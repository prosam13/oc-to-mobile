package com.spz.octomobile.runtime;

import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;

/**
 * Проба готовности сервера: GET /api/info с Basic-авторизацией.
 * Проверено на opencode 2.1.4: без пароля — 401, с юзером "opencode" и паролем
 * из OPENCODE_SERVER_PASSWORD — 200 и JSON вида
 * {"version":"2.1.4","pid":...,"urls":[...],"capabilities":{"persistentPty":true}}.
 */
public final class HttpProbe {

    private static final String TAG = "OCMobile";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int CONNECT_TIMEOUT_MS = 2000;
    private static final int READ_TIMEOUT_MS = 5000;

    private HttpProbe() {
    }

    public static String user() {
        return "opencode";
    }

    /** Base64 для заголовка Authorization (без переносов строк). */
    public static String basic(String user, String password) {
        String pair = user + ":" + (password == null ? "" : password);
        return Base64.encodeToString(pair.getBytes(UTF8), Base64.NO_WRAP);
    }

    /**
     * Ответ на запрос разрешения: POST /api/session/{sid}/permission/{rid}/reply
     * с телом {"decision":"once|always|reject"}. Возвращает HTTP-код (204 — успех, -1 — сеть).
     */
    public static int reply(int port, String password, String sessionId, String requestId,
                            String decision) {
        return replyUrl("http://127.0.0.1:" + port, password, sessionId, requestId, decision);
    }

