package com.ocmobile.runtime;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

/**
 * Выбор свободного порта на loopback. Хардкод порта — источник конфликтов
 * (PLAN §6 п.4 и §9): слушаем :0, забираем выданный номер, закрываем сокет,
 * отдаём номер серверу.
 *
 * Гонка «между close и стартом сервера порт займут» теоретически возможна,
 * поэтому ServerProcess умеет повторить попытку с новым портом.
 */
public final class PortAllocator {

    private PortAllocator() {
    }

    public static int allocate() throws IOException {
        ServerSocket socket = new ServerSocket();
        try {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1);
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
