package com.spz.octomobile;

import android.content.Context;
import android.util.Log;

/** Сборная конфигурация сборки. Значения, которые меняются без пересборки, живут в prefs/state. */
public final class AppConfig {

    /** Пакет официального приложения opencode-android — проверяем конфликт портов/пакетов. */
    public static final String OFFICIAL_PACKAGE = "com.opencode";

    /** Версия приложения из манифеста — единственный источник (versionName задаёт сборка). */
    public static String versionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            Log.w("OCMobile", "версия недоступна: " + e.getMessage());
            return "?";
        }
    }

    /** Код версии приложения из манифеста (versionCode задаёт сборка). */
    public static int versionCode(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            Log.w("OCMobile", "versionCode недоступен: " + e.getMessage());
            return 0;
        }
    }

    /** Ключ prefs: последняя виденная версия сборки (для одноразовой очистки web-кэшей при обновлении). */
    public static final String PREF_LAST_SEEN_VC = "last_seen_vc";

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

    /**
     * Ключ prefs: базовый URL активного сервера (например {@code http://127.0.0.1:4199}
     * или {@code http://10.0.2.2:4300} в режиме отладки). По нему фоновые компоненты
     * (ответ на запрос разрешения) находят сервер, не угадывая хост.
     */
    public static final String PREF_SERVER_BASE = "server_base";

    /**
     * Ключ prefs: JSON-ответ {@code GET /api/project} активного сервера.
     * Список проектов в веб-интерфейсе opencode хранится на клиенте
     * (localStorage, ключ {@code opencode.global.dat:server}), поэтому на новом
     * устройстве он пуст, хотя сервер проекты знает. Мы забираем список в фоне
     * и подставляем в страницу до инициализации интерфейса.
     */
    public static final String PREF_SERVER_PROJECTS = "server_projects";

    /**
     * Ключ prefs: JSON-массив каталогов, которые сервер знает, но в которых нет
     * ни одной сессии (побочный эффект scoped-запросов: медиа-папки, служебные
     * каталоги). Подстановка проектов их не добавляет и вычищает из списка.
     */
    public static final String PREF_SERVER_PROJECTS_EMPTY = "server_projects_empty";

    /**
     * Ключ prefs: каталог, который пользователь только что добавил через системный
     * пикер. Подстановка проектов делает его активным при следующей загрузке
     * страницы; после подстановки ключ очищается.
     */
    public static final String PREF_PENDING_PROJECT = "pending_project";

    /** Ключ prefs: сколько раз подряд сервер не поднялся (для самолечения). */
    public static final String PREF_FAST_FAILURES = "fast_failures";

    /** URL манифеста обновлений (пусто = автопроверка выключена). */
    public static final String UPDATE_MANIFEST_URL = "";

    /** Ключ prefs: переопределение URL манифеста (для тестов). */
    public static final String PREF_UPDATE_URL = "update_url";

    /** Ключ prefs: время последней проверки обновлений (epoch ms). */
    public static final String PREF_UPDATE_CHECKED_AT = "update_checked_at";

    /** Ключ prefs: отладочный откат обновления при следующем старте (только для тестов). */
    public static final String PREF_ROLLBACK_DEBUG = "rollback_update";

    /** Имя prefs-файла (совпадает во всех классах). */
    public static final String PREFS = "ocm";

    /** Флаг prefs: онбординг первого запуска пройден. */
    public static final String PREF_ONBOARDED = "onboarded";

    /**
     * Ключ prefs: список профилей серверов (JSON) и активный профиль.
     * Профиль — это либо сервер на этом телефоне ({@code local}), либо внешний сервер opencode
     * на компьютере ({@code url} + {@code password}).
     */
    public static final String PREF_SERVERS = "servers";
    public static final String PREF_ACTIVE_SERVER = "active_server";

    /** Ключ prefs: язык интерфейса («ru», «en» или пусто — по языку системы). */
    public static final String PREF_UI_LANG = "ui_lang";

    private AppConfig() {}
}
