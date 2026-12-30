package org.zquestclassic.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import org.liballeg.android.Theme8;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The library as a shelf of game covers. A cover is the last thing the player saw in
 * that quest (PlayerActivity saves it); quests never played get a generated tile map.
 * Swipe or use a D-pad to move, tap the big cover or press A to play. Upright, the space
 * below holds every quest as a small cover; tapping one brings it to the front.
 */
final class QuestShelf extends View {
    interface OnPlay { void play(File quest); }
    interface OnHold { void hold(Item quest); }

    static final class Item {
        final String title; final File file; final boolean played; final Bitmap cover;
        Item(String title, File file, File coverFile, File saveFile) {
            this.title = title; this.file = file;
            Bitmap b = coverFile.isFile() ? BitmapFactory.decodeFile(coverFile.getPath(), small()) : null;
            played = b != null || saveFile.isFile();   // saves can predate covers
            cover = b != null ? b : tileMap(title);
        }
    }

    /** Half the memory per cover; big libraries hold a lot of them. */
    private static BitmapFactory.Options small() {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return o;
    }

    private static final int INK = Theme8.INK, CREAM = Theme8.CREAM, GREEN = Theme8.GREEN, GOLD = Theme8.GOLD;

    private final List<Item> items = new ArrayList<>();
    private final Paint pixels = new Paint();
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final OverScroller scroller;
    private final int slop;
    private final OnPlay onPlay;
    private final OnHold onHold;
    private final Runnable holdTimer = this::held;
    private boolean wasHeld;
    private final float density;
    private VelocityTracker velocity;
    private float position, downX, downY, lastX;                     // position is in cards, not pixels
    private boolean dragging;
    private int settled = -1;

