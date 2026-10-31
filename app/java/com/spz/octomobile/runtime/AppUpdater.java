package com.spz.octomobile.runtime;

import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Обновление «сервера» (бинарник opencode и сопровождающие .so).
 *
 * Схема (PLAN.md, этап 6):
 *  1. fetch(manifestUrl) — скачиваем манифест (version, abi, files[path,size,sha256,url]);
 *  2. stage() — качаем файлы в <files>/.staged.tmp, проверяем size+sha256,
 *     затем атомарно переименовываем .staged.tmp → .staged;
 *  3. при следующем старте RuntimeService вызывает apply(): файлы из .staged
 *     заменяют файлы в runtime/, старые копируются в .staged-backup, пишется
 *     маркер state/markers/update-version;
 *  4. если после обновления сервер не поднялся — rollback() возвращает бэкап.
 *
 * Никакого применения «на лету»: обновление всегда применяется при старте.
 */
public final class AppUpdater {

    private static final String TAG = "OCMobile";
    private static final String STAGED = ".staged";
    private static final String STAGED_TMP = ".staged.tmp";
    private static final String STAGED_BACKUP = ".staged-backup";
    private static final String MANIFEST = "manifest.json";
    private static final String VERSION_MARKER = "update-version";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 60000;
    /** Максимум ручных редиректов при скачивании. */
    private static final int MAX_REDIRECTS = 3;

    public interface Progress {
        void onProgress(String stage, int percent);
    }

    /** Один файл обновления из манифеста. */
    public static final class Entry {
        public final String path;
        public final String url;
        public final String sha256;
        public final long size;

        Entry(String path, String url, String sha256, long size) {
            this.path = path;
            this.url = url;
            this.sha256 = sha256;
            this.size = size;
        }
    }

    /** Разобранный манифест. */
    public static final class Manifest {
        public final String version;
        public final String abi;
        public final List<Entry> files;

        Manifest(String version, String abi, List<Entry> files) {
            this.version = version;
            this.abi = abi;
            this.files = files;
        }

        /** Относительные пути файлов внутри payload. */
        public List<String> paths() {
            List<String> out = new ArrayList<String>();
            if (files != null) {
                for (Entry e : files) {
                    out.add(e.path);
                }
            }
            return out;
        }
    }

    private AppUpdater() {}

    /** GET манифеста. null при любой ошибке (ошибка — в logcat). */
    public static Manifest fetch(String manifestUrl) {
        if (manifestUrl == null || manifestUrl.isEmpty()) {
            return null;
        }
        try {
            Log.i(TAG, "update: скачиваю манифест " + manifestUrl);
            byte[] raw = httpGet(manifestUrl, 1024 * 1024);
            Manifest m = parseManifest(new String(raw, "UTF-8"));
            if (m == null) {
                Log.w(TAG, "update: манифест не разобран: " + manifestUrl);
                return null;
            }
            Log.i(TAG, "update: манифест version=" + m.version + " abi=" + m.abi
                    + " файлов=" + (m.files == null ? 0 : m.files.size()));
            return m;
        } catch (Throwable t) {
            Log.w(TAG, "update: манифест недоступен: " + t);
            return null;
        }
    }

    /** Разбирает JSON-текст манифеста. null, если структура не похожа на манифест. */
    static Manifest parseManifest(String text) {
        try {
            Object root = Json.parse(text);
            if (!(root instanceof Map)) {
                return null;
            }
            Map<?, ?> map = (Map<?, ?>) root;
            Object version = map.get("version");
            if (!(version instanceof String)) {
                return null;
            }
            Object abi = map.get("abi");
            Object filesRaw = map.get("files");
            List<Entry> files = new ArrayList<Entry>();
            if (filesRaw instanceof List) {
                for (Object o : (List<?>) filesRaw) {
                    if (!(o instanceof Map)) {
                        return null;
                    }
                    Map<?, ?> f = (Map<?, ?>) o;
                    Object path = f.get("path");
                    Object size = f.get("size");
                    Object sha = f.get("sha256");
                    Object url = f.get("url");
                    if (!(path instanceof String) || !(url instanceof String)) {
                        return null;
                    }
                    String p = (String) path;
                    if (p.startsWith("/") || p.contains("..")) {
                        Log.w(TAG, "update: небезопасный путь в манифесте: " + p);
                        return null;
                    }
                    long sz = size instanceof Number ? ((Number) size).longValue() : -1L;
                    files.add(new Entry(p, (String) url, sha instanceof String ? (String) sha : null, sz));
                }
            }
            return new Manifest((String) version, abi instanceof String ? (String) abi : null, files);
        } catch (Throwable t) {
            Log.w(TAG, "update: разбор манифеста не удался: " + t);
            return null;
        }
    }

