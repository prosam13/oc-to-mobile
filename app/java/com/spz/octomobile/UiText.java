package com.spz.octomobile;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Тексты оболочки приложения (уведомления, статусы, окна выбора папки) на двух языках.
 *
 * <p>Язык берётся из настроек: если пользователь выбрал его на стартовом экране, берём
 * выбор; иначе — язык системы (русский → русский, любой другой → английский).
 * Те же правила действуют для веб-части (серверный экран), поэтому переключатель
 * языка пишет одно значение в prefs и перезагружает страницу.
 */
public final class UiText {

    public static final String RU = "ru";
    public static final String EN = "en";

    private UiText() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(AppConfig.PREFS, Context.MODE_PRIVATE);
    }

    /** Язык интерфейса: принудительный из настроек или по языку системы. */
    public static String lang(Context ctx) {
        String forced = prefs(ctx).getString(AppConfig.PREF_UI_LANG, "");
        if (RU.equals(forced) || EN.equals(forced)) {
            return forced;
        }
        return RU.equals(Locale.getDefault().getLanguage()) ? RU : EN;
    }

    /** Принудительный язык (ru/en); пустая строка — следовать языку системы. */
    public static void setLang(Context ctx, String lang) {
        String value = RU.equals(lang) || EN.equals(lang) ? lang : "";
        prefs(ctx).edit().putString(AppConfig.PREF_UI_LANG, value).apply();
    }

    /** Текст по ключу; в шаблоне подставляются {0}, {1}… */
    public static String get(Context ctx, String key, Object... args) {
        return format(pick(lang(ctx), key), args);
    }

    private static String format(String text, Object... args) {
        if (args == null || args.length == 0) {
            return text;
        }
        String out = text;
        for (int i = 0; i < args.length; i++) {
            out = out.replace("{" + i + "}", String.valueOf(args[i]));
        }
        return out;
    }

    private static String pick(String lang, String key) {
        boolean en = EN.equals(lang);
        switch (key) {
            // Уведомления: каналы.
            case "ch.runtime.title":
                return en ? "Runtime" : "Рантайм";
            case "ch.runtime.desc":
                return en ? "Status of the local opencode server" : "Состояние локального сервера opencode";
            case "ch.perm.title":
                return en ? "Permission requests" : "Запросы разрешения";
            case "ch.perm.desc":
                return en ? "The agent asks for permission to run an action" : "Агент просит разрешение на действие";
            case "ch.msg.title":
                return en ? "Agent replies" : "Ответы агента";
            case "ch.msg.desc":
                return en ? "The agent finished, asked a question or failed"
                        : "Агент завершил ответ, задал вопрос или упал с ошибкой";
            // Запрос разрешения.
            case "perm.title":
                return en ? "The agent asks for permission" : "Агент просит разрешение";
            case "perm.allow":
                return en ? "Allow" : "Разрешить";
            case "perm.always":
                return en ? "Always" : "Всегда";
            case "perm.reject":
                return en ? "Deny" : "Запретить";
            // Статусы сервера.
            case "rt.preparing":
                return en ? "Preparing runtime…" : "Подготовка рантайма…";
            case "rt.envCheck":
                return en ? "Checking environment ({0})…" : "Проверка окружения ({0})…";
            case "rt.installing":
                return en ? "Installing runtime ({0})…" : "Установка рантайма ({0})…";
            case "rt.shellCheck":
                return en ? "Checking shell…" : "Проверка shell…";
            case "rt.starting":
                return en ? "Starting server…" : "Запуск сервера…";
            case "rt.ready":
                return en ? "Server is running on port {0}" : "Сервер запущен на порту {0}";
            case "rt.external":
                return en ? "external server: {0}" : "внешний сервер: {0}";
            case "rt.externalConnected":
                // Постоянное уведомление: подключение к серверу на компьютере состоялось.
                return en ? "Connected to a remote server" : "Подключено к удалённому серверу";
            case "rt.error":
                return en ? "Error: {0}" : "Ошибка: {0}";
            case "rt.stopped":
                return en ? "Service stopped" : "Сервис остановлен";
            case "rt.restart":
                return en ? "Restarting runtime…" : "Перезапуск рантайма…";
            case "rt.connecting":
                return en ? "Connecting to the server…" : "Подключаюсь к серверу…";
            case "rt.running":
                return en ? "Running in the background" : "Работает в фоне";
            case "rt.quit":
                // В шторке кнопка одна, и по ней гаснет и сервер, и приложение целиком —
                // поэтому подпись говорит об этом прямо, а не просто «Закрыть».
                return en ? "Stop and close" : "Остановить и закрыть";
            case "rt.timeout":
                return en
                        ? "The server did not start within {0} s.\n\nLog ({1}):\n{2}"
                        : "Сервер не запустился за {0} с.\n\nЛог ({1}):\n{2}";
            // Выбор папки.
            case "folder.unreadable":
                return en ? "No access" : "Нет доступа";
            case "folder.count":
                return en ? "Folders: {0}" : "Папок: {0}";
            case "pick.failed":
                // Сервер может работать от другого пользователя и не видеть каталог
                // (например, чужая папка на карте памяти) — тогда проекта не будет.
                return en
                        ? "The server cannot read this folder"
                        : "Сервер не может прочитать эту папку";
            // Экран серверов.
            case "main.loadError":
                return en ? "Load failed: {0}" : "Ошибка загрузки: {0}";
            case "main.needPassword":
                return en
                        ? "The server requires a password (host={0}). Set it: adb shell am start "
                        + "-n com.spz.octomobile/.MainActivity -e pass <password>"
                        : "Сервер требует пароль (host={0}). Задайте: adb shell am start "
                        + "-n com.spz.octomobile/.MainActivity -e pass <пароль>";
            default:
                return key;
        }
    }
}
