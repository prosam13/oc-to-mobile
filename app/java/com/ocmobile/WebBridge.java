package com.ocmobile;

import android.app.Activity;
import android.content.Context;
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
        return AppConfig.VERSION;
    }

    @JavascriptInterface
    public String getInfo() {
        RuntimeBus bus = RuntimeBus.get();
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"appVersion\":\"").append(AppConfig.VERSION).append("\",");
        sb.append("\"packageName\":\"").append(activity.getPackageName()).append("\",");
        sb.append("\"abi\":\"").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?").append("\",");
        sb.append("\"abiList\":\"").append(String.join(",", Build.SUPPORTED_ABIS)).append("\",");
        sb.append("\"sdk\":").append(Build.VERSION.SDK_INT).append(',');
        sb.append("\"device\":\"").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\",");
        sb.append("\"state\":\"").append(bus.state().name()).append("\",");
        sb.append("\"url\":\"").append(bus.url() == null ? "" : bus.url()).append("\"");
        sb.append("}");
        return sb.toString();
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
            RuntimeService.stop(activity);
            RuntimeService.start(activity);
        });
    }

    @JavascriptInterface
    public String pickFolder() {
        // Асинхронно: результат придёт в window.ocmOnFolderPicked(path, canWrite).
        ((MainActivity) activity).pickFolder(null);
        return "";
    }

    @JavascriptInterface
    public void setServer(String url) {
        Context ctx = activity.getApplicationContext();
        ctx.getSharedPreferences("ocm", Context.MODE_PRIVATE).edit()
                .putString(AppConfig.PREF_DEV_SERVER, url == null ? "" : url).apply();
        restartRuntime();
    }
}
