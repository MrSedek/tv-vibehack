package com.gathin.tvbridge;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Downloads artwork from a URL with bounds: http(s) only, a byte cap, a time limit, a downscaled decode. */
final class ArtFetch {

    static final int MAX_BYTES = 2 * 1024 * 1024;
    static final long MAX_MS = 15_000;

    private ArtFetch() {
    }

    static boolean isHttpUrl(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** Reads at most {@code max} bytes within {@code maxMs}; null when the stream is longer or too slow. */
    static byte[] readCapped(InputStream in, int max, long maxMs) throws IOException {
        long deadline = System.currentTimeMillis() + maxMs;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) {
            if (out.size() + n > max || System.currentTimeMillis() > deadline) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** The image at {@code url}, decoded with at most about {@link ArtEncoder#MAX_SIDE} * 2 px on its long side; null on any failure. */
    static Bitmap bitmap(String url) throws IOException {
        if (!isHttpUrl(url)) return null;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            if (c.getContentLength() > MAX_BYTES) return null;
            byte[] bytes;
            try (InputStream in = c.getInputStream()) {
                bytes = readCapped(in, MAX_BYTES, MAX_MS);
            }
            if (bytes == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            int side = Math.max(o.outWidth, o.outHeight);
            if (side <= 0) return null;
            o.inJustDecodeBounds = false;
            o.inSampleSize = 1;
            while (side / (o.inSampleSize * 2) >= ArtEncoder.MAX_SIDE * 2) o.inSampleSize *= 2;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
        } finally {
            c.disconnect();
        }
    }
}
