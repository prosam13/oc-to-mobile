package com.spz.octomobile;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Состояние рантайма, доступное и сервису, и активити в одном процессе.
 * Сервис публикует, UI подписывается. Никаких broadcast'ов — процесс один.
 */
public final class RuntimeBus {

    public enum State { PREPARING, STARTING, READY, FAILED }

    public interface Listener {
        void onRuntimeState(State state, String message, String url);
    }

    private static final RuntimeBus INSTANCE = new RuntimeBus();

    public static RuntimeBus get() {
        return INSTANCE;
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile State state = State.PREPARING;
    private volatile String message = "";
    private volatile String url = null;

    private RuntimeBus() {}

    public State state() {
        return state;
    }

    public String message() {
        return message;
    }

    public String url() {
        return url;
    }

    public void add(Listener listener) {
        listeners.add(listener);
        listener.onRuntimeState(state, message, url);
    }

    public void remove(Listener listener) {
        listeners.remove(listener);
    }

    public void publish(State newState, String newMessage, String newUrl) {
        state = newState;
        message = newMessage == null ? "" : newMessage;
        url = newUrl;
        for (Listener l : listeners) {
            l.onRuntimeState(state, message, url);
        }
    }
}
