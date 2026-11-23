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

import android.content.Context;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The backdrop picture of a title, in one place for the home picks, the lists and Explore: one file
 * per title in the cache folder, checked before it is kept, a title with no picture not asked for
 * again for a while, and the oldest files let go once there are too many.
 */
final class Backdrops {

    private static final long RETRY_MS = 15L * 60L * 1000L;
    private static final int MAX_FILES = 300;
    private static final Map<String, Long> MISSED = new HashMap<String, Long>();

    private Backdrops() { }

    static File file(Context c, String id) {
        return new File(c.getCacheDir(), "bd-" + id + ".jpg");
    }

    /** The picture file of a title, fetched if it is not there; null if there is none to be had. */
    static File ensure(Context c, String id) {
        File f = file(c, id);
        if (f.isFile()) {
            if (f.length() > 0) { f.setLastModified(System.currentTimeMillis()); return f; }
            f.delete();
        }
        long now = System.currentTimeMillis();
        synchronized (MISSED) {
            Long last = MISSED.get(id);
            if (last != null && now - last < RETRY_MS) return null;
        }
        File tmp = new File(f.getPath() + ".tmp");
        try {
            byte[] data = Net.download("https://images.metahub.space/background/small/" + id + "/img", 300 * 1024);
            // Kept only if it is a picture: an error page saved as one would never be fetched again.
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) throw new Exception("not a picture");
            FileOutputStream out = new FileOutputStream(tmp);
            try { out.write(data); } finally { out.close(); }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
            return f.isFile() ? f : null;
        } catch (Exception e) {
            tmp.delete();
            synchronized (MISSED) { MISSED.put(id, now); }
            return null;
        }
    }

    /** Lets the oldest files go beyond a few hundred, never one of the titles in keep. */
    static void trim(Context c, Set<String> keep) {
        File[] all = c.getCacheDir().listFiles();
        if (all == null) return;
        int n = 0;
        for (File f : all) if (f.getName().startsWith("bd-tt")) n++;
        if (n <= MAX_FILES) return;
        File[] mine = new File[n];
        int i = 0;
        for (File f : all) if (f.getName().startsWith("bd-tt")) mine[i++] = f;
        Arrays.sort(mine, new Comparator<File>() {
            public int compare(File a, File b) {
                long x = a.lastModified(), y = b.lastModified();
                return x < y ? -1 : x > y ? 1 : 0;
            }
        });
        for (int k = 0; k < mine.length && n > MAX_FILES; k++) {
            String id = mine[k].getName().substring(3, mine[k].getName().length() - 4);
            if (keep != null && keep.contains(id)) continue;
            if (mine[k].delete()) n--;
        }
    }
}
