package com.spz.octomobile.runtime;

import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Распаковка zip с сохранением UNIX-прав и символических ссылок.
 *
 * java.util.zip не отдаёт unix mode, а bootstrap Termux без симлинков
 * (bin/sh -> dash и т.п.) нерабочий. Поэтому режимы читаем из central directory
 * вручную, а ссылки создаём через android.system.Os.symlink (API 21+).
 */
public final class ZipExtract {

    private static final String TAG = "OCMobile";
    private static final int S_IFMT = 0xF000;
    private static final int S_IFLNK = 0xA000;
    private static final int S_IFDIR = 0x4000;

    private ZipExtract() {
    }

    public static final class Result {
        public int files;
        public int dirs;
        public int links;
        public long bytes;

        @Override
        public String toString() {
            return "файлов " + files + ", каталогов " + dirs + ", ссылок " + links
                    + ", распаковано " + (bytes / (1024 * 1024)) + " МБ";
        }
    }

    public static Result extract(File zip, File targetDir) throws IOException {
        if (!targetDir.isDirectory() && !targetDir.mkdirs() && !targetDir.isDirectory()) {
            throw new IOException("не создаётся каталог " + targetDir);
        }
        String root = targetDir.getCanonicalPath();
        Map<String, Integer> modes = readModes(zip);
        Result result = new Result();
        ZipFile zf = new ZipFile(zip);
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry entry = en.nextElement();
                String name = entry.getName();
                if (name == null || name.length() == 0 || name.startsWith("__MACOSX/")) {
                    continue;
                }
                File out = new File(targetDir, name);
                if (isOutside(root, out)) {
                    throw new IOException("zip-slip: " + name);
                }
                Integer modeObj = modes.get(name);
                int mode = modeObj == null ? 0 : modeObj.intValue();
                int type = mode & S_IFMT;

                if (entry.isDirectory() || type == S_IFDIR) {
                    if (!out.isDirectory() && !out.mkdirs() && !out.isDirectory()) {
                        throw new IOException("не создаётся каталог " + out);
                    }
                    result.dirs++;
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                    throw new IOException("не создаётся каталог " + parent);
                }
                if (out.exists() && !out.delete()) {
                    Log.w(TAG, "не удалилось перед распаковкой: " + out);
                }
                if (type == S_IFLNK) {
                    String linkTarget = readLinkTarget(zf, entry);
                    if (linkTarget == null || linkTarget.isEmpty()) {
                        Log.w(TAG, "пустая симлинк-цель у " + name);
                        continue;
                    }
                    if (!safeLinkTarget(root, name, linkTarget)) {
                        Log.w(TAG, "опасная симлинк-цель (абсолютная или вне каталога распаковки),"
                                + " пропускаю: " + name + " -> " + linkTarget);
                        continue;
                    }
                    try {
                        Os.symlink(linkTarget, out.getAbsolutePath());
                        result.links++;
                    } catch (ErrnoException e) {
                        // на некоторых ФС симлинки запрещены — кладём копию содержимого цели
                        Log.w(TAG, "symlink не создался (" + name + " -> " + linkTarget + "): " + e);
                        if (!copyResolved(zf, name, linkTarget, out)) {
                            throw new IOException("не удалось материализовать ссылку " + name, e);
                        }
                        result.files++;
                    }
                } else {
                    copyEntry(zf, entry, out);
                    result.files++;
                    result.bytes += entry.getSize() > 0 ? entry.getSize() : out.length();
                }
                applyMode(out, mode);
            }
        } finally {
            try {
                zf.close();
            } catch (IOException ignored) {
                // закрытие архива не критично
            }
        }
        // каталоги тоже должны быть доступны на исполнение
        applyMode(targetDir, 0755);
        return result;
    }

    /** true, если файл не внутри root (проверка zip-slip, канонические пути). */
    private static boolean isOutside(String root, File f) {
        try {
            String p = f.getCanonicalPath();
            // сам root разрешён; соседние каталоги вида root+"foobar" — нет
            return !p.equals(root) && !p.startsWith(root + File.separator);
        } catch (IOException e) {
            // не удалось нормализовать путь — считаем опасным
            return true;
        }
    }

    /**
     * true, если цель симлинка безопасна: относительная и после нормализации
     * остаётся внутри каталога распаковки root.
     */
    private static boolean safeLinkTarget(String root, String linkName, String target) {
        if (target.startsWith("/")) {
            return false;
        }
        String base = linkName.contains("/") ? linkName.substring(0, linkName.lastIndexOf('/')) : "";
        File resolved = new File(root, normalize(base, target));
        return !isOutside(root, resolved);
    }

    private static boolean copyResolved(ZipFile zf, String name, String linkTarget, File out) {
        // цель обычно относительная внутри того же архива
        String base = name.contains("/") ? name.substring(0, name.lastIndexOf('/')) : "";
        String resolved = normalize(base, linkTarget);
        ZipEntry target = zf.getEntry(resolved);
        if (target == null) {
            return false;
        }
        try {
            copyEntry(zf, target, out);
            return true;
        } catch (IOException e) {
            Log.w(TAG, "не скопировалась цель ссылки " + resolved + ": " + e);
            return false;
        }
    }

    private static String normalize(String base, String path) {
        List<String> parts = new ArrayList<String>();
        if (!path.startsWith("/") && base.length() > 0) {
            for (String p : base.split("/")) {
                if (p.length() > 0) {
                    parts.add(p);
                }
            }
        }
        for (String p : path.split("/")) {
            if (p.length() == 0 || ".".equals(p)) {
                continue;
            }
            if ("..".equals(p)) {
                if (!parts.isEmpty()) {
                    parts.remove(parts.size() - 1);
                }
            } else {
                parts.add(p);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static void copyEntry(ZipFile zf, ZipEntry entry, File out) throws IOException {
        InputStream in = zf.getInputStream(entry);
        FileOutputStream fos = new FileOutputStream(out, false);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
        } finally {
            SessionStore.close(in);
            SessionStore.close(fos);
        }
    }

    private static String readLinkTarget(ZipFile zf, ZipEntry entry) {
        InputStream in = null;
        try {
            in = zf.getInputStream(entry);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return new String(buf.toByteArray(), "UTF-8");
        } catch (IOException e) {
            return null;
        } finally {
            SessionStore.close(in);
        }
    }

    private static void applyMode(File f, int mode) {
        int perm = mode & 0777;
        if (perm == 0) {
            perm = f.isDirectory() ? 0755 : 0644;
        }
        boolean ownerR = (perm & 0400) != 0;
        boolean ownerW = (perm & 0200) != 0;
        boolean ownerX = (perm & 0100) != 0;
        f.setReadable(ownerR, false);
        f.setWritable(ownerW, false);
        f.setExecutable(ownerX, false);
    }

    /**
     * Читает карту «имя в архиве -> unix mode» из central directory.
     * Если структура нестандартная — возвращает пустую карту (права по умолчанию).
     */
    static Map<String, Integer> readModes(File zip) {
        Map<String, Integer> modes = new HashMap<String, Integer>();
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(zip, "r");
            long len = raf.length();
            int scan = (int) Math.min(len, 66000);
            byte[] tail = new byte[scan];
            raf.seek(len - scan);
            raf.readFully(tail);
            int eocd = -1;
            for (int i = scan - 4; i >= 0; i--) {
                if (tail[i] == 'P' && tail[i + 1] == 'K' && tail[i + 2] == 5 && tail[i + 3] == 6) {
                    eocd = i;
                    break;
                }
            }
            if (eocd < 0) {
                return modes;
            }
            int entries = u16(tail, eocd + 10);
            long cdOffset = u32(tail, eocd + 16);
            raf.seek(cdOffset);
            byte[] cd = new byte[46];
            for (int i = 0; i < entries; i++) {
                raf.readFully(cd);
                if (!(cd[0] == 'P' && cd[1] == 'K' && cd[2] == 1 && cd[3] == 2)) {
                    break;
                }
                int nameLen = u16(cd, 28);
                int extraLen = u16(cd, 30);
                int commentLen = u16(cd, 32);
                long external = u32(cd, 38);
                byte[] nameBytes = new byte[nameLen];
                raf.readFully(nameBytes);
                int mode = (int) ((external >> 16) & 0xFFFF);
                modes.put(new String(nameBytes, "UTF-8"), Integer.valueOf(mode));
                raf.seek(raf.getFilePointer() + extraLen + commentLen);
            }
        } catch (Throwable t) {
            Log.w(TAG, "не удалось прочитать режимы из " + zip + ": " + t);
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (IOException ignored) {
                    // закрытие не критично
                }
            }
        }
        return modes;
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    /**
     * Материализует симлинки Termux-bootstrap: в архиве они лежат не записями,
     * а текстовым файлом SYMLINKS.txt в формате "<цель>←<путь ссылки>"
     * (например "curses.h←./include/ncurses.h").
     *
     * @return количество созданных ссылок
     */
    public static int applyTermuxSymlinks(File dir) {
        File manifest = new File(dir, "SYMLINKS.txt");
        if (!manifest.isFile()) {
            return 0;
        }
        int created = 0;
        int failed = 0;
        try {
            String text = new String(SessionStore.readAll(manifest), "UTF-8");
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.length() == 0) {
                    continue;
                }
                int sep = line.indexOf('\u2190');
                if (sep <= 0 || sep >= line.length() - 1) {
                    continue;
                }
                String target = line.substring(0, sep);
                String path = line.substring(sep + 1);
                if (path.startsWith("./")) {
                    path = path.substring(2);
                }
                File link = new File(dir, path);
                String root = dir.getAbsolutePath();
                if (!safeLinkTarget(root, path, target)) {
                    Log.w(TAG, "опасная цель в SYMLINKS.txt, пропускаю: " + path + " -> " + target);
                    failed++;
                    continue;
                }
                File parent = link.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                    failed++;
                    continue;
                }
                if (link.exists()) {
                    link.delete();
                }
                try {
                    Os.symlink(target, link.getAbsolutePath());
                    created++;
                } catch (ErrnoException e) {
                    failed++;
                    if (failed <= 5) {
                        Log.w(TAG, "symlink " + path + " -> " + target + " не создан: " + e);
                    }
                }
            }
            Log.i(TAG, "симлинки bootstrap: создано " + created + ", ошибок " + failed);
        } catch (IOException e) {
            Log.w(TAG, "не прочитался SYMLINKS.txt: " + e);
        } finally {
            manifest.delete();
        }
        return created;
    }

    public static void copyAsset(android.content.res.AssetManager assets, String assetPath, File dest,
                                 String expectedMachine) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("не создаётся каталог " + parent);
        }
        InputStream in = assets.open(assetPath);
        FileOutputStream out = new FileOutputStream(dest, false);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            SessionStore.close(in);
            SessionStore.close(out);
        }
        if (expectedMachine != null) {
            Elf.check(dest, expectedMachine);
        }
    }

    static long length(File f) {
        return f == null ? 0 : f.length();
    }
}
