package com.spz.octomobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Уведомления о запросах разрешения от агента: канал IMPORTANCE_HIGH и три кнопки
 * (Разрешить / Всегда / Запретить) прямо в шторке. Решение уходит в PermissionReceiver.
 */
public final class Notify {

    public static final String TAG = "OCMobile";

    public static final String CHANNEL_RUNTIME = "runtime";
    public static final String CHANNEL_PERMISSIONS = "permissions";
    public static final String CHANNEL_MESSAGES = "messages";

    public static final String ACTION_DECISION = "com.spz.octomobile.DECISION";
    public static final String ACTION_CLOSED = "com.spz.octomobile.NOTIFY_CLOSED";
    public static final String EXTRA_DECISION = "decision";   // once|always|reject
    public static final String EXTRA_SESSION = "sessionID";
    public static final String EXTRA_REQUEST = "requestID";
    /** Идентификатор уведомления из JS (Web Notification API → notifyshim.js). */
    public static final String EXTRA_NOTIFY_CLICK = "notifyClick";
    public static final String EXTRA_NOTIFY_ID = "notifyID";

    private static final int MAX_DETAIL = 120;

    private Notify() {
    }

    /** Создаёт каналы уведомлений. Идемпотентно. */
    public static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(CHANNEL_PERMISSIONS,
                "Запросы разрешения", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Агент просит разрешение на действие");
        ch.enableVibration(true);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
        NotificationChannel rt = new NotificationChannel(CHANNEL_RUNTIME,
                "Рантайм", NotificationManager.IMPORTANCE_LOW);
        rt.setDescription("Состояние локального сервера opencode");
        nm.createNotificationChannel(rt);
        NotificationChannel msg = new NotificationChannel(CHANNEL_MESSAGES,
                "Ответы агента", NotificationManager.IMPORTANCE_HIGH);
        msg.setDescription("Агент завершил ответ, задал вопрос или упал с ошибкой");
        msg.enableVibration(true);
        nm.createNotificationChannel(msg);
    }

    /** Стабильный id уведомления: своё пространство, чтобы не пересечься с запросами разрешения. */
    private static int idOf(String key) {
        return 0x4D000000 ^ (key == null ? 0 : key.hashCode());
    }

    /**
     * Уведомление из веб-UI (Web Notification API, см. assets/notifyshim.js):
     * «Ответ готов», «Вопрос», «Ошибка сессии».
     */
    public static void message(Context c, String jsId, String title, String body) {
        ensureChannels(c);
        String key = jsId == null || jsId.isEmpty() ? "ocm-message" : jsId;

        Intent open = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_NOTIFY_CLICK, key);
        PendingIntent contentPi = PendingIntent.getActivity(c, idOf(key), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent closed = new Intent(c, PermissionReceiver.class)
                .setAction(ACTION_CLOSED)
                .setData(Uri.parse("ocm://notify-closed/" + key))
                .putExtra(EXTRA_NOTIFY_ID, key);
        PendingIntent deletePi = PendingIntent.getBroadcast(c, idOf(key), closed,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL_MESSAGES)
                : new Notification.Builder(c);

        String t = title == null || title.isEmpty() ? "OC to mobile" : title;
        b.setContentTitle(t)
                .setContentText(text("", body))
                .setStyle(new Notification.BigTextStyle().bigText(text("", body)))
                .setSmallIcon(R.drawable.ic_stat_logo)
                .setLargeIcon(largeIcon(c))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setPriority(Notification.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setOngoing(false)
                .setContentIntent(contentPi)
                .setDeleteIntent(deletePi);

        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(idOf(key), b.build());
            Log.i(TAG, "message notification: id=" + key + " title=" + t);
        }
    }

    /**
     * Иконка приложения для шторки: в строке состояния Android рисует только
     * белый трафарет ({@code ic_stat_logo}), а в самом уведомлении можно
     * показать настоящий логотип.
     */
    static Bitmap largeIcon(Context c) {
        try {
            return BitmapFactory.decodeResource(c.getResources(), R.mipmap.ic_launcher);
        } catch (Throwable t) {
            Log.w(TAG, "notify: иконка приложения не прочитана: " + t);
            return null;
        }
    }

