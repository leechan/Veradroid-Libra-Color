package com.veradroid.home;

/**
 * Page-turn and animation-direction logic for the reader, used before the whole book has been paginated.
 */
final class ReaderTurn {
    private ReaderTurn() { }

    /** Where a page starting at from ends (ReaderActivity.pageEnd). */
    interface Cut { int end(String s, int from); }

    /** Skip blank lines at the top of a page (no page starts with a blank line). */
    static int skipBreaks(String s, int i) {
        while (i < s.length() && (s.charAt(i) == '\n' || s.charAt(i) == '\r')) i++;
        return i;
    }

    /**
     * Start of the last page in this chapter that starts before before; -1 if there is no page before it.
     * before = Integer.MAX_VALUE: start of the chapter's last page; -1 for an empty chapter.
     */
    static int prevStart(String s, int before, Cut cut) {
        int i = 0, last = -1;
        while (i < s.length()) {
            i = skipBreaks(s, i);
            if (i >= s.length() || i >= before) break;
            last = i;
            int e = cut.end(s, i);
            i = e > i ? e : i + 1;
        }
        return last;
    }

    /** Is there more text in this chapter after page [start, end)? (No = last page of the chapter; the next page goes into the next chapter.) */
    static boolean chapterHasMore(String s, int end) {
        return skipBreaks(s, Math.max(0, end)) < s.length();
    }

    /** Direction for the display bridge SWIPE (0 down, 1 up, 2 left, 3 right); -1 = no animation. mode: 0 off, 1 follow, 2 left, 3 right, 4 up, 5 down. */
    static int slideDir(int mode, boolean noSwipe, int dir) {
        if (mode <= 0 || mode > 5 || noSwipe) return -1;
        switch (mode) {
        case 2: return 2;
        case 3: return 3;
        case 4: return 1;
        case 5: return 0;
        default: return dir < 0 ? 3 : 2;
        }
    }
}
