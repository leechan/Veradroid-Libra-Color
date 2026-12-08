package com.veradroid.home;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.TextPaint;
import android.widget.TextView;

/**
 * Reader body text, fully justified (API 25's StaticLayout has no JUSTIFICATION_MODE; that arrived in API 26).
 *
 * Line breaking is left entirely to the TextView's own StaticLayout (left-aligned, same parameters as pagination);
 * only drawing changes here: for each line, compute how far it falls short of the right margin and spread that
 * evenly over the line's stretchable points --
 * between any two CJK characters (including full-width punctuation; —— …… and curly quotes don't count, they only
 * stretch on the side touching a CJK character), between CJK and Latin text, and in Latin text only at spaces
 * (words are never split apart).
 * The last line of a paragraph (ends in a newline), and the last line of the page when the paragraph ends there,
 * stay left-aligned.
 * Trailing spaces have no width (not stretched; the last visible character sits flush with the right margin, so
 * full stops and commas touch the right margin at line end).
 * A line with nowhere to stretch (one very long word / URL) or needing too much per gap (more than two character
 * widths) also stays left-aligned, so the text isn't pulled apart.
 * So pagination, resume position and bookmarks are unaffected: each page holds exactly the same text as when
 * left-aligned.
 */
final class JustifiedText extends TextView {
    private boolean justify;
    /** The paragraph continues past this page's last line (on the next page): justify the last line too. */
    private boolean continues;

    JustifiedText(Context c) { super(c); }

    void setJustify(boolean on) { if (on != justify) { justify = on; invalidate(); } }
    void setContinues(boolean on) { if (on != continues) { continues = on; invalidate(); } }
    boolean justify() { return justify; }

    /** Tappable links on this page (EPUB footnote markers, TOC links): [start, end) pairs, as offsets into this page's text. Drawn with a dashed underline. */
    private int[] links = new int[0];
    void setLinks(int[] l) { links = l == null ? new int[0] : l; invalidate(); }

    @Override protected void onDraw(Canvas canvas) {
        Layout l = getLayout();
        if (!justify || l == null) { super.onDraw(canvas); if (l != null && links.length > 0) drawLinks(canvas, l); return; }
        CharSequence text = l.getText();
        TextPaint p = getPaint();
        p.setColor(getCurrentTextColor());
        p.drawableState = getDrawableState();
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        int top = getScrollY(), bottom = top + getHeight();
        int n = l.getLineCount();
        for (int line = 0; line < n; line++) {
            if (l.getLineBottom(line) < top) continue;
            if (l.getLineTop(line) > bottom) break;
            int s = l.getLineStart(line), e = l.getLineEnd(line);
            int ve = e;                                            // Strip trailing newline and whitespace
            while (ve > s && isTrailingSpace(text.charAt(ve - 1))) ve--;
            boolean paraEnd = e > s && text.charAt(e - 1) == '\n' || line == n - 1 && !continues;
            float left = l.getParagraphLeft(line);                 // First-line indent (LeadingMarginSpan) is already included
            float avail = l.getParagraphRight(line) - left;
            int base = l.getLineBaseline(line);
            if (paraEnd || ve <= s || !drawJustified(canvas, text, s, ve, left, avail, base, p)) {
                canvas.drawText(text, s, ve, l.getLineLeft(line), base, p);
            }
        }
        canvas.restore();
        if (links.length > 0) drawLinks(canvas, l);
    }

