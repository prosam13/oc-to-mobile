package com.spz.octomobile;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.webkit.HttpAuthHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.spz.octomobile.runtime.HttpProbe;

import org.json.JSONArray;
import org.json.JSONObject;

/** WebView-хост: грузит Bootstrap-страницу, ждёт готовности сервера и открывает UI. */
public class MainActivity extends Activity implements RuntimeBus.Listener {

    private static final String TAG = "OCMobile";

    /**
     * Экран выбора сервера. Живёт по https-адресу, который перехватывается в shouldInterceptRequest
     * и отдаётся из assets: только на secure origin работают камера и BarcodeDetector,
     * то есть QR-сканирование ссылки pairing.
     */
    private static final String SERVERS_URL = "https://ocm.local/servers.html";
    private static final String SERVERS_HOST = "ocm.local";
    /** Путь скрипта подстановки проектов (отдаётся перехватом на origin сервера). */
    private static final String SEED_PATH = "/__ocm/projects_seed.js";
    /** Путь стиля, скрывающего экран подключения веб-UI до автозаполнения. */
    private static final String GATE_CSS_PATH = "/__ocm/gate_hide.css";
    /**
     * Путь перехватчика «Добавить проект». Отдаётся в шапке главного документа,
     * поэтому работает с первого клика: evaluateJavascript из onPageFinished
     * успевает слишком поздно, и первый клик уходил в родной диалог opencode.
     */
    private static final String PICK_PATH = "/__ocm/projectpick.js";
    private static final int REQ_PICK_FOLDER = 1001;
    private static final int REQ_STORAGE_PERMISSION = 1002;
    private static final int REQ_FILE_CHOOSER = 1003;
    private static final int REQ_CAMERA = 1004;
    private static final int REQ_EXPORT_SAVE = 1005;

    private WebView web;
    private ProgressBar progress;
    private TextView status;

    private String pendingUrl = null;
    /** Пользователь выбрал сервер и ждёт его UI: грузим, как только сервис станет READY. */
    private boolean wantServer = false;
    private String autoconnectJs = null;
    private String projectPickJs = null;
    private String notifyShimJs = null;
    /** assets/topmenu.js: язычок вверху и выдвижное меню оболочки. */
    private String topMenuJs = null;
    /** assets/exportfix.js: перехват blob-экспорта сессии из веб-UI. */
    private String exportFixJs = null;
    private byte[] pendingExportBytes = null;
    private String pendingExportName = null;
    /** Идентификатор уведомления из тапа по системному уведомлению ждёт загрузки UI. */
    private String pendingNotifyClick = null;
    /** Страница UI opencode загружена — можно отдавать ей события. */
    private boolean serverPageLoaded = false;
    /** На экране сейчас выбор сервера: не уводим в UI, пока не выбрали. */
    private boolean serversScreen = false;
    /** Activity видна пользователю (onResume..onPause). */
    private boolean foreground = false;
    private android.content.BroadcastReceiver closedReceiver = null;
    /** Ждёт ответа системного выбора файла для <input type="file"> в UI. */
    private android.webkit.ValueCallback<Uri[]> fileChooserCallback = null;
    /** Нажатие «Добавить проект» ждёт разрешения на хранилище — после выдачи открываем пикер. */
    private boolean pendingPickRequest = false;
    private String pendingPickTitle = null;
    /** Запрос камеры из WebView ждёт системного разрешения CAMERA. */
    private android.webkit.PermissionRequest pendingCameraRequest = null;
    /** Последнее состояние рантайма для веб-экрана; текст по умолчанию подставит сам экран. */
    private String lastStateJson = "{\"state\":\"PREPARING\",\"message\":\"\"}";
    /** Готовые (дополненные) чанки русской локали: url -> js. */
    private final java.util.concurrent.ConcurrentHashMap<String, String> i18nCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Чанки локали, которые патчить не нужно (feature-словари с плоскими ключами). */
    private final java.util.Set<String> i18nSkip = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Пропатченные байты app_bg.wasm: url -> wasm (патчится один раз). */
    private final java.util.concurrent.ConcurrentHashMap<String, byte[]> wasmCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** URL app_bg.wasm, которые патчить не нужно/не получилось — отдаём сетью. */
    private final java.util.Set<String> wasmSkip = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Объединённый en+ru hunspell-словарь из ассетов: url -> тело .dic/.aff. */
    private final java.util.concurrent.ConcurrentHashMap<String, byte[]> spellCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Пропатченный /api/provider (пустое имя провайдера): url -> json. */
    private final java.util.concurrent.ConcurrentHashMap<String, String> providerCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** URL /api/provider, которые патчить не нужно/не получилось — отдаём сетью. */
    private final java.util.Set<String> providerSkip = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Пропатченный /api/integration (пустое имя интеграции opencode): url -> json. */
    private final java.util.concurrent.ConcurrentHashMap<String, String> integrationCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** URL /api/integration, которые патчить не нужно/не получилось — отдаём сетью. */
    private final java.util.Set<String> integrationSkip = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Шаблон assets/projects_seed.js (подстановка проектов сервера в localStorage). */
    private String projectSeedJs = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        web = findViewById(R.id.webview);
        progress = findViewById(R.id.progress);
        status = findViewById(R.id.status);

        // Пересоздание Activity (память, смена темы и т.п.) не должно терять место,
        // где был пользователь: запоминаем страницу до configureWebView().
        if (savedInstanceState != null) {
            restoreUrl = savedInstanceState.getString(STATE_LAST_URL);
            Log.i(TAG, "пересоздание Activity, последняя страница: " + restoreUrl);
        }

        configureWebView();
        handleIntent(getIntent());

        RuntimeBus.get().add(this);
        RuntimeService.start(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        // WebView сам не узнаёт о возврате в приложение: без onResume() страница
        // остаётся в document.visibilityState='hidden', SDK opencode считает поток
        // событий закрытым и не переподключается (в логах — «event stream disconnected»).
        if (web != null) {
            web.onResume();
            web.resumeTimers();
        }
        registerClosedReceiver();
        // Пользователь вернулся в приложение: висящие в шторке «Ответ готов»
        // уже прочитаны (или будут прочитаны сейчас) — снимаем их.
        int dropped = Notify.cancelMessages(this);
        if (dropped > 0) {
            Log.i(Notify.TAG, "снято уведомлений ответов при возврате: " + dropped);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        // Какую страницу показывали — чтобы после пересоздания Activity вернуться туда,
        // а не выбрасывать пользователя на экран выбора сервера.
        out.putString(STATE_LAST_URL, lastLoadedUrl != null ? lastLoadedUrl : SERVERS_URL);
    }

    @Override
    protected void onPause() {
        foreground = false;
        unregisterClosedReceiver();
        if (web != null) {
            // onPause() нужен: он переводит страницу в visibilityState='hidden', по которому
            // веб-UI решает, что уведомление уместно. А pauseTimers() — НЕЛЬЗЯ: он замораживает
            // JS-таймеры WebView, и UI, уйдя в фон, перестаёт обрабатывать поток событий сервера
            // («агент закончил» / «нужно разрешение») — уведомления просто не доходят.
            // Проверено на устройстве: со pauseTimers() setInterval в фоне даёт 1 тик за 10 с.
            web.onPause();
        }
        super.onPause();
    }

    /** Приложение на переднем плане: уведомления из UI не нужны, пользователь и так смотрит. */
    public boolean isForeground() {
        return foreground;
    }

    /** Последний URL, который мы сами грузили: getUrl() бывает null во время навигации. */
    private volatile String lastLoadedUrl;

    /** Метка времени (uptimeMillis), до которого идёт обмен pair-кода на signin-токен. */
    private volatile long pairInProgressUntilMs = 0;

    /** JS сброса web-кэшей при обновлении версии сборки (вызывается из onPageFinished). */
    private static final String BUST_JS =
            "(async()=>{try{localStorage.removeItem('rune.dev:plugins.contributions');"
            + "for(const lk of Object.keys(localStorage)){if(lk.includes('rune.launch.catalog'))localStorage.removeItem(lk);}"
            + "const ks=await caches.keys();for(const k of ks)await caches.delete(k);"
            + "const rs=await navigator.serviceWorker.getRegistrations();"
            + "for(const r of rs)await r.unregister();}catch(e){}"
            + "setTimeout(()=>location.reload(),250);})()";

    /** Ключ savedInstanceState: какую страницу показывали перед пересозданием Activity. */
    private static final String STATE_LAST_URL = "ocm.lastUrl";

    /** URL, который нужно восстановить после пересоздания Activity (null — холодный старт). */
    private String restoreUrl;

    /** Мы загрузили восстановленную страницу и ждём результата: при ошибке покажем экран серверов. */
    private boolean restoringPage;

    /** Страница, которую надо вернуть после того, как поднимется рантайм. */
    private String pendingRestore;

    /** Текущий URL WebView — для origin-гейта в WebBridge (проверка «свой ли» хост). */
    public String currentUrl() {
        WebView w = web;
        // @JavascriptInterface вызывается из потока JavaBridge: методы WebView оттуда
        // бросают RuntimeException, поэтому там отдаём lastLoadedUrl без обращения к WebView.
        if (w != null && Looper.myLooper() == Looper.getMainLooper()) {
            String u = null;
            try {
                u = w.getUrl();
            } catch (Exception e) {
                Log.w(TAG, "currentUrl: getUrl() " + e);
            }
            if (u == null || u.isEmpty()) {
                try {
                    u = w.getOriginalUrl();
                } catch (Exception e) {
                    Log.w(TAG, "currentUrl: getOriginalUrl() " + e);
                }
            }
            if (u != null && !u.isEmpty()) {
                return u;
            }
        }
        return lastLoadedUrl;
    }

    /**
     * Смахнутое уведомление: PermissionReceiver переиздаёт ACTION_CLOSED без компонента,
     * ловим здесь и сообщаем веб-UI (Notification#onclose).
     */
    private void registerClosedReceiver() {
        if (closedReceiver != null) {
            return;
        }
        closedReceiver = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(android.content.Context context, Intent intent) {
                final String id = intent.getStringExtra(Notify.EXTRA_NOTIFY_ID);
                Log.i(TAG, "notify dismissed: " + id);
                if (id == null || web == null) {
                    return;
                }
                web.evaluateJavascript(
                        "window.__ocmNotifyDismiss && window.__ocmNotifyDismiss(" + quote(id) + ")",
                        null);
            }
        };
        android.content.IntentFilter filter =
                new android.content.IntentFilter(Notify.ACTION_CLOSED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(closedReceiver, filter,
                    android.content.Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(closedReceiver, filter);
        }
    }

    private void unregisterClosedReceiver() {
        if (closedReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(closedReceiver);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "receiver уже снят: " + e);
        }
        closedReceiver = null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** Вызывается из {@link WebBridge#pickFolder()}. Результат придёт в JS через ocmOnFolderPicked(). */
    public void pickFolder(String title) {
        runOnUiThread(() -> {
            if (!hasStoragePermission()) {
                pendingPickRequest = true;
                pendingPickTitle = title;
                requestPermissions(
                        new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
                                Manifest.permission.WRITE_EXTERNAL_STORAGE},
                        REQ_STORAGE_PERMISSION);
                return;
            }
            openFolderPicker(title);
        });
    }

    private boolean hasStoragePermission() {
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** READ_EXTERNAL_STORAGE есть, а WRITE — нет (типично для Android 11+). */
    private boolean hasWritePermission() {
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Просит доступ к файлам заранее, сразу после загрузки UI локального сервера:
     * иначе первый тап по «Добавить проект» уходил на системный диалог разрешения,
     * а наш пикер открывался только со второго нажатия.
     *
     * <p>Запрашиваем только недостающее и без WRITE на Android 11+, где система
     * всё равно отвечает «отказано»: иначе диалог показывался бы каждый запуск.
     * Результат нужен только для пикера — при отказе просто пробуем ещё раз по клику.
     */
    @android.annotation.SuppressLint("NewApi")
    private void ensureStoragePermission() {
        if (hasStoragePermission() && hasWritePermission()) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            if (!hasStoragePermission()) {
                requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                        REQ_STORAGE_PERMISSION);
            }
            return;
        }
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        if (!hasStoragePermission()) {
            need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        if (!hasWritePermission()) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_STORAGE_PERMISSION);
        }
    }

