package com.spz.octomobile.runtime;

import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Гостевой shell агента: скрипт oc-shell, который заводит proot и отдаёт
 * управление bash/sh внутри Termux-bootstrap.
 *
 * Почему так, а не напрямую (проверено по ELF из bootstrap):
 *  - бинарники Termux имеют жёстко прописанный RUNPATH /data/data/com.termux/files/usr/lib,
 *    поэтому префикс обязан быть виден гостю ровно по этому пути;
 *  - наш реальный префикс лежит в /data/data/com.spz.octomobile/files/usr, значит нужен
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
        s.append("# Сгенерировано OC to Mobile. Не редактировать: файл создаётся заново при старте приложения.\n");
        s.append("# Рецепт сверен с рабочим tixyq/opencode-android (writeOcShell).\n");
        s.append("B=$(dirname \"$0\")\n");
        s.append("F='").append(paths.files.getAbsolutePath()).append("'\n");
        s.append("RT='").append(paths.runtime.getAbsolutePath()).append("'\n");
        s.append("GP='").append(GUEST_PREFIX).append("'\n");
        s.append("GH='").append(GUEST_HOME).append("'\n");
        s.append("unset LD_PRELOAD\n");
        // HOME обязан быть гостевым путём: унаследованный хостовый ($F/...) внутри chroot
        // резолвится от нового корня и попадает в пустой каталог-фантом.
        s.append("export HOME=\"$GH\"\n");
        s.append("export PROOT_TMP_DIR='").append(paths.tmp.getAbsolutePath()).append("'\n");
        s.append("export TMPDIR=\"$PROOT_TMP_DIR\"\n");
        s.append("export PROOT_LOADER=\"$RT/libexec/proot/loader\"\n");
        s.append("export PROOT_LOADER_32=\"$RT/libexec/proot/loader32\"\n");
        s.append("export LD_LIBRARY_PATH=\"$RT:$F/usr/lib:$GP/lib\"\n");
        s.append("export TERMUX_HUSHLOGIN=1\n");
        s.append("if [ ! -x \"$F/usr/bin/login\" ] && [ ! -x \"$F/usr/bin/sh\" ]; then\n");
        s.append("  echo \"oc-shell: userland не распакован ($F/usr)\" >&2\n");
        s.append("  exec /system/bin/sh \"$@\"\n");
        s.append("fi\n");
        s.append("A=\"--kill-on-exit\"\n");
        s.append("A=\"$A -b /system:/system -b /vendor:/vendor -b /apex:/apex\"\n");
        s.append("A=\"$A -b /property_contexts:/property_contexts\"\n");
        s.append("A=\"$A -b /storage:/storage\"\n");
        s.append("if [ -f /linkerconfig/ld.config.txt ]; then\n");
        s.append("  A=\"$A -b /linkerconfig/ld.config.txt:/linkerconfig/ld.config.txt\"\n");
        s.append("fi\n");
        // Привязка самого префикса: без неё хостовые абсолютные пути ($F/usr, $F/home, $F/tmp)
        // внутри chroot указывают на пустые каталоги, которые proot создаёт сам.
        // Ставится до остальных привязок префикса: proot даёт приоритет более поздним.
        s.append("A=\"$A -b $F:$F\"\n");
        s.append("A=\"$A -b $F/usr:$GP -b $F/usr:/usr\"\n");
        s.append("A=\"$A -b $F/home:$GH -b $F/home:/home\"\n");
        s.append("A=\"$A -b $F/tmp:/tmp -b $RT:$RT\"\n");
        // tmp исключён: /tmp должен совпадать с PROOT_TMP_DIR/TMPDIR ($F/tmp), иначе
        // скрипты видят пустой $F/usr/tmp, а proot пишет временные в $F/tmp.
        s.append("for d in bin etc lib share var; do A=\"$A -b $F/usr/$d:/$d\"; done\n");
        s.append("for d in dev proc sys; do A=\"$A -b /$d:/$d\"; done\n");
        s.append("P=\"$RT/proot\"\n");
        s.append("if [ $# -gt 0 ]; then\n");
        // Флаги вызывающего (-l/-c) нельзя склеивать в строку команды: sh получил бы "-l"
        // как команду и умер бы с "Illegal option -". Если первый аргумент — флаг,
        // пробрасываем аргументы как есть; иначе трактуем строку как команду.
        s.append("  case \"$1\" in\n");
        s.append("    -*) exec \"$P\" $A -r \"$F\" -w \"$GH\" \"$GP/bin/sh\" \"$@\" ;;\n");
        s.append("    *)  exec \"$P\" $A -r \"$F\" -w \"$GH\" \"$GP/bin/sh\" -l -c \"$*\" ;;\n");
        s.append("  esac\n");
        s.append("fi\n");
        s.append("exec \"$P\" $A -r \"$F\" -w \"$GH\" \"$GP/bin/login\"\n");

        String body = s.toString();
        File file = new File(paths.runtime, SCRIPT);
        if (body.equals(read(file))) {
            ProcessUtil.executable(file);
            Log.i(TAG, "oc-shell актуален: " + file);
            return file;
        }
        FileOutputStream out = new FileOutputStream(file, false);
        try {
            out.write(body.getBytes("UTF-8"));
            out.flush();
        } finally {
            SessionStore.close(out);
        }
        ProcessUtil.executable(file);
        Log.i(TAG, "oc-shell записан: " + file);
        return file;
    }

    /**
     * Больше не нужен: корнем гостя служит сам каталог files (как в рабочем референсе),
     * поэтому точки монтирования уже существуют. Оставлено ради обратной совместимости
     * с RuntimeInstaller и проверки, что базовая раскладка на месте.
     */
    public static void ensureRootfs(Paths paths) throws IOException {
        if (!paths.usr.isDirectory() || !paths.home.isDirectory() || !paths.tmp.isDirectory()) {
            throw new IOException("неполная раскладка files/: " + paths.files);
        }
    }

    /**
     * Читает сгенерированный скрипт, чтобы не перезаписывать файл с тем же содержимым
     * (лишняя запись + лишний chmod на каждом старте).
     */
    private static String read(File file) {
        if (!file.isFile()) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return new String(buf.toByteArray(), "UTF-8");
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // поток закрывается при выходе процесса
                }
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
        final Process[] holder = new Process[1];
        final AtomicBoolean done = new AtomicBoolean(false);
        Process p = null;
        try {
            p = pb.start();
            holder[0] = p;
            StringBuilder out = new StringBuilder();
            BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            // Сторож: если процесс не отдал маркер за timeout — убиваем его принудительно,
            // иначе зависший readLine() никогда не вернётся (т.к. deadline проверяется
            // только между строками, а сам readLine блокируется навсегда).
            Thread watchdog = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(timeoutMs);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!done.get()) {
                        Log.w(TAG, "проверка shell не уложилась в таймаут, процесс уничтожается");
                        holder[0].destroyForcibly();
                    }
                }
            }, "ocm-selftest-watch");
            watchdog.setDaemon(true);
            watchdog.start();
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
            done.set(true);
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
