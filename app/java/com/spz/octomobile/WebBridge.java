package com.spz.octomobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.webkit.JavascriptInterface;

/** Мост JS ↔ Java. Все методы вызываются из UI-потока WebView, поэтому тяжёлое — в сервис. */
public class WebBridge {

    private static final String TAG = "OCMobile";

    private final Activity activity;

    /** Хост экрана выбора серверов — страница отдаётся самим приложением (см. MainActivity.SERVERS_URL). */
    private static final String SERVERS_HOST = "ocm.local";

    /**
     * Последний хост, прошедший проверку. Нужен на время перехода между страницами,
     * когда WebView.getUrl() ещё/уже возвращает null: старые таймеры страницы не должны
     * получать отказ, но и чужой хост сюда не попадёт.
     */
    private static volatile String lastTrustedHost = null;

    public WebBridge(Activity activity) {
        this.activity = activity;
    }

    /** Текущий URL WebView: через актуальный аксессор MainActivity либо напрямую. */
    private String currentUrl() {
        try {
            if (activity instanceof MainActivity) {
                return ((MainActivity) activity).currentUrl();
            }
        } catch (Exception ignored) {
            // ниже вернём null
        }
        return null;
    }

    /**
     * Origin-гейт: JS-мост доступен только «своим» страницам (та же логика, что
     * в MainActivity.isOurHost): локальный рантайм (127.0.0.1/localhost/10.0.2.2),
     * экран выбора серверов (ocm.local) или активный внешний сервер.
     * Чужая страница (произвольный сайт в WebView, перенаправление и т.п.) не может
     * ни писать профили серверов, ни читать данные рантайма.
     */
    private boolean trusted() {
        String url = currentUrl();
        if (url == null) {
            String last = lastTrustedHost;
            if (last != null) {
                return true;
            }
            Log.w(TAG, "JS-мост: URL недоступен, вызов запрещён");
            return false;
        }
        String host;
        try {
            host = Uri.parse(url).getHost();
        } catch (Exception e) {
            Log.w(TAG, "JS-мост: не разобран URL " + url + ": " + e);
            return false;
        }
        if (host == null) {
            Log.w(TAG, "JS-мост: у страницы нет хоста (" + url + "), вызов запрещён");
            return false;
        }
        if ("127.0.0.1".equals(host) || "localhost".equals(host) || "10.0.2.2".equals(host)) {
            lastTrustedHost = host;
            return true;
        }
        if (SERVERS_HOST.equalsIgnoreCase(host)) {
            lastTrustedHost = host;
            return true;
        }
        // Активный внешний сервер: его интерфейс тоже пользуется мостом
        // (уведомления, экран серверов, перезапуск подключения).
        Context ctx = activity.getApplicationContext();
        String active = ServerStore.activeUrl(ctx);
        if (active == null || active.isEmpty()) {
            active = activity.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE)
                    .getString(AppConfig.PREF_SERVER_BASE, "");
        }
        if (active != null && !active.isEmpty()) {
            String activeHost = Uri.parse(active).getHost();
            if (activeHost != null && activeHost.equalsIgnoreCase(host)) {
                lastTrustedHost = host;
                return true;
            }
        }
        Log.w(TAG, "JS-мост: вызов с чужого хоста '" + host + "' запрещён");
        return false;
    }

    @JavascriptInterface
    public String getVersion() {
        return trusted() ? AppConfig.versionName(activity) : "";
    }

    @JavascriptInterface
    public String getInfo() {
        if (!trusted()) return "{}";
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
        sb.append("\"runtime\":").append(runtimeSources()).append(',');
        sb.append("\"url\":\"").append(bus.url() == null ? "" : bus.url()).append("\"");
        sb.append("}");
        return sb.toString();
    }

    /**
     * Версии компонентов рантайма — блок sources из assets/runtime/<abi>/payload.json
     * (server, bootstrap, пакеты Termux). Отдаётся как JSON-объект; если payload нет
     * (сборка без рантайма) — пустой объект.
     */
    private String runtimeSources() {
        try {
            com.spz.octomobile.runtime.Paths paths = new com.spz.octomobile.runtime.Paths(activity.getFilesDir());
            String sources = com.spz.octomobile.runtime.RuntimeInstaller.readPayload(activity, new com.spz.octomobile.runtime.RuntimeInstaller(activity, paths).abi());
            return sources == null ? "{}" : sources;
        } catch (Throwable t) {
            Log.w(TAG, "runtimeSources: " + t);
            return "{}";
        }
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
        if (!trusted()) return false;
        return activity.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE)
                .getBoolean(AppConfig.PREF_ONBOARDED, false);
    }

    /** Онбординг пройден. Отдельного экрана онбординга больше нет. */
    @JavascriptInterface
    public void setOnboarded() {
        if (!trusted()) return;
        activity.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(AppConfig.PREF_ONBOARDED, true).apply();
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
        if (!trusted()) return "UNKNOWN";
        RuntimeBus bus = RuntimeBus.get();
        return bus.state().name();
    }

    @JavascriptInterface
    public void log(String message) {
        if (!trusted()) return;
        Log.i(TAG, "[web] " + message);
    }

    @JavascriptInterface
    public void restartRuntime() {
        if (!trusted()) return;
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
        if (!trusted()) return "";
        // Асинхронно: результат придёт в window.ocmOnFolderPicked(path, canWrite).
        ((MainActivity) activity).pickFolder(null);
        return "";
    }

    /** Экспорт из веб-UI: JS перехватил blob-download, байты в base64 — открыть диалог сохранения. */
    @JavascriptInterface
    public void saveExportedFile(String name, String mime, String base64) {
        if (!trusted()) return;
        byte[] bytes;
        try {
            bytes = android.util.Base64.decode(base64 == null ? "" : base64, android.util.Base64.DEFAULT);
        } catch (Exception e) {
            Log.w(TAG, "export: не удалось декодировать файл", e);
            return;
        }
        if (activity instanceof MainActivity) {
            ((MainActivity) activity).saveExportedFile(name, mime, bytes);
        }
    }

    /** Системное уведомление из веб-UI (см. assets/notifyshim.js). */
    @JavascriptInterface
    public void notifyMessage(String id, String title, String body) {
        if (!trusted()) return;
        Notify.message(activity, id, title, body);
    }

    /** Полный выход из приложения: остановить сервер и выгрузить процесс (кнопка «Выйти»). */
    @JavascriptInterface
    public void quitApp() {
        if (!trusted()) return;
        activity.runOnUiThread(() -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).quitApp();
            }
        });
    }

    /** Видно ли приложение пользователю прямо сейчас (Activity на переднем плане). */
    @JavascriptInterface
    public boolean isForeground() {
        if (!trusted()) return false;
        return ((MainActivity) activity).isForeground();
    }

    /** Notification#close() — снять уведомление. */
    @JavascriptInterface
    public void cancelMessage(String id) {
        if (!trusted()) return;
        Notify.cancelMessage(activity, id);
    }

    @JavascriptInterface
    public void setServer(String url) {
        if (!trusted()) return;
        Context ctx = activity.getApplicationContext();
        ctx.getSharedPreferences("ocm", Context.MODE_PRIVATE).edit()
                .putString(AppConfig.PREF_DEV_SERVER, url == null ? "" : url).apply();
        restartRuntime();
    }

    // ── профили серверов (экран assets/servers.html) ─────────────────────────

    /** Список профилей: {"items":[…],"active":"id"}. */
    @JavascriptInterface
    public String servers() {
        if (!trusted()) return "{\"items\":[],\"active\":\"\"}";
        Context ctx = activity.getApplicationContext();
        ServerStore.migrateLegacy(ctx);
        String active = ServerStore.activeId(ctx);
        return "{\"items\":" + ServerStore.listJson(ctx)
                + ",\"active\":" + quote(active) + "}";
    }

    /** Сохраняет внешний сервер, возвращает id профиля (пустая строка — ошибка). */
    @JavascriptInterface
    public String saveServer(String url, String password, String name) {
        if (!trusted()) return "";
        return ServerStore.upsert(activity.getApplicationContext(), url, password, name);
    }

    @JavascriptInterface
    public String removeServer(String id) {
        if (!trusted()) return "false";
        return String.valueOf(ServerStore.remove(activity.getApplicationContext(), id));
    }

    /** Делает профиль активным и перезапускает подключение. */
    @JavascriptInterface
    public String activateServer(String id) {
        if (!trusted()) return "false";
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
        if (!trusted()) return "{}";
        return com.spz.octomobile.runtime.HttpProbe.probeJson(url, password);
    }

    /** Показать экран выбора сервера (из онбординга). */
    @JavascriptInterface
    public void showServers() {
        if (!trusted()) return;
        activity.runOnUiThread(() -> {
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).showServers();
            }
        });
    }

    /**
     * Локальный ли сейчас активный профиль. Верхнее меню показывает «Обновить»
     * только внешнему серверу: у локального изменения и так приходят событиями.
     */
    @JavascriptInterface
    public boolean isLocalServer() {
        return ServerStore.isLocalActive(activity);
    }

    /**
     * На Android 13+ приложение с targetSdk 28 не получает POST_NOTIFICATIONS автоматически,
     * поэтому уведомления о запросах прав молча теряются. Проверяем и предлагаем настроить.
     */
    @JavascriptInterface
    public boolean notificationsEnabled() {
        if (!trusted()) return false;
        android.app.NotificationManager nm =
                (android.app.NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** Открывает системный экран уведомлений для нашего пакета. */
    @JavascriptInterface
    public void openNotificationSettings() {
        if (!trusted()) return;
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

    /** Текущий язык оболочки: «ru» или «en». */
    @JavascriptInterface
    public String uiLang() {
        return UiText.lang(activity);
    }

    /**
     * Пользователь выбрал язык на стартовом экране. Сохраняем выбор и обновляем
     * названия каналов уведомлений — они создаются один раз и иначе остаются
     * на прежнем языке.
     */
    @JavascriptInterface
    public void setUiLang(String lang) {
        if (!trusted()) return;
        UiText.setLang(activity, lang);
        Log.i(TAG, "язык интерфейса: " + UiText.lang(activity));
        activity.runOnUiThread(() -> {
            Notify.recreateChannels(activity);
            if (activity instanceof MainActivity) {
                ((MainActivity) activity).republishStatus();
            }
        });
    }
}