    /**
     * То же, но с явным базовым URL: в режиме отладки сервер живёт не на 127.0.0.1,
     * а на внешнем хосте (например {@code http://10.0.2.2:4300}).
     */
    public static int replyUrl(String baseUrl, String password, String sessionId, String requestId,
                               String decision) {
        HttpURLConnection c = null;
        try {
            String base = baseUrl.endsWith("/")
                    ? baseUrl.substring(0, baseUrl.length() - 1)
                    : baseUrl;
            URL url = new URL(base + "/api/session/"
                    + encode(sessionId) + "/permission/" + encode(requestId) + "/reply");
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Accept", "application/json");
            if (password != null && !password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + basic(user(), password));
            }
            String body = "{\"decision\":\"" + decision + "\"}";
            c.getOutputStream().write(body.getBytes(UTF8));
            c.getOutputStream().flush();
            return c.getResponseCode();
        } catch (IOException e) {
            Log.w(TAG, "permission reply: " + e);
            return -1;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static String encode(String s) {
        try {
            return java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    /**
     * Одна попытка. Возвращает тело ответа при 200, иначе null.
     */
    public static String info(int port, String password) {
        HttpURLConnection c = null;
        try {
            URL url = new URL("http://127.0.0.1:" + port + "/api/info");
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            c.setRequestProperty("Accept", "application/json");
            if (password != null && !password.isEmpty()) {
                String token = Base64.encodeToString((user() + ":" + password).getBytes(UTF8),
                        Base64.NO_WRAP);
                c.setRequestProperty("Authorization", "Basic " + token);
            }
            int code = c.getResponseCode();
            if (code == 200) {
                return read(c.getInputStream());
            }
            Log.d(TAG, "/api/info -> HTTP " + code);
            return null;
        } catch (IOException e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /**
     * Создаёт одноразовый код сопряжения для входа веб-UI opencode 2.6.7.
     * POST /api/pair с Basic-авторизацией; ответ {"code":"...","expires_in":300}.
     */
    public static String pairCode(String baseUrl, String password) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(stripSlash(baseUrl) + "/api/pair");
            c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            c.setRequestProperty("Accept", "application/json");
            if (password != null && !password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + basic(user(), password));
            }
            int code = c.getResponseCode();
            if (code == 200) {
                String body = read(c.getInputStream());
                return com.spz.octomobile.runtime.Json.str(body, "code");
            }
            Log.d(TAG, "/api/pair -> HTTP " + code);
            return null;
        } catch (IOException e) {
            Log.d(TAG, "/api/pair: " + e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /**
     * Произвольный GET с Basic-авторизацией. Возвращает тело при 200, иначе null.
     * Используется для получения статики UI (чанки локали) перед её доработкой.
     */
    public static String get(String url, String password) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            if (password != null && !password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + basic(user(), password));
            }
            int code = c.getResponseCode();
            if (code == 200) {
                return read(c.getInputStream());
            }
            Log.d(TAG, "GET " + url + " -> HTTP " + code);
            return null;
        } catch (IOException e) {
            Log.w(TAG, "GET " + url + ": " + e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /**
     * Байтовый аналог {@link #get(String, String)}: произвольный GET с
     * Basic-авторизацией, тело при 200 возвращается сырыми байтами (без
     * декодирования в строку), иначе null. Нужен для app_bg.wasm (29 МБ).
     */
    public static byte[] getBytes(String url, String password) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            if (password != null && !password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + basic(user(), password));
            }
            int code = c.getResponseCode();
            if (code == 200) {
                return readBytes(c.getInputStream());
            }
            Log.d(TAG, "GET " + url + " -> HTTP " + code);
            return null;
        } catch (IOException e) {
            Log.w(TAG, "GET " + url + ": " + e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** Читает поток в byte[] чанками; при ошибке чтения — null. */
    private static byte[] readBytes(InputStream in) {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return buf.toByteArray();
        } catch (IOException e) {
            return null;
        } finally {
            SessionStore.close(in);
        }
    }

    /** Таймауты длиннее обычных: сканирование каталога бывает медленным (сеть, SAF). */
    private static final int SCAN_CONNECT_TIMEOUT_MS = 4000;
    private static final int SCAN_READ_TIMEOUT_MS = 15000;

    /**
     * Проверяет, что сервер видит каталог: {@code GET /api/fs/list} с
     * {@code location[directory]=path}. Параметры передаются в square-bracket
     * виде — так их сериализует сам клиент opencode.
     */
    public static boolean canReadFolder(String baseUrl, String password, String path) {
        return getWithTimeout(baseUrl + "/api/fs/list?path=.&location%5Bdirectory%5D=" + encode(path),
                password, SCAN_CONNECT_TIMEOUT_MS, SCAN_READ_TIMEOUT_MS) != null;
    }

    /**
     * Регистрирует каталог как проект на сервере и возвращает его id.
     *
     * <p>Побочный эффект {@code GET /api/location} — запись каталога в реестр
     * проектов; в ответе приходит {@code project.id}. Именно этот вызов делает
     * клиент opencode, когда пользователь выбирает папку проекта.
     */
    public static String locationProjectId(String baseUrl, String password, String path) {
        String json = getWithTimeout(baseUrl + "/api/location?location%5Bdirectory%5D=" + encode(path),
                password, SCAN_CONNECT_TIMEOUT_MS, SCAN_READ_TIMEOUT_MS);
        if (json == null) {
            return null;
        }
        String id = com.spz.octomobile.runtime.Json.str(
                com.spz.octomobile.runtime.Json.obj(json, "project"), "id");
        if (id != null && !id.isEmpty()) {
            return id;
        }
        // Запасной разбор: {"project":{"id":"..."}} без общей утилиты JSON.
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"project\"\\s*:\\s*\\{[^}]*\"id\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private static String getWithTimeout(String url, String password, int connectMs, int readMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setUseCaches(false);
            if (password != null && !password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + basic(user(), password));
            }
            int code = c.getResponseCode();
            if (code == 200) {
                return read(c.getInputStream());
            }
            Log.d(TAG, "GET " + url + " -> HTTP " + code);
            return null;
        } catch (IOException e) {
            Log.w(TAG, "GET " + url + ": " + e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /**
     * Список проектов сервера, в которых есть хотя бы одна сессия.
     *
     * <p>Зачем фильтр. Проект в opencode — это каталог, попавший в реестр сервера;
     * он регистрируется побочным эффектом любого scoped-запроса (просмотр файлов,
     * терминал, поиск), поэтому в {@code GET /api/project} лежат системные и
     * медиа-каталоги, которые пользователь проектами не считает. Если подставлять
     * их в меню, они висят там как «удалённые». Проект без сессий показывать нечего:
     * сессий нет — нет ни истории, ни работы. Проект, созданный пользователем
     * вручную, интерфейс добавляет в список сам, этот фильтр его не касается.
     *
     * <p>Предохранитель: если у сервера вообще нет проектов с сессиями (или запрос
     * не удался), возвращается исходный список — пустое меню хуже лишних строк.
     *
     * @return JSON-массив проектов либо {@code null}, если сервер не ответил
     */
    public static String projectsWithSessions(String baseUrl, String password,
                                              java.util.List<String> emptyOut) {
        String json = get(stripSlash(baseUrl) + "/api/project", password);
        if (json == null || !json.trim().startsWith("[")) {
            return null;
        }
        try {
            org.json.JSONArray all = new org.json.JSONArray(json);
            org.json.JSONArray kept = new org.json.JSONArray();
            java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
            int withoutSessions = 0;
            for (int i = 0; i < all.length(); i++) {
                org.json.JSONObject p = all.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String dir = p.optString("canonical", "");
                if (dir.isEmpty() || !seen.add(dir)) {
                    continue;
                }
                if (hasSessions(baseUrl, password, dir)) {
                    kept.put(p);
                } else {
                    withoutSessions++;
                    if (emptyOut != null) {
                        emptyOut.add(dir);
                    }
                }
            }
            Log.i(TAG, "проекты: с сессиями " + kept.length() + ", без сессий " + withoutSessions);
            if (kept.length() == 0) {
                if (emptyOut != null) {
                    emptyOut.clear();
                }
                return json;
            }
            return kept.toString();
        } catch (Exception e) {
            Log.w(TAG, "проекты: разбор /api/project: " + e);
            if (emptyOut != null) {
                emptyOut.clear();
            }
            return json;
        }
    }

    /** Есть ли у каталога хотя бы одна сессия. Сбой запроса — «есть» (не терять проект). */
    private static boolean hasSessions(String baseUrl, String password, String dir) {
        String body = get(stripSlash(baseUrl) + "/api/session?limit=1&directory=" + encode(dir),
                password);
        if (body == null) {
            return true;
        }
        int start = body.indexOf("\"data\"");
        if (start < 0) {
            return true;
        }
        int open = body.indexOf('[', start);
        int close = open < 0 ? -1 : body.indexOf(']', open);
        if (open < 0 || close < 0) {
            return true;
        }
        return body.substring(open + 1, close).trim().length() > 0;
    }

    private static String stripSlash(String s) {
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
     * GET с произвольным паролем и возвратом HTTP-кода вместе с телом.
     * Нужен экрану серверов: проверка /api/info, обмен кода pairing на пароль
     * ({@code GET /auth/connect/<code>} → {@code {"token":"…"}}).
     *
     * @return JSON-строка {@code {"status":200,"body":"…"}} либо {@code {"status":-1,"error":"…"}}
     */
    public static String probeJson(String url, String password) {
        HttpURLConnection c = null;
        String body = "";
        int code = -1;
        String error = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            if (password != null && !password.isEmpty()) {
                c.setRequestProperty("Authorization", "Basic " + basic(user(), password));
            }
            code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String raw = in == null ? "" : read(in);
            body = raw == null ? "" : raw;
            if (body.length() > 65536) {
                body = body.substring(0, 65536);
            }
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
            Log.w(TAG, "probe " + url + ": " + error);
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        StringBuilder sb = new StringBuilder("{\"status\":").append(code);
        if (error != null) {
            sb.append(",\"error\":\"").append(escape(error)).append('"');
        }
        sb.append(",\"body\":\"").append(escape(body)).append("\"}");
        return sb.toString();
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format("\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }

    /**
     * Ждёт готовности сервера. Возвращает тело /api/info или null по таймауту.
     * Прерывается, если снаружи isCancelled() == true (процесс уже умер).
     */
    public static String waitReady(int port, String password, long timeoutMs,
                                   int processAliveCheckPid, Callback callback) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int attempt = 0;
        while (System.currentTimeMillis() < deadline) {
            if (callback != null && callback.isCancelled()) {
                Log.w(TAG, "ожидание сервера прервано");
                return null;
            }
            attempt++;
            String body = info(port, password);
            if (body != null) {
                Log.i(TAG, "сервер готов с попытки " + attempt + ": " + body);
                return body;
            }
            if (processAliveCheckPid > 0 && !ProcessUtil.isAlive(processAliveCheckPid)) {
                Log.w(TAG, "процесс сервера умер во время ожидания (pid " + processAliveCheckPid + ")");
                return null;
            }
            sleep(300);
        }
        Log.w(TAG, "сервер не ответил за " + timeoutMs + " мс (" + attempt + " попыток)");
        return null;
    }

    public interface Callback {
        boolean isCancelled();
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String read(InputStream in) {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            return new String(buf.toByteArray(), UTF8);
        } catch (IOException e) {
            return null;
        } finally {
            SessionStore.close(in);
        }
    }
}
