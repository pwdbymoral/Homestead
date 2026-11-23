/*
 * Homestead - a replacement home screen for Fire TV.
 * Copyright (C) 2026 Homestead contributors
 *
 * This program is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation, either
 * version 3 of the License, or (at your option) any later version. It is distributed in
 * the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details. You should have received a copy of the GNU General
 * Public License along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.homestead.launcher;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The little HTTPS client the Discover page uses: plain GET/POST with timeouts and a size
 * cap, and small posters kept in a memory cache of a few dozen entries. HTTPS only; only a title's
 * name or id, a search text or a genre is sent (see SECURITY.md).
 */
final class Net {

    private static final int CONNECT_MS = 8000, READ_MS = 15000;

    private Net() { }

    /** A pool whose threads end when idle, so a few pools do not keep a few dozen threads for ever. */
    static java.util.concurrent.ExecutorService pool(int n) {
        java.util.concurrent.ThreadPoolExecutor p = new java.util.concurrent.ThreadPoolExecutor(n, n, 20L,
                java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<Runnable>());
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    static String get(String url, int maxBytes) throws IOException {
        return request(url, null, maxBytes);
    }

    /** The raw bytes of a response, for an image kept as it came. */
    static byte[] download(String url, int maxBytes) throws IOException {
        return bytes(url, null, maxBytes);
    }

    static String post(String url, String json, int maxBytes) throws IOException {
        return request(url, json, maxBytes);
    }

    private static String request(String url, String body, int maxBytes) throws IOException {
        return new String(bytes(url, body, maxBytes), "UTF-8");
    }

    /** A GET with a bearer token, for TMDB's v4 read access token; null sends none. */
    static String getAuth(String url, int maxBytes, String bearer) throws IOException {
        return new String(bytes(url, null, maxBytes, bearer), "UTF-8");
    }

    private static byte[] bytes(String url, String body, int maxBytes) throws IOException {
        return bytes(url, body, maxBytes, null);
    }

    private static byte[] bytes(String url, String body, int maxBytes, String bearer) throws IOException {
        if (!url.startsWith("https://")) throw new IOException("https only");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Homestead");
            c.setRequestProperty("Accept", "application/json, image/*");
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            if (body != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                OutputStream out = c.getOutputStream();
                try { out.write(body.getBytes("UTF-8")); } finally { out.close(); }
            }
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream buf = new ByteArrayOutputStream(16 * 1024);
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    if (buf.size() + n > maxBytes) throw new IOException("response too large");
                    buf.write(chunk, 0, n);
                }
                return buf.toByteArray();
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }

    /**
     * A response as a stream, for big JSON that is read piece by piece: nothing of it is kept
     * whole in memory. Closing it closes the connection. Reading past maxBytes fails.
     */
    static Reader reader(String url, final int maxBytes) throws IOException {
        if (!url.startsWith("https://")) throw new IOException("https only");
        final HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Homestead");
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code / 100 != 2) throw new IOException("HTTP " + code);
            InputStream in = new FilterInputStream(c.getInputStream()) {
                private int total;
                @Override public int read() throws IOException {
                    int b = super.read();
                    if (b >= 0 && ++total > maxBytes) throw new IOException("response too large");
                    return b;
                }
                @Override public int read(byte[] buf, int off, int len) throws IOException {
                    int n = super.read(buf, off, len);
                    if (n > 0 && (total += n) > maxBytes) throw new IOException("response too large");
                    return n;
                }
                @Override public void close() throws IOException {
                    try { super.close(); } finally { c.disconnect(); }
                }
            };
            return new InputStreamReader(in, "UTF-8");
        } catch (IOException e) {
            c.disconnect();
            throw e;
        }
    }

    // ------------------------------------------------------------------ posters

    private static final Map<String, Bitmap> POSTERS = new LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> e) {
            return size() > 32;
        }
    };

    /** A poster already fetched, or null. Safe from any thread. */
    static synchronized Bitmap cachedPoster(String url) {
        return url == null ? null : POSTERS.get(url);
    }

    /** Downloads a poster and decodes it at about the size asked for. Blocking. */
    static Bitmap poster(String url, int w, int h) {
        if (url == null || url.isEmpty()) return null;
        Bitmap hit = cachedPoster(url);
        if (hit != null) return hit;
        try {
            byte[] data = bytes(url, null, 600 * 1024);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (b != null) synchronized (Net.class) { POSTERS.put(url, b); }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Frees the poster cache, for when the page is left. */
    static synchronized void dropPosters() {
        POSTERS.clear();
    }
}
