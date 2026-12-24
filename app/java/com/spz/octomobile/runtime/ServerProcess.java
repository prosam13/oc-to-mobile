package com.spz.octomobile.runtime;

import android.util.Log;

import com.spz.octomobile.AppConfig;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Запуск и остановка самого сервера opencode.
 *
 * Ключевые решения (обоснованы в PLAN.md §6 и проверены на 2.1.4):
 *  - сервер живёт в host namespace, БЕЗ proot: его бинарник — обычный Android ELF
 *    с интерпретатором /system/bin/linker64;
 *  - шим close_range приезжает как DT_NEEDED (libopencode-crhandler.so), поэтому
 *    достаточно LD_LIBRARY_PATH, LD_PRELOAD не нужен;
 *  - пароль обязателен: без OPENCODE_SERVER_PASSWORD сервер не стартует;
 *  - порт выбирается динамически, при конфликте — повтор с новым портом;
 *  - готовность определяется опросом /api/info, а не «подождали N секунд».
 */
public final class ServerProcess {

    private static final String TAG = "OCMobile";
    private static final String BINARY = "bun";
    private static final int MAX_LOG_BYTES = 2 * 1024 * 1024;
    private static final int START_ATTEMPTS = 2;

    public interface LogListener {
        void onLog(String line);
    }

    private final Paths paths;
    private final LogListener listener;

    private Process process;
    private int pid = -1;
    private int port = -1;
    private int preferredPort = 0;
    private String lastInfo;
    private File logFile;
    private Thread pump;
    private volatile boolean stopping;

    public ServerProcess(Paths paths, LogListener listener) {
        this.paths = paths;
        this.listener = listener;
    }

    public boolean isRunning() {
        return process != null && ProcessUtil.isAlive(pid);
    }

    public int port() {
        return port;
    }

    /**
     * Порт, который сервер занимал в прошлый раз. Если он свободен — будет
     * использован снова, чтобы адрес не менялся между запусками.
     */
    public void setPreferredPort(int value) {
        preferredPort = value;
    }

    public int preferredPort() {
        return preferredPort;
    }

    public String lastInfo() {
        return lastInfo;
    }

    public int pid() {
        return pid;
    }

    public File logFile() {
        return logFile;
    }

    /**
     * Стартует сервер и ждёт /api/info.
     *
     * @param password пароль из SessionStore
     * @param shell    путь к oc-shell (для инструмента shell у агента)
     * @return тело /api/info при успехе, null при неудаче
     */
    public String start(String password, String shell) throws IOException {
        File binary = resolveBinary();
        if (binary == null) {
            Log.e(TAG, "бинарник сервера не найден");
            return null;
        }
        if (!Elf.check(binary, "aarch64") && !Elf.check(binary, "x86_64")) {
            return null;
        }
        ProcessUtil.executable(binary);

        for (int attempt = 1; attempt <= START_ATTEMPTS; attempt++) {
            int chosen = PortAllocator.allocate(attempt == 1 ? preferredPort : 0);
            Log.i(TAG, "старт сервера: попытка " + attempt + ", порт " + chosen);
            String info = tryStart(binary, chosen, password, shell);
            if (info != null) {
                port = chosen;
                lastInfo = info;
                return info;
            }
            stop();
            if (attempt < START_ATTEMPTS) {
                HttpProbe.sleep(700);
            }
        }
        return null;
    }

    private String tryStart(File binary, int chosenPort, String password, String shell) throws IOException {
        writeServiceJson(chosenPort, password);

        String usr = paths.usr.getAbsolutePath();
        List<String> cmd = new ArrayList<String>();
        cmd.add(binary.getAbsolutePath());
        cmd.add("--smol");
        cmd.add("--no-install");
        cmd.add("--no-env-file");
        cmd.add("--no-warnings");
        cmd.add("--config=" + usr + "/lib/opencode/bunfig.toml");
        cmd.add("--user-agent=opencode/latest/2.6.7/cli");
        cmd.add(usr + "/lib/opencode/index.js");
        cmd.add("serve");
        // --service заставляет сервер брать hostname/port/password из service.json
        // и работать без интерактивного TUI (рецепт рабочего референса).
        cmd.add("--service");
        cmd.add("--port");
        cmd.add(String.valueOf(chosenPort));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(paths.home);
        pb.redirectErrorStream(true);
        // окружение НЕ очищаем: bionic/Bun рассчитывают на унаследованные ANDROID_*
        Map<String, String> env = pb.environment();
        env.put("HOME", paths.home.getAbsolutePath());
        env.put("TMPDIR", paths.tmp.getAbsolutePath());
        env.put("PREFIX", paths.usr.getAbsolutePath());
        env.put("XDG_CONFIG_HOME", new File(paths.home, ".config").getAbsolutePath());
        env.put("XDG_DATA_HOME", new File(paths.home, ".local/share").getAbsolutePath());
        env.put("PATH", paths.runtime.getAbsolutePath() + ":" + paths.usr.getAbsolutePath()
                + "/bin:/system/bin:/system/xbin");
        env.put("SHELL", shell == null ? "/system/bin/sh" : shell);
        env.put("OPENCODE_DISABLE_AUTOUPDATE", "1");
        env.put("OPENCODE_SERVER_PASSWORD", password);
        env.put("LANG", "en_US.UTF-8");
        env.put("TERM", "xterm-256color");
        File terminfo = new File(paths.usr, "share/terminfo");
        if (terminfo.isDirectory()) {
            env.put("TERMINFO", terminfo.getAbsolutePath());
        }

        StringBuilder libPath = new StringBuilder(binary.getParentFile().getAbsolutePath());
        libPath.append(':').append(paths.usr.getAbsolutePath()).append("/lib");
        env.put("LD_LIBRARY_PATH", libPath.toString());

        // Демон терминала. opencode умеет распаковать его из себя (/$bunfs/...), но на bionic
        // этот виртуальный путь не резолвится — распаковка молча падает и терминал не работает.
        // Поэтому демон кладётся в рантайм отдельным файлом и подсовывается через OPENCODE_PTY_BIN.
        File ptyDaemon = new File(paths.runtime, "opencode-pty");
        if (ptyDaemon.isFile()) {
            ProcessUtil.executable(ptyDaemon);
            env.put("OPENCODE_PTY_BIN", ptyDaemon.getAbsolutePath());
        }
        File ptyState = new File(paths.home, ".local/state");
        if (!ptyState.isDirectory()) {
            ptyState.mkdirs();
        }
        env.put("XDG_STATE_HOME", ptyState.getAbsolutePath());
        // Демону нужен каталог для собственных сокетов. По умолчанию он берёт путь из
        // XDG_STATE_HOME и падает с EACCES (os error 13) при создании сокета внутри
        // files/home/.local/state/... на Android — каталог состояния для сокета не годится.
        // Отдельный короткий каталог внутри files/ решает проблему (проверено вручную).
        File ptySockets = new File(paths.files, "pty-sockets");
        if (!ptySockets.isDirectory()) {
            ptySockets.mkdirs();
        }
        env.put("OPENCODE_PTY_SOCKET_DIR", ptySockets.getAbsolutePath());

        stopping = false;
        process = pb.start();
        pid = ProcessUtil.pid(process);
        logFile = paths.logFile("server.log");
        startPump(process);

        String info = HttpProbe.waitReady(chosenPort, password, AppConfig.READY_TIMEOUT_MS, pid,
                new HttpProbe.Callback() {
                    @Override
                    public boolean isCancelled() {
                        return stopping;
                    }
                });
        if (info == null) {
            Log.e(TAG, "сервер не поднялся на порту " + chosenPort + ", хвост лога:\n"
                    + ProcessUtil.tail(logFile, 30, 4000));
            return null;
        }
        Log.i(TAG, "сервер запущен: pid=" + pid + ", порт " + chosenPort);
        return info;
    }

