package com.spz.octomobile.runtime;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * Установка рантайма из assets: bootstrap Termux + proot + серверный бинарник.
 *
 * Идемпотентность через маркер: в state/markers/payload-<abi>.json лежит точная
 * копия payload.json из сборки. Совпало и ключевые ELF на месте — ничего не делаем.
 * Это дешевле, чем «проверять контрольные суммы 300 МБ при каждом старте»
 * (антипаттерн из CONTEXT.md).
 */
public final class RuntimeInstaller {

    private static final String TAG = "OCMobile";
    private static final String ASSET_ROOT = "runtime";

    private final Context context;
    private final Paths paths;
    private final String abi;

    private String lastError;
    private String lastStage;

    public RuntimeInstaller(Context context, Paths paths) {
        this.context = context.getApplicationContext();
        this.paths = paths;
        this.abi = pickAbi();
    }

    public String abi() {
        return abi;
    }

    /**
     * Ожидаемая машина ELF для текущего ABI: arm64-v8a → aarch64, x86_64 → x86_64,
     * armeabi-v7a → arm. Используется при копировании серверных бинарников и их проверке.
     */
    public String expectedMachine() {
        if ("arm64-v8a".equals(abi)) {
            return "aarch64";
        }
        if ("armeabi-v7a".equals(abi)) {
            return "arm";
        }
        return "x86_64";
    }

    public String lastError() {
        return lastError;
    }

    public String lastStage() {
        return lastStage;
    }

    /**
     * Блок sources из assets/runtime/<abi>/payload.json — версии server, bootstrap
     * и пакетов Termux. Нужен экрану инфо: отдаётся как JSON-объект (или null).
     * Статический, чтобы не поднимать весь установщик ради чтения пары строк.
     */
    public static String readPayload(Context context, String abi) {
        String text = readAsset(context, ASSET_ROOT + "/" + abi + "/payload.json");
        return text == null ? null : com.spz.octomobile.runtime.Json.obj(text, "sources");
    }

