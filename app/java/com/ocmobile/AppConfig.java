package com.ocmobile;

/** Сборная конфигурация сборки. Значения, которые меняются без пересборки, живут в prefs/state. */
public final class AppConfig {

    public static final String VERSION = "0.1.0";

    /** Пакет официального приложения opencode-android — проверяем конфликт портов/пакетов. */
    public static final String OFFICIAL_PACKAGE = "com.opencode";

    /** Таймаут ожидания готовности сервера. */
    public static final long READY_TIMEOUT_MS = 60_000L;

    /** Ключ prefs: внешний сервер для отладки на эмуляторе (x86_64 не запускает aarch64-бинарник). */
    public static final String PREF_DEV_SERVER = "dev_server_url";

    /** Ключ prefs: логин/пароль Basic-авторизации сервера (по умолчанию opencode / пароль из SessionStore). */
    public static final String PREF_SERVER_USER = "server_user";
    public static final String PREF_SERVER_PASS = "server_pass";
    public static final String DEFAULT_SERVER_USER = "opencode";

    /** Ключ prefs: порт последнего успешного запуска. */
    public static final String PREF_LAST_PORT = "last_port";

    /** Ключ prefs: сколько раз подряд сервер не поднялся (для самолечения). */
    public static final String PREF_FAST_FAILURES = "fast_failures";

    private AppConfig() {}
}