    QuestShelf(Context context, Typeface font, OnPlay onPlay, OnHold onHold) {
        super(context);
        this.onPlay = onPlay;
        this.onHold = onHold;
        density = getResources().getDisplayMetrics().density;
        scroller = new OverScroller(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        text.setTypeface(font);
        text.setTextAlign(Paint.Align.CENTER);
        setFocusable(true);
        setFocusableInTouchMode(true);
        pixels.setFilterBitmap(false);                        // on by default since Android 12; keep hard pixels
        setDefaultFocusHighlight();
    }

    private void setDefaultFocusHighlight() {
        if (android.os.Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
    }

    void setItems(List<Item> next, String select) {
        items.clear();
        items.addAll(next);
        position = 0;
        for (int i = 0; i < items.size(); i++) if (items.get(i).file.getPath().equals(select)) position = i;
        settled = -1;
        describe();
        invalidate();
    }

    Item selected() { return items.isEmpty() ? null : items.get(current()); }

    private void held() {
        int i = thumbAt(downX, downY);
        if (i < 0 && Math.abs(downX - getWidth() / 2f) <= cardW() / 2 && downY < cardY() + cardH() / 2) i = current();
        if (i < 0) return;
        wasHeld = true;
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        onHold.hold(items.get(i));
    }

    private int current() { return Math.max(0, Math.min(items.size() - 1, Math.round(position))); }

    private void describe() {
        if (items.isEmpty() || settled == current()) return;
        settled = current();
        setContentDescription(items.get(settled).title + ", quest " + (settled + 1) + " of " + items.size() + ". Double tap to play.");
    }

    private static final float RATIO = 8f / 7f;               // a full 256x224 game screen
    private static final int COLS = 3;

    private boolean upright() { return getHeight() > getWidth(); }
    private float cardH() { return upright() ? Math.min(getWidth() * .80f / RATIO, getHeight() * .46f) : Math.min(getHeight() * .61f, getWidth() * .5f / RATIO); }
    private float cardW() { return cardH() * RATIO; }
    private float cardY() { return upright() ? 14 * density + cardH() / 2 : getHeight() * .40f; }
    private float step() { return cardW() * (upright() ? .92f : .86f); }

    // The upright grid of small covers.
    private float gap() { return 12 * density; }
    private float gridTop() { return cardY() + cardH() / 2 + 96 * density; }
    private float thumbW() { return (getWidth() - gap() * (COLS + 1)) / COLS; }
    private float thumbH() { return thumbW() / RATIO; }
    private int gridRows() { return Math.max(0, (int) ((getHeight() - gridTop()) / (thumbH() + gap()))); }
    private boolean hasGrid() { return upright() && items.size() > 1 && gridRows() > 0; }
    /** First row shown, chosen so the selected quest is always on screen. */
    private int firstRow() {
        int rows = (items.size() + COLS - 1) / COLS, shown = gridRows();
        return Math.max(0, Math.min(rows - shown, current() / COLS - shown / 2));
    }
    private RectF thumb(int i) {
        int slot = i - firstRow() * COLS;
        float x = gap() + (slot % COLS) * (thumbW() + gap()), y = gridTop() + (slot / COLS) * (thumbH() + gap());
        return new RectF(x, y, x + thumbW(), y + thumbH());
    }
    private int thumbAt(float x, float y) {
        if (!hasGrid()) return -1;
        int from = firstRow() * COLS, to = Math.min(items.size(), from + gridRows() * COLS);
        for (int i = from; i < to; i++) if (thumb(i).contains(x, y)) return i;
        return -1;
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        c.drawColor(INK);
        if (items.isEmpty()) return;
        Item now = items.get(current());

        // Backdrop: the selected cover, enlarged and faded into the page.
        Rect src = crop(now.cover, w / (float) h);
        smooth.setAlpha(95);
        c.drawBitmap(now.cover, src, new RectF(0, 0, w, h), smooth);
        fill.setColor(0xFF000000);                            // the paint's alpha also scales the gradient
        fill.setShader(new LinearGradient(0, 0, 0, h, new int[]{0xE60B0F0C, 0x660B0F0C, 0xFF0B0F0C}, new float[]{0, .45f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, fill);
        fill.setShader(null);

        int mid = current();
        for (int d = 3; d >= 1; d--) { card(c, mid - d); card(c, mid + d); }
        card(c, mid);

        float base = cardY() + cardH() / 2f, room = upright() ? 84 * density : h - base;
        text.setColor(CREAM);
        text.setTextSize(Math.min(22 * density, w / 20f));
        float full = text.measureText(now.title.toUpperCase(java.util.Locale.ROOT));
        if (full > w * .92f) text.setTextSize(text.getTextSize() * Math.max(.6f, w * .92f / full));
        String title = TextUtils.ellipsize(now.title.toUpperCase(java.util.Locale.ROOT), text, w * .92f, TextUtils.TruncateAt.END).toString();
        c.drawText(title, w / 2f, base + room * .52f, text);
        text.setTextSize(Math.min(11 * density, w / 34f));
        text.setColor(GOLD);
        c.drawText(now.played ? "PRESS TO CONTINUE" : "NEW QUEST", w / 2f, base + room * .82f, text);

        if (!hasGrid()) return;
        int from = firstRow() * COLS, to = Math.min(items.size(), from + gridRows() * COLS);
        for (int i = from; i < to; i++) {
            RectF r = thumb(i);
            Bitmap b = items.get(i).cover;
            float edge = 3 * density;
            fill.setColor(i == mid ? GREEN : 0xFF3B433C);
            c.drawRect(r.left - edge, r.top - edge, r.right + edge, r.bottom + edge, fill);
            c.drawBitmap(b, crop(b, RATIO), r, b.getWidth() < 100 ? pixels : smoothFull());
        }
    }

    private void card(Canvas c, int i) {
        if (i < 0 || i >= items.size()) return;
        float off = i - position, away = Math.min(1f, Math.abs(off));
        float scale = 1f - .30f * away, ch = cardH() * scale, cw = cardW() * scale;
        float cx = getWidth() / 2f + off * step(), cy = cardY();
        if (cx + cw / 2 < 0 || cx - cw / 2 > getWidth()) return;
        RectF r = new RectF(cx - cw / 2, cy - ch / 2, cx + cw / 2, cy + ch / 2);
        float edge = 4 * density;
        fill.setColor(away < .5f ? GREEN : 0xFF3B433C);
        // Stepped corners, the way a sprite would draw a rounded box.
        c.drawRect(r.left - edge, r.top, r.right + edge, r.bottom, fill);
        c.drawRect(r.left, r.top - edge, r.right, r.bottom + edge, fill);
        Item it = items.get(i);
        c.drawBitmap(it.cover, crop(it.cover, RATIO), r, it.cover.getWidth() < 100 ? pixels : smoothFull());
        fill.setColor(Color.argb((int) (150 * away), 11, 15, 12));
        c.drawRect(r, fill);
    }

    private Paint smoothFull() { smooth.setAlpha(255); return smooth; }

    private static Rect crop(Bitmap b, float ratio) {
        int w = b.getWidth(), h = b.getHeight();
        if (w > h * ratio) { int n = Math.round(h * ratio); return new Rect((w - n) / 2, 0, (w + n) / 2, h); }
        int n = Math.round(w / ratio);
        return new Rect(0, (h - n) / 2, w, (h + n) / 2);
    }

    /** A little overworld seeded by the quest's name, so each unplayed quest looks different. */
    private static Bitmap tileMap(String name) {
        final int W = 64, H = 48;
        Random rnd = new Random(name.hashCode() * 0x9E3779B97F4A7C15L);   // spread out similar names
        int[][] themes = {{0xFF3E8E41, 0xFF2C6B2F, 0xFFD9B36C, 0xFF2F6FD0}, {0xFFC98B3C, 0xFF8A5523, 0xFFE8CB8A, 0xFF3AA6A0},
                {0xFF5B6B86, 0xFF39455C, 0xFF9FB1CC, 0xFF1F2A44}, {0xFF7A4A8C, 0xFF4C2B5C, 0xFFC79AD6, 0xFFB03A48}};
        int[] t = themes[Math.floorMod(name.hashCode() * 31 + name.length(), themes.length)];
        int[] p = new int[W * H];
        double a = rnd.nextDouble() * 6, b = rnd.nextDouble() * 6;
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int tx = x / 4, ty = y / 4;
            double v = Math.sin(tx * .55 + a) + Math.cos(ty * .7 + b) + Math.sin((tx + ty) * .35 + a);
            int color = v > 1.1 ? t[1] : v < -1.2 ? t[3] : Math.abs(v) < .28 ? t[2] : t[0];
            if (v > 1.1 && (x % 4 == 0 || y % 4 == 3)) color = shade(color);
            else if (((x * 7 + y * 13) % 23) == 0) color = shade(color);
            p[y * W + x] = color;
        }
        return Bitmap.createBitmap(p, W, H, Bitmap.Config.ARGB_8888);
    }

    private static int shade(int c) { return Color.rgb(Color.red(c) * 3 / 4, Color.green(c) * 3 / 4, Color.blue(c) * 3 / 4); }

    private void glideTo(int i) {
        i = Math.max(0, Math.min(items.size() - 1, i));
        int from = Math.round(position * 1000);
        scroller.startScroll(from, 0, i * 1000 - from, 0, 260);
        postInvalidateOnAnimation();
    }

    @Override public void computeScroll() {
        if (scroller.computeScrollOffset()) { position = scroller.getCurrX() / 1000f; describe(); postInvalidateOnAnimation(); }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (items.isEmpty()) return false;
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.forceFinished(true); downX = lastX = e.getX(); downY = e.getY(); dragging = false; wasHeld = false;
                postDelayed(holdTimer, ViewConfiguration.getLongPressTimeout() + 150); return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(e.getX() - downX) > slop && !(hasGrid() && downY > gridTop())) dragging = true;
                if (dragging || Math.abs(e.getY() - downY) > slop) removeCallbacks(holdTimer);
                if (dragging) {
                    position = Math.max(-.3f, Math.min(items.size() - .7f, position - (e.getX() - lastX) / step()));
                    describe(); invalidate();
                }
                lastX = e.getX(); return true;
            case MotionEvent.ACTION_UP:
                removeCallbacks(holdTimer);
                if (wasHeld) { /* the hold already acted */ }
                else if (dragging) {
                    velocity.computeCurrentVelocity(1000);
                    glideTo(Math.round(position - velocity.getXVelocity() / step() * .18f));
                } else {
                    float off = e.getX() - getWidth() / 2f;
                    int small = thumbAt(e.getX(), e.getY());
                    if (small >= 0) glideTo(small);
                    else if (hasGrid() && e.getY() > gridTop()) { /* a gap in the grid */ }
                    else if (Math.abs(off) <= cardW() / 2) performClick();
                    else glideTo(current() + (off > 0 ? 1 : -1));
                }
                // fall through
            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(holdTimer);
                if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) glideTo(current());
                velocity.recycle(); velocity = null; return true;
            default: return true;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        if (!items.isEmpty()) onPlay.play(items.get(current()).file);
        return true;
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        int target = scroller.isFinished() ? current() : Math.round(scroller.getFinalX() / 1000f);
        if (code == KeyEvent.KEYCODE_DPAD_LEFT && target > 0) { glideTo(target - 1); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && target < items.size() - 1) { glideTo(target + 1); return true; }
        if (hasGrid() && code == KeyEvent.KEYCODE_DPAD_UP && target >= COLS) { glideTo(target - COLS); return true; }
        if (hasGrid() && code == KeyEvent.KEYCODE_DPAD_DOWN && target + COLS < items.size()) { glideTo(target + COLS); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_BUTTON_A) {
            if (e.getRepeatCount() == 0) performClick();
            return true;
        }
        return super.onKeyDown(code, e);
    }
}
