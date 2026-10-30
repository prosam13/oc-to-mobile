package com.spz.octomobile.runtime;

import java.io.File;

/**
 * Раскладка каталогов на устройстве. Ровно то, что описано в PLAN.md §5.
 *
 * <pre>
 * filesDir/
 * ├─ usr/                  # распакованный Termux bootstrap (наш собственный префикс)
 * ├─ home/                 # HOME гостя: проекты, ~/.config/opencode
 * ├─ runtime/              # proot, .so, oc-shell
 * ├─ state/                # server.json, markers/, logs/
 * └─ .staged/              # подготовленное обновление сервера
 * </pre>
 */
public final class Paths {

    public final File files;
    public final File usr;
    public final File home;
    public final File runtime;
    public final File state;
    public final File markers;
    public final File logs;
    public final File staged;
    public final File tmp;
    public final File rootfs;

    public Paths(File filesDir) {
        this.files = filesDir;
        this.usr = new File(filesDir, "usr");
        this.home = new File(filesDir, "home");
        this.runtime = new File(filesDir, "runtime");
        this.state = new File(filesDir, "state");
        this.markers = new File(state, "markers");
        this.logs = new File(state, "logs");
        this.staged = new File(filesDir, ".staged");
        this.tmp = new File(filesDir, "tmp");
        this.rootfs = new File(filesDir, "rootfs");
    }

    /** Создаёт все каталоги, если их нет. Возвращает true, если раскладка готова. */
    public boolean mkdirs() {
        File[] all = {files, usr, home, runtime, state, markers, logs, tmp, rootfs};
        boolean ok = true;
        for (File f : all) {
            if (!f.isDirectory() && !f.mkdirs() && !f.isDirectory()) {
                ok = false;
            }
        }
        return ok;
    }

    /** Префикс гостя в termux-нотации — нужен для shebang'ов внутри bootstrap. */
    public String prefix() {
        return usr.getAbsolutePath();
    }

    public File logFile(String name) {
        return new File(logs, name);
    }

    public File marker(String name) {
        return new File(markers, name);
    }

    @Override
    public String toString() {
        return "Paths{" + files + "}";
    }
}
