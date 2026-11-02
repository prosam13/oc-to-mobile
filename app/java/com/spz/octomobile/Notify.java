package com.spz.octomobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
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

    /**
     * Канал постоянного уведомления о работе сервера. Идентификатор с суффиксом:
     * у старого «runtime» на устройстве пользователь поднял важность до высокой,
     * а важность канала приложение изменить не может — только создать новый.
     */
    public static final String CHANNEL_RUNTIME = "runtime2";
    public static final String CHANNEL_PERMISSIONS = "permissions";
    public static final String CHANNEL_MESSAGES = "messages";

    public static final String ACTION_DECISION = "com.spz.octomobile.DECISION";
    public static final String ACTION_CLOSED = "com.spz.octomobile.NOTIFY_CLOSED";
    /**
     * Кнопка «Закрыть» в постоянном уведомлении рантайма: гасит сервер и выгружает
     * приложение из памяти — то же, что кнопка «Выйти» на стартовом экране.
     */
    public static final String ACTION_QUIT = "com.spz.octomobile.QUIT";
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
                UiText.get(c, "ch.perm.title"), NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription(UiText.get(c, "ch.perm.desc"));
        ch.enableVibration(true);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
        NotificationChannel rt = new NotificationChannel(CHANNEL_RUNTIME,
                UiText.get(c, "ch.runtime.title"), NotificationManager.IMPORTANCE_LOW);
        rt.setDescription(UiText.get(c, "ch.runtime.desc"));
        // Постоянное уведомление о работе сервера не должно привлекать внимание:
        // ни звука, ни вибрации, ни значка-точки. Пересоздание канала с другой
        // важностью делает RuntimeService.createChannel().
        rt.setSound(null, null);
        rt.enableVibration(false);
        rt.setShowBadge(false);
        nm.createNotificationChannel(rt);
        NotificationChannel msg = new NotificationChannel(CHANNEL_MESSAGES,
                UiText.get(c, "ch.msg.title"), NotificationManager.IMPORTANCE_HIGH);
        msg.setDescription(UiText.get(c, "ch.msg.desc"));
        msg.enableVibration(true);
        nm.createNotificationChannel(msg);
    }

    /**
     * Пересоздаёт каналы после смены языка интерфейса: название и описание канала
     * задаются при создании, поэтому обновить их можно только пересозданием.
     */
    public static void recreateChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) {
            return;
        }
        nm.deleteNotificationChannel(CHANNEL_PERMISSIONS);
        nm.deleteNotificationChannel(CHANNEL_MESSAGES);
        ensureChannels(c);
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
                .setSmallIcon(R.drawable.ic_stat_oc)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setPriority(Notification.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setOngoing(false)
                .setContentIntent(contentPi)
                .setDeleteIntent(deletePi)
                // Своя группа на каждое уведомление: иначе Android сам сваливает
                // 4+ уведомления приложения в одну стопку, и разные ответы агента
                // выглядят как одно сообщение.
                .setGroup("ocm." + key);

        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(idOf(key), b.build());
            Log.i(TAG, "message notification: id=" + key + " title=" + t);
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

        b.setContentTitle(UiText.get(c, "perm.title"))
                .setContentText(text(action, detail))
                .setStyle(new Notification.BigTextStyle().bigText(text(action, detail)))
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setPriority(Notification.PRIORITY_HIGH)
                .setAutoCancel(false)
                .setOngoing(false)
                .setContentIntent(contentPi);

        b.addAction(action(c, requestId, sessionId, UiText.get(c, "perm.allow"), "once", R.drawable.ic_check));
        b.addAction(action(c, requestId, sessionId, UiText.get(c, "perm.always"), "always", R.drawable.ic_done_all));
        b.addAction(action(c, requestId, sessionId, UiText.get(c, "perm.reject"), "reject", R.drawable.ic_close));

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
