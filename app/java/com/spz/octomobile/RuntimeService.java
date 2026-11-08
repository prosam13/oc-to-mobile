package com.spz.octomobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

import com.spz.octomobile.runtime.EventStream;
import com.spz.octomobile.runtime.GuestShell;
import com.spz.octomobile.runtime.HttpProbe;
import com.spz.octomobile.runtime.Paths;
import com.spz.octomobile.runtime.ProcessUtil;
import com.spz.octomobile.runtime.RuntimeInstaller;
import com.spz.octomobile.runtime.ServerProcess;
import com.spz.octomobile.runtime.SessionStore;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Foreground-сервис, который держит рантайм: установка, shell, серверный процесс.
 *
 * Порядок (PLAN.md §6): mkdirs → установка рантайма → oc-shell + round-trip →
 * выбор порта → пароль → запуск сервера → ожидание /api/info → READY.
 * Любой сбой публикуется в RuntimeBus с текстом и хвостом лога; три падения
 * подряд включают самолечение (переустановка usr из assets).
 */
public class RuntimeService extends Service {

    private static final String TAG = "OCMobile";
    /**
     * Канал постоянного уведомления. Суффикс обязателен: у старого «runtime»
     * пользователь в системных настройках поднял важность, а приложение важность
     * существующего канала изменить не может (даже пересоздание восстанавливает
     * выбор пользователя). Новый id — единственный способ вернуть тихий режим.
     */
    private static final String CHANNEL_ID = "runtime2";
    /** Канал прежних версий: удаляем, чтобы не висел в настройках. */
    private static final String CHANNEL_ID_LEGACY = "runtime";
    /** Id постоянного уведомления; снимается при выходе из приложения. */
    static final int NOTIFICATION_ID = 1;

    private static final String ACTION_START = "com.spz.octomobile.action.START";
    private static final String ACTION_STOP = "com.spz.octomobile.action.STOP";
    public static final String EXTRA_SERVER = "server";

    private static final int SHELL_SELFTEST_TIMEOUT_MS = 20000;
    private static final int MAX_FAST_FAILURES = 3;

    // Статические флаги: пересоздание Activity заново стартует сервис, но это тот же
    // процесс Android — состояние bootstrap'а должно переживать пересоздание экземпляра.
    private static volatile boolean bootstrapping = false;
    private static volatile CountDownLatch bootstrapDone = null;
    private static volatile boolean runtimeUp = false;
    private static volatile boolean restarting = false;
    private volatile boolean appliedThisRun = false;
    private Thread worker;
    private ServerProcess server;
    private EventStream events;

