package com.spz.octomobile.runtime;

import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Пароль сервера opencode: генерируется один раз (32 случайных байта, base64url),
 * лежит в state/server.json с правами 0600. Пароль нужен всегда — без
 * OPENCODE_SERVER_PASSWORD сервер отказывается стартовать (проверено на 2.1.4).
 */
public final class SessionStore {

    private static final String TAG = "OCMobile";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Pattern PASSWORD = Pattern.compile("\"password\"\\s*:\\s*\"([^\"]*)\"");
    private static final int TOKEN_BYTES = 32;

    private final File file;
    private String cached;

    public SessionStore(Paths paths) {
        this.file = new File(paths.state, "server.json");
    }

    public File file() {
        return file;
    }

    /** Пароль сервера. При первом вызове создаётся и сохраняется. */
    public synchronized String password() throws IOException {
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        String existing = read();
        if (existing != null && !existing.isEmpty()) {
            cached = existing;
            return cached;
        }
        String created = randomToken();
        write(created);
        cached = created;
        Log.i(TAG, "сгенерирован пароль сервера (" + created.length() + " симв.), файл: " + file);
        return cached;
    }

    private String read() {
        if (!file.isFile()) {
            return null;
        }
        try {
            String json = new String(readAll(file), UTF8);
            Matcher m = PASSWORD.matcher(json);
            return m.find() ? m.group(1) : null;
        } catch (IOException e) {
            Log.w(TAG, "не читается " + file + ": " + e);
            return null;
        }
    }

    private void write(String password) throws IOException {
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("не создаётся каталог " + dir);
        }
        String json = "{\"password\":\"" + password + "\",\"generated\":true}";
        // Пишем во временный файл и делаем атомарный rename: при падении между
        // записью и переименованием существующий server.json не портится.
        File tmp = new File(dir, file.getName() + ".tmp");
        boolean done = false;
        try {
            FileOutputStream out = new FileOutputStream(tmp, false);
            try {
                out.write(json.getBytes(UTF8));
                out.flush();
                out.getFD().sync();
            } finally {
                close(out);
            }
            chmod600(tmp);
            done = tmp.renameTo(file);
            if (!done) {
                // Fallback (в т.ч. когда target уже существует и plain rename не работает):
                java.nio.file.Path from = tmp.toPath();
                java.nio.file.Path to = file.toPath();
                try {
                    java.nio.file.Files.move(from, to,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    done = true;
                } catch (IOException atomicFailed) {
                    java.nio.file.Files.move(from, to,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    done = true;
                }
            }
        } finally {
            if (!done && tmp.exists()) {
                // не оставляем мусор после неудачной записи
                tmp.delete();
            }
        }
        chmod600(file);
    }

    private static void chmod600(File f) {
        // setReadable(false, false) + точные права: только владелец rw
        boolean ok = f.setReadable(false, false) && f.setWritable(false, false)
                && f.setReadable(true, true) && f.setWritable(true, true);
        if (!ok) {
            Log.w(TAG, "не удалось выставить 0600 на " + f);
        }
    }

    private static String randomToken() {
        byte[] raw = new byte[TOKEN_BYTES];
        new SecureRandom().nextBytes(raw);
        return Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    static byte[] readAll(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.max(1024, (int) Math.min(f.length(), 1 << 20)));
            byte[] chunk = new byte[16384];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return buf.toByteArray();
        } finally {
            close(in);
        }
    }

    static void close(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // ничего полезного сделать нельзя
            }
        }
    }
}