    /** Манифест уже подготовленного обновления (.staged/manifest.json) или null. */
    public static Manifest staged(Paths paths) {
        File f = new File(paths.staged, MANIFEST);
        if (!f.isFile()) {
            return null;
        }
        try {
            return parseManifest(readAll(f));
        } catch (Throwable t) {
            Log.w(TAG, "update: staged-манифест не читается: " + t);
            return null;
        }
    }

    /**
     * Скачивает и проверяет все файлы манифеста в .staged.tmp, затем
     * переименовывает .staged.tmp → .staged. true = готово к применению.
     */
    public static boolean stage(Paths paths, Manifest m, Progress progress) {
        if (m == null || m.files == null || m.files.isEmpty()) {
            Log.w(TAG, "update: stage: пустой манифест");
            return false;
        }
        File tmp = new File(paths.files, STAGED_TMP);
        File staged = paths.staged;
        boolean moved = false;
        try {
            deleteRecursive(tmp);
            if (!tmp.mkdirs() && !tmp.isDirectory()) {
                Log.w(TAG, "update: stage: не создаётся " + tmp);
                return false;
            }
            int i = 0;
            for (Entry e : m.files) {
                i++;
                if (progress != null) {
                    progress.onProgress("download", i * 100 / m.files.size());
                }
                File dest = new File(tmp, e.path);
                File parent = dest.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("не создаётся " + parent);
                }
                if (e.sha256 == null || e.sha256.isEmpty()) {
                    Log.w(TAG, "update: в манифесте нет sha256 для " + e.path
                            + " — обновление отклонено");
                    return false;
                }
                Log.i(TAG, "update: скачиваю " + e.path + " (" + e.size + " байт) из " + e.url);
                // потоково в файл: digest считается по ходу записи, size проверяется внутри
                String got = downloadToFile(e.url, dest, e.size);
                if (!e.sha256.equalsIgnoreCase(got)) {
                    Log.w(TAG, "update: несовпадение sha256 для " + e.path
                            + ": ожидалось " + e.sha256.toLowerCase() + ", получено " + got);
                    return false;
                }
            }
            // манифест кладём рядом с файлами: apply() читает его из .staged
            File mf = new File(tmp, MANIFEST);
            FileOutputStream mout = new FileOutputStream(mf, false);
            try {
                mout.write(manifestJson(m).getBytes("UTF-8"));
                mout.flush();
            } finally {
                SessionStore.close(mout);
            }
            // атомарная подмена: сначала убрать старый .staged
            deleteRecursive(staged);
            if (!tmp.renameTo(staged)) {
                Log.w(TAG, "update: stage: не переименовывается " + tmp + " → " + staged);
                return false;
            }
            moved = true;
            if (progress != null) {
                progress.onProgress("done", 100);
            }
            Log.i(TAG, "update: готово к применению при следующем запуске (version " + m.version + ")");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "update: stage не удался: " + t);
            return false;
        } finally {
            // недокачанный/непроверенный набор не оставляем на диске
            if (!moved) {
                deleteRecursive(tmp);
            }
        }
    }

    /**
     * Применяет подготовленное обновление: файлы из .staged заменяют файлы в
     * runtime/, существующие копируются в .staged-backup. true = применили.
     */
    public static boolean apply(Paths paths) {
        File staged = paths.staged;
        if (!staged.isDirectory()) {
            return false;
        }
        Manifest m = staged(paths);
        if (m == null) {
            Log.w(TAG, "update: apply: в .staged нет валидного manifest.json — чистлю");
            deleteRecursive(staged);
            return false;
        }
        Log.i(TAG, "update: применяю обновление version " + m.version + " (" + m.files.size() + " файл(ов))");
        File backup = new File(paths.files, STAGED_BACKUP);
        try {
            deleteRecursive(backup);
            for (String rel : m.paths()) {
                File from = new File(staged, rel);
                if (!from.isFile()) {
                    Log.w(TAG, "update: в .staged нет файла " + rel + " — отказываюсь");
                    return false;
                }
                File to = new File(paths.runtime, rel);
                File destParent = to.getParentFile();
                if (destParent != null && !destParent.isDirectory() && !destParent.mkdirs()) {
                    throw new IOException("не создаётся " + destParent);
                }
                if (to.isFile()) {
                    File bak = new File(backup, rel);
                    File bakParent = bak.getParentFile();
                    if (bakParent != null && !bakParent.isDirectory() && !bakParent.mkdirs()) {
                        throw new IOException("не создаётся " + bakParent);
                    }
                    if (!to.renameTo(bak)) {
                        copyFile(to, bak); // rename может не сработать — тогда копия
                        to.delete();
                    }
                }
                copyFile(from, to);
            }
            deleteRecursive(staged);
            String ver = m.version == null ? "" : m.version;
            writeMarker(paths, ver);
            fixExecPermissions(paths);
            Log.i(TAG, "update: обновление применено, версия " + ver);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "update: apply не удался: " + t);
            return false;
        }
    }

    /** Возвращает файлы из .staged-backup в runtime/. true, если откатили. */
    public static boolean rollback(Paths paths) {
        File backup = new File(paths.files, STAGED_BACKUP);
        if (!backup.isDirectory()) {
            Log.w(TAG, "update: rollback: бэкапа нет — откатывать нечего");
            return false;
        }
        Log.i(TAG, "update: откатываю обновление из " + backup);
        boolean ok = true;
        try {
            List<File> all = new ArrayList<File>();
            collectFiles(backup, all);
            for (File f : all) {
                String rel = relUnder(backup, f);
                File to = new File(paths.runtime, rel);
                File toParent = to.getParentFile();
                if (toParent != null && !toParent.isDirectory() && !toParent.mkdirs()) {
                    throw new IOException("не создаётся " + toParent);
                }
                copyFile(f, to);
            }
        } catch (Throwable t) {
            Log.w(TAG, "update: rollback не удался: " + t);
            ok = false;
        }
        if (ok) {
            deleteRecursive(backup);
            paths.marker(VERSION_MARKER).delete();
            fixExecPermissions(paths);
            Log.i(TAG, "update: откат выполнен");
        } else {
            Log.w(TAG, "update: откат выполнен не полностью, бэкап сохранён");
        }
        return ok;
    }

    /** Версия применённого обновления (маркер update-version), либо null. */
    public static String appliedVersion(Paths paths) {
        File marker = paths.marker(VERSION_MARKER);
        if (!marker.isFile()) {
            return null;
        }
        try {
            String v = readAll(marker).trim();
            return v.isEmpty() ? null : v;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------ внутрянка

    /** Сериализует манифест обратно в JSON (нужен для .staged/manifest.json). */
    private static String manifestJson(Manifest m) {
        java.util.Map<String, Object> root = new java.util.LinkedHashMap<String, Object>();
        root.put("version", m.version);
        root.put("abi", m.abi);
        List<Object> files = new ArrayList<Object>();
        if (m.files != null) {
            for (Entry e : m.files) {
                java.util.Map<String, Object> f = new java.util.LinkedHashMap<String, Object>();
                f.put("path", e.path);
                f.put("url", e.url);
                f.put("sha256", e.sha256);
                f.put("size", Long.valueOf(e.size));
                files.add(f);
            }
        }
        root.put("files", files);
        return Json.render(root);
    }

    /** Открывает GET-соединение только по https, редиректы выключены. */
    private static HttpURLConnection connect(String urlStr) throws IOException {
        URL url = new URL(urlStr);
        String proto = url.getProtocol();
        if (!"https".equalsIgnoreCase(proto)) {
            throw new IOException("разрешены только https-URL обновления, получено " + proto);
        }
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        c.setRequestMethod("GET");
        // редиректы обрабатываем вручную — HttpURLConnection по умолчанию может
        // тихо уйти с https на http и в приватную схему
        c.setInstanceFollowRedirects(false);
        return c;
    }

    /** GET с ручными редиректами (301/302/303/307/308, не более 3), каждый URL — тоже https. */
    private static HttpURLConnection httpGetResolved(String urlStr) throws IOException {
        String current = urlStr;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            HttpURLConnection c = connect(current);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("редирект без Location (HTTP " + code + ")");
                }
                if (i == MAX_REDIRECTS) {
                    throw new IOException("слишком много редиректов (> " + MAX_REDIRECTS + ")");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                c.disconnect();
                throw new IOException("HTTP " + code);
            }
            return c;
        }
        throw new IOException("слишком много редиректов (> " + MAX_REDIRECTS + ")");
    }

    /** GET небольшого ответа в память (манифест, до maxBytes). */
    private static byte[] httpGet(String urlStr, long maxBytes) throws IOException {
        HttpURLConnection c = httpGetResolved(urlStr);
        InputStream in = c.getInputStream();
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            byte[] chunk = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(chunk)) >= 0) {
                total += n;
                if (maxBytes > 0 && total > maxBytes) {
                    throw new IOException("файл больше ожидаемого (" + total + " > " + maxBytes + ")");
                }
                buf.write(chunk, 0, n);
            }
        } finally {
            SessionStore.close(in);
            c.disconnect();
        }
        return buf.toByteArray();
    }

    /** Для больших файлов: качает сразу в файл, проверяет size, считает sha256 по ходу записи. */
    private static String downloadToFile(String urlStr, File dest, long expectedSize) throws Throwable {
        HttpURLConnection c = httpGetResolved(urlStr);
        FileOutputStream out = null;
        boolean ok = false;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            out = new FileOutputStream(dest, false);
            InputStream in = c.getInputStream();
            byte[] chunk = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(chunk)) >= 0) {
                total += n;
                digest.update(chunk, 0, n);
                out.write(chunk, 0, n);
            }
            if (expectedSize >= 0 && total != expectedSize) {
                Log.w(TAG, "update: несовпадение size: ожидалось " + expectedSize + ", получено " + total);
                throw new IOException("size mismatch");
            }
            ok = true;
            return hex(digest.digest());
        } finally {
            SessionStore.close(out);
            c.disconnect();
            if (!ok) {
                // недокачанный/непроверенный файл на диске не оставляем
                dest.delete();
            }
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append("0123456789abcdef".charAt((b >> 4) & 0xF));
            sb.append("0123456789abcdef".charAt(b & 0xF));
        }
        return sb.toString();
    }

    private static String readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) >= 0) {
                buf.write(chunk, 0, n);
            }
            return new String(buf.toByteArray(), "UTF-8");
        } finally {
            SessionStore.close(in);
        }
    }

    private static void copyFile(File from, File to) throws IOException {
        FileInputStream in = new FileInputStream(from);
        try {
            OutputStream out = new FileOutputStream(to, false);
            try {
                byte[] chunk = new byte[16384];
                int n;
                while ((n = in.read(chunk)) >= 0) {
                    out.write(chunk, 0, n);
                }
            } finally {
                SessionStore.close(out);
            }
        } finally {
            SessionStore.close(in);
        }
    }

    private static void writeMarker(Paths paths, String version) {
        try {
            File marker = paths.marker(VERSION_MARKER);
            File parent = marker.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                return;
            }
            FileOutputStream out = new FileOutputStream(marker, false);
            try {
                out.write((version + "\n").getBytes("UTF-8"));
            } finally {
                SessionStore.close(out);
            }
        } catch (Throwable t) {
            Log.w(TAG, "update: маркер версии не записан: " + t);
        }
    }

    /** Права 700 на исполняемые файлы в runtime/server и runtime/bin. */
    private static void fixExecPermissions(Paths paths) {
        for (String dir : new String[]{"server", "bin"}) {
            File d = new File(paths.runtime, dir);
            if (!d.isDirectory()) {
                continue;
            }
            for (File f : d.listFiles()) {
                if (f.isFile()) {
                    // 700: владелец rwx, прочим ничего
                    f.setWritable(false, false);
                    f.setWritable(true, true);
                    f.setExecutable(true, true);
                    f.setReadable(true, true);
                }
            }
        }
    }

    private static void collectFiles(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File f : children) {
            if (f.isDirectory()) {
                collectFiles(f, out);
            } else {
                out.add(f);
            }
        }
    }

    private static String relUnder(File base, File f) {
        String b = base.getAbsolutePath();
        String p = f.getAbsolutePath();
        if (p.startsWith(b) && p.length() > b.length() + 1) {
            return p.substring(b.length() + 1).replace('\\', '/');
        }
        return f.getName();
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteRecursive(c);
            }
        }
        f.delete();
    }
}
