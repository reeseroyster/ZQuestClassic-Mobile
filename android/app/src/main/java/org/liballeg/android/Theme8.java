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

/** The app's one look: the library, the touch pad, every menu, dialog and message. */
public final class Theme8 {
    public static final int INK = 0xFF0B0F0C, PANEL = 0xFF161D17, EDGE = 0xFF3B433C;
    public static final int CREAM = 0xFFFFF3D6, DIM = 0xFFA8A48F, GREEN = 0xFF8FE04B, GOLD = 0xFFFFB52E;

    private static Typeface font;

    private Theme8() { }

    public static Typeface font(Context c) {
        if (font == null) font = android.os.Build.VERSION.SDK_INT >= 26
                ? c.getResources().getFont(R.font.press_start) : Typeface.MONOSPACE;
        return font;
    }

    public static void text(TextView t, float sp, int color) {
        t.setTypeface(font(t.getContext()));
        t.setTextSize(sp);
        t.setTextColor(color);
    }

    /** A short message in our look. Android only styles these itself when no view is given. */
    public static void toast(Context c, CharSequence message, boolean longer) {
        float d = c.getResources().getDisplayMetrics().density;
        TextView t = new TextView(c);
        text(t, 10, CREAM);
        t.setText(message);
        t.setGravity(android.view.Gravity.CENTER);
        t.setLineSpacing(0, 1.6f);
        t.setMaxWidth((int) (Math.min(420 * d, c.getResources().getDisplayMetrics().widthPixels * .86f)));
        t.setPadding((int) (18 * d), (int) (14 * d), (int) (18 * d), (int) (14 * d));
        t.setBackground(box(PANEL, GREEN, (int) Math.max(2, 3 * d), 1));
        android.widget.Toast toast = new android.widget.Toast(c.getApplicationContext());
        toast.setDuration(longer ? android.widget.Toast.LENGTH_LONG : android.widget.Toast.LENGTH_SHORT);
        toast.setGravity(android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL, 0, (int) (84 * d));
        toast.setView(t);
        toast.show();
    }

    /** Every dialog goes through here: pixel frame, room around the content, our font. */
    public static android.app.AlertDialog show(android.app.AlertDialog.Builder builder) {
        android.app.AlertDialog dialog = builder.create();
        float d = dialog.getContext().getResources().getDisplayMetrics().density;
        // The inset doubles as the window's padding, which keeps content inside the frame.
        dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.InsetDrawable(
                box(PANEL, GREEN, (int) Math.max(2, 3 * d), 2), (int) (16 * d)));
        dialog.show();
        TextView message = dialog.findViewById(android.R.id.message);
        if (message != null) {
            text(message, 11, CREAM);
            message.setLineSpacing(0, 1.6f);
            message.setPadding(message.getPaddingLeft(), (int) (16 * d), message.getPaddingRight(), message.getPaddingBottom());
        }
        return dialog;
    }

    /** A box with corners cut in square steps, the way a sprite would draw a rounded one. */
    public static Drawable box(final int fill, final int edge, final int px, final int steps) {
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
