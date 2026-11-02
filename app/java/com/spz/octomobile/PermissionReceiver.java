package com.spz.octomobile;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import com.spz.octomobile.runtime.HttpProbe;
import com.spz.octomobile.runtime.Paths;
import com.spz.octomobile.runtime.SessionStore;

/**
 * Принимает решение по запросу разрешения (кнопки в уведомлении) и отвечает серверу
 * через HttpProbe.reply. Сеть в onReceive нельзя — уходим в короткий фоновый поток.
 */
public class PermissionReceiver extends BroadcastReceiver {

    private static final String TAG = "OCMobile";

    /** Пауза перед убийством процесса: сервис должен успеть остановить opencode. */
    private static final long QUIT_DELAY_MS = 2500L;

    @Override
    public void onReceive(Context context, Intent intent) {
        Log.i(TAG, "permission receiver: intent=" + intent);
        if (Notify.ACTION_QUIT.equals(intent.getAction())) {
            quit(context);
            return;
        }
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

        // Пароль берём строго по адресату: пароль локального рантайма (PREF_SERVER_PASS /
        // SessionStore) валиден ТОЛЬКО для локального сервера. Для внешнего base — пароль
        // соответствующего профиля из ServerStore; нет профиля — не отправляем ничего.
        final String password;
        if (isLocalBase(base)) {
            String stored = prefs.getString(AppConfig.PREF_SERVER_PASS, "");
            password = (stored != null && !stored.isEmpty()) ? stored : readSessionPassword(app);
        } else {
            password = profilePasswordFor(app, base);
        }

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

    /**
     * Кнопка «Закрыть» в постоянном уведомлении: полностью выгружаем приложение из памяти —
     * то же, что кнопка «Выйти» на стартовом экране.
     *
     * <p>Просто убить процесс нельзя: opencode живёт в дочернем процессе, и если не дать
     * {@link RuntimeService} остановить его в {@code onDestroy}, сервер останется висеть
     * сиротой и будет держать порт. Поэтому порядок такой: снимаем постоянное уведомление,
     * убираем задачу из «недавних», гасим сервис (он останавливает сервер, до 1.5 с)
     * и лишь затем добиваем свой процесс.
     */
    private static void quit(Context context) {
        final Context app = context.getApplicationContext();
        Log.i(TAG, "quit из уведомления: остановка сервера и выход");
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(RuntimeService.NOTIFICATION_ID);
            }
        } catch (Throwable t) {
            Log.w(TAG, "quit: уведомление не снято: " + t);
        }
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (android.app.ActivityManager.AppTask task : am.getAppTasks()) {
                    task.finishAndRemoveTask();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "quit: задача не убрана из недавних: " + t);
        }
        try {
            RuntimeService.stop(app);
        } catch (Throwable t) {
            Log.w(TAG, "quit: не удалось остановить сервис: " + t);
        }
        // Запас на остановку сервера в RuntimeService.onDestroy (там ожидание до 1.5 с).
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                Log.i(TAG, "quit: процесс завершён");
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        }, QUIT_DELAY_MS);
    }

    /** Локальные адреса, на которые валиден пароль рантайма (PREF_SERVER_PASS / SessionStore). */
    private static boolean isLocalBase(String base) {
        String host = android.net.Uri.parse(base == null ? "" : base).getHost();
        return "127.0.0.1".equals(host) || "localhost".equals(host);
    }

    /** Пароль внешнего профиля, чей URL совпадает с base (без хвостов('/')). */
    private static String profilePasswordFor(Context app, String base) {
        try {
            JSONArray profiles = ServerStore.list(app);
            String clean = ServerStore.stripSlash(base);
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject p = profiles.optJSONObject(i);
                if (p == null || p.optBoolean("local", false)) continue;
                if (clean.equals(ServerStore.stripSlash(p.optString("url", "")))) {
                    return p.optString("password", "");
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "поиск профиля по базе: " + e);
        }
        Log.w(TAG, "для внешнего адреса нет профиля с паролем: " + ServerStore.hostOf(base));
        return "";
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