    private static String readAsset(Context context, String path) {
        InputStream in = null;
        Context app = context.getApplicationContext();
        try {
            in = (app == null ? context : app).getAssets().open(path);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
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

    /**
     * ABI берётся по первой (приоритетной) записи: на x86_64-эмуляторе arm64-v8a
     * тоже присутствует в списке, но нативно там исполняется только x86_64.
     */
    private static String pickAbi() {
        String[] abis = android.os.Build.SUPPORTED_ABIS;
        if (abis != null && abis.length > 0) {
            String primary = abis[0];
            if (primary != null && primary.startsWith("arm64")) return "arm64-v8a";
            if (primary != null && primary.startsWith("x86_64")) return "x86_64";
            if (primary != null && primary.startsWith("armeabi")) return "armeabi-v7a";
        }
        return "x86_64";
    }

    /** Путь к ассету payload для текущей ABI. */
    private String asset(String name) {
        return ASSET_ROOT + "/" + abi + "/" + name;
    }

    public boolean payloadPresent() {
        return assetExists(asset("payload.json"));
    }

    /** Есть ли такой ассет в сборке (не бросает исключение). */
    private boolean assetExists(String name) {
        try {
            InputStream in = context.getAssets().open(name);
            in.close();
            return true;
        } catch (IOException e) {
            return false;
        }
    }


    /**
     * Гарантирует установленный рантайм.
     *
     * @return null при успехе, иначе текст ошибки для экрана статуса
     */
    public String ensure() {
        lastError = null;
        lastStage = "проверка payload";
        AssetManager assets = context.getAssets();
        String payload = readAsset(asset("payload.json"));
        if (payload == null) {
            lastError = "В сборку не вложен рантайм для " + abi
                    + " (нет assets/" + asset("payload.json") + "). "
                    + "Соберите payload скриптом tools/fetch_runtime.py или укажите внешний сервер.";
            return lastError;
        }
        File marker = paths.marker("payload-" + abi + ".json");
        if (!paths.mkdirs()) {
            lastError = "не создаётся раскладка каталогов в " + paths.files;
            return lastError;
        }
        boolean markerMatches = marker.isFile() && payload.equals(readFile(marker));
        boolean binariesOk = new File(paths.runtime, "bun").isFile()
                && new File(paths.runtime, "rg").isFile()
                && new File(paths.runtime, "proot").isFile()
                && new File(paths.runtime, "libc++_shared.so").isFile()
                && new File(paths.runtime, "libicudata.so.79").isFile()
                && new File(paths.runtime, "libicui18n.so.79").isFile()
                && new File(paths.runtime, "libicuuc.so.79").isFile()
                && new File(paths.runtime, "libpcre2-8.so").isFile()
                && new File(paths.usr, "bin/sh").exists()
                && new File(paths.usr, "lib/opencode/index.js").isFile()
                // демон терминала: если ассет есть в сборке, он должен лежать и на диске,
                // иначе установка считается неполной (иначе после обновления
                // приложения без переустановки рантайма терминал останется сломан).
                && (!assetExists(asset("server/opencode-pty"))
                        || new File(paths.runtime, "opencode-pty").isFile());
        if (markerMatches && binariesOk) {
            Log.i(TAG, "рантайм уже установлен (" + abi + "), распаковка не нужна");
            return null;
        }

        try {
            lastStage = "распаковка bootstrap";
            File bootstrapZip = copyAssetToFile(asset("bootstrap.zip"), new File(paths.tmp, "bootstrap.zip"));
            ZipExtract.Result r = ZipExtract.extract(bootstrapZip, paths.usr);
            Log.i(TAG, "bootstrap распакован в " + paths.usr + ": " + r);
            int links = ZipExtract.applyTermuxSymlinks(paths.usr);
            Log.i(TAG, "восстановлено симлинков: " + links);
            bootstrapZip.delete();

            lastStage = "скелет rootfs для proot";
            GuestShell.ensureRootfs(paths);

            lastStage = "установка proot";
            ZipExtract.copyAsset(assets, asset("bin/proot"), new File(paths.runtime, "proot"), null);
            ProcessUtil.executable(new File(paths.runtime, "proot"));

            lastStage = "лоадер proot";
            File prootLibexec = new File(paths.runtime, "libexec/proot");
            if (!prootLibexec.isDirectory() && !prootLibexec.mkdirs()) {
                lastError = "не удалось создать " + prootLibexec;
                return lastError;
            }
            for (String loader : new String[]{"loader", "loader32"}) {
                try {
                    File dest = new File(prootLibexec, loader);
                    ZipExtract.copyAsset(assets, asset("libexec/proot/" + loader), dest, null);
                    ProcessUtil.executable(dest);
                } catch (IOException e) {
                    // без loader proot не стартует вообще, без loader32 — только 32-битные гости
                    if ("loader".equals(loader)) {
                        lastError = "в payload нет libexec/proot/loader — proot не запустится: " + e.getMessage();
                        return lastError;
                    }
                    Log.w(TAG, "нет loader32 в payload: " + e.getMessage());
                }
            }

            lastStage = "библиотеки proot";
            // talloc нужен proot, libandroid-shmem — эмуляция ashmem. Обе опциональны:
            // без них приложение работает, но часть сценариев proot деградирует.
            String[] libs = {"libtalloc.so.2", "libandroid-shmem.so"};
            for (String lib : libs) {
                try {
                    ZipExtract.copyAsset(assets, asset("lib/" + lib), new File(paths.runtime, lib), null);
                } catch (IOException e) {
                    Log.w(TAG, "нет библиотеки " + lib + " в payload: " + e.getMessage());
                }
            }

            String machine = expectedMachine();

            lastStage = "библиотеки opencode 2.6.7";
            String[] runtimeLibs = {
                    "libc++_shared.so", "libicudata.so.79", "libicui18n.so.79",
                    "libicuuc.so.79", "libpcre2-8.so"
            };
            for (String lib : runtimeLibs) {
                ZipExtract.copyAsset(assets, asset("lib/" + lib), new File(paths.runtime, lib), null);
            }

            // сносим бинарник и шим старого сервера Hope2333 (2.3.2), если остались от прошлой версии
            lastStage = "очистка старого сервера";
            new File(paths.runtime, "opencode").delete();
            new File(paths.runtime, "libopencode-crhandler.so").delete();

            lastStage = "установка bun";
            File bun = new File(paths.runtime, "bun");
            ZipExtract.copyAsset(assets, asset("server/bun"), bun, machine);
            ProcessUtil.executable(bun);

            lastStage = "установка ripgrep";
            File rg = new File(paths.runtime, "rg");
            ZipExtract.copyAsset(assets, asset("server/rg"), rg, machine);
            ProcessUtil.executable(rg);

            lastStage = "распаковка opencode 2.6.7";
            File opencodeZip = copyAssetToFile(asset("server/opencode-js.zip"),
                    new File(paths.tmp, "opencode-js.zip"));
            ZipExtract.Result opencodeResult = ZipExtract.extract(opencodeZip, paths.usr);
            Log.i(TAG, "opencode JS распакован в " + paths.usr + ": " + opencodeResult);
            opencodeZip.delete();

            // Демон терминала: opencode не может распаковать его из себя на bionic,
            // поэтому он приезжает отдельным файлом и передаётся через OPENCODE_PTY_BIN.
            lastStage = "демон терминала";
            File ptyDaemon = new File(paths.runtime, "opencode-pty");
            try {
                ZipExtract.copyAsset(assets, asset("server/opencode-pty"), ptyDaemon, machine);
                ProcessUtil.executable(ptyDaemon);
            } catch (IOException e) {
                Log.w(TAG, "в payload нет opencode-pty — терминал не заработает: " + e.getMessage());
            }

            lastStage = "проверка ELF";
            if (!Elf.check(new File(paths.runtime, "proot"), machine)) {
                lastError = "proot не является " + machine + "-ELF";
                return lastError;
            }
            if (!Elf.check(bun, machine)) {
                lastError = "bun не является " + machine + "-ELF";
                return lastError;
            }
            if (!Elf.check(rg, machine)) {
                lastError = "rg не является " + machine + "-ELF";
                return lastError;
            }

            lastStage = "маркер установки";
            writeText(marker, payload);
            Log.i(TAG, "рантайм установлен: " + abi);
            return null;
        } catch (Exception e) {
            lastError = "этап «" + lastStage + "»: " + e;
            Log.e(TAG, "установка рантайма провалилась на этапе «" + lastStage + "»", e);
            return lastError;
        }
    }

    private File copyAssetToFile(String assetPath, File dest) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("не создаётся каталог " + parent);
        }
        ZipExtract.copyAsset(context.getAssets(), assetPath, dest, null);
        return dest;
    }

    private String readAsset(String path) {
        InputStream in = null;
        try {
            in = context.getAssets().open(path);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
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

    private static String readFile(File f) {
        try {
            return new String(SessionStore.readAll(f), "UTF-8");
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeText(File f, String text) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("не создаётся каталог " + parent);
        }
        java.io.FileOutputStream out = new java.io.FileOutputStream(f, false);
        try {
            out.write(text.getBytes("UTF-8"));
            out.flush();
        } finally {
            SessionStore.close(out);
        }
    }
}
