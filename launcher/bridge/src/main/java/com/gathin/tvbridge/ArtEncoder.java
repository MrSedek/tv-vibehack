package com.gathin.tvbridge;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.io.ByteArrayOutputStream;

/** Artwork for the phones: at most 320 px on the long side, JPEG at quality 80. */
final class ArtEncoder {

    static final int MAX_SIDE = 320;
    static final int QUALITY = 80;

    private ArtEncoder() {
    }

    /** JPEG bytes, or null when the bitmap can't be read (recycled, hardware-backed). */
    static byte[] toJpeg(Bitmap src) {
        try {
            Bitmap bmp = src;
            int w = src.getWidth(), h = src.getHeight(), side = Math.max(w, h);
            if (side > MAX_SIDE) {
                bmp = Bitmap.createScaledBitmap(src, Math.max(1, w * MAX_SIDE / side), Math.max(1, h * MAX_SIDE / side), true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) return null;
            return out.toByteArray();
        } catch (RuntimeException e) {
            Log.w("TvBridge", "could not encode artwork", e);
            return null;
        }
    }

    /** An app's banner or icon, drawn on black (JPEG has no transparency). */
    static byte[] toJpeg(Drawable d) {
        int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0) {
            w = MAX_SIDE;
            h = MAX_SIDE * 9 / 16;
        }
        int side = Math.max(w, h);
        if (side > MAX_SIDE) {
            w = Math.max(1, w * MAX_SIDE / side);
            h = Math.max(1, h * MAX_SIDE / side);
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        canvas.drawColor(Color.BLACK);
        d.setBounds(0, 0, w, h);
        d.draw(canvas);
        return toJpeg(bmp);
    }
}