    /** Снимает уведомление, закрытое из JS (Notification#close()). */
    public static void cancelMessage(Context c, String jsId) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && jsId != null && !jsId.isEmpty()) {
            nm.cancel(idOf(jsId));
        }
    }

    /**
     * Снимает все висящие уведомления канала «Ответы агента».
     * Вызывается, когда пользователь вернулся в приложение: прочитанное в UI
     * уведомление в шторке уже неактуально.
     *
     * @return сколько уведомлений снято
     */
    public static int cancelMessages(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return 0;
        }
        int count = 0;
        for (StatusBarNotification sbn : nm.getActiveNotifications()) {
            if (!c.getPackageName().equals(sbn.getPackageName())) {
                continue;
            }
            String channel = sbn.getNotification().getChannelId();
            if (!CHANNEL_MESSAGES.equals(channel)) {
                continue;
            }
            nm.cancel(sbn.getTag(), sbn.getId());
            count++;
        }
        return count;
    }

    /** Показывает уведомление о запросе разрешения с тремя кнопками решения. */
    public static void permission(Context c, String requestId, String sessionId,
                                  String action, String detail) {
        ensureChannels(c);

        PendingIntent contentPi = PendingIntent.getActivity(c, 0,
                new Intent(c, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL_PERMISSIONS)
                : new Notification.Builder(c);

        b.setContentTitle("Агент просит разрешение")
                .setContentText(text(action, detail))
                .setStyle(new Notification.BigTextStyle().bigText(text(action, detail)))
                .setSmallIcon(R.drawable.ic_stat_logo)
                .setLargeIcon(largeIcon(c))
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setPriority(Notification.PRIORITY_HIGH)
                .setAutoCancel(false)
                .setOngoing(false)
                .setContentIntent(contentPi);

        b.addAction(action(c, requestId, sessionId, "Разрешить", "once", R.drawable.ic_check));
        b.addAction(action(c, requestId, sessionId, "Всегда", "always", R.drawable.ic_done_all));
        b.addAction(action(c, requestId, sessionId, "Запретить", "reject", R.drawable.ic_close));

        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(requestId == null ? 0 : requestId.hashCode(), b.build());
            Log.i(TAG, "permission notification: id=" + requestId + " action=" + action);
        }
    }

    /** Снимает уведомление запроса разрешения. */
    public static void cancelPermission(Context c, String requestId) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && requestId != null) {
            nm.cancel(requestId.hashCode());
        }
    }

    private static Notification.Action action(Context c, String requestId, String sessionId,
                                              String label, String decision, int icon) {
        // Разный data-uri обязателен: иначе PendingIntent'ы склеятся в один.
        // Intent явный (на класс приёмника) — надёжная доставка из SystemUI.
        Intent i = new Intent(c, PermissionReceiver.class)
                .setAction(ACTION_DECISION)
                .setData(Uri.parse("ocm://decision/" + requestId + "/" + decision))
                .putExtra(EXTRA_DECISION, decision)
                .putExtra(EXTRA_SESSION, sessionId == null ? "" : sessionId)
                .putExtra(EXTRA_REQUEST, requestId);
        PendingIntent pi = PendingIntent.getBroadcast(c, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Собственная иконка приложения: framework-ресурсы в Action на API 34 SystemUI
        // может не отрисовать (действия пропадают из развёрнутого уведомления).
        android.graphics.drawable.Icon ic = android.graphics.drawable.Icon.createWithResource(c, icon);
        return new Notification.Action.Builder(ic, label, pi).build();
    }

    private static String text(String action, String detail) {
        String a = action == null ? "" : action;
        String d = detail == null ? "" : detail;
        int nl = d.indexOf('\n');
        if (nl >= 0) {
            d = d.substring(0, nl);
        }
        if (d.length() > MAX_DETAIL) {
            d = d.substring(0, MAX_DETAIL) + "…";
        }
        String body = (a.isEmpty() || d.isEmpty()) ? (a + d) : (a + ": " + d);
        return body.length() > MAX_DETAIL ? body.substring(0, MAX_DETAIL) + "…" : body;
    }
}
