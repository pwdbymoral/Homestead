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
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Keeps a copy of the settings in /sdcard/Homestead/settings-backup.json so they survive an
 * uninstall (app-private storage does not) and come back on the next install.
 *
 * It needs the storage permission, which is granted from a computer
 * (adb shell pm grant com.homestead.launcher android.permission.WRITE_EXTERNAL_STORAGE).
 * Without it, both calls do nothing. Only plain preferences are saved: the ADB key lives in
 * private files and is never copied.
 */
final class Backup {

    private static final String TAG = "Homestead";
    private static final String[] FILES = { "settings", "launchtimes", "bing_wallpaper", "taste" };
    /** Short-lived state that should not outlive the install it belongs to. */
    private static final String[] SKIP = { "update_started_at" };

    private Backup() { }

    private static File file() {
        return new File(new File(Environment.getExternalStorageDirectory(), "Homestead"),
                "settings-backup.json");
    }

    private static boolean allowed(Context c) {
        return c.checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")
                == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                == PackageManager.PERMISSION_GRANTED;
    }

    private static boolean skipped(String key) {
        for (String s : SKIP) if (s.equals(key)) return true;
        return false;
    }

    /** Writes every preference file to the backup. Safe to call often; it is small. */
    static void save(Context c) {
        if (!allowed(c)) return;
        try {
            JSONObject all = new JSONObject();
            for (String name : FILES) {
                JSONObject one = new JSONObject();
                Map<String, ?> m = c.getSharedPreferences(name, Context.MODE_PRIVATE).getAll();
                for (Map.Entry<String, ?> e : m.entrySet()) {
                    if (skipped(e.getKey())) continue;
                    Object v = e.getValue();
                    JSONObject cell = new JSONObject();
                    if (v instanceof Boolean) { cell.put("t", "b"); cell.put("v", v); }
                    else if (v instanceof Integer) { cell.put("t", "i"); cell.put("v", v); }
                    else if (v instanceof Long) { cell.put("t", "l"); cell.put("v", v); }
                    else if (v instanceof Float) { cell.put("t", "f"); cell.put("v", (double) (Float) v); }
                    else if (v instanceof String) { cell.put("t", "s"); cell.put("v", v); }
                    else if (v instanceof Set) {
                        JSONArray a = new JSONArray();
                        for (Object o : (Set<?>) v) a.put(String.valueOf(o));
                        cell.put("t", "set");
                        cell.put("v", a);
                    } else continue;
                    one.put(e.getKey(), cell);
                }
                all.put(name, one);
            }
            File f = file();
            File dir = f.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, "settings-backup.json.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(all.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
        } catch (Throwable t) {
            Log.w(TAG, "settings backup failed: " + t);
        }
    }

    /**
     * On a fresh install (the setup guide was never finished), puts the saved settings back.
     * Call before anything reads Prefs.
     *
     * @return true if something was restored
     */
    static boolean restoreIfFresh(Context c) {
        try {
            if (c.getSharedPreferences("settings", Context.MODE_PRIVATE).contains("onboarded")) {
                return false;
            }
            if (!allowed(c)) return false;
            File f = file();
            if (!f.isFile() || f.length() == 0 || f.length() > 1024 * 1024) return false;
            byte[] buf = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            try {
                int n = 0;
                while (n < buf.length) {
                    int r = in.read(buf, n, buf.length - n);
                    if (r < 0) break;
                    n += r;
                }
            } finally {
                in.close();
            }
            JSONObject all = new JSONObject(new String(buf, "UTF-8"));
            // Only a backup that finished the guide is worth restoring.
            JSONObject main = all.optJSONObject("settings");
            if (main == null || !main.has("onboarded")) return false;
            for (String name : FILES) {
                JSONObject one = all.optJSONObject(name);
                if (one == null) continue;
                SharedPreferences.Editor ed =
                        c.getSharedPreferences(name, Context.MODE_PRIVATE).edit();
                java.util.Iterator<String> it = one.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    if (skipped(key)) continue;
                    JSONObject cell = one.getJSONObject(key);
                    String t = cell.getString("t");
                    if (t.equals("b")) ed.putBoolean(key, cell.getBoolean("v"));
                    else if (t.equals("i")) ed.putInt(key, cell.getInt("v"));
                    else if (t.equals("l")) ed.putLong(key, cell.getLong("v"));
                    else if (t.equals("f")) ed.putFloat(key, (float) cell.getDouble("v"));
                    else if (t.equals("s")) ed.putString(key, cell.getString("v"));
                    else if (t.equals("set")) {
                        JSONArray a = cell.getJSONArray("v");
                        Set<String> s = new HashSet<String>();
                        for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
                        ed.putStringSet(key, s);
                    }
                }
                ed.commit();
            }
            Taste.reload();
            Log.i(TAG, "settings restored from backup");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "settings restore failed: " + t);
            return false;
        }
    }
}
