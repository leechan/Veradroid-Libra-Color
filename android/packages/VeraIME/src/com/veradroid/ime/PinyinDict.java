// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.ime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The phrase dictionary (assets/pinyin.dat, written by tools/ime/gen_pinyin_dict.py), read in place: the buffer is
 * a read-only mapping of the file inside the APK, so nothing but the syllable names is copied to the heap.
 * Plain Java (no Android classes): the same code runs in the JVM tests.
 *
 * A trie over syllable ids; a node at depth L holds the words of L characters with exactly those syllables, cheapest
 * first.  Costs are -ln(p) * 10.  Word ids are positions in the word table; the id {@link #start} is "start of sentence".
 */
final class PinyinDict {
    static final int SCALE = 10;

    private final ByteBuffer b;
    final int nSyl, nNodes, nWords, maxLen, nBiA, nBi;
    private final int oWords, oBiA, oBiOff, oBi;
    /** the trie index, copied out of the mapping (bulk copies): array reads are much cheaper than buffer reads,
     *  above all in the interpreter (legacy models run the IME without ahead-of-time compiled code) */
    final char[] nodeSyl;
    final int[] nodeChild, nodeWord;
    /** syllable id -> letters, sorted */
    final char[][] syl;
    /** compact trie over the syllables: node*26 + letter -> child, terminal id, prefix id range */
    final int[] sylNext, sylTerm, sylLoArr, sylHiArr;
    /** bigram tables copied out of the mapping for fast (interpreter-safe) lookups */
    final int[] biRowA, biOff, biE;
    /** per-word metadata (length, unigram cost, backoff cost, context tail length) */
    final byte[] wordLenA, wordCostA, wordBowA, wordTailA;
    final int[] lenFirst, lenOff;
    /** small direct-mapped cache of the formatted word text (immutable, so safe to share) */
    private final int[] textKey = new int[1024];
    private final String[] textVal = new String[1024];
    /** word id of "start of sentence" (context only) */
    final int start;

    PinyinDict(ByteBuffer buf) {
        b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        if (b.capacity() < 64 || b.getInt(0) != 0x31595056 || b.getInt(4) != 1) throw new IllegalArgumentException("not a VPY1 dictionary");
        nSyl = b.getInt(8); nNodes = b.getInt(12); nWords = b.getInt(16); maxLen = b.getInt(20);
        nBiA = b.getInt(24); nBi = b.getInt(28);
        int oSyl = b.getInt(32);
        int oNodeSyl = b.getInt(36), oNodeChild = b.getInt(40), oNodeWord = b.getInt(44);
        int oLen = b.getInt(48);
        oWords = b.getInt(52); oBiA = b.getInt(56); oBiOff = oBiA + 4 * nBiA; oBi = b.getInt(60);
        if (oBiA < 0 || oBiOff + 4L * (nBiA + 1) > b.capacity() || oBi + 4L * nBi > b.capacity())
            throw new IllegalArgumentException("dictionary truncated");
        nodeSyl = new char[nNodes];
        nodeChild = new int[nNodes + 1];
        nodeWord = new int[nNodes + 1];
        ByteBuffer v = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        v.position(oNodeSyl); v.slice().order(ByteOrder.LITTLE_ENDIAN).asCharBuffer().get(nodeSyl);
        v.position(oNodeChild); v.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(nodeChild);
        v.position(oNodeWord); v.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(nodeWord);
        syl = new char[nSyl][];
        for (int i = 0; i < nSyl; i++) {
            int n = 0;
            while (n < 8 && b.get(oSyl + 8 * i + n) != 0) n++;
            syl[i] = new char[n];
            for (int k = 0; k < n; k++) syl[i][k] = (char) b.get(oSyl + 8 * i + k);
        }
        lenFirst = new int[maxLen + 2];
        lenOff = new int[maxLen + 2];
        for (int i = 0; i < maxLen + 2; i++) { lenFirst[i] = b.getInt(oLen + 8 * i); lenOff[i] = b.getInt(oLen + 8 * i + 4); }
        start = nWords;

        // bigram table: row keys, row offsets, entries as plain int arrays
        biRowA = new int[nBiA];
        biOff = new int[nBiA + 1];
        biE = new int[nBi];
        if (nBiA > 0) {
            v.position(oBiA); v.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(biRowA);
            v.position(oBiOff); v.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(biOff);
        }
        if (nBi > 0) {
            v.position(oBi); v.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(biE);
        }

        // syllable trie: insertion in sorted id order gives each prefix its contiguous id range
        int cap = Math.max(64, nSyl * 8);
        int[] nx = new int[cap * 26], term = new int[cap], loA = new int[cap], hiA = new int[cap];
        java.util.Arrays.fill(nx, -1);
        java.util.Arrays.fill(term, -1);
        java.util.Arrays.fill(loA, nSyl);
        java.util.Arrays.fill(hiA, 0);
        int nodes = 1;
        for (int sid = 0; sid < nSyl; sid++) {
            int node = 0;
            if (sid < loA[node]) loA[node] = sid;
            hiA[node] = sid + 1;
            char[] w = syl[sid];
            for (int k = 0; k < w.length; k++) {
                int ci = node * 26 + (w[k] - 'a');
                int next = nx[ci];
                if (next < 0) {
                    if (nodes == cap) {
                        int ncap = cap * 2;
                        nx = java.util.Arrays.copyOf(nx, ncap * 26);
                        java.util.Arrays.fill(nx, cap * 26, ncap * 26, -1);
                        term = java.util.Arrays.copyOf(term, ncap);
                        java.util.Arrays.fill(term, cap, ncap, -1);
                        loA = java.util.Arrays.copyOf(loA, ncap);
                        java.util.Arrays.fill(loA, cap, ncap, nSyl);
                        hiA = java.util.Arrays.copyOf(hiA, ncap);
                        java.util.Arrays.fill(hiA, cap, ncap, 0);
                        cap = ncap;
                    }
                    next = nodes++;
                    nx[ci] = next;
                }
                node = next;
                if (sid < loA[node]) loA[node] = sid;
                hiA[node] = sid + 1;
            }
            term[node] = sid;
        }
        sylNext = java.util.Arrays.copyOf(nx, nodes * 26);
        sylTerm = java.util.Arrays.copyOf(term, nodes);
        sylLoArr = java.util.Arrays.copyOf(loA, nodes);
        sylHiArr = java.util.Arrays.copyOf(hiA, nodes);

        wordLenA = new byte[nWords];
        wordCostA = new byte[nWords];
        wordBowA = new byte[nWords];
        wordTailA = new byte[nWords];
        for (int len = 1; len <= maxLen; len++) {
            int from = lenFirst[len], to = lenFirst[len + 1];
            int base = oWords + lenOff[len], recLen = 2 * len + 3;
            for (int id = from; id < to; id++) {
                int q = base + (id - from) * recLen + 2 * len;
                wordLenA[id] = (byte) len;
                wordCostA[id] = b.get(q);
                wordBowA[id] = b.get(q + 1);
                wordTailA[id] = b.get(q + 2);
            }
        }
        java.util.Arrays.fill(textKey, Integer.MIN_VALUE);
    }

    // ---------------------------------------------------------------- syllables

    /** id of the syllable s[from, from+len), or -1 */
    int syllable(char[] s, int from, int len) {
        int lo = 0, hi = nSyl - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1, c = compare(syl[mid], s, from, len);
            if (c == 0) return mid;
            if (c < 0) lo = mid + 1; else hi = mid - 1;
        }
        return -1;
    }

    /** first syllable id that is >= the prefix s[from, from+len) */
    int syllableLower(char[] s, int from, int len) {
        int lo = 0, hi = nSyl;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (compare(syl[mid], s, from, len) < 0) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    /** one past the last syllable id that starts with s[from, from+len) */
    int syllableUpper(char[] s, int from, int len) {
        int i = syllableLower(s, from, len);
        while (i < nSyl && startsWith(syl[i], s, from, len)) i++;
        return i;
    }

    private static boolean startsWith(char[] a, char[] s, int from, int len) {
        if (a.length < len) return false;
        for (int i = 0; i < len; i++) if (a[i] != s[from + i]) return false;
        return true;
    }

    private static int compare(char[] a, char[] s, int from, int len) {
        int n = Math.min(a.length, len);
        for (int i = 0; i < n; i++) { int d = a[i] - s[from + i]; if (d != 0) return d; }
        return a.length - len;
    }

    int syllable(String s) { return syllable(s.toCharArray(), 0, s.length()); }

    // ---------------------------------------------------------------- trie

    int nodeSyl(int n) { return nodeSyl[n]; }
    int childStart(int n) { return nodeChild[n]; }
    int wordStart(int n) { return nodeWord[n]; }

    /** first child of node whose syllable id is >= s (may be the end of the children) */
    int childLower(int node, int s) {
        int lo = nodeChild[node], hi = nodeChild[node + 1];
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (nodeSyl[mid] < s) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    int child(int node, int s) {
        int lo = nodeChild[node], hi = nodeChild[node + 1];
        if (lo >= hi) return -1;
        int v = nodeSyl[lo];
        if (v == s) return lo;
        if (v > s || hi - lo == 1) return -1;
        lo++;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (nodeSyl[mid] < s) lo = mid + 1; else hi = mid;
        }
        return lo < nodeChild[node + 1] && nodeSyl[lo] == s ? lo : -1;
    }

    int parent(int node) {
        int lo = 0, hi = nNodes - 1;            // last p with childStart(p) <= node
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (childStart(mid) <= node) lo = mid; else hi = mid - 1;
        }
        return lo;
    }

    /** node of a syllable sequence, or -1 */
    int node(int[] syls) {
        int n = 0;
        for (int i = 0; i < syls.length && n >= 0; i++) n = child(n, syls[i]);
        return n;
    }

    // ---------------------------------------------------------------- words

    int wordLen(int id) {
        if (id >= 0 && id < nWords) return wordLenA[id] & 0xff;
        int l = 1;
        while (l < maxLen && id >= lenFirst[l + 1]) l++;
        return l;
    }

    private int rec(int id, int len) { return oWords + lenOff[len] + (id - lenFirst[len]) * (2 * len + 3); }

    String text(int id) {
        int slot = ((id * 0x9E3779B1) >>> 22) & 1023;
        if (textKey[slot] == id) return textVal[slot];
        int len = wordLen(id), o = rec(id, len);
        char[] c = new char[len];
        for (int i = 0; i < len; i++) c[i] = b.getChar(o + 2 * i);
        String s = new String(c);
        textKey[slot] = id; textVal[slot] = s;
        return s;
    }

    int cost(int id, int len) { return wordCostA[id] & 0xff; }
    int cost(int id) { return wordCostA[id] & 0xff; }

    /** backoff cost of a context word: added when the next word is not one of its listed followers */
    int backoff(int id) {
        if (id < 0 || id >= nWords) return 0;
        return wordBowA[id] & 0xff;
    }

    /**
     * The word whose followers apply after word id: the last word of its chain (你好 -> 好), or id itself.
     * -1 when that word is not in the dictionary.
     */
    int context(int id) {
        if (id < 0 || id >= nWords) return id;
        int len = wordLen(id), o = rec(id, len), tail = wordTailA[id] & 0xff;
        if (tail == 0 || tail >= len) return id;
        int[] p = path(nodeOf(id)), syls = new int[tail];
        char[] c = new char[tail];
        for (int i = 0; i < tail; i++) { syls[i] = p[len - tail + i]; c[i] = b.getChar(o + 2 * (len - tail + i)); }
        return find(syls, new String(c));
    }

    /** the node that holds a word (its syllables are the path to it) */
    int nodeOf(int id) {
        int lo = 0, hi = nNodes - 1;            // last node with wordStart(n) <= id
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (wordStart(mid) <= id) lo = mid; else hi = mid - 1;
        }
        return lo;
    }

    /** syllable ids of a node, root first */
    int[] path(int node) {
        int d = 0;
        for (int n = node; n != 0; n = parent(n)) d++;
        int[] p = new int[d];
        for (int n = node; n != 0; n = parent(n)) p[--d] = nodeSyl(n);
        return p;
    }

    /** id of the word with these syllables and this text, or -1 */
    int find(int[] syls, String text) {
        int n = node(syls);
        if (n < 0 || text.length() != syls.length) return -1;
        for (int id = wordStart(n), e = wordStart(n + 1); id < e; id++) {
            int o = rec(id, syls.length), i = 0;
            while (i < syls.length && b.getChar(o + 2 * i) == text.charAt(i)) i++;
            if (i == syls.length) return id;
        }
        return -1;
    }

    // ---------------------------------------------------------------- bigrams

    /** row of a context word in the bigram table, or -1 */
    int row(int a) {
        if (a < 0) return -1;
        int lo = 0, hi = nBiA - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1, v = biRowA[mid];
            if (v == a) return mid;
            if (v < a) lo = mid + 1; else hi = mid - 1;
        }
        return -1;
    }

    int rowStart(int row) { return biOff[row]; }
    int rowEnd(int row) { return biOff[row + 1]; }
    /** entry i of the bigram table: follower id << 8 | cost */
    int entry(int i) { return biE[i]; }

    /** first entry in [from, to) whose follower id is >= id */
    int entryLower(int from, int to, int id) {
        while (from < to) {
            int mid = (from + to) >>> 1;
            if ((biE[mid] >>> 8) < id) from = mid + 1; else to = mid;
        }
        return from;
    }

    /** cost of word w after the context row, or -1 when it is not listed */
    int follow(int row, int w) {
        if (row < 0) return -1;
        int e = biOff[row + 1], i = entryLower(biOff[row], e, w);
        if (i < e) { int v = biE[i]; if ((v >>> 8) == w) return v & 0xff; }
        return -1;
    }
}
