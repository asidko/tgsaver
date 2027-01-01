package com.tgsaver;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class Sent {
    private static final Map<String, String> fileKeys = new ConcurrentHashMap<>();
    private final SharedPreferences prefs;

    Sent(Context c, long accountId) { prefs = c.getSharedPreferences("sent_" + accountId, Context.MODE_PRIVATE); }

    static String key(String text) throws IOException {
        return "text:" + sha256(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    static String key(File f, String caption) throws IOException {
        String version = f.getPath() + "|" + f.length() + "|" + f.lastModified();
        String key = fileKeys.get(version);
        if (key == null) {
            try (InputStream is = new FileInputStream(f)) { key = f.length() + ":" + sha256(is); }
            fileKeys.put(version, key);
        }
        return caption.isEmpty() ? key : key + "+" + key(caption);
    }

    boolean containsKey(String key) { return prefs.contains(key); }

    boolean containsText(String text) {
        try { return containsKey(key(text)); }
        catch (IOException e) { return false; }
    }

    boolean containsFile(File f) {
        if (!hasSize(f.length())) return false;
        try { return containsKey(key(f, "")); }
        catch (IOException e) { return false; }
    }

    private boolean hasSize(long size) {
        for (String key : prefs.getAll().keySet()) if (key.startsWith(size + ":")) return true;
        return false;
    }

    void add(String key) {
        prefs.edit().putBoolean(key, true).putBoolean(key.split("\\+")[0], true).apply();
    }

    private static String sha256(InputStream is) throws IOException {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[256 * 1024];
            int r;
            while ((r = is.read(buf)) > 0) d.update(buf, 0, r);
            return new BigInteger(1, d.digest()).toString(16);
        } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
    }
}
