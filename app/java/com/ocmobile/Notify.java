package com.ocmobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

/**
 * Уведомления о запросах разрешения от агента: канал IMPORTANCE_HIGH и три кнопки
 * (Разрешить / Всегда / Запретить) прямо в шторке. Решение уходит в PermissionReceiver.
 */
public final class Notify {

    public static final String TAG = "OCMobile";

    public static final String CHANNEL_RUNTIME = "runtime";
    public static final String CHANNEL_PERMISSIONS = "permissions";

    public static final String ACTION_DECISION = "com.ocmobile.DECISION";
    public static final String EXTRA_DECISION = "decision";   // once|always|reject
    public static final String EXTRA_SESSION = "sessionID";
    public static final String EXTRA_REQUEST = "requestID";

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
                .setSmallIcon(android.R.drawable.stat_sys_warning)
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
        String body = a + (d.isEmpty() ? "" : ": " + d);
        return body.length() > MAX_DETAIL ? body.substring(0, MAX_DETAIL) + "…" : body;
    }
}
