package com.spz.octomobile.runtime;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

import android.util.Log;

/**
 * Выбор свободного порта на loopback. Хардкод порта — источник конфликтов
 * (PLAN §6 п.4 и §9): слушаем :0, забираем выданный номер, закрываем сокет,
 * отдаём номер серверу.
 *
 * Гонка «между close и стартом сервера порт займут» теоретически возможна,
 * поэтому ServerProcess умеет повторить попытку с новым портом.
 */
public final class PortAllocator {

    private static final String TAG = "PortAllocator";

    private PortAllocator() {
    }

    public static int allocate() throws IOException {
        return bind(0);
    }

    /**
     * Пробует занять конкретный порт (чтобы адрес сервера не менялся от запуска
     * к запуску: от этого зависит ключ сервера в хранилище веб-UI), при неудаче
     * отдаёт любой свободный.
     */
    public static int allocate(int preferred) throws IOException {
        if (preferred > 1024 && preferred < 65535) {
            // Прошлый сервер может умирать ещё пару секунд после force-stop,
            // поэтому не сдаёмся после первой неудачи.
            for (int i = 0; i < 15; i++) {
                try {
                    int got = bind(preferred);
                    Log.i(TAG, "preferred=" + preferred + " -> " + got + " try=" + i);
                    return got;
                } catch (IOException e) {
                    Log.w(TAG, "preferred=" + preferred + " busy try=" + i + ": " + e.getMessage());
                }
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } else {
            Log.i(TAG, "preferred=" + preferred + " ignored");
        }
        int any = bind(0);
        Log.i(TAG, "preferred=" + preferred + " -> fallback " + any);
        return any;
    }

    private static int bind(int port) throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            // SO_REUSEADDR обязателен: после остановки прошлого сервера порт остаётся
            // в TIME_WAIT, и без этой опции bind(preferred) падает с EADDRINUSE.
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
            return socket.getLocalPort();
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
                // закрытие временного сокета не критично
            }
        }
    }
}
