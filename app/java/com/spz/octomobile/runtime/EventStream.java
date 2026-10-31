package com.spz.octomobile.runtime;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Подписка на SSE-поток сервера ({@code GET /api/event}).
 *
 * <p>Формат строк сервера 2.1.4:
 * <pre>
 * data: {"id":"evt_...","type":"permission.asked","data":{...}}
 * : heartbeat
 * </pre>
 * Строки, начинающиеся с ':', — комментарии/пульс. Поле {@code data} может быть как объектом,
 * так и JSON-строкой (двойное кодирование) — разворачиваем оба варианта.
 */
public final class EventStream {

    private static final String TAG = "OCMobile";
    private static final long RECONNECT_MIN_MS = 1_000;
    private static final long RECONNECT_MAX_MS = 15_000;

    /** Колбэки приходят из сетевого потока — UI-обновления нужно переносить в главный поток. */
    public interface Listener {
        /** @param type тип события, например {@code permission.asked}; @param dataJson объект из поля data */
        void onEvent(String type, String dataJson);

        void onConnected(boolean connected);
    }

    private final String baseUrl;
    private final String user;
    private final String password;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private Thread thread;
    private volatile HttpURLConnection connection;

    public EventStream(String baseUrl, String user, String password) {
        this.baseUrl = baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1)
                : baseUrl;
        this.user = user;
        this.password = password;
    }

    /** Идемпотентно запускает фоновый поток чтения потока событий. */
    public void start(Listener listener) {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        thread = new Thread(() -> loop(listener), "ocm-events");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running.set(false);
        HttpURLConnection c = connection;
        if (c != null) {
            try {
                c.disconnect();
            } catch (Exception ignored) {
                // соединение уже закрыто
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    private void loop(Listener listener) {
        long backoff = RECONNECT_MIN_MS;
        while (running.get()) {
            boolean delivered = false;
            try {
                delivered = read(listener);
                backoff = RECONNECT_MIN_MS;
            } catch (Exception e) {
                if (running.get()) {
                    Log.w(TAG, "event stream: " + e);
                }
            } finally {
                listener.onConnected(false);
            }
            if (!running.get()) {
                break;
            }
            // Поток завершился штатно (сервер перезапустился) — ждём и пробуем снова.
            long pause = delivered ? RECONNECT_MIN_MS : backoff;
            backoff = Math.min(backoff * 2, RECONNECT_MAX_MS);
            try {
                Thread.sleep(pause);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Log.i(TAG, "event stream остановлен");
    }

    /** Читает поток до закрытия. Возвращает true, если удалось подключиться. */
    private boolean read(Listener listener) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + "/api/event").openConnection();
        connection = c;
        c.setConnectTimeout(5_000);
        // Поток бесконечный, но сервер шлёт heartbeat-комментарии; ограничиваем чтение,
        // чтобы зависшее соединение (мёртвый TCP без FIN) не держало поток вечно.
        c.setReadTimeout(45_000);
        c.setRequestProperty("Accept", "text/event-stream");
        c.setRequestProperty("Cache-Control", "no-cache");
        c.setRequestProperty("Authorization", "Basic " + HttpProbe.basic(user, password));

        int status = c.getResponseCode();
        if (status != 200) {
            Log.w(TAG, "event stream: HTTP " + status);
            c.disconnect();
            return false;
        }
        Log.i(TAG, "event stream подключён");
        listener.onConnected(true);

        InputStream in = c.getInputStream();
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        try {
            String line;
            while (running.get() && (line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == ':') {
                    continue; // комментарий или heartbeat
                }
                if (!line.startsWith("data:")) {
                    continue; // id:/event:/retry: не используются
                }
                String payload = line.substring(5).trim();
                if (!payload.isEmpty()) {
                    dispatch(payload, listener);
                }
            }
        } finally {
            try {
                reader.close();
            } catch (Exception ignored) {
                // поток уже закрыт
            }
            c.disconnect();
            connection = null;
        }
        return true;
    }

    private void dispatch(String payload, Listener listener) {
        String type = Json.str(payload, "type");
        String data = Json.obj(payload, "data");
        if (data == null) {
            data = "{}";
        }
        if (type == null) {
            return; // безымянные служебные кадры игнорируем
        }
        try {
            listener.onEvent(type, data);
        } catch (Exception e) {
            Log.w(TAG, "event handler " + type + " упал", e);
        }
    }
}
