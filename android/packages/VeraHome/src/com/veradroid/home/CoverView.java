// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/**
 * A book's cover cell, all in a single View: the cover image (center-cropped) or a white placeholder with
 * "title + format", a 1-pixel black border, and a white-on-black progress badge in the top-right corner. A cell used
 * to be FrameLayout + ImageView + two or three TextViews, so a page had dozens of views to measure and lay out;
 * now it is one view per cell, so building and drawing a page are both fast, and there is no pressed state (a
 * pressed highlight costs an extra frame on e-ink).
 */
class CoverView extends View {
    private final Lib.Book book;
    private Bitmap bitmap;
    private final boolean badge;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private StaticLayout titleLayout;
    private int titleFor = -1;

    CoverView(Context c, Lib.Book b, Bitmap bm, boolean badge) {
        super(c);
        book = b;
        bitmap = bm;
        this.badge = badge;
        text.setTypeface(Fonts.typeface(c));
    }

    Lib.Book book() { return book; }
    boolean hasBitmap() { return bitmap != null && !bitmap.isRecycled(); }
    void setBitmap(Bitmap bm) { if (bm != bitmap) { bitmap = bm; invalidate(); } }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (hasBitmap()) {
            // Center-crop to the cell's aspect ratio
            int bw = bitmap.getWidth(), bh = bitmap.getHeight();
            Rect src;
            if ((long) bw * h > (long) bh * w) { int cw = (int) ((long) bh * w / h); src = new Rect((bw - cw) / 2, 0, (bw + cw) / 2, bh); }
            else { int ch = (int) ((long) bw * h / w); src = new Rect(0, (bh - ch) / 2, bw, (bh + ch) / 2); }
            c.drawBitmap(bitmap, src, new Rect(0, 0, w, h), paint);
        } else {
            c.drawColor(Color.WHITE);
            float ts = Math.max(14f, w / 8.5f);
            // This paint is also used for the format name and badge, so reset it before drawing the title each time (the layout references the same paint)
            text.setColor(Color.BLACK);
            text.setFakeBoldText(true);
            text.setTextSize(ts);
            if (titleLayout == null || titleFor != w) {
                int pad = Math.max(6, w / 12);
                CharSequence t = book.title == null ? "" : book.title;
                titleLayout = new StaticLayout(t, 0, t.length(), text, Math.max(10, w - 2 * pad), Layout.Alignment.ALIGN_CENTER,
                    1.15f, 0f, false, TextUtils.TruncateAt.END, Math.max(10, w - 2 * pad));
                titleFor = w;
            }
            int lines = Math.min(titleLayout.getLineCount(), h > w ? 4 : 2);
            int th = titleLayout.getLineBottom(lines - 1);
            c.save();
            c.translate(Math.max(6, w / 12), Math.max(4, (h - th) / 2 - h / 14));
            c.clipRect(0, 0, titleLayout.getWidth(), th);
            titleLayout.draw(c);
            c.restore();
            text.setFakeBoldText(false);
            text.setTextSize(ts * 0.62f);
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText(book.ext(), w / 2f, h - ts * 0.7f, text);
            text.setTextAlign(Paint.Align.LEFT);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(Color.BLACK);
        paint.setStrokeWidth(hasBitmap() ? 1 : 2);
        float half = hasBitmap() ? 0.5f : 1f;
        c.drawRect(half, half, w - half, h - half, paint);
        if (badge && (book.percent > 0 || book.lastRead > 1)) {
            String s = book.percent >= 100 ? L.s("Done", "已读") : book.percent + "%";
            float bs = Math.max(20f, w / 11f);   // Must stay legible on small covers
            text.setTextSize(bs);
            text.setFakeBoldText(true);
            float tw = text.measureText(s), px = bs * 0.45f, bh = bs * 1.45f;
            paint.setStyle(Paint.Style.FILL);
            c.drawRect(w - tw - 2 * px, 0, w, bh, paint);
            text.setColor(Color.WHITE);
            c.drawText(s, w - tw - px, bh - bs * 0.38f, text);
            text.setColor(Color.BLACK);
        }
        paint.setStyle(Paint.Style.FILL);
    }
}
