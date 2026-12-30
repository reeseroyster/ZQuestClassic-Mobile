package org.liballeg.android;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.widget.TextView;

import org.zquestclassic.android.R;

/** The quest shelf's look, for the pad and menus drawn over the game. */
final class Theme8 {
    static final int INK = 0xFF0B0F0C, PANEL = 0xFF161D17, EDGE = 0xFF3B433C;
    static final int CREAM = 0xFFFFF3D6, DIM = 0xFFA8A48F, GREEN = 0xFF8FE04B, GOLD = 0xFFFFB52E;

    private static Typeface font;

    private Theme8() { }

    static Typeface font(Context c) {
        if (font == null) font = android.os.Build.VERSION.SDK_INT >= 26
                ? c.getResources().getFont(R.font.press_start) : Typeface.MONOSPACE;
        return font;
    }

    static void text(TextView t, float sp, int color) {
        t.setTypeface(font(t.getContext()));
        t.setTextSize(sp);
        t.setTextColor(color);
    }

    /** Shows a dialog with its message in our font; the platform layout hard-codes its own. */
    static void show(android.app.AlertDialog.Builder builder) {
        TextView message = builder.show().findViewById(android.R.id.message);
        if (message == null) return;
        text(message, 10, CREAM);
        message.setLineSpacing(0, 1.6f);
    }

    /** A box with corners cut in square steps, the way a sprite would draw a rounded one. */
    static Drawable box(final int fill, final int edge, final int px, final int steps) {
        return new Drawable() {
            private final Paint paint = new Paint();          // no anti-aliasing: hard pixels

            private void shape(Canvas c, Rect b, int inset, int color) {
                paint.setColor(color);
                for (int i = 0; i <= steps; i++) {
                    int x = inset + i * px, y = inset + (steps - i) * px;
                    c.drawRect(b.left + x, b.top + y, b.right - x, b.bottom - y, paint);
                }
            }

            @Override public void draw(Canvas c) {
                Rect b = getBounds();
                // The rim is cut out of the fill so see-through buttons don't double up.
                int save = c.saveLayer(b.left, b.top, b.right, b.bottom, null);
                shape(c, b, 0, edge);
                paint.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC));
                shape(c, b, px, fill);
                paint.setXfermode(null);
                c.restoreToCount(save);
            }

            @Override public void setAlpha(int a) { }
            @Override public void setColorFilter(ColorFilter f) { }
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }
}
