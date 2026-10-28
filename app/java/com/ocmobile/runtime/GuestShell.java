package com.ocmobile.runtime;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Гостевой shell агента: скрипт oc-shell, который заводит proot и отдаёт
 * управление bash/sh внутри Termux-bootstrap.
 *
 * Почему так, а не напрямую (проверено по ELF из bootstrap):
 *  - бинарники Termux имеют жёстко прописанный RUNPATH /data/data/com.termux/files/usr/lib,
 *    поэтому префикс обязан быть виден гостю ровно по этому пути;
 *  - наш реальный префикс лежит в /data/data/com.ocmobile/files/usr, значит нужен
 *    proot с привязкой к termux-пути;
 *  - корнем гостя служит свой rootfs-скелет (files/rootfs), где заранее созданы
 *    точки монтирования — иначе proot некуда привязывать /dev, /proc, /storage;
 *  - сервер opencode при этом запускается ВНЕ proot (см. ServerProcess): ему нужна
 *    скорость, а не изоляция.
 */
public final class GuestShell {

    private static final String TAG = "OCMobile";
    private static final String SCRIPT = "oc-shell";
    private static final String GUEST_PREFIX = "/data/data/com.termux/files/usr";
    private static final String GUEST_HOME = "/data/data/com.termux/files/home";

    private GuestShell() {
    }

    public static File write(Paths paths) throws IOException {
        StringBuilder s = new StringBuilder();
        s.append("#!/system/bin/sh\n");
        s.append("# Сгенерировано OC Mobile при запуске. Не редактировать — файл перезаписывается.\n");
        s.append("RT='").append(paths.runtime.getAbsolutePath()).append("'\n");
        s.append("PREFIX='").append(paths.usr.getAbsolutePath()).append("'\n");
        s.append("HOME_DIR='").append(paths.home.getAbsolutePath()).append("'\n");
        s.append("ROOTFS='").append(paths.rootfs.getAbsolutePath()).append("'\n");
        s.append("GP='").append(GUEST_PREFIX).append("'\n");
        s.append("GH='").append(GUEST_HOME).append("'\n");
        s.append("export PROOT_TMP_DIR='").append(paths.tmp.getAbsolutePath()).append("'\n");
        s.append("export PROOT_NO_SECCOMP=1\n");
        s.append("exec \"$RT/proot\" \\\n");
        s.append("  --link2symlink \\\n");
        s.append("  -0 \\\n");
        s.append("  -r \"$ROOTFS\" \\\n");
        s.append("  -b \"$PREFIX:$GP\" \\\n");
        s.append("  -b \"$HOME_DIR:$GH\" \\\n");
        s.append("  -b \"$RT:$RT\" \\\n");
        s.append("  -b /dev -b /proc -b /sys -b /system -b /vendor -b /storage \\\n");
        s.append("  -w \"$GH\" \\\n");
        s.append("  --kill-on-exit \\\n");
        s.append("  \"$GP/bin/env\" -i \\\n");
        s.append("    HOME=\"$GH\" \\\n");
        s.append("    PREFIX=\"$GP\" \\\n");
        s.append("    PATH=\"$GP/bin\" \\\n");
        s.append("    TMPDIR=\"$GP/tmp\" \\\n");
        s.append("    LD_LIBRARY_PATH=\"$GP/lib\" \\\n");
        s.append("    TERM=xterm-256color \\\n");
        s.append("    LANG=en_US.UTF-8 \\\n");
        s.append("    \"$GP/bin/sh\" -l -c \"$*\"\n");

        File file = new File(paths.runtime, SCRIPT);
        FileOutputStream out = new FileOutputStream(file, false);
        try {
            out.write(s.toString().getBytes("UTF-8"));
            out.flush();
        } finally {
            SessionStore.close(out);
        }
        ProcessUtil.executable(file);
        Log.i(TAG, "oc-shell записан: " + file);
        return file;
    }

    /** Скелет rootfs с точками монтирования — создаётся один раз при установке. */
    public static void ensureRootfs(Paths paths) throws IOException {
        String[] dirs = {
                "", "dev", "proc", "sys", "tmp", "system", "vendor", "storage",
                "data", "data/data", "data/data/com.termux", "data/data/com.termux/files",
                "data/data/com.termux/files/usr", "data/data/com.termux/files/home",
        };
        for (String d : dirs) {
            File f = d.isEmpty() ? paths.rootfs : new File(paths.rootfs, d);
            if (!f.isDirectory() && !f.mkdirs() && !f.isDirectory()) {
                throw new IOException("не создаётся точка монтирования " + f);
            }
        }
    }

    public static final class SelfTest {
        public final boolean ok;
        public final String output;

        SelfTest(boolean ok, String output) {
            this.ok = ok;
            this.output = output;
        }
    }

    /**
     * Round-trip проверка: запускаем oc-shell и ждём маркер.
     * Если proot не работает (SELinux, нет прав на exec) — узнаём об этом сразу,
     * а не когда агент попытается выполнить первую команду.
     */
    public static SelfTest selfTest(Paths paths, File shell, long timeoutMs) {
        List<String> cmd = new ArrayList<String>();
        cmd.add("/system/bin/sh");
        cmd.add(shell.getAbsolutePath());
        cmd.add("echo OC_SHELL_OK");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(paths.home);
        pb.redirectErrorStream(true);
        Process p = null;
        try {
            p = pb.start();
            StringBuilder out = new StringBuilder();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            long deadline = System.currentTimeMillis() + timeoutMs;
            String line;
            while (System.currentTimeMillis() < deadline && (line = reader.readLine()) != null) {
                out.append(line).append('\n');
                if (out.indexOf("OC_SHELL_OK") >= 0) {
                    break;
                }
            }
            boolean finished = p.waitFor(Math.max(500, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            String text = out.toString().trim();
            boolean ok = text.contains("OC_SHELL_OK");
            Log.i(TAG, "проверка shell: ok=" + ok + ", вывод: " + brief(text));
            if (!finished) {
                p.destroy();
            }
            return new SelfTest(ok, text);
        } catch (Exception e) {
            Log.w(TAG, "проверка shell провалилась: " + e);
            return new SelfTest(false, String.valueOf(e));
        } finally {
            if (p != null) {
                try {
                    p.getInputStream().close();
                } catch (IOException ignored) {
                    // поток всё равно закрывается при выходе процесса
                }
            }
        }
    }

    private static String brief(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\n', '|');
        return flat.length() > 300 ? flat.substring(0, 300) + "…" : flat;
    }
}
