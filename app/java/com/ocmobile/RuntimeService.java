package com.ocmobile;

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

/**
 * Foreground-сервис, который держит рантайм: распаковку, shell, серверный процесс.
 * Этап 1: только жизненный цикл и публикация состояния. Установка/запуск — Этап 2.
 */
public class RuntimeService extends Service {

    private static final String TAG = "OCMobile";
    private static final String CHANNEL_ID = "runtime";
    private static final int NOTIFICATION_ID = 1;

    private static final String ACTION_START = "com.ocmobile.action.START";
    private static final String ACTION_STOP = "com.ocmobile.action.STOP";
    public static final String EXTRA_SERVER = "server";

    private volatile boolean bootstrapping = false;
    private Thread worker;

    public static void start(Context context) {
        Intent i = new Intent(context, RuntimeService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(i);
        } else {
            context.startService(i);
        }
    }

    public static void stop(Context context) {
        context.startService(new Intent(context, RuntimeService.class).setAction(ACTION_STOP));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOTIFICATION_ID, buildNotification("Подготовка рантайма…"));
        RuntimeBus.get().publish(RuntimeBus.State.PREPARING, "Подготовка рантайма…", null);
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
        if (!bootstrapping) {
            bootstrapping = true;
            worker = new Thread(this::bootstrap, "ocm-bootstrap");
            worker.start();
        }
        return START_STICKY;
    }

    private void bootstrap() {
        RuntimeBus bus = RuntimeBus.get();
        try {
            String dev = prefs().getString(AppConfig.PREF_DEV_SERVER, "");
            if (dev != null && !dev.isEmpty()) {
                // Отладочный режим: UI смотрим на внешний сервер (эмулятор не тянет aarch64-бинарник).
                Log.i(TAG, "dev server: " + dev);
                bus.publish(RuntimeBus.State.READY, "внешний сервер: " + dev, dev);
                return;
            }
            bus.publish(RuntimeBus.State.STARTING, "Проверка рантайма…", null);
            bus.publish(RuntimeBus.State.FAILED,
                    "Рантайм не установлен: RuntimeInstaller и ServerProcess появятся на Этапе 2. "
                            + "Для отладки задайте внешний сервер: adb shell am start -n com.ocmobile/.MainActivity "
                            + "-e server http://10.0.2.2:4096", null);
        } catch (Throwable t) {
            Log.e(TAG, "bootstrap failed", t);
            bus.publish(RuntimeBus.State.FAILED, t.getClass().getSimpleName() + ": " + t.getMessage(), null);
        } finally {
            bootstrapping = false;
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
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Рантайм", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Состояние локального сервера opencode");
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("OC Mobile")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public void onDestroy() {
        RuntimeBus.get().publish(RuntimeBus.State.FAILED, "Сервис остановлен", null);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
