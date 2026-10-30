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