    /** Draw a dashed line under a link (clear on e-ink, and distinct from underlines in the text). */
    private void drawLinks(Canvas canvas, Layout l) {
        CharSequence text = l.getText();
        android.graphics.Paint lp = new android.graphics.Paint();
        lp.setColor(getCurrentTextColor());
        float th = Math.max(2f, getTextSize() / 14f);
        float dash = getTextSize() / 4f;
        canvas.save();
        canvas.translate(getCompoundPaddingLeft(), getExtendedPaddingTop());
        for (int k = 0; k + 1 < links.length; k += 2) {
            int a = Math.max(0, links[k]), b = Math.min(text.length(), links[k + 1]);
            if (b <= a) continue;
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                float y = l.getLineBaseline(line) + th * 2;
                for (float x = r[0]; x < r[1]; x += dash * 1.6f) canvas.drawRect(x, y, Math.min(r[1], x + dash), y + th, lp);
            }
        }
        canvas.restore();
    }

    /** Left and right screen edges of characters [a, b) on line `line` (stretched positions when justified); null if not on this line. */
    private float[] span(Layout l, CharSequence text, int line, int a, int b) {
        int s = l.getLineStart(line), e = l.getLineEnd(line);
        int ve = e;
        while (ve > s && isTrailingSpace(text.charAt(ve - 1))) ve--;
        int x0 = Math.max(a, s), x1 = Math.min(b, ve);
        if (x1 <= x0) return null;
        float per = justify ? perOf(l, text, line, s, e, ve) : -1;
        return new float[] { xAt(l, text, line, s, x0, per), xAt(l, text, line, s, x1, per) };
    }

    /** How much each gap on this line is stretched when justified; -1 if the line stays left-aligned (same test as onDraw). */
    private float perOf(Layout l, CharSequence text, int line, int s, int e, int ve) {
        boolean paraEnd = e > s && text.charAt(e - 1) == '\n' || line == l.getLineCount() - 1 && !continues;
        if (paraEnd || ve <= s) return -1;
        TextPaint p = getPaint();
        int lead = s;
        while (lead < ve && text.charAt(lead) == '\u3000') lead++;
        int gaps = 0;
        for (int i = s + 1; i < ve; i++) if (i > lead && breakBetween(text.charAt(i - 1), text.charAt(i))) gaps++;
        float natural = p.measureText(text, s, ve);
        float extra = l.getParagraphRight(line) - l.getParagraphLeft(line) - natural;
        if (gaps == 0 || extra <= 0) return -1;
        float per = extra / gaps;
        return per > 2 * p.getTextSize() ? -1 : per;
    }

    private float xAt(Layout l, CharSequence text, int line, int s, int off, float per) {
        if (per < 0) return l.getPrimaryHorizontal(off);
        int lead = s;
        while (lead < off && text.charAt(lead) == '\u3000') lead++;
        int gaps = 0;
        for (int i = s + 1; i <= off && i < text.length(); i++) if (i > lead && breakBetween(text.charAt(i - 1), text.charAt(i))) gaps++;
        return l.getParagraphLeft(line) + getPaint().measureText(text, s, off) + per * gaps;
    }

    /**
     * Index (index in links / 2) of the link near the tap at (x, y) (view coordinates), or -1 if none.
     * Footnote markers are often a single character and hard to hit with a finger: anything within one line
     * vertically and slop pixels horizontally counts; the nearest wins.
     */
    int linkAt(float x, float y, float slop) {
        Layout l = getLayout();
        if (l == null || links.length == 0) return -1;
        CharSequence text = l.getText();
        x -= getCompoundPaddingLeft(); y -= getExtendedPaddingTop();
        int best = -1; float bestD = Float.MAX_VALUE;
        for (int k = 0; k + 1 < links.length; k += 2) {
            int a = Math.max(0, links[k]), b = Math.min(text.length(), links[k + 1]);
            if (b <= a) continue;
            for (int line = l.getLineForOffset(a); line < l.getLineCount() && l.getLineStart(line) < b; line++) {
                float[] r = span(l, text, line, a, b);
                if (r == null) continue;
                float top = l.getLineTop(line), bot = l.getLineBottom(line);
                float dx = x < r[0] ? r[0] - x : x > r[1] ? x - r[1] : 0;
                float dy = y < top ? top - y : y > bot ? y - bot : 0;
                if (dx > slop || dy > slop * 0.6f) continue;
                float d = dx + dy;
                if (d < bestD) { bestD = d; best = k / 2; }
            }
        }
        return best;
    }

    /** Draw one justified line; returns false if it shouldn't be stretched (the caller draws it normally). */
    private static boolean drawJustified(Canvas c, CharSequence t, int s, int e, float x, float avail, int y, TextPaint p) {
        // First count the stretch points and measure the natural width (measured per run: text between two stretch points is measured together, so Latin letter spacing is unchanged)
        // Paragraphs indented with full-width spaces (common in Chinese TXT: "　　"): the indent spaces are not stretched, so all first-line indents are equally wide
        int lead = s;
        while (lead < e && t.charAt(lead) == '\u3000') lead++;
        int gaps = 0;
        float natural = 0;
        int runStart = s;
        for (int i = s + 1; i <= e; i++) {
            if (i == e || i > lead && breakBetween(t.charAt(i - 1), t.charAt(i))) {
                natural += p.measureText(t, runStart, i);
                if (i < e) gaps++;
                runStart = i;
            }
        }
        float extra = avail - natural;
        if (gaps == 0 || extra <= 0) return false;
        float per = extra / gaps;
        if (per > 2 * p.getTextSize()) return false;              // More than two character widths per gap: left-aligned looks better
        runStart = s;
        for (int i = s + 1; i <= e; i++) {
            if (i == e || i > lead && breakBetween(t.charAt(i - 1), t.charAt(i))) {
                c.drawText(t, runStart, i, x, y, p);
                x += p.measureText(t, runStart, i) + per;
                runStart = i;
            }
        }
        return true;
    }

    /** Can the gap between a and b stretch: after a space, before/after a CJK character (not inside a surrogate pair or before a combining mark). */
    static boolean breakBetween(char a, char b) {
        if (Character.isHighSurrogate(a) || Character.isLowSurrogate(b)) return false;
        if (Character.getType(b) == Character.NON_SPACING_MARK || Character.getType(b) == Character.ENCLOSING_MARK) return false;
        if (a == '\u00A0' || b == '\u00A0') return false;             // No-break space: both sides stay together
        if (b == ' ') return false;                                // A space belongs to the preceding word; the stretch point is after the space
        if (a == ' ') return true;
        return cjk(a) || cjk(b);
    }

    private static boolean isTrailingSpace(char c) { return c == '\n' || c == '\r' || c == ' ' || c == '\t'; }

    /** CJK ideographs, kana, bopomofo, full-width punctuation and full-width letters (gaps between these can all stretch evenly). */
    static boolean cjk(char c) {
        return c >= 0x2E80 && c <= 0x9FFF      // Radicals, CJK symbols and punctuation (incl. ideographic space, 「」《》。、), kana, bopomofo, unified ideographs
            || c >= 0xAC00 && c <= 0xD7AF      // Hangul
            || c >= 0xF900 && c <= 0xFAFF      // CJK compatibility ideographs
            || c >= 0xFE30 && c <= 0xFE4F      // CJK compatibility forms (vertical punctuation)
            || c >= 0xFF00 && c <= 0xFFEF;     // Full-width ASCII and punctuation (，！？：；（）)
        // —— …… and curly quotes don't count: they are used in both Chinese and English, and counting them would stretch English ago—never into ago — never; next to a CJK character the CJK side still stretches, and two dashes are never pulled apart (—— stays whole)
    }
}
