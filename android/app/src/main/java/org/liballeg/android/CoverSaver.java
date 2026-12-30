package org.liballeg.android;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;

import java.io.File;
import java.io.FileOutputStream;

/** Saves what the game is showing as the quest's cover in the library. */
final class CoverSaver {
    private CoverSaver() { }

    static void save(View root, File target) {
        SurfaceView surface = find(root);
        if (android.os.Build.VERSION.SDK_INT < 24 || surface == null || surface.getWidth() == 0
                || !surface.getHolder().getSurface().isValid()) return;
        int w = 640, h = Math.max(1, 640 * surface.getHeight() / surface.getWidth());
        Bitmap shot = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            PixelCopy.request(surface, shot, result -> {
                if (result == PixelCopy.SUCCESS) new Thread(() -> write(shot, target), "cover").start();
            }, new Handler(Looper.getMainLooper()));
        } catch (IllegalArgumentException gone) {
            // The surface went away between the check and the copy; keep the old cover.
        }
    }

    private static SurfaceView find(View v) {
        if (v instanceof SurfaceView) return (SurfaceView) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            SurfaceView s = find(((ViewGroup) v).getChildAt(i));
            if (s != null) return s;
        }
        return null;
    }

    private static void write(Bitmap shot, File target) {
        int w = shot.getWidth(), h = shot.getHeight(), left = w, top = h, right = -1, bottom = -1, lit = 0;
        int[] p = new int[w * h];
        shot.getPixels(p, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int c = p[y * w + x];
            if (((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255) < 60) continue;
            lit++;
            left = Math.min(left, x); right = Math.max(right, x); top = Math.min(top, y); bottom = Math.max(bottom, y);
        }
        // A fade, a dark room or the sliding item screen would make a black cover, so keep the previous one.
        if (right - left < 80 || bottom - top < 60 || lit < (right - left) * (bottom - top) * 2 / 5) return;
        File dir = target.getParentFile(), tmp = new File(dir, target.getName() + ".tmp");
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            Bitmap.createBitmap(shot, left, top, right - left + 1, bottom - top + 1).compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (java.io.IOException e) {
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(target)) tmp.delete();
    }
}