    private void openFolderPicker(String title) {
        Intent intent = new Intent(this, com.spz.octomobile.ui.FolderPickerActivity.class);
        if (title != null && !title.isEmpty()) {
            intent.putExtra(com.spz.octomobile.ui.FolderPickerActivity.EXTRA_TITLE, title);
        }
        try {
            startActivityForResult(intent, REQ_PICK_FOLDER);
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "folder picker не найден", e);
            deliverPickedFolder(null, false);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            boolean ok = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            android.webkit.PermissionRequest req = pendingCameraRequest;
            pendingCameraRequest = null;
            if (req == null) return;
            if (ok) {
                Log.i(TAG, "камера: системное разрешение выдано");
                req.grant(new String[]{android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            } else {
                Log.w(TAG, "камера: системное разрешение отклонено");
                req.deny();
            }
            return;
        }
        if (requestCode != REQ_STORAGE_PERMISSION) {
            return;
        }
        // Здесь только предварительный запрос (ensureStoragePermission при загрузке UI)
        // или повторный запрос из pickFolder() — пикер открываем, только если его
        // действительно ждёт нажатие пользователя.
        boolean granted = grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            if (pendingPickRequest) {
                pendingPickRequest = false;
                openFolderPicker(pendingPickTitle);
            }
            return;
        }
        if (pendingPickRequest) {
            pendingPickRequest = false;
            Log.w(TAG, "нет разрешения на хранилище");
            deliverPickedFolder(null, false);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            deliverChosenFiles(resultCode, data);
            return;
        }
        if (requestCode == REQ_EXPORT_SAVE) {
            deliverExportSave(resultCode, data);
            return;
        }
        if (requestCode != REQ_PICK_FOLDER) {
            return;
        }
        String path = null;
        boolean canWrite = false;
        if (resultCode == RESULT_OK && data != null) {
            path = data.getStringExtra(com.spz.octomobile.ui.FolderPickerActivity.EXTRA_PICKED_PATH);
            canWrite = data.getBooleanExtra(com.spz.octomobile.ui.FolderPickerActivity.EXTRA_CAN_WRITE, false);
        }
        deliverPickedFolder(path, canWrite);
    }

    /**
     * <input type="file"> в WebView сам по себе не работает: хост обязан показать
     * системный выбор файла и вернуть результат в callback. Без этого кнопка
     * «прикрепить» в чате opencode не открывает ничего.
     */
    private boolean openFileChooser(android.webkit.ValueCallback<Uri[]> callback,
                                    WebChromeClient.FileChooserParams params) {
        if (fileChooserCallback != null) {
            fileChooserCallback.onReceiveValue(null);
        }
        fileChooserCallback = callback;

        java.util.List<String> mimes = new java.util.ArrayList<>();
        if (params != null && params.getAcceptTypes() != null) {
            for (String raw : params.getAcceptTypes()) {
                if (raw == null) {
                    continue;
                }
                String t = raw.trim().toLowerCase();
                // Расширения (.png) и пустые строки в MIME-фильтр Android не годятся.
                if (t.isEmpty() || t.startsWith(".")) {
                    continue;
                }
                if (!mimes.contains(t)) {
                    mimes.add(t);
                }
            }
        }

        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(mimes.isEmpty() ? "*/*" : mimes.get(0));
        if (mimes.size() > 1) {
            intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes.toArray(new String[0]));
        }
        if (params != null && params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }

        try {
            startActivityForResult(intent, REQ_FILE_CHOOSER);
            Log.i(TAG, "file chooser: запрошен выбор файла, mime=" + mimes
                    + " multiple=" + intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
            return true;
        } catch (Exception e) {
            Log.w(TAG, "file chooser: не удалось открыть выбор файла — " + e);
            fileChooserCallback = null;
            callback.onReceiveValue(null);
            return false;
        }
    }

    private void deliverExportSave(int resultCode, Intent data) {
        byte[] bytes = pendingExportBytes;
        String name = pendingExportName;
        pendingExportBytes = null;
        pendingExportName = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null || bytes == null) {
            Log.i(TAG, "export: сохранение отменено");
            return;
        }
        final Uri uri = data.getData();
        new Thread(() -> {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new java.io.IOException("нет потока записи");
                out.write(bytes);
                Log.i(TAG, "export: сохранено " + name + " -> " + uri);
                runOnUiThread(() -> Toast.makeText(this,
                        "Экспорт сохранён: " + name, Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                Log.w(TAG, "export: не удалось записать файл", e);
                runOnUiThread(() -> Toast.makeText(this,
                        "Не удалось сохранить файл экспорта", Toast.LENGTH_SHORT).show());
            }
        }, "ocm-export-save").start();
    }