    public static void start(Context context) {
        Intent i = new Intent(context, RuntimeService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    public static void stop(Context context) {
        // На API 26+ startService() из фона бросает IllegalStateException; остановка
        // сервиса не требует запуска — прямо вызываем stopService().
        context.stopService(new Intent(context, RuntimeService.class));
    }

    /** Перезапуск «с нуля»: гасим сервис и поднимаем заново, чтобы не осталось старого состояния. */
    public static void restart(Context context) {
        restarting = true;
        stop(context);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            restarting = false;
            start(context);
        }, 600);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Notify.ensureChannels(this);
        createChannel();
        startForeground(NOTIFICATION_ID, buildNotification(UiText.get(this, "rt.preparing")));
        RuntimeBus.get().publish(RuntimeBus.State.PREPARING, UiText.get(this, "rt.preparing"), null);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && intent.hasExtra(EXTRA_SERVER)) {
            prefs().edit().putString(AppConfig.PREF_DEV_SERVER, intent.getStringExtra(EXTRA_SERVER)).apply();
        }
        // Повторный ACTION_START (пересоздание Activity, смена темы/шрифта) не должен
        // перезапускать bootstrap заново: ждём, если предыдущий ещё идёт, и выходим,
        // если рантайм уже поднят и процесс жив.
        CountDownLatch pending = bootstrapDone;
        if (pending != null && bootstrapping) {
            try {
                // Готовность рантайма обычно укладывается в READY_TIMEOUT_MS; даём запас.
                pending.await(AppConfig.READY_TIMEOUT_MS + 60_000L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (bootstrapping) {
            Log.w(TAG, "bootstrap уже идёт (висит дольше ожидаемого), повторный старт пропущен");
            return START_STICKY;
        }
        if (server != null && server.isRunning()) {
            Log.i(TAG, "сервер уже жив (pid=" + server.pid() + "), повторный старт пропущен");
            return START_STICKY;
        }
        synchronized (RuntimeService.class) {
            if (bootstrapping || (server != null && server.isRunning())) {
                return START_STICKY;
            }
            bootstrapping = true;
            bootstrapDone = new CountDownLatch(1);
        }
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                bootstrap();
            }
        }, "ocm-bootstrap");
        worker.start();
        return START_STICKY;
    }

    private void bootstrap() {
        RuntimeBus bus = RuntimeBus.get();
        appliedThisRun = false;
        try {
            // Этап 6: применяем подготовленное ранее обновление до всего остального.
            Paths pathsAtStart = new Paths(getFilesDir());
            if (prefs().getBoolean(AppConfig.PREF_ROLLBACK_DEBUG, false)) {
                prefs().edit().putBoolean(AppConfig.PREF_ROLLBACK_DEBUG, false).apply();
                Log.i(TAG, "update: отладочный откат по запросу из intent");
                com.spz.octomobile.runtime.AppUpdater.rollback(pathsAtStart);
            }
            if (com.spz.octomobile.runtime.AppUpdater.apply(pathsAtStart)) {
                appliedThisRun = true;
                Log.i(TAG, "update: применено при старте, версия "
                        + com.spz.octomobile.runtime.AppUpdater.appliedVersion(pathsAtStart));
            }

            // Профиль сервера: локальный рантайм или внешний opencode на компьютере.
            ServerStore.migrateLegacy(this);
            String external = ServerStore.isLocalActive(this) ? "" : ServerStore.activeUrl(this);
            if (external != null && !external.isEmpty()) {
                String dev = external;
                Log.i(TAG, "внешний сервер: " + dev);
                String devPass = ServerStore.activePassword(this);
                int devPort = devPort(dev);
                if (devPort > 0) {
                    prefs().edit().putInt(AppConfig.PREF_LAST_PORT, devPort).apply();
                }
                prefs().edit().putString(AppConfig.PREF_SERVER_BASE, stripSlash(dev)).apply();
                startEventStream(dev, devPass);
                loadServerProjects(dev, devPass);
                bus.publish(RuntimeBus.State.READY, UiText.get(this, "rt.external", dev), dev);
                // Постоянное уведомление создано в onCreate() с текстом «Подготовка
                // рантайма…»; в ветке внешнего сервера его нужно переписать, иначе
                // в шторке навсегда остаётся статус подготовки.
                updateNotification(UiText.get(this, "rt.externalConnected"));
                maybeCheckUpdates(new Paths(getFilesDir()), true);
                return;
            }

            Paths paths = new Paths(getFilesDir());
            if (!paths.mkdirs()) {
                throw new IllegalStateException("не создаётся раскладка каталогов в " + getFilesDir());
            }

            RuntimeInstaller installer = new RuntimeInstaller(this, paths);
            publish(bus, RuntimeBus.State.PREPARING, UiText.get(this, "rt.envCheck", installer.abi()));
            if (!installer.payloadPresent()) {
                fail(bus, "В сборке нет рантайма для " + installer.abi() + ".\n"
                        + "Соберите payload: python tools\\fetch_runtime.py и установите APK с --with-runtime.\n"
                        + "Для отладки UI можно указать внешний сервер:\n"
                        + "adb shell am start -n com.spz.octomobile/.MainActivity -e server http://10.0.2.2:4199 -e pass <пароль>");
                return;
            }

            publish(bus, RuntimeBus.State.PREPARING, UiText.get(this, "rt.installing", installer.abi()));
            String installError = installer.ensure();
            if (installError != null) {
                fail(bus, installError);
                return;
            }

            publish(bus, RuntimeBus.State.PREPARING, UiText.get(this, "rt.shellCheck"));
            File shell = GuestShell.write(paths);
            GuestShell.SelfTest selfTest = GuestShell.selfTest(paths, shell, SHELL_SELFTEST_TIMEOUT_MS);
            if (!selfTest.ok) {
                // Не фатально: сервер живёт вне proot. Но инструмент shell у агента не заработает —
                // поэтому пишем в лог и показываем в статусе.
                Log.w(TAG, "proot не прошёл round-trip: " + selfTest.output);
            }

            publish(bus, RuntimeBus.State.STARTING, UiText.get(this, "rt.starting"));
            SessionStore sessions = new SessionStore(paths);
            String password = sessions.password();
            // После force-stop дочерний opencode остаётся жив и держит порт: адрес менялся
            // на каждом старте. Убиваем своих осиротевших ТОЛЬКО если наш предыдущий
            // сервер точно не жив: пересоздание Activity попадает сюда уже после проверки
            // в onStartCommand, но страхуемся, чтобы не убить работающий сервер.
            if (server == null || !server.isRunning()) {
                int orphans = ProcessUtil.killMatching("/com.spz.octomobile/");
                if (orphans > 0) {
                    Log.i(TAG, "осиротевших серверов убито: " + orphans);
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
            } else {
                Log.i(TAG, "живой сервер уже запущен, осиротевших не трогаю");
            }
            server = new ServerProcess(paths, new ServerProcess.LogListener() {
                @Override
                public void onLog(String line) {
                    // поток лога уже пишется в файл; здесь только точка расширения
                }
            });
            // Порт прошлого запуска: стабильный адрес сервера важен для веб-UI,
            // который хранит сервер по ключу-URL. Занят — выделится новый.
            server.setPreferredPort(prefs().getInt(AppConfig.PREF_LAST_PORT, 0));
            Log.i(TAG, "stable port: pref=" + server.preferredPort());
            String info = server.start(password, shell.getAbsolutePath());
            if (info == null && appliedThisRun) {
                // Этап 6: после обновления сервер не поднялся — откат и одна повторная попытка.
                Log.w(TAG, "update: сервер не поднялся после обновления, откатываю");
                com.spz.octomobile.runtime.AppUpdater.rollback(paths);
                appliedThisRun = false;
                Log.i(TAG, "update: повторная попытка старта после отката");
                server = new ServerProcess(paths, new ServerProcess.LogListener() {
                    @Override
                    public void onLog(String line) {
                    }
                });
                server.setPreferredPort(prefs().getInt(AppConfig.PREF_LAST_PORT, 0));
                info = server.start(password, shell.getAbsolutePath());
            }
            if (info == null) {
                String tail = server.logFile() == null ? "" : ProcessUtil.tail(server.logFile(), 40, 4000);
                registerFailure(bus, UiText.get(this, "rt.timeout",
                        AppConfig.READY_TIMEOUT_MS / 1000,
                        server.logFile() == null ? "-" : server.logFile().toString(),
                        tail));
                return;
            }

            int port = server.port();
            prefs().edit()
                    .putString(AppConfig.PREF_SERVER_USER, HttpProbe.user())
                    .putString(AppConfig.PREF_SERVER_PASS, password)
                    .putInt(AppConfig.PREF_LAST_PORT, port)
                    .putString(AppConfig.PREF_SERVER_BASE, "http://127.0.0.1:" + port)
                    .putInt(AppConfig.PREF_FAST_FAILURES, 0)
                    .apply();

            String url = "http://127.0.0.1:" + port + "/";
            startEventStream("http://127.0.0.1:" + port, password);
            loadServerProjects("http://127.0.0.1:" + port, password);
            bus.publish(RuntimeBus.State.READY, UiText.get(this, "rt.ready", port), url);
            runtimeUp = true;
            maybeCheckUpdates(paths, false);
            updateNotification(UiText.get(this, "rt.running"));
            Log.i(TAG, "runtime ready: " + url + (selfTest.ok ? "" : " (shell без proot)"));
        } catch (Throwable t) {
            Log.e(TAG, "bootstrap failed", t);
            fail(bus, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            runtimeUp = runtimeUp && server != null && server.isRunning();
            bootstrapping = false;
            CountDownLatch l = bootstrapDone;
            if (l != null) {
                l.countDown();
            }
        }
    }

    /**
     * Этап 6: фоновая проверка обновлений (раз в 24 часа; из intent — всегда).
     * Только скачивает и готовит .staged — применение происходит при следующем старте.
     */
    private void maybeCheckUpdates(final Paths paths, final boolean fromIntent) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String url = prefs().getString(AppConfig.PREF_UPDATE_URL, "");
                    if (url == null || url.isEmpty()) {
                        url = AppConfig.UPDATE_MANIFEST_URL;
                    }
                    if (url == null || url.isEmpty()) {
                        return;
                    }
                    long now = System.currentTimeMillis();
                    long checkedAt = prefs().getInt(AppConfig.PREF_UPDATE_CHECKED_AT, 0) * 1000L;
                    if (!fromIntent && checkedAt > 0 && now - checkedAt < 24L * 60 * 60 * 1000) {
                        Log.i(TAG, "update: проверка выполнялась менее 24 ч назад, пропускаю");
                        return;
                    }
                    com.spz.octomobile.runtime.AppUpdater.Manifest m = com.spz.octomobile.runtime.AppUpdater.fetch(url);
                    prefs().edit()
                            .putInt(AppConfig.PREF_UPDATE_CHECKED_AT,
                                    (int) (System.currentTimeMillis() / 1000L))
                            .apply();
                    if (m == null) {
                        Log.w(TAG, "update: манифест не получен, проверка прервана");
                        return;
                    }
                    String applied = com.spz.octomobile.runtime.AppUpdater.appliedVersion(paths);
                    if (m.version != null && m.version.equals(applied)) {
                        Log.i(TAG, "update: версия " + m.version + " уже применена");
                        return;
                    }
                    boolean ok = com.spz.octomobile.runtime.AppUpdater.stage(paths, m, null);
                    if (ok) {
                        Log.i(TAG, "update: готово к применению при следующем запуске (version "
                                + m.version + ")");
                    } else {
                        Log.w(TAG, "update: подготовка обновления не удалась");
                    }
                } catch (Throwable t2) {
                    Log.w(TAG, "update: проверка обновлений упала: " + t2);
                }
            }
        }, "ocm-update-check");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Забирает список проектов сервера и кладёт его в prefs: {@code MainActivity}
     * подставит эти проекты в localStorage веб-интерфейса до его инициализации.
     *
     * <p>Список проектов opencode хранит на клиенте, поэтому без этой подстановки
     * на новом устройстве (или на другом сервере — у него свой origin и свой
     * localStorage) меню проектов пустое, хотя сервер проекты знает.
     */
    private void loadServerProjects(String baseUrl, String password) {
        try {
            java.util.List<String> empty = new java.util.ArrayList<String>();
            String json = HttpProbe.projectsWithSessions(stripSlash(baseUrl), password, empty);
            if (json == null || !json.trim().startsWith("[")) {
                Log.w(TAG, "проекты: сервер не отдал список");
                return;
            }
            prefs().edit()
                    .putString(AppConfig.PREF_SERVER_PROJECTS, json)
                    .putString(AppConfig.PREF_SERVER_PROJECTS_EMPTY,
                            new org.json.JSONArray(empty).toString())
                    .apply();
            Log.i(TAG, "проекты: список сохранён, " + json.length() + " байт, без сессий "
                    + empty.size());
        } catch (Throwable t) {
            Log.w(TAG, "проекты: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    /** Запускает подписку на события сервера (SSE) — уведомления о запросах разрешения. */
    private void startEventStream(String baseUrl, String password) {
        EventStream old = events;
        if (old != null) {
            old.stop();
            events = null;
        }
        if (baseUrl == null || baseUrl.isEmpty()) {
            return;
        }
        events = new EventStream(baseUrl, HttpProbe.user(), password);
        events.start(new EventStream.Listener() {
            @Override
            public void onEvent(String type, String dataJson) {
                if ("permission.asked".equals(type)) {
                    String id = com.spz.octomobile.runtime.Json.str(dataJson, "id");
                    String sid = com.spz.octomobile.runtime.Json.str(dataJson, "sessionID");
                    String action = com.spz.octomobile.runtime.Json.str(dataJson, "action");
                    String msg = com.spz.octomobile.runtime.Json.str(dataJson, "message");
                    Notify.permission(RuntimeService.this, id, sid, action, msg);
                } else if ("permission.replied".equals(type)) {
                    // сервер отдаёт requestID (у некоторых версий — id); снимаем по любому из них
                    String rid = com.spz.octomobile.runtime.Json.str(dataJson, "requestID");
                    if (rid == null || rid.isEmpty()) {
                        rid = com.spz.octomobile.runtime.Json.str(dataJson, "id");
                    }
                    Notify.cancelPermission(RuntimeService.this, rid);
                } else {
                    Log.d(TAG, "event: " + type);
                }
            }

            @Override
            public void onConnected(boolean connected) {
                if (!connected) {
                    Log.d(TAG, "event stream потерян, будет переподключение");
                }
            }
        });
    }

    /** Порт из dev-URL (например http://10.0.2.2:4199) или 0. */
    private static int devPort(String url) {
        try {
            return new java.net.URL(url).getPort();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Убирает завершающий слэш, чтобы базовый URL склеивался с путями API. */
    private static String stripSlash(String url) {
        if (url == null) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private void publish(RuntimeBus bus, RuntimeBus.State state, String message) {
        bus.publish(state, message, null);
        updateNotification(message);
    }

    private void fail(RuntimeBus bus, String message) {
        bus.publish(RuntimeBus.State.FAILED, message, null);
        updateNotification(UiText.get(this, "rt.error", firstLine(message)));
    }

    /** Учитывает быстрые падения и на третьем подряд включает переустановку окружения. */
    private void registerFailure(RuntimeBus bus, String message) {
        int failures = prefs().getInt(AppConfig.PREF_FAST_FAILURES, 0) + 1;
        prefs().edit().putInt(AppConfig.PREF_FAST_FAILURES, failures).apply();
        if (failures >= MAX_FAST_FAILURES) {
            try {
                Paths paths = new Paths(getFilesDir());
                File marker = paths.marker("payload-" + new RuntimeInstaller(this, paths).abi() + ".json");
                marker.delete();
                prefs().edit().putInt(AppConfig.PREF_FAST_FAILURES, 0).apply();
                message += "\n\nСделано " + failures + " неудачных запусков подряд: "
                        + "маркер установки сброшен, при следующем старте окружение распакуется заново.";
            } catch (Throwable t) {
                Log.w(TAG, "самолечение не удалось: " + t);
            }
        }
        fail(bus, message);
    }

    private static String firstLine(String text) {
        if (text == null) {
            return "";
        }
        int nl = text.indexOf('\n');
        return nl < 0 ? text : text.substring(0, nl);
    }

    private void updateNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("ocm", MODE_PRIVATE);
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        // Важность канала после создания меняет только пользователь, приложению
        // это запрещено. Если канал остался от старой версии с более высокой
        // важностью, уведомление «Запуск сервера…» всплывает поверх экрана и
        // разворачивается — удаляем и создаём заново уже тихим.
        NotificationChannel old = nm.getNotificationChannel(CHANNEL_ID);
        if (old != null && old.getImportance() > NotificationManager.IMPORTANCE_LOW) {
            Log.i(TAG, "канал " + CHANNEL_ID + ": важность " + old.getImportance() + " -> LOW, пересоздаю");
            nm.deleteNotificationChannel(CHANNEL_ID);
        }
        if (nm.getNotificationChannel(CHANNEL_ID_LEGACY) != null) {
            Log.i(TAG, "канал " + CHANNEL_ID_LEGACY + " больше не используется, удаляю");
            nm.deleteNotificationChannel(CHANNEL_ID_LEGACY);
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, UiText.get(this, "ch.runtime.title"), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(UiText.get(this, "ch.runtime.desc"));
        // Постоянное уведомление о работе сервера — только строка в шторке:
        // без звука, вибрации и всплывания поверх приложения.
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Кнопка «Закрыть»: останавливает сервер и выгружает приложение из памяти.
        // Обработчик — PermissionReceiver (тот же приёмник, что и у кнопок разрешений).
        Intent quit = new Intent(this, PermissionReceiver.class)
                .setAction(Notify.ACTION_QUIT)
                .setData(android.net.Uri.parse("ocm://quit"));
        PendingIntent quitPi = PendingIntent.getBroadcast(this, 0, quit,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("OC to Mobile")
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_stat_oc)
                .setOngoing(true)
                .setContentIntent(pi)
                // Обновления текста (подготовка → запуск → готов) не должны
                // привлекать внимание повторно: только тихая замена строки.
                .setOnlyAlertOnce(true);
        if (Build.VERSION.SDK_INT >= 26) {
            // Даже если у канала осталась высокая важность, звук и вибрацию
            // конкретного уведомления это отключает (setSilent есть только
            // в NotificationCompat, здесь — через defaults/sound/vibrate).
            b.setDefaults(0);
            b.setSound(null);
            b.setVibrate(null);
        } else {
            b.setPriority(Notification.PRIORITY_LOW);
            b.setDefaults(0);
        }
        // Своя иконка приложения: framework-ресурс в Action на новых версиях
        // SystemUI может не отрисоваться, и кнопка пропадёт из шторки.
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_close),
                UiText.get(this, "rt.quit"), quitPi).build());
        return b.build();
    }

    @Override
    public void onDestroy() {
        // Прерываем worker: без этого bootstrap может продолжаться после смерти сервиса
        // (например, висеть на ожидании READY о павшего сервера).
        Thread w = worker;
        worker = null;
        if (w != null) {
            w.interrupt();
        }
        EventStream es = events;
        events = null;
        if (es != null) {
            es.stop();
        }
        if (server != null) {
            server.stop();
            server = null;
        }
        // Сброс статического состояния bootstrap'а: сервис может подняться заново
        // (restart() или системный перезапуск), и статистика не должна врать.
        runtimeUp = false;
        synchronized (RuntimeService.class) {
            bootstrapping = false;
            CountDownLatch l = bootstrapDone;
            if (l != null) {
                l.countDown();
                bootstrapDone = null;
            }
        }
        if (!restarting) {
            RuntimeBus.get().publish(RuntimeBus.State.FAILED, UiText.get(this, "rt.stopped"), null);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
