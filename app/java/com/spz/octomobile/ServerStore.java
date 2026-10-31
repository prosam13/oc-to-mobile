package com.spz.octomobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Профили серверов: «на этом телефоне» (локальный рантайм) или внешний сервер opencode
 * на компьютере (адрес + пароль). Хранятся одним JSON-массивом в prefs, активный профиль — id.
 *
 * <p>Смысл: приложение работает в двух режимах — самодостаточный сервер в телефоне и клиент
 * к уже запущенному серверу. Режим выбирается профилем, а не отдельной сборкой.
 */
public final class ServerStore {

    private static final String TAG = "OCMobile";

    /** id профиля локального сервера: он один и не удаляется. */
    public static final String LOCAL_ID = "local";

    private ServerStore() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE);
    }

    /** Локальный профиль — заготовка (адрес и пароль подставляет рантайм при старте). */
    public static JSONObject localProfile(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", LOCAL_ID);
            o.put("name", ctx.getString(R.string.server_local_name));
            o.put("local", true);
            // Адрес локального рантайма здесь намеренно пустой: PREF_SERVER_BASE общий
            // и при работе с внешним сервером указывает на него (нужен PermissionReceiver),
            // поэтому показывать его как адрес телефона нельзя — в UI будет чужой хост.
            o.put("url", "");
        } catch (Exception e) {
            Log.w(TAG, "server store: локальный профиль: " + e.getMessage());
        }
        return o;
    }

    /** Список профилей. Локальный всегда первым, даже если в prefs его нет. */
    public static JSONArray list(Context ctx) {
        JSONArray stored = null;
        try {
            String raw = prefs(ctx).getString(AppConfig.PREF_SERVERS, "");
            if (raw != null && !raw.isEmpty()) stored = new JSONArray(raw);
        } catch (Exception e) {
            Log.w(TAG, "server store: чтение профилей: " + e.getMessage());
        }
        JSONArray out = new JSONArray();
        out.put(localProfile(ctx));
        if (stored != null) {
            for (int i = 0; i < stored.length(); i++) {
                JSONObject o = stored.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty() || LOCAL_ID.equals(id)) continue;
                out.put(o);
            }
        }
        return out;
    }

    /** Сериализованный список для JS (пароль не отдаём — UI передаёт его явно при connect/probe). */
    public static String listJson(Context ctx) {
        JSONArray src = list(ctx);
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; i < src.length(); i++) {
                JSONObject o = src.optJSONObject(i);
                if (o == null) continue;
                JSONObject safe = new JSONObject();
                java.util.Iterator<String> keys = o.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if ("password".equalsIgnoreCase(k)) continue; // наружу не отдаём
                    Object v = o.opt(k);
                    safe.put(k, v == null ? JSONObject.NULL : v);
                }
                out.put(safe);
            }
        } catch (org.json.JSONException e) {
            Log.w(TAG, "listJson: " + e);
            return "[]";
        }
        return out.toString();
    }

    /**
     * Сохраняет список, пришедший из JS. Локальный профиль не сохраняется (он всегда есть),
     * внешние валидируются: обязательны непустые url и id.
     *
     * @return true, если запись прошла
     */
    public static synchronized boolean save(Context ctx, String json) {
        try {
            JSONArray in = new JSONArray(json == null ? "[]" : json);
            JSONArray out = new JSONArray();
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.optJSONObject(i);
                if (o == null) continue;
                if (o.optBoolean("local", false) || LOCAL_ID.equals(o.optString("id", ""))) continue;
                String url = o.optString("url", "").trim();
                if (url.isEmpty()) continue;
                JSONObject keep = new JSONObject();
                keep.put("id", o.optString("id", idFor(url)));
                keep.put("name", o.optString("name", hostOf(url)));
                keep.put("url", url);
                keep.put("password", o.optString("password", ""));
                keep.put("local", false);
                out.put(keep);
            }
            prefs(ctx).edit().putString(AppConfig.PREF_SERVERS, out.toString()).apply();
            Log.i(TAG, "server store: сохранено профилей: " + out.length());
            return true;
        } catch (Exception e) {
            Log.w(TAG, "server store: сохранение профилей: " + e.getMessage());
            return false;
        }
    }

    /** Добавляет/обновляет один профиль и возвращает его id. */
    public static synchronized String upsert(Context ctx, String url, String password, String name) {
        String clean = stripSlash(url == null ? "" : url.trim());
        if (clean.isEmpty()) return "";
        String id = idFor(clean);
        try {
            JSONArray cur = list(ctx);
            JSONArray out = new JSONArray();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o == null) continue;
                if (o.optBoolean("local", false) || LOCAL_ID.equals(o.optString("id", ""))) continue;
                if (id.equals(o.optString("id", ""))) continue; // заменяем
                out.put(o);
            }
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("name", (name == null || name.trim().isEmpty()) ? hostOf(clean) : name.trim());
            item.put("url", clean);
            item.put("password", password == null ? "" : password);
            item.put("local", false);
            out.put(item);
            prefs(ctx).edit().putString(AppConfig.PREF_SERVERS, out.toString()).apply();
            Log.i(TAG, "server store: профиль сохранён: " + clean);
        } catch (Exception e) {
            Log.w(TAG, "server store: добавление профиля: " + e.getMessage());
        }
        return id;
    }

    /** Удаляет внешний профиль. Если он был активным — активным становится локальный. */
    public static synchronized boolean remove(Context ctx, String id) {
        if (id == null || id.isEmpty() || LOCAL_ID.equals(id)) return false;
        try {
            JSONArray cur = list(ctx);
            JSONArray out = new JSONArray();
            for (int i = 0; i < cur.length(); i++) {
                JSONObject o = cur.optJSONObject(i);
                if (o == null) continue;
                if (o.optBoolean("local", false) || LOCAL_ID.equals(o.optString("id", ""))) continue;
                if (id.equals(o.optString("id", ""))) continue;
                out.put(o);
            }
            prefs(ctx).edit().putString(AppConfig.PREF_SERVERS, out.toString()).apply();
            if (id.equals(activeId(ctx))) setActive(ctx, LOCAL_ID);
            Log.i(TAG, "server store: профиль удалён: " + id);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "server store: удаление профиля: " + e.getMessage());
            return false;
        }
    }

    /** id активного профиля (по умолчанию локальный). */
    public static String activeId(Context ctx) {
        String id = prefs(ctx).getString(AppConfig.PREF_ACTIVE_SERVER, "");
        if (id == null || id.isEmpty()) return LOCAL_ID;
        if (!LOCAL_ID.equals(id)) {
            JSONObject p = find(ctx, id);
            if (p == null) return LOCAL_ID; // профиль удалён — откатываемся на локальный
        }
        return id;
    }

    public static synchronized void setActive(Context ctx, String id) {
        String value = (id == null || id.isEmpty()) ? LOCAL_ID : id;
        prefs(ctx).edit()
                .putString(AppConfig.PREF_ACTIVE_SERVER, value)
                // Список проектов принадлежит серверу: при смене профиля старый
                // не должен попасть в интерфейс нового (пока тот не ответил).
                .remove(AppConfig.PREF_SERVER_PROJECTS)
                .remove(AppConfig.PREF_SERVER_PROJECTS_EMPTY)
                .apply();
        Log.i(TAG, "server store: активный профиль: " + value);
    }

    /** Активный профиль целиком. */
    public static JSONObject active(Context ctx) {
        String id = activeId(ctx);
        if (LOCAL_ID.equals(id)) return localProfile(ctx);
        JSONObject p = find(ctx, id);
        return p != null ? p : localProfile(ctx);
    }

    public static boolean isLocalActive(Context ctx) {
        return LOCAL_ID.equals(activeId(ctx));
    }

    /** URL активного профиля (для локального — адрес последнего успешного запуска). */
    public static String activeUrl(Context ctx) {
        return active(ctx).optString("url", "");
    }

    /** Пароль активного профиля. Для локального — из prefs рантайма. */
    public static String activePassword(Context ctx) {
        JSONObject p = active(ctx);
        if (p.optBoolean("local", false)) {
            return prefs(ctx).getString(AppConfig.PREF_SERVER_PASS, "");
        }
        return p.optString("password", "");
    }

    private static JSONObject find(Context ctx, String id) {
        JSONArray arr = list(ctx);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id", ""))) return o;
        }
        return null;
    }

    /** Стабильный id профиля: по адресу (повторное добавление того же адреса обновляет запись). */
    public static String idFor(String url) {
        String clean = stripSlash(url);
        return Integer.toHexString(clean.hashCode()) + "-" + clean.length();
    }

    public static String stripSlash(String url) {
        String s = url == null ? "" : url.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** Подпись профиля по умолчанию: host:port. */
    public static String hostOf(String url) {
        String s = url == null ? "" : url.trim();
        int i = s.indexOf("://");
        if (i >= 0) s = s.substring(i + 3);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        return s;
    }

    /**
     * Миграция со старого отладочного режима: если в prefs лежит {@code dev_server_url},
     * заводим из него профиль и делаем его активным (понятно: пользователь уже подключался).
     */
    public static void migrateLegacy(Context ctx) {
        String dev = prefs(ctx).getString(AppConfig.PREF_DEV_SERVER, "");
        if (dev == null || dev.isEmpty()) return;
        String id = upsert(ctx,
                dev,
                prefs(ctx).getString(AppConfig.PREF_SERVER_PASS, ""),
                null);
        if (!id.isEmpty()) setActive(ctx, id);
        prefs(ctx).edit().remove(AppConfig.PREF_DEV_SERVER).apply();
        Log.i(TAG, "server store: миграция отладочного сервера: " + dev);
    }
}