    /** Результат системного выбора файла — отдаём его в WebView (null = отмена). */
    private void deliverChosenFiles(int resultCode, Intent data) {
        android.webkit.ValueCallback<Uri[]> cb = fileChooserCallback;
        fileChooserCallback = null;
        if (cb == null) {
            return;
        }
        Uri[] uris = null;
        if (resultCode == RESULT_OK && data != null) {
            android.content.ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                uris = new Uri[clip.getItemCount()];
                for (int i = 0; i < clip.getItemCount(); i++) {
                    uris[i] = clip.getItemAt(i).getUri();
                }
            } else if (data.getData() != null) {
                uris = new Uri[]{data.getData()};
            }
        }
        Log.i(TAG, "file chooser: " + (uris == null ? "<отменено>" : "выбрано файлов: " + uris.length));
        cb.onReceiveValue(uris);
    }

    private void deliverPickedFolder(String path, boolean canWrite) {
        Log.i(TAG, "picked folder: " + (path == null ? "<отменено>" : path) + " canWrite=" + canWrite);
        if (path == null || serversScreen || web == null) {
            if (web != null) {
                web.evaluateJavascript("window.ocmOnFolderPicked && window.ocmOnFolderPicked("
                        + (path == null ? "null" : quote(path)) + "," + canWrite + ")", null);
            }
            return;
        }
        // Родной диалог opencode не эмулируем (эмуляция кликов в его внутренних
        // компонентах ненадёжна): регистрируем проект через API сервера и
        // перезагружаем интерфейс — проекты подставит projects_seed.js.
        final String target = path;
        new Thread(() -> openProject(target), "ocm-open-project").start();
    }

    /**
     * Регистрирует каталог как проект на активном сервере и открывает его.
     *
     * <p>Порядок повторяет клиент opencode: {@code file.list} (проверяет, что
     * каталог читается) → {@code location.get} (сервер заводит проект и отдаёт
     * id). Затем список проектов из {@code GET /api/project} сохраняется в prefs
     * (его подхватит {@link #seedBody()}) и WebView перезагружается — новый
     * проект появится в меню и станет активным (ключ PREF_PENDING_PROJECT).
     */
    private void openProject(final String path) {
        final String base = ServerStore.isLocalActive(this)
                ? "http://127.0.0.1:" + getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                        .getInt(AppConfig.PREF_LAST_PORT, 0)
                : ServerStore.activeUrl(this);
        final String pass = serverPassword();
        if (base == null || base.isEmpty() || pass == null || pass.isEmpty()) {
            Log.w(TAG, "open project: нет активного сервера или пароля");
            toastProjectFailed();
            return;
        }
        final String url = trimSlash(base);
        if (!HttpProbe.canReadFolder(url, pass, path)) {
            Log.w(TAG, "open project: каталог не читается сервером: " + path);
            toastProjectFailed();
            return;
        }
        final String projectId = HttpProbe.locationProjectId(url, pass, path);
        if (projectId == null) {
            Log.w(TAG, "open project: сервер не вернул проект для " + path);
            toastProjectFailed();
            return;
        }
        Log.i(TAG, "open project: " + path + " -> " + projectId);
        getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE).edit()
                .putString(AppConfig.PREF_PENDING_PROJECT, path)
                .apply();
        String json = HttpProbe.get(url + "/api/project", pass);
        if (json != null && json.trim().startsWith("[")) {
            getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE).edit()
                    .putString(AppConfig.PREF_SERVER_PROJECTS, json)
                    .apply();
        }
        runOnUiThread(() -> {
            String current = lastLoadedUrl;
            if (current == null || current.isEmpty()) {
                current = ServerStore.activeUrl(MainActivity.this);
            }
            if (current == null || current.isEmpty()) {
                Log.w(TAG, "open project: не known URL страницы, перезагрузка отменена");
                return;
            }
            loadServer(current);
        });
    }

    private void toastProjectFailed() {
        runOnUiThread(() -> android.widget.Toast.makeText(this,
                UiText.get(this, "pick.failed"), android.widget.Toast.LENGTH_LONG).show());
    }

    private void handleIntent(Intent intent) {
        String notifyClick = intent.getStringExtra(Notify.EXTRA_NOTIFY_CLICK);
        if (notifyClick != null && !notifyClick.isEmpty()) {
            pendingNotifyClick = notifyClick;
            Log.i(TAG, "notify click pending: " + notifyClick);
            deliverNotifyClick();
        }
        if (intent == null) {
            return;
        }
        if (intent.hasExtra(RuntimeService.EXTRA_SERVER) || intent.hasExtra("user")
                || intent.hasExtra("pass") || intent.hasExtra("updateUrl")
                || intent.hasExtra("rollbackUpdate")) {
            android.content.SharedPreferences.Editor e = getSharedPreferences("ocm", MODE_PRIVATE).edit();
            if (intent.hasExtra(RuntimeService.EXTRA_SERVER)) {
                String url = intent.getStringExtra(RuntimeService.EXTRA_SERVER);
                e.putString(AppConfig.PREF_DEV_SERVER, url == null ? "" : url);
            }
            if (intent.hasExtra("user")) {
                e.putString(AppConfig.PREF_SERVER_USER, intent.getStringExtra("user"));
            }
            if (intent.hasExtra("pass")) {
                e.putString(AppConfig.PREF_SERVER_PASS, intent.getStringExtra("pass"));
            }
            // Этап 6: отладочный URL манифеста обновлений; сбрасываем «проверено 24 ч»,
            // чтобы тестовый прогон проверял всегда.
            if (intent.hasExtra("updateUrl")) {
                e.putString(AppConfig.PREF_UPDATE_URL, intent.getStringExtra("updateUrl"));
                e.putInt(AppConfig.PREF_UPDATE_CHECKED_AT, 0);
            }
            if (intent.hasExtra("rollbackUpdate")) {
                e.putBoolean(AppConfig.PREF_ROLLBACK_DEBUG, true);
            }
            e.apply();
        }
        String dbg = intent.getStringExtra("debugPermission");
        if ("1".equals(dbg) || "true".equals(dbg)) {
            Notify.permission(this, "per_test", "ses_test", "bash", "rm -rf build/ && echo hello");
            // Отладка приёмника: решение из uid приложения — тот же путь, что у PendingIntent кнопки.
            String pressed = intent.getStringExtra("debugDecision");
            if (pressed != null && !pressed.isEmpty()) {
                final Intent dec = new Intent(Notify.ACTION_DECISION)
                        .setPackage(getPackageName())
                        .putExtra(Notify.EXTRA_DECISION, pressed)
                        .putExtra(Notify.EXTRA_SESSION, "ses_test")
                        .putExtra(Notify.EXTRA_REQUEST, "per_test");
                new Thread(() -> {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException ignored) {
                    }
                    sendBroadcast(dec);
                }, "ocm-debug-press").start();
            }
        }
        String url = getSharedPreferences("ocm", MODE_PRIVATE).getString(AppConfig.PREF_DEV_SERVER, "");
        if (url != null && !url.isEmpty()) {
            loadServer(url);
        }
    }

    private String serverUser() {
        String u = getSharedPreferences("ocm", MODE_PRIVATE).getString(AppConfig.PREF_SERVER_USER, null);
        return u == null || u.isEmpty() ? AppConfig.DEFAULT_SERVER_USER : u;
    }

    private String serverPassword() {
        // Пароль активного профиля: для внешнего сервера — сохранённый в профиле,
        // для локального — пароль рантайма. Раньше здесь всегда читался локальный,
        // из-за чего удалённый сервер отвечал 401 и WebView зацикливал запрос авторизации.
        String pass = ServerStore.activePassword(this);
        if (pass != null && !pass.isEmpty()) return pass;
        return getSharedPreferences("ocm", MODE_PRIVATE).getString(AppConfig.PREF_SERVER_PASS, "");
    }

    @SuppressWarnings({"SetJavaScriptEnabled", "deprecation"})
    private void configureWebView() {
        // chrome://inspect + CDP: только в отладочной сборке
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        // Вложения в чате opencode приходят из системного выбора как content:// URI.
        // При false WebView откажется их читать — файлы «не прикрепляются».
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        s.setBuiltInZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(s.getUserAgentString() + " OCtoMobile/" + AppConfig.versionName(this));

        // Запросы под управлением Service Worker (opencode отдаёт /i18n/ru.json
        // через SW-кэш) не проходят через WebViewClient.shouldInterceptRequest,
        // поэтому патч русской локали нужно перехватывать и здесь. Оригинал
        // interceptRussianChunk тянет напрямую через HttpProbe, рекурсии нет.
        try {
            android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(
                    new android.webkit.ServiceWorkerClient() {
                        @Override
                        public android.webkit.WebResourceResponse shouldInterceptRequest(
                                android.webkit.WebResourceRequest request) {
                            android.webkit.WebResourceResponse wasmResp =
                                    interceptAppWasm(request.getUrl());
                            if (wasmResp != null) {
                                return wasmResp;
                            }
                            android.webkit.WebResourceResponse provResp =
                                    interceptProviderJson(request.getUrl());
                            if (provResp != null) {
                                return provResp;
                            }
                            android.webkit.WebResourceResponse integResp =
                                    interceptIntegrationJson(request.getUrl());
                            if (integResp != null) {
                                return integResp;
                            }
                            android.webkit.WebResourceResponse spellResp =
                                    interceptSpellDict(request.getUrl());
                            return spellResp != null ? spellResp
                                    : interceptRussianChunk(request.getUrl());
                        }
                    });
        } catch (Exception e) {
            Log.w(TAG, "не удалось установить ServiceWorkerClient: " + e);
        }

        web.setBackgroundColor(0xFF0D1117);
        web.addJavascriptInterface(new WebBridge(this), "OCMobile");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setProgress(newProgress);
                progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage msg) {
                Log.i(TAG, "[console:" + msg.messageLevel() + "] " + msg.message()
                        + " @" + msg.sourceId() + ":" + msg.lineNumber());
                return false;
            }

            @Override
            public boolean onShowFileChooser(WebView view,
                                             android.webkit.ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                return openFileChooser(callback, params);
            }

            /**
             * Камера для QR-сканера на экране серверов. Без этого getUserMedia
             * в WebView возвращает NotAllowedError.
             */
            @Override
            public void onPermissionRequest(android.webkit.PermissionRequest request) {
                boolean video = false;
                for (String r : request.getResources()) {
                    if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) {
                        video = true;
                    }
                }
                if (!video) {
                    request.deny();
                    return;
                }
                // WebView отдаёт камеру только после системного разрешения приложения:
                // CAMERA — dangerous permission, спрашиваем его здесь же.
                if (checkSelfPermission(android.Manifest.permission.CAMERA)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    pendingCameraRequest = request;
                    requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA);
                    return;
                }
                Log.i(TAG, "камера: запрос разрешён для " + request.getOrigin());
                request.grant(new String[]{android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            }
        });
        // Страховка для обычных http-загрузок: blob сюда не попадает, его
        // перехватывает assets/exportfix.js и отдаёт через saveExportedFile.
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            Log.i(TAG, "download: " + url + " mime=" + mimeType + " len=" + contentLength);
            if (url == null || url.startsWith("blob:")) {
                return; // blob перехватывает exportfix.js
            }
            String filename = filenameFromDisposition(contentDisposition);
            if (filename == null && url != null) {
                try {
                    String path = Uri.parse(url).getLastPathSegment();
                    filename = path;
                } catch (Exception ignored) {}
            }
            if (filename == null || filename.isEmpty()) filename = "export.bin";
            final String fname = filename;
            new Thread(() -> {
                byte[] bytes = HttpProbe.getBytes(url, serverPassword());
                if (bytes == null) {
                    Log.w(TAG, "download: не удалось скачать " + url);
                    runOnUiThread(() -> Toast.makeText(this,
                            "Не удалось скачать файл: " + fname, Toast.LENGTH_SHORT).show());
                    return;
                }
                saveExportedFile(fname, mimeType, bytes);
            }, "ocm-download").start();
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            @SuppressWarnings("deprecation")
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                Uri uri = Uri.parse(url);
                android.webkit.WebResourceResponse local = interceptLocalAsset(uri);
                if (local != null) {
                    return local;
                }
                // Строгая перегрузка вызывается и для навигации: путь "/" у главного
                // документа — единственный такой запрос, поэтому mainFrame считаем true.
                android.webkit.WebResourceResponse doc = interceptMainDocument(uri, true);
                if (doc != null) {
                    return doc;
                }
                android.webkit.WebResourceResponse gate = interceptGateCss(uri);
                if (gate != null) {
                    return gate;
                }
                android.webkit.WebResourceResponse seed = interceptSeedScript(uri);
                if (seed != null) {
                    return seed;
                }
                android.webkit.WebResourceResponse pick = interceptPickScript(uri);
                if (pick != null) {
                    return pick;
                }
                android.webkit.WebResourceResponse wasmResp = interceptAppWasm(uri);
                if (wasmResp != null) {
                    return wasmResp;
                }
                android.webkit.WebResourceResponse provResp = interceptProviderJson(uri);
                if (provResp != null) {
                    return provResp;
                }
                android.webkit.WebResourceResponse integResp = interceptIntegrationJson(uri);
                if (integResp != null) {
                    return integResp;
                }
                android.webkit.WebResourceResponse spellResp = interceptSpellDict(uri);
                return spellResp != null ? spellResp : interceptRussianChunk(uri);
            }

            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view,
                                                                             WebResourceRequest request) {
                Uri uri = request.getUrl();
                android.webkit.WebResourceResponse local = interceptLocalAsset(uri);
                if (local != null) {
                    return local;
                }
                android.webkit.WebResourceResponse document = interceptMainDocument(uri, request.isForMainFrame());
                if (document != null) {
                    return document;
                }
                android.webkit.WebResourceResponse gate = interceptGateCss(uri);
                if (gate != null) {
                    return gate;
                }
                android.webkit.WebResourceResponse seed = interceptSeedScript(uri);
                if (seed != null) {
                    return seed;
                }
                android.webkit.WebResourceResponse pick = interceptPickScript(uri);
                if (pick != null) {
                    return pick;
                }
                android.webkit.WebResourceResponse wasmResp = interceptAppWasm(uri);
                if (wasmResp != null) {
                    return wasmResp;
                }
                android.webkit.WebResourceResponse provResp = interceptProviderJson(uri);
                if (provResp != null) {
                    return provResp;
                }
                android.webkit.WebResourceResponse integResp = interceptIntegrationJson(uri);
                if (integResp != null) {
                    return integResp;
                }
                android.webkit.WebResourceResponse spellResp = interceptSpellDict(uri);
                return spellResp != null ? spellResp : interceptRussianChunk(uri);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return openExternally(request.getUrl());
            }

            @Override
            public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler handler, String host, String realm) {
                String user = serverUser();
                String pass = serverPassword();
                Log.i(TAG, "http auth required host=" + host + " realm=" + realm + " user=" + user
                        + " passSet=" + (pass != null && !pass.isEmpty()));
                if (pass != null && !pass.isEmpty()) {
                    handler.proceed(user, pass);
                } else {
                    handler.cancel();
                    showStatus(UiText.get(MainActivity.this, "main.needPassword", host));
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null && !url.isEmpty()) {
                    lastLoadedUrl = url;
                }
                if (url != null && url.startsWith(SERVERS_URL)) {
                    serversScreen = true;
                    Log.i(TAG, "экран серверов загружен");
                    evaluateServersState();
                    return;
                }
                Log.i(TAG, "page finished: " + url);
                // Одноразово при смене версии сборки сбрасываем web-кэши: Service Worker
                // может отдать старый ru.json в обход перехвата, а contributions плагинов
                // кэшируются по hash и после обновления показывают старые строки.
                // Чистая установка (PREF отсутствует): устаревших кэшей нет — только
                // записываем версию, без сброса и reload.
                // Обмен pair-кода (/auth/connect/ -> редирект на /#pair=<code>) нельзя
                // прерывать reload-ом через 250 мс: UI не успевает обменять код на
                // signin-токен и показывает ворота сопряжения. Поэтому при активном
                // pair-обмене bust откладываем на 10 с (к тому моменту обмен завершён,
                // reload безопасен), PREF при этом сразу не пишем.
                try {
                    android.content.SharedPreferences prefs =
                            getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE);
                    int vc = AppConfig.versionCode(MainActivity.this);
                    boolean pairFlow = (url != null
                            && (url.contains("/auth/connect/") || url.contains("#pair=")))
                            || android.os.SystemClock.uptimeMillis() < pairInProgressUntilMs;
                    if (vc > 0 && !prefs.contains(AppConfig.PREF_LAST_SEEN_VC)) {
                        prefs.edit().putInt(AppConfig.PREF_LAST_SEEN_VC, vc).apply();
                    } else if (vc > 0
                            && prefs.getInt(AppConfig.PREF_LAST_SEEN_VC, 0) < vc) {
                        if (pairFlow) {
                            final int fvc = vc;
                            view.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        android.content.SharedPreferences p2 = getSharedPreferences(
                                                AppConfig.PREFS, MODE_PRIVATE);
                                        if (p2.getInt(AppConfig.PREF_LAST_SEEN_VC, 0) < fvc) {
                                            p2.edit().putInt(AppConfig.PREF_LAST_SEEN_VC, fvc).apply();
                                            Log.i(TAG, "версия сборки обновилась до " + fvc
                                                    + ": сбрасываю web-кэши (отложенный bust после pair)");
                                            view.evaluateJavascript(BUST_JS, null);
                                        }
                                    } catch (Exception e) {
                                        Log.w(TAG, "отложенный сброс web-кэшей не удался: "
                                                + e.getMessage());
                                    }
                                }
                            }, 10000);
                            Log.i(TAG, "pair-обмен идёт, bust отложен на 10 с");
                        } else {
                            prefs.edit().putInt(AppConfig.PREF_LAST_SEEN_VC, vc).apply();
                            Log.i(TAG, "версия сборки обновилась до " + vc + ": сбрасываю web-кэши");
                            view.evaluateJavascript(BUST_JS, null);
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "сброс web-кэшей при обновлении не удался: " + e.getMessage());
                }
                restoringPage = false;
                autoconnect(url);
                // Выбор папки — только для локального сервера: у удалённого пути чужие,
                // наш FolderPicker показывает файлы телефона и подставил бы неверный путь.
                if (ServerStore.isLocalActive(MainActivity.this)) {
                    injectProjectPick();
                    ensureStoragePermission();
                }
                injectNotifyShim();
                injectTopMenu();
                injectExportFix();
                serverPageLoaded = true;
                deliverNotifyClick();
                view.evaluateJavascript(
                        "(function(){try{OCMobile.log('ui loaded title='+document.title+' url='+location.href"
                                + "+' text='+(document.body?document.body.innerText.trim().length:0)"
                                + "+' nodes='+(document.body?document.body.querySelectorAll('*').length:0)"
                                + "+' sw='+(!!navigator.serviceWorker));}catch(e){OCMobile.log('probe failed '+e);}})()", null);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    showStatus(UiText.get(MainActivity.this, "main.loadError", error.getDescription()));
                    // Восстановленная страница не открылась (сервер ещё не поднялся) —
                    // показываем экран серверов, чтобы пользователь не остался с ошибкой.
                    if (restoringPage && !serversScreen) {
                        restoringPage = false;
                        Log.i(TAG, "восстановление не удалось, показываю экран серверов");
                        showServers();
                    }
                }
            }
        });

        // При холодном запуске пользователь сам решает, с чем работать: этот телефон
        // или компьютер в сети. Но если Activity просто пересоздалась (мало памяти,
        // смена темы/шрифта/языка), возвращаем ту страницу, где он был — иначе экран
        // серверов «проскальзывает» посреди работы.
        String restore = restoreUrl;
        boolean canRestore = restore != null && !restore.isEmpty()
                && !restore.startsWith(SERVERS_URL)
                && (RuntimeBus.get().state() == RuntimeBus.State.READY || !serverPassword().isEmpty());
        restoreUrl = null;
        if (canRestore) {
            if (RuntimeBus.get().state() == RuntimeBus.State.READY) {
                Log.i(TAG, "восстановление страницы: " + restore);
                serversScreen = false;
                serverPageLoaded = false;
                restoringPage = true;
                lastLoadedUrl = restore;
                web.loadUrl(restore);
                return;
            }
            // Рантайм ещё поднимается (процесс убили в фоне). Сразу грузить страницу
            // сервера бессмысленно — получим ERR_CONNECTION_REFUSED. Запоминаем адрес
            // и вернёмся на него из onRuntimeState(), когда сервер ответит READY.
            pendingRestore = restore;
            Log.i(TAG, "восстановление после старта рантайма: " + restore);
        }
        serversScreen = true;
        lastLoadedUrl = SERVERS_URL;
        web.loadUrl(SERVERS_URL);
    }

    /**
     * Отдаёт файлы экрана серверов из assets по адресу https://ocm.local/…
     * Фиктивный https-origin нужен, чтобы WebView считал страницу secure-контекстом
     * (иначе не работают камера и BarcodeDetector).
     */
    private android.webkit.WebResourceResponse interceptLocalAsset(Uri uri) {
        if (uri == null || !SERVERS_HOST.equals(uri.getHost())) {
            return null;
        }
        String path = uri.getPath();
        String name = (path == null || path.equals("/") || path.isEmpty())
                ? "servers.html"
                : path.substring(1);
        if (name.contains("..")) {
            return null;
        }
        try {
            java.io.InputStream in = getAssets().open(name);
            String mime = name.endsWith(".css") ? "text/css"
                    : name.endsWith(".js") ? "application/javascript"
                    : name.endsWith(".png") ? "image/png"
                    : "text/html";
            Log.i(TAG, "asset: " + name + " -> " + SERVERS_HOST);
            // У картинки кодировку не указываем: WebResourceResponse ждёт её только для текста.
            if (mime.startsWith("image/")) {
                return new android.webkit.WebResourceResponse(mime, null, in);
            }
            // В текстовые ассеты подставляем выбранный язык интерфейса: страница
            // стартового экрана не умеет спрашивать настройки сама до первой отрисовки.
            byte[] raw = readAll(in);
            String text = new String(raw, "UTF-8").replace("%OCM_LANG%", UiText.lang(this));
            return new android.webkit.WebResourceResponse(mime, "UTF-8",
                    new java.io.ByteArrayInputStream(text.getBytes("UTF-8")));
        } catch (Exception e) {
            Log.w(TAG, "asset не найден: " + name);
            return null;
        }
    }

    /** Читает поток целиком (нужно для подстановки языка в текстовые ассеты). */
    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    /**
     * Главный документ веб-интерфейса opencode: перед его разбором подставляем
     * в localStorage список проектов сервера (см. assets/projects_seed.js).
     *
     * <p>Список проектов в opencode клиентский, поэтому на новом устройстве и на
     * любом другом сервере (свой origin — свой localStorage) меню проектов пустое,
     * хотя сервер их знает. Пишем только до инициализации UI: позже стор уже
     * прочитан, а на pagehide он сохранит своё состояние и затрёт запись.
     */
    private android.webkit.WebResourceResponse interceptMainDocument(Uri uri, boolean mainFrame) {
        if (!mainFrame || uri == null) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !(path.equals("/") || path.equals("/index.html"))) {
            return null;
        }
        String active = ServerStore.activeUrl(this);
        if (active == null || active.isEmpty()) {
            // У локального профиля адрес подставляет рантайм при старте
            // (ServerStore.localProfile отдаёт пустой url) — берём его отсюда.
            active = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                    .getString(AppConfig.PREF_SERVER_BASE, "");
        }
        if (active == null || active.isEmpty()) {
            return null;
        }
        String target = uri.getScheme() + "://" + uri.getAuthority();
        if (!trimSlash(active).equalsIgnoreCase(trimSlash(target))) {
            return null;
        }
        String html = com.spz.octomobile.runtime.HttpProbe.get(uri.toString(), serverPassword());
        if (html == null || html.isEmpty()) {
            Log.w(TAG, "projects seed: главный документ не получен, отдаём как есть");
            return null;
        }
        // Внешние same-origin файлы, а не inline: сервер отдаёт
        // Content-Security-Policy script-src/style-src 'self', и inline-код браузер отклоняет.
        //
        // Стиль идёт первым и добавляется всегда: он скрывает экран подключения opencode
        // ещё до первой отрисовки, иначе форма «Connect to server» мелькает, пока
        // autoconnect.js заполняет поля. Снимает стиль сам autoconnect.js (успех/отказ).
        StringBuilder extra = new StringBuilder();
        extra.append("<link id=\"__ocm_gate_css\" rel=\"stylesheet\" href=\"")
                .append(GATE_CSS_PATH).append("\">");
        // Перехватчик «Добавить проект» — первым делом и всегда (в том числе у внешнего
        // сервера): он срабатывает на capture-фазе и умеет полностью подменить родной
        // диалог, поэтому не должен зависеть от инъекции по onPageFinished.
        extra.append("<script src=\"").append(PICK_PATH).append("\"></script>");
        boolean seed = seedBody() != null;
        if (seed) {
            extra.append("<script src=\"").append(SEED_PATH).append("\"></script>");
        } else {
            Log.i(TAG, "projects seed: список пуст, внедрение не нужно");
        }
        String tag = extra.toString();
        String out;
        int head = html.indexOf("<head");
        int close = head >= 0 ? html.indexOf('>', head) : -1;
        if (close > 0) {
            out = html.substring(0, close + 1) + tag + html.substring(close + 1);
        } else {
            out = tag + html;
        }
        Log.i(TAG, "внедрение в " + trimSlash(target) + ": гейт + перехват пикера"
                + (seed ? " + список проектов" : ""));
        return response("text/html", out.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Стиль, скрывающий экран подключения («Connect to server») до автозаполнения.
     *
     * <p>На первом запуске в хранилище веб-UI ещё нет сервера, поэтому opencode
     * показывает форму с адресом и паролем. Приложение знает их и подставляет само
     * ({@code assets/autoconnect.js}), но форма успевает отрисоваться и мелькнуть.
     * Стиль прячет её с первой отрисовки; снимает его автозаполнение, когда
     * подключение прошло или когда стало ясно, что автозаполнение не удалось.
     */
    private android.webkit.WebResourceResponse interceptGateCss(Uri uri) {
        if (uri == null || !GATE_CSS_PATH.equals(uri.getPath())) {
            return null;
        }
        String css = "[data-component=connect-server]{visibility:hidden!important}";
        return response("text/css", css.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Отдаёт скрипт подстановки проектов (тот же origin, что и страница: так его
     * пропускает CSP сервера).
     */
    private android.webkit.WebResourceResponse interceptSeedScript(Uri uri) {
        if (uri == null || !SEED_PATH.equals(uri.getPath())) {
            return null;
        }
        String body = seedBody();
        if (body == null) {
            return response("application/javascript", "/* список проектов пуст */"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Log.i(TAG, "projects seed: скрипт отдан (" + body.length() + " байт)");
        return response("application/javascript", body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * Отдаёт перехватчик «Добавить проект» тем же origin, что и страница: CSP сервера
     * запрещает inline-скрипты, внешний same-origin файл проходит. Скрипт подключается
     * из шапки документа, поэтому его обработчик стоит до первой отрисовки UI.
     */
    private android.webkit.WebResourceResponse interceptPickScript(Uri uri) {
        if (uri == null || !PICK_PATH.equals(uri.getPath())) {
            return null;
        }
        String js = projectPickJs();
        if (js == null) {
            return response("application/javascript", "/* нет projectpick.js */"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return response("application/javascript", js.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Читает assets/projectpick.js один раз за процесс. */
    private String projectPickJs() {
        if (projectPickJs == null) {
            try (java.io.InputStream in = getAssets().open("projectpick.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                projectPickJs = out.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "projectpick: нет ассета projectpick.js: " + e);
                return null;
            }
        }
        return projectPickJs;
    }

    /** Ответ WebView без кеширования: список проектов меняется между запусками. */
    private static android.webkit.WebResourceResponse response(String mime, byte[] body) {
        android.webkit.WebResourceResponse r = new android.webkit.WebResourceResponse(mime, "UTF-8",
                new java.io.ByteArrayInputStream(body));
        java.util.Map<String, String> headers = new java.util.HashMap<>();
        headers.put("Cache-Control", "no-store");
        r.setResponseHeaders(headers);
        return r;
    }

    /**
     * Код подстановки проектов: шаблон assets/projects_seed.js с JSON-списком
     * каталогов из ответа сервера {@code GET /api/project} (поле {@code canonical}).
     */
    private String seedBody() {
        String json = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                .getString(AppConfig.PREF_SERVER_PROJECTS, "");
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        if (projectSeedJs == null) {
            try (java.io.InputStream in = getAssets().open("projects_seed.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                projectSeedJs = out.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "projects_seed.js не прочитан: " + e);
                return null;
            }
        }
        String seed;
        try {
            org.json.JSONArray items = new org.json.JSONArray(json);
            org.json.JSONArray list = new org.json.JSONArray();
            for (int i = 0; i < items.length(); i++) {
                org.json.JSONObject p = items.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String dir = p.optString("canonical", "");
                if (dir.isEmpty()) {
                    continue;
                }
                org.json.JSONObject item = new org.json.JSONObject();
                item.put("worktree", dir);
                String id = p.optString("id", "");
                if (!id.isEmpty()) {
                    item.put("id", id);
                }
                list.put(item);
            }
            if (list.length() == 0) {
                return null;
            }
            seed = list.toString();
        } catch (Exception e) {
            Log.w(TAG, "projects seed: список проектов не разобран: " + e);
            return null;
        }
        String empty = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                .getString(AppConfig.PREF_SERVER_PROJECTS_EMPTY, "[]");
        if (empty == null || !empty.trim().startsWith("[")) {
            empty = "[]";
        }
        // Каталог, только что добавленный пользователем через системный пикер:
        // подстановка делает его активным и ставит первым в списке. Ключ
        // одноразовый — читаем и сразу очищаем.
        String pending = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                .getString(AppConfig.PREF_PENDING_PROJECT, "");
        if (pending == null) {
            pending = "";
        }
        if (!pending.isEmpty()) {
            getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE).edit()
                    .remove(AppConfig.PREF_PENDING_PROJECT).apply();
        }
        return projectSeedJs.replace("__OCM_PROJECTS__", seed)
                .replace("__OCM_EMPTY__", empty)
                .replace("__OCM_PENDING__", quote(pending));
    }

    /** Сравнение адресов серверов без учёта хвостового слэша. */
    private static String trimSlash(String s) {
        if (s == null) {
            return "";
        }
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '/') {
            end--;
        }
        return s.substring(0, end);
    }

    /**
     * Дополняет русскую локаль нашими переводами (см. I18nPatch).
     * Поддерживает старый UI 2.3.x (JS-чанки /_assets/ru-*.js) и новый
     * Rust/WASM UI 2.6+ (/i18n/ru.json). Оригинал берём с того же адреса
     * с Basic-авторизацией, поэтому чужие строки всегда актуальны.
     */
    private android.webkit.WebResourceResponse interceptRussianChunk(Uri uri) {
        if (uri == null) {
            return null;
        }
        String path = uri.getPath();
        boolean ruJson = I18nPatch.isRussianJson(path);
        boolean legacy = !ruJson && I18nPatch.isRussianChunk(path);
        if (!ruJson && !legacy) {
            return null;
        }
        String url = uri.toString();
        if (i18nSkip.contains(url)) {
            return null;
        }
        String body = i18nCache.get(url);
        if (body == null) {
            String original = HttpProbe.get(url, serverPassword());
            if (original == null) {
                Log.w(TAG, "i18n: оригинал недоступен, отдаём как есть: " + path);
                return null;
            }
            if (ruJson) {
                body = I18nPatch.applyRussianJson(original);
            } else {
                String json = I18nPatch.json(this);
                // Принудительные переопределения (MCP/LSP): работают даже если основного патча нет.
                String overrides = I18nPatch.overrides(this);
                if (json == null && overrides == null) {
                    return null;
                }
                body = I18nPatch.apply(original, json, overrides);
            }
            if (body == null) {
                // Не смогли разобрать/пропатчить ресурс — запоминаем и отдаём как есть,
                // чтобы не дёргать сервер на каждый запрос.
                i18nSkip.add(url);
                return null;
            }
            i18nCache.put(url, body);
            java.nio.charset.Charset utf8 = java.nio.charset.Charset.forName("UTF-8");
            Log.i(TAG, "i18n: патч применён к " + path + " (" + original.getBytes(utf8).length + " -> "
                    + body.getBytes(utf8).length + " байт)");
        }
        String mime = ruJson ? "application/json" : "application/javascript";
        return new android.webkit.WebResourceResponse(mime, "UTF-8",
                new java.io.ByteArrayInputStream(body.getBytes(java.nio.charset.Charset.forName("UTF-8"))));
    }

    /**
     * Патчит каталоги плагинов в app_bg.wasm (см. PluginCatalogPatch): оригинал
     * тянем с того же адреса через HttpProbe.getBytes, патчим один раз на URL
     * и кэшируем. При ошибке/пустом теле — null (отдать оригинал сетью) и skip.
     */
    private android.webkit.WebResourceResponse interceptAppWasm(Uri uri) {
        if (uri == null) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !path.endsWith("/app_bg.wasm")) {
            return null;
        }
        String url = uri.toString();
        if (wasmSkip.contains(url)) {
            return null;
        }
        byte[] body = wasmCache.get(url);
        if (body == null) {
            byte[] original = HttpProbe.getBytes(url, serverPassword());
            if (original == null || original.length == 0) {
                Log.w(TAG, "wasm: оригинал недоступен, отдаём как есть: " + path);
                wasmSkip.add(url);
                return null;
            }
            try {
                body = PluginCatalogPatch.apply(original, getApplicationContext());
            } catch (Exception e) {
                Log.w(TAG, "wasm: патч не применён: " + e);
                body = null;
            }
            if (body == null || body.length == 0) {
                wasmSkip.add(url);
                return null;
            }
            wasmCache.put(url, body);
            Log.i(TAG, "wasm: патч применён к " + path + " (" + original.length + " -> "
                    + body.length + " байт)");
        }
        return new android.webkit.WebResourceResponse("application/wasm", "UTF-8",
                new java.io.ByteArrayInputStream(body));
    }

    /**
     * Отдаёт объединённый en+ru hunspell-словарь под именем en-US. В web-сборке
     * rune-spell зарегистрирован только тег en-US, ru-тег не загрузится, а
     * десктопный путь (Windows Spell Checker / Android SpellCheckerSession)
     * в WebView wasm недоступен. Слитый словарь собран из en-US (SCOWL,
     * upstream) и ru_RU (LibreOffice, MPL-2.0) с перемаппингом ru-флагов на
     * свободные ASCII-символы; файлы лежат в assets/spell/en-US.{dic,aff}.
     * На /spell/ru-RU.* отдаём то же тело на всякий случай.
     */
    private android.webkit.WebResourceResponse interceptSpellDict(Uri uri) {
        if (uri == null) {
            return null;
        }
        String path = uri.getPath();
        if (path == null) {
            return null;
        }
        String asset = null;
        if (path.endsWith("/spell/en-US.dic") || path.endsWith("/spell/ru-RU.dic")) {
            asset = "spell/en-US.dic";
        } else if (path.endsWith("/spell/en-US.aff") || path.endsWith("/spell/ru-RU.aff")) {
            asset = "spell/en-US.aff";
        } else {
            return null;
        }
        String url = uri.toString();
        byte[] body = spellCache.get(url);
        if (body == null) {
            try (java.io.InputStream in = getAssets().open(asset)) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                body = bos.toByteArray();
            } catch (Exception e) {
                Log.w(TAG, "spell: ассет " + asset + " недоступен: " + e);
                return null;
            }
            spellCache.put(url, body);
            Log.i(TAG, "spell: словарь отдан " + path + " (" + body.length + " байт)");
        }
        return new android.webkit.WebResourceResponse("text/plain", "UTF-8",
                new java.io.ByteArrayInputStream(body));
    }

    /**
     * Убирает префикс источника из строки модели в футере opencode 2.6+: UI
     * собирает подпись модели как «{provider.name} / {model.name}», поэтому
     * в /api/provider заменяем name каждого провайдера пробелом: пустое имя
     * UI заменяет на id провайдера («opencode»), а пробел — непустое, и в
     * строке визуально остаётся только имя модели. Оригинал тянем с того же
     * адреса через HttpProbe.
     */
    private android.webkit.WebResourceResponse interceptProviderJson(Uri uri) {
        if (uri == null) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !path.endsWith("/api/provider")) {
            return null;
        }
        // Ключ кэша нормализуем декодированием: wasm ходит за провайдерами с
        // экранированным query (?location%5Bdirectory%5D=%2F...), а пикер — с
        // буквальным (?location[directory]=...). Без нормализации экранированный
        // вариант не совпадает с рабочим ключом и уходит в сеть без патча.
        String url = Uri.decode(uri.toString());
        if (providerSkip.contains(url)) {
            Log.i(TAG, "provider: пропуск по списку исключений: " + url);
            return null;
        }
        String body = providerCache.get(url);
        if (body == null) {
            String original = HttpProbe.get(url, serverPassword());
            if (original == null) {
                Log.w(TAG, "provider: оригинал недоступен, отдаём как есть: " + path);
                return null;
            }
            try {
                int changed = 0;
                JSONObject root = new JSONObject(original);
                Object data = root.opt("data");
                if (data instanceof JSONArray) {
                    JSONArray arr = (JSONArray) data;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject provider = arr.optJSONObject(i);
                        if (provider != null && provider.has("name")) {
                            provider.put("name", " ");
                            changed++;
                        }
                    }
                }
                if (changed == 0) {
                    // Пустой/неполный ответ на холодном старте (data:[] до загрузки
                    // каталога на сервере) — не повод навсегда отключать патч:
                    // следующий запрос может уже принести провайдеров.
                    Log.w(TAG, "provider: нечего патчить сейчас, ответ: "
                            + original.substring(0, Math.min(200, original.length())));
                    return null;
                }
                body = root.toString();
                providerCache.put(url, body);
                Log.i(TAG, "provider: префикс источника убран, провайдеров " + changed);
            } catch (Exception e) {
                Log.w(TAG, "provider: патч не применён: " + e);
                providerSkip.add(url);
                return null;
            }
        }
        return new android.webkit.WebResourceResponse("application/json", "UTF-8",
                new java.io.ByteArrayInputStream(body.getBytes(java.nio.charset.Charset.forName("UTF-8"))));
    }

    /**
     * Дополнение к interceptProviderJson: launch catalog собирает имя провайдера
     * join-ом с /api/integration по integrationID, и при пустом provider.name
     * берёт integration.name («OpenCode»). Зануляем name записи opencode, чтобы
     * префикс источника в строке модели футера исчез полностью. Оригинал тянем
     * с того же адреса через HttpProbe.
     */
    private android.webkit.WebResourceResponse interceptIntegrationJson(Uri uri) {
        if (uri == null) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !path.endsWith("/api/integration")) {
            return null;
        }
        // См. interceptProviderJson: нормализуем ключ кэша декодированием URL.
        String url = Uri.decode(uri.toString());
        if (integrationSkip.contains(url)) {
            Log.i(TAG, "integration: пропуск по списку исключений: " + url);
            return null;
        }
        String body = integrationCache.get(url);
        if (body == null) {
            String original = HttpProbe.get(url, serverPassword());
            if (original == null) {
                Log.w(TAG, "integration: оригинал недоступен, отдаём как есть: " + path);
                return null;
            }
            try {
                int changed = 0;
                JSONObject root = new JSONObject(original);
                Object data = root.opt("data");
                if (data instanceof JSONArray) {
                    JSONArray arr = (JSONArray) data;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item != null && "opencode".equals(item.optString("id"))
                                && item.has("name")) {
                            item.put("name", "");
                            changed++;
                        }
                    }
                }
                if (changed == 0) {
                    // См. interceptProviderJson: пустой ответ на холодном старте —
                    // не отключаем патч навсегда.
                    Log.w(TAG, "integration: нечего патчить сейчас, ответ: "
                            + original.substring(0, Math.min(200, original.length())));
                    return null;
                }
                body = root.toString();
                integrationCache.put(url, body);
                Log.i(TAG, "integration: имя источника убрано, записей " + changed);
            } catch (Exception e) {
                Log.w(TAG, "integration: патч не применён: " + e);
                integrationSkip.add(url);
                return null;
            }
        }
        return new android.webkit.WebResourceResponse("application/json", "UTF-8",
                new java.io.ByteArrayInputStream(body.getBytes(java.nio.charset.Charset.forName("UTF-8"))));
    }

    /** Возвращает true, если ссылку надо открыть вне приложения. */
    private boolean openExternally(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            return false;
        }
        if ("file".equals(scheme) || "about".equals(scheme)
                || "data".equals(scheme) || "blob".equals(scheme)
                || "javascript".equals(scheme)) {
            return false;
        }
        if (("http".equals(scheme) || "https".equals(scheme)) && isOurHost(uri)) {
            return false;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "no activity for " + uri);
        }
        return true;
    }

    /**
     * Наш ли это хост: локальный рантайм, экран серверов или активный профиль.
     * Раньше «своими» считались только 127.0.0.1/localhost/10.0.2.2, поэтому
     * при работе с сервером на компьютере любой переход внутри интерфейса
     * уводил во внешний браузер.
     */
    private boolean isOurHost(Uri uri) {
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        if ("127.0.0.1".equals(host) || "localhost".equals(host) || "10.0.2.2".equals(host)) {
            return true;
        }
        if (SERVERS_HOST.equals(host)) {
            return true;
        }
        String active = ServerStore.activeUrl(this);
        if (active == null || active.isEmpty()) {
            active = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                    .getString(AppConfig.PREF_SERVER_BASE, "");
        }
        if (active == null || active.isEmpty()) {
            return false;
        }
        String activeHost = Uri.parse(active).getHost();
        return activeHost != null && activeHost.equalsIgnoreCase(host);
    }

    private void loadServer(String url) {
        if (url == null || url.isEmpty()) {
            return;
        }
        // opencode 2.6.7 не принимает старый способ входа через форму: веб-UI
        // авторизуется одноразовой pairing-ссылкой /auth/connect/<code>
        // (сервер выпускает код по POST /api/pair с Basic-паролем). Код
        // запрашиваем в фоне, затем открываем ссылку — UI сам погасит её
        // и сохранит сессионный токен. Для старого сервера /api/pair вернёт
        // ошибку/404, и мы просто грузим url как раньше.
        Uri parsed = Uri.parse(url);
        String path = parsed.getPath();
        boolean authConnect = path != null && path.startsWith("/auth/connect/");
        final String pass = serverPassword();
        if (!authConnect && pass != null && !pass.isEmpty()) {
            final String base = activeBaseUrl();
            if (base != null && !base.isEmpty()) {
                new Thread(() -> {
                    final String pair = HttpProbe.pairCode(base, pass);
                    runOnUiThread(() -> {
                        if (pair != null && !pair.isEmpty()) {
                            Log.i(TAG, "pair: код получен, открываю auth/connect");
                            loadServerPage(trimSlash(base) + "/auth/connect/" + pair);
                        } else {
                            loadServerPage(url);
                        }
                    });
                }, "ocm-pair").start();
                return;
            }
        }
        loadServerPage(url);
    }

    private void loadServerPage(String url) {
        if (url == null || url.isEmpty()) {
            return;
        }
        serversScreen = false;
        serverPageLoaded = false;
        lastLoadedUrl = url;
        if (url.contains("/auth/connect/")) {
            pairInProgressUntilMs = android.os.SystemClock.uptimeMillis() + 30000;
        }
        web.loadUrl(url);
    }

    /** Базовый URL активного сервера для /api/pair (локальный рантайм или внешний профиль). */
    private String activeBaseUrl() {
        if (ServerStore.isLocalActive(this)) {
            int port = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                    .getInt(AppConfig.PREF_LAST_PORT, 0);
            return port > 0 ? "http://127.0.0.1:" + port : "";
        }
        String url = ServerStore.activeUrl(this);
        return url == null ? "" : url;
    }

    /**
     * Пересобирает последний статус на текущем языке интерфейса. Нужен после смены
     * языка: сервер уже отдал строку по-старому, а экран показывает её как есть.
     */
    public void republishStatus() {
        RuntimeBus bus = RuntimeBus.get();
        RuntimeBus.State state = bus.state();
        if (state == RuntimeBus.State.READY) {
            if (ServerStore.isLocalActive(this)) {
                int port = getSharedPreferences(AppConfig.PREFS, MODE_PRIVATE)
                        .getInt(AppConfig.PREF_LAST_PORT, 0);
                bus.publish(state, UiText.get(this, "rt.ready", port), bus.url());
            } else {
                bus.publish(state, UiText.get(this, "rt.external", ServerStore.activeUrl(this)), bus.url());
            }
        } else if (state == RuntimeBus.State.PREPARING) {
            bus.publish(state, UiText.get(this, "rt.preparing"), bus.url());
        } else if (state == RuntimeBus.State.STARTING) {
            bus.publish(state, UiText.get(this, "rt.connecting"), bus.url());
        }
    }

    /** Пользователь нажал «Перезапустить»: перезапускаем сервис целиком. */
    public void startRuntimeRestart() {
        RuntimeBus.get().publish(RuntimeBus.State.STARTING, UiText.get(this, "rt.restart"), null);
        wantServer = false;
        serversScreen = true;
        showServers();
        RuntimeService.restart(this);
    }

    /** Экран выбора сервера: локальный рантайм или компьютер в сети. */
    public void showServers() {
        serversScreen = true;
        serverPageLoaded = false;
        Log.i(TAG, "экран серверов");
        lastLoadedUrl = SERVERS_URL;
        web.loadUrl(SERVERS_URL);
    }

    /**
     * Профиль сервера сменился. Промежуточных экранов нет: остаёмся на экране выбора
     * сервера (он показывает статус), а как только сервис станет READY, грузим UI.
     * Порядок важен: сервис при подключении к внешнему серверу забирает список
     * проектов, и UI должен грузиться уже после этого.
     */
    public void restartForActiveServer() {
        boolean local = ServerStore.isLocalActive(this);
        String url = local ? "" : ServerStore.activeUrl(this);
        Log.i(TAG, "переключение сервера: " + (local ? "локальный" : url));
        wantServer = true;
        serverPageLoaded = false;
        pendingUrl = null;
        RuntimeBus.get().publish(RuntimeBus.State.STARTING, UiText.get(this, "rt.connecting"), null);
        if (!serversScreen) {
            serversScreen = true;
            lastLoadedUrl = SERVERS_URL;
            web.loadUrl(SERVERS_URL);
        } else {
            evaluateServersState();
        }
        RuntimeService.restart(this);
    }

    private void showStatus(String text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private void hideStatus() {
        status.setVisibility(View.GONE);
    }

    @Override
    public void onRuntimeState(RuntimeBus.State state, String message, String url) {
        final String json = "{\"state\":\"" + state.name() + "\",\"message\":" + quote(message) + "}";
        lastStateJson = json;
        runOnUiThread(() -> {
            switch (state) {
                case READY:
                    progress.setVisibility(View.GONE);
                    // Строку состояния не показываем: UI opencode сам сообщает о готовности.
                    hideStatus();
                    if (wantServer) {
                        // Пользователь выбрал сервер — сразу открываем его UI,
                        // никаких промежуточных экранов.
                        wantServer = false;
                        loadServer(url);
                    } else if (pendingRestore != null) {
                        // Activity пересоздалась, когда рантайм ещё поднимался: возвращаем
                        // пользователя на ту страницу, где он был, а не на экран серверов.
                        String back = pendingRestore;
                        pendingRestore = null;
                        Log.i(TAG, "восстановление страницы после READY: " + back);
                        loadServer(back);
                    } else if (serversScreen) {
                        evaluateServersState();
                    }
                    break;
                case FAILED:
                    progress.setVisibility(View.GONE);
                    showStatus(message);
                    if (serversScreen) {
                        evaluateServersState();
                    }
                    break;
                default:
                    progress.setVisibility(View.VISIBLE);
                    showStatus(message);
                    if (serversScreen) {
                        evaluateServersState();
                    }
                    break;
            }
        });
    }

    /** Экран серверов получает состояние рантайма: подготовка, готовность, ошибка. */
    private void evaluateServersState() {
        String js = "window.ocmServersState && window.ocmServersState(" + lastStateJson + ");";
        web.evaluateJavascript(js, null);
    }

    /**
     * Программно подключает веб-UI к встроенному серверу.
     *
     * Первый запуск UI показывает экран «Connect to server»: запись сервера с
     * паролем ещё не сохранена, health-запрос /api/info уходит без Authorization
     * и получает 401. Адрес и пароль у приложения есть, поэтому заполняем экран
     * из JS (см. assets/autoconnect.js). После успешной проверки UI сам сохраняет
     * запись сервера, и при следующих запусках гейт не появляется.
     */
    private void autoconnect(String pageUrl) {
        final String password = serverPassword();
        if (password == null || password.isEmpty()) {
            return;
        }
        if (autoconnectJs == null) {
            try (java.io.InputStream in = getAssets().open("autoconnect.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                autoconnectJs = out.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "autoconnect: нет ассета autoconnect.js: " + e);
                return;
            }
        }
        String base = pageUrl == null ? "" : pageUrl;
        int hash = base.indexOf('#');
        if (hash >= 0) {
            base = base.substring(0, hash);
        }
        int query = base.indexOf('?');
        if (query >= 0) {
            base = base.substring(0, query);
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        final String target = base;
        String js = "window.OCM_SEED={url:" + quote(target) + ",password:" + quote(password) + "};\n"
                + autoconnectJs;
        web.evaluateJavascript(js, value -> Log.i(TAG, "autoconnect " + target + " -> " + value));
    }

    /** Подключает assets/projectpick.js: перехват «Добавить проект» и ocmPickProject(). */
    private void injectProjectPick() {
        String js = projectPickJs();
        if (js == null) {
            return;
        }
        web.evaluateJavascript(js, null);
    }

    /** Выбрать папку проекта в родном диалоге UI opencode (после нашего пикера). */
    private void projectPick(String path) {
        injectProjectPick();
        String js = "window.ocmPickProject && window.ocmPickProject(" + quote(path) + ")";
        web.evaluateJavascript(js, value -> Log.i(TAG, "projectpick " + path + " -> " + value));
    }

    /**
     * Подключает assets/notifyshim.js: реализация Web Notification API поверх
     * системных уведомлений Android (веб-UI opencode шлёт «ответ готов», «ошибка»).
     */
    private void injectNotifyShim() {
        if (notifyShimJs == null) {
            try (java.io.InputStream in = getAssets().open("notifyshim.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                notifyShimJs = out.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "notify: нет ассета notifyshim.js: " + e);
                return;
            }
        }
        web.evaluateJavascript(notifyShimJs, null);
    }

    /**
     * Подключает assets/topmenu.js: язычок вверху по центру и выдвижное меню
     * («На стартовую страницу», у внешнего сервера ещё «Обновить»).
     */
    private void injectTopMenu() {
        if (topMenuJs == null) {
            try (java.io.InputStream in = getAssets().open("topmenu.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                topMenuJs = out.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "menu: нет ассета topmenu.js: " + e);
                return;
            }
        }
        web.evaluateJavascript(topMenuJs, null);
    }

    /**
     * Подключает assets/exportfix.js: перехват blob-экспорта сессии из
     * веб-UI (в WebView blob-download теряется), байты уходят в мост.
     */
    private void injectExportFix() {
        if (exportFixJs == null) {
            try (java.io.InputStream in = getAssets().open("exportfix.js")) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                exportFixJs = out.toString("UTF-8");
            } catch (Exception e) {
                Log.w(TAG, "exportfix: нет ассета exportfix.js: " + e);
                return;
            }
        }
        web.evaluateJavascript(exportFixJs, null);
    }

    /** Экспорт сессии из UI: показываем системный диалог «создать документ» — пользователь выбирает место. */
    public void saveExportedFile(String name, String mime, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            Log.w(TAG, "export: пустой файл от UI");
            return;
        }
        pendingExportBytes = bytes;
        pendingExportName = (name == null || name.isEmpty()) ? "session-export.md" : name;
        runOnUiThread(() -> {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(mime == null || mime.isEmpty() ? "text/markdown" : mime);
            intent.putExtra(Intent.EXTRA_TITLE, pendingExportName);
            try {
                startActivityForResult(intent, REQ_EXPORT_SAVE);
                Log.i(TAG, "export: диалог сохранения, файл " + pendingExportName + " (" + bytes.length + " байт)");
            } catch (Exception e) {
                pendingExportBytes = null;
                Log.w(TAG, "export: не удалось открыть диалог сохранения", e);
                Toast.makeText(this, "Не удалось сохранить файл экспорта", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** Имя файла из Content-Disposition (filename="..." или filename=...), null если нет. */
    private String filenameFromDisposition(String disposition) {
        if (disposition == null) {
            return null;
        }
        String quoted = "\"";
        int key = disposition.toLowerCase(java.util.Locale.ROOT).indexOf("filename=");
        if (key < 0) {
            return null;
        }
        int start = key + "filename=".length();
        while (start < disposition.length() && disposition.charAt(start) == ' ') {
            start++;
        }
        if (start < disposition.length() && disposition.charAt(start) == '"') {
            int end = disposition.indexOf(quoted, start + 1);
            if (end <= start + 1) {
                return null;
            }
            return disposition.substring(start + 1, end);
        }
        int end = disposition.indexOf(';', start);
        if (end < 0) {
            end = disposition.length();
        }
        String name = disposition.substring(start, end).trim();
        return name.isEmpty() ? null : name;
    }

    /** Тап по системному уведомлению: отдаём клик в UI (переход на нужную сессию). */
    private void deliverNotifyClick() {
        if (pendingNotifyClick == null || web == null || !serverPageLoaded) {
            return;
        }
        final String id = pendingNotifyClick;
        pendingNotifyClick = null;
        web.evaluateJavascript(
                "window.__ocmNotifyClick && window.__ocmNotifyClick(" + quote(id) + ");",
                value -> Log.i(TAG, "notify click " + id + " -> " + value));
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
                case '\r': break;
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

    @Override
    public void onBackPressed() {
        if (web != null && !serversScreen && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    /**
     * Кнопка «Выйти» на стартовом экране: полностью выгружает приложение из памяти.
     *
     * Просто {@code finish()} тут не годится — сервер живёт в foreground-сервисе и
     * продолжает работать после закрытия Activity (это нужно, чтобы агент доделал
     * задачу). Поэтому сначала гасим RuntimeService (он останавливает opencode и
     * убирает постоянное уведомление), затем убираем задачу из «недавних» и
     * добиваем свой процесс: иначе WebView и статика сервиса остаются в памяти.
     */
    public void quitApp() {
        Log.i(TAG, "quit: остановка сервера и выход");
        try {
            RuntimeService.stop(this);
        } catch (Exception e) {
            Log.w(TAG, "quit: не удалось остановить сервис: " + e);
        }
        if (web != null) {
            web.loadUrl("about:blank");
        }
        finishAndRemoveTask();
        if (web != null) {
            web.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 500);
        } else {
            android.os.Process.killProcess(android.os.Process.myPid());
        }
    }

    @Override
    protected void onDestroy() {
        RuntimeBus.get().remove(this);
        if (web != null) {
            web.destroy();
        }
        super.onDestroy();
    }
}
