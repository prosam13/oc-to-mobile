package com.ocmobile.runtime;

import android.util.Log;

import java.io.File;
import java.lang.reflect.Field;

/**
 * Утилиты для работы с процессами без внешних зависимостей.
 * java.lang.Process.pid() появился позже нашей compile-цели, поэтому pid
 * достаём рефлексией (поле pid у UNIXProcess), а живость проверяем по /proc.
 */
public final class ProcessUtil {

    private static final String TAG = "OCMobile";

    private ProcessUtil() {
    }

    public static int pid(Process process) {
        if (process == null) {
            return -1;
        }
        try {
            Field field = process.getClass().getDeclaredField("pid");
            field.setAccessible(true);
            return ((Integer) field.get(process)).intValue();
        } catch (Throwable t) {
            return -1;
        }
    }

    public static boolean isAlive(int pid) {
        return pid > 0 && new File("/proc/" + pid).isDirectory();
    }

    /** chmod через файловый API: rwx для владельца, без прав для остальных. */
    public static boolean executable(File f) {
        boolean ok = f.setExecutable(true, true) && f.setReadable(true, true) && f.setWritable(true, true);
        if (!ok) {
            Log.w(TAG, "chmod 700 не применился к " + f);
        }
        return ok;
    }

    public static void killQuietly(int pid) {
        if (pid <= 0) {
            return;
        }
        try {
            android.os.Process.sendSignal(pid, 9);
        } catch (Throwable t) {
            Log.w(TAG, "не удалось послать SIGKILL " + pid + ": " + t);
        }
    }

    /** Последние N строк из файла — для экрана ошибки и уведомлений. */
    public static String tail(File file, int maxLines, int maxChars) {
        if (file == null || !file.isFile()) {
            return "";
        }
        try {
            byte[] all = SessionStore.readAll(file);
            String text = new String(all, "UTF-8");
            String[] lines = text.split("\n", -1);
            int from = Math.max(0, lines.length - maxLines);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            String out = sb.toString();
            if (out.length() > maxChars) {
                out = out.substring(out.length() - maxChars);
            }
            return out;
        } catch (Throwable t) {
            return "<лог недоступен: " + t + ">";
        }
    }
}