    /**
     * service.json — при `serve --service` сервер берёт отсюда hostname, port и пароль.
     * Пишем при каждом старте: порт динамический.
     */
    private void writeServiceJson(int chosenPort, String password) throws IOException {
        File cfgDir = new File(paths.home, ".config/opencode");
        if (!cfgDir.isDirectory() && !cfgDir.mkdirs()) {
            throw new IOException("не создаётся " + cfgDir);
        }
        String origin = "http://127.0.0.1:" + chosenPort;
        String json = "{\"hostname\":\"127.0.0.1\",\"port\":" + chosenPort
                + ",\"password\":\"" + password + "\""
                + ",\"cors\":[\"" + origin + "\"]}\n";
        File file = new File(cfgDir, "service.json");
        FileOutputStream out = new FileOutputStream(file, false);
        try {
            out.write(json.getBytes("UTF-8"));
            out.flush();
        } finally {
            SessionStore.close(out);
        }
        file.setReadable(false, false);
        file.setReadable(true, true);
        file.setWritable(false, false);
        file.setWritable(true, true);
        Log.i(TAG, "service.json: порт " + chosenPort + ", " + file);
    }

    private File resolveBinary() {
        // Никогда не запускаем бинарник прямо из .staged: подготовленное обновление
        // сначала применяется AppUpdater.apply() при старте сервиса (иначе не будет
        // ни бэкапа, ни возможности откатиться).
        File installed = new File(paths.runtime, BINARY);
        if (installed.isFile()) {
            return installed;
        }
        return null;
    }

    private void startPump(final Process p) {
        final File log = logFile;
        if (log != null && log.length() > MAX_LOG_BYTES) {
            // не даём логу расти бесконечно между запусками
            FileOutputStream truncate = null;
            try {
                truncate = new FileOutputStream(log, false);
                truncate.write("--- лог пересоздан ---\n".getBytes("UTF-8"));
            } catch (IOException ignored) {
                // лог не критичен
            } finally {
                SessionStore.close(truncate);
            }
        }
        pump = new Thread(new Runnable() {
            @Override
            public void run() {
                OutputStream out = null;
                BufferedReader reader = null;
                try {
                    out = new FileOutputStream(log, true);
                    reader = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.write((line + "\n").getBytes("UTF-8"));
                        out.flush();
                        if (listener != null) {
                            listener.onLog(line);
                        }
                        if (Log.isLoggable(TAG, Log.DEBUG)) {
                            Log.d(TAG, "server| " + line);
                        }
                    }
                } catch (IOException e) {
                    if (!stopping) {
                        Log.w(TAG, "чтение лога сервера прервалось: " + e);
                    }
                } finally {
                    SessionStore.close(reader);
                    SessionStore.close(out);
                }
            }
        }, "ocm-server-log");
        pump.setDaemon(true);
        pump.start();
    }

    public void stop() {
        stopping = true;
        Process p = process;
        process = null;
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignored) {
                // процесса уже нет
            }
            final Process dying = p;
            Thread waiter = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        // Ограниченное ожидание: поток-официант не должен висеть вечно,
                        // если процесс игнорирует SIGTERM/SIGQUIT.
                        if (!dying.waitFor(3, TimeUnit.SECONDS)) {
                            try {
                                dying.destroyForcibly();
                            } catch (Throwable ignored) {
                                // нечего форсировать
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }, "ocm-server-wait");
            waiter.setDaemon(true);
            waiter.start();
            try {
                waiter.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (ProcessUtil.isAlive(pid)) {
            ProcessUtil.killQuietly(pid);
        }
        pid = -1;
        port = -1;
    }
}
