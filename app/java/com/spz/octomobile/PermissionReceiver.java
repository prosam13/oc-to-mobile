package com.spz.octomobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import com.spz.octomobile.runtime.HttpProbe;
import com.spz.octomobile.runtime.Paths;
import com.spz.octomobile.runtime.SessionStore;

/**
 * Принимает решение по запросу разрешения (кнопки в уведомлении) и отвечает серверу
 * через HttpProbe.reply. Сеть в onReceive нельзя — уходим в короткий фоновый поток.
 */
public class PermissionReceiver extends BroadcastReceiver {

    private static final String TAG = "OCMobile";

    @Override
    public void onReceive(Context context, Intent intent) {
        Log.i(TAG, "permission receiver: intent=" + intent);
        if (Notify.ACTION_CLOSED.equals(intent.getAction())) {
            // Уведомление смахнули в шторке: явный intent пришёл только нам —
            // переиздаём без компонента, чтобы его поймал получатель в MainActivity
            // и сообщил веб-UI (Notification#onclose).
            String id = intent.getStringExtra(Notify.EXTRA_NOTIFY_ID);
            Intent seen = new Intent(Notify.ACTION_CLOSED)
                    .setPackage(context.getPackageName())
                    .putExtra(Notify.EXTRA_NOTIFY_ID, id);
            context.getApplicationContext().sendBroadcast(seen);
            return;
        }
        if (!Notify.ACTION_DECISION.equals(intent.getAction())) {
            Log.i(TAG, "permission receiver: не наш action: " + intent.getAction());
            return;
        }
        final Context app = context.getApplicationContext();
        final String decision = intent.getStringExtra(Notify.EXTRA_DECISION);
        final String sessionId = intent.getStringExtra(Notify.EXTRA_SESSION);
        final String requestId = intent.getStringExtra(Notify.EXTRA_REQUEST);

        SharedPreferences prefs = app.getSharedPreferences("ocm", Context.MODE_PRIVATE);
        final int port = prefs.getInt(AppConfig.PREF_LAST_PORT, 0);

        // Базовый URL активного подключения: в dev-режиме сервер может жить на внешнем
        // хосте (10.0.2.2 в эмуляторе), поэтому 127.0.0.1 — только запасной вариант.
        String storedBase = prefs.getString(AppConfig.PREF_SERVER_BASE, "");
        final String base = (storedBase != null && !storedBase.isEmpty())
                ? storedBase
                : (port > 0 ? "http://127.0.0.1:" + port : "");

        // Пароль активного подключения: RuntimeService сохраняет его и в dev-режиме,
        // и при локальном запуске сервера (PREF_SERVER_PASS). SessionStore — fallback
        // (свой сгенерированный токен, валиден только для локального сервера).
        String stored = prefs.getString(AppConfig.PREF_SERVER_PASS, "");
        final String password = (stored != null && !stored.isEmpty()) ? stored : readSessionPassword(app);

        if (base.isEmpty() || password.isEmpty()) {
            Log.w(TAG, "решение '" + decision + "' не отправлено: база="
                    + (base.isEmpty() ? "нет" : base)
                    + " пароль=" + (password.isEmpty() ? "пуст" : "есть") + "; снимаем уведомление");
            Notify.cancelPermission(app, requestId);
            return;
        }

        Notify.cancelPermission(app, requestId);
        new Thread(new Runnable() {
            @Override
            public void run() {
                int code = HttpProbe.replyUrl(base, password, sessionId, requestId, decision);
                Log.i(TAG, "permission reply: request=" + requestId + " decision=" + decision
                        + " session=" + sessionId + " -> HTTP " + code);
            }
        }, "ocm-perm-reply").start();
    }

    /** Резервный источник пароля — SessionStore (только для локального сервера). */
    private static String readSessionPassword(Context app) {
        try {
            return new SessionStore(new Paths(app.getFilesDir())).password();
        } catch (Exception e) {
            Log.w(TAG, "пароль сервера недоступен: " + e);
            return "";
        }
    }
}
