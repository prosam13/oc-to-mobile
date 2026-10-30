package com.spz.octomobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;
import android.webkit.JavascriptInterface;

/** Мост JS ↔ Java. Все методы вызываются из UI-потока WebView, поэтому тяжёлое — в сервис. */
public class WebBridge {

    private static final String TAG = "OCMobile";

    private final Activity activity;

    public WebBridge(Activity activity) {
        this.activity = activity;
    }

    @JavascriptInterface
    public String getVersion() {
        return AppConfig.versionName(activity);
    }

    @JavascriptInterface
    public String getInfo() {
        RuntimeBus bus = RuntimeBus.get();
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"appVersion\":\"").append(AppConfig.versionName(activity)).append("\",");
        sb.append("\"packageName\":\"").append(activity.getPackageName()).append("\",");
        sb.append("\"abi\":\"").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?").append("\",");
        sb.append("\"abiList\":\"").append(String.join(",", Build.SUPPORTED_ABIS)).append("\",");
        sb.append("\"sdk\":").append(Build.VERSION.SDK_INT).append(',');
        sb.append("\"device\":\"").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\",");
        sb.append("\"state\":\"").append(bus.state().name()).append("\",");
        sb.append("\"onboarded\":").append(isOnboarded()).append(',');
        sb.append("\"log\":").append(quote(logTail())).append(',');
        sb.append("\"url\":\"").append(bus.url() == null ? "" : bus.url()).append("\"");
        sb.append("}");
        return sb.toString();
    }

    /** Хвост server.log — то, что попадает в «Скопировать лог» на экране ошибки. */
    private String logTail() {
        try {
            com.spz.octomobile.runtime.Paths paths = new com.spz.octomobile.runtime.Paths(activity.getFilesDir());
            String log = com.spz.octomobile.runtime.ProcessUtil.tail(paths.logFile("server.log"), 60, 6000);
            return log == null ? "" : log;
        } catch (Throwable t) {
            Log.w(TAG, "logTail: " + t);
            return "";
        }
    }

    @JavascriptInterface
    public boolean isOnboarded() {
        return activity.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean(AppConfig.PREF_ONBOARDED, false);
    }

    /** Онбординг пройден: дальше можно грузить UI, не дожидаясь следующих показов. */
    @JavascriptInterface
    public void setOnboarded() {
        activity.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(AppConfig.PREF_ONBOARDED, true).apply();
        if (activity instanceof MainActivity) {
            ((MainActivity) activity).onOnboardingDone();
        }
    }

    private static String quote(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    @JavascriptInterface
    public String getState() {
        RuntimeBus bus = RuntimeBus.get();
        return bus.state().name();
    }

    @JavascriptInterface
    public void log(String message) {
        Log.i(TAG, "[web] " + message);
    }

    @JavascriptInterface
    public void restartRuntime() {
        activity.runOnUiThread(() -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).startRuntimeRestart();
            } else {
                RuntimeService.restart(activity);
            }
        });
    }

    @JavascriptInterface
    public String pickFolder() {
        // Асинхронно: результат придёт в window.ocmOnFolderPicked(path, canWrite).
        ((MainActivity) activity).pickFolder(null);
        return "";
    }

    /** Системное уведомление из веб-UI (см. assets/notifyshim.js). */
    @JavascriptInterface
    public void notifyMessage(String id, String title, String body) {
        Notify.message(activity, id, title, body);
    }

    /** Видно ли приложение пользователю прямо сейчас (Activity на переднем плане). */
    @JavascriptInterface
    public boolean isForeground() {
        return ((MainActivity) activity).isForeground();
    }

    /** Notification#close() — снять уведомление. */
    @JavascriptInterface
    public void cancelMessage(String id) {
        Notify.cancelMessage(activity, id);
    }

    @JavascriptInterface
    public void setServer(String url) {
        Context ctx = activity.getApplicationContext();
        ctx.getSharedPreferences("ocm", Context.MODE_PRIVATE).edit()
                .putString(AppConfig.PREF_DEV_SERVER, url == null ? "" : url).apply();
        restartRuntime();
    }

    // ── профили серверов (экран assets/servers.html) ─────────────────────────

    /** Список профилей: {"items":[…],"active":"id"}. */
    @JavascriptInterface
    public String servers() {
        Context ctx = activity.getApplicationContext();
        ServerStore.migrateLegacy(ctx);
        String active = ServerStore.activeId(ctx);
        return "{\"items\":" + ServerStore.listJson(ctx)
                + ",\"active\":" + quote(active) + "}";
    }

    /** Сохраняет внешний сервер, возвращает id профиля (пустая строка — ошибка). */
    @JavascriptInterface
    public String saveServer(String url, String password, String name) {
        return ServerStore.upsert(activity.getApplicationContext(), url, password, name);
    }

    @JavascriptInterface
    public String removeServer(String id) {
        return String.valueOf(ServerStore.remove(activity.getApplicationContext(), id));
    }

    /** Делает профиль активным и перезапускает подключение. */
    @JavascriptInterface
    public String activateServer(String id) {
        Context ctx = activity.getApplicationContext();
        ServerStore.setActive(ctx, id);
        activity.runOnUiThread(() -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).restartForActiveServer();
            } else {
                RuntimeService.restart(activity);
            }
        });
        return "true";
    }

    /** GET с явным паролем: {"status":N,"body":"…"}. Для проверки сервера и обмена pairing-кода. */
    @JavascriptInterface
    public String probeServer(String url, String password) {
        return com.spz.octomobile.runtime.HttpProbe.probeJson(url, password);
    }

    /** Показать экран выбора сервера (из онбординга). */
    @JavascriptInterface
    public void showServers() {
        activity.runOnUiThread(() -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).showServers();
            }
        });
    }

    /**
     * На Android 13+ приложение с targetSdk 28 не получает POST_NOTIFICATIONS автоматически,
     * поэтому уведомления о запросах прав молча теряются. Проверяем и предлагаем настроить.
     */
    @JavascriptInterface
    public boolean notificationsEnabled() {
        android.app.NotificationManager nm =
                (android.app.NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** Открывает системный экран уведомлений для нашего пакета. */
    @JavascriptInterface
    public void openNotificationSettings() {
        activity.runOnUiThread(() -> {
            try {
                Intent intent = new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                intent.putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
            } catch (Exception e) {
                Log.w(TAG, "не открылись настройки уведомлений: " + e);
            }
        });
    }
}
