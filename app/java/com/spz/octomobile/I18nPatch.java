package com.spz.octomobile;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Локальное дополнение русского перевода UI opencode.
 *
 * В веб-интерфейсе opencode 946 ключей английского словаря, из них 157 отсутствуют
 * в русском — на них интерфейс откатывается в английский (например «More…» в меню
 * сессии, описание авто-принятия разрешений, «Changed files»). Своей сборки UI мы не
 * имеем, поэтому дополняем словарь на лету: перехватываем загрузку чанка локали
 * (/_assets/ru-*.js) и перед экспортом добавляем недостающие ключи.
 *
 * Ключи добавляются только те, которых в чанке нет: если opencode обновится и
 * пришлёт свой перевод, он имеет приоритет и наш патч останется невостребованным.
 */
public final class I18nPatch {

    private static final String TAG = "OCMobile";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String ASSET = "i18n_ru_patch.json";
    /**
     * Термины, которые upstream перевёл неправильно (например MCP -> «МКП»,
     * LSP -> «ЛСП»). Их нельзя добавлять через i18n_ru_patch.json: тот патч
     * вставляет только отсутствующие ключи. Здесь — принудительная замена.
     */
    private static final String OVERRIDE_ASSET = "i18n_ru_override.json";

    /** Хвост чанка локали: `export{e as dict};` — имя объекта словаря. */
    private static final Pattern EXPORT = Pattern.compile("export\\{([A-Za-z_$][\\w$]*) as dict\\}");

    private static String cachedJson;
    private static String cachedOverride;

    private I18nPatch() {
    }

    /** Чанк русской локали: /_assets/ru-<hash>.js (базовый и feature-словари). */
    public static boolean isRussianChunk(String path) {
        return path != null && path.startsWith("/_assets/ru-") && path.endsWith(".js");
    }

    /** Наши переводы как JSON-объект (читается из assets один раз). */
    public static synchronized String json(Context ctx) {
        if (cachedJson == null) {
            cachedJson = readAsset(ctx, ASSET);
        }
        return cachedJson;
    }

    /**
     * Принудительные переопределения существующих переводов.
     *
     * Отдельный файл, потому что {@link #json(Context)} умеет только дополнять
     * словарь отсутствующими ключами; здесь мы намеренно затираем перевод
     * upstream (MCP и LSP должны остаться латиницей).
     */
    public static synchronized String overrides(Context ctx) {
        if (cachedOverride == null) {
            cachedOverride = readAsset(ctx, OVERRIDE_ASSET);
        }
        return cachedOverride;
    }

    /** Читает текстовый ассет в строку; при ошибке пишет в лог и возвращает null. */
    private static String readAsset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            String text = new String(buf.toByteArray(), UTF8).trim();
            Log.i(TAG, "i18n: " + name + " загружен, " + text.getBytes(UTF8).length + " байт");
            return text;
        } catch (Exception e) {
            Log.w(TAG, "i18n: не удалось прочитать " + name + ": " + e);
            return null;
        }
    }

    /**
     * Дополняет чанк локали нашими переводами и переопределяет ошибочные термины.
     *
     * Патчим только полные словари базовой локали (`export{X as dict}`) — у них ключи
     * с точками, как в нашем JSON. Feature-чанки (WSL, SSH, файлы, перемещение сессии
     * и т.п.) экспортируют плоский словарь как `export{X as default}` и собираются под
     * свой namespace; добавлять туда ключи с полными путями нельзя. Для них возвращаем
     * null — вызывающий код отдаст ресурс WebView без подмены.
     *
     * @param js          оригинальный чанк, скачанный с сервера
     * @param patchJson   ключи, которых у upstream нет (null — пропустить)
     * @param overrideJson ключи с принудительной заменой перевода (null — пропустить)
     */
    public static String apply(String js, String patchJson, String overrideJson) {
        if (js == null || (patchJson == null && overrideJson == null)) {
            return null;
        }
        int at = js.lastIndexOf("export{");
        if (at < 0) {
            return null;
        }
        Matcher m = EXPORT.matcher(js);
        String name = null;
        while (m.find()) {
            name = m.group(1);
        }
        if (name == null) {
            return null;
        }
        // Сначала дополняем отсутствующие ключи (перевод upstream важнее нашего),
        // затем принудительно переопределяем термины, которые upstream перевёл неверно.
        StringBuilder inject = new StringBuilder("(function(p,t,o){");
        if (patchJson != null) {
            inject.append("for(var k in p){if(!(k in t)){t[k]=p[k];}}");
        }
        if (overrideJson != null) {
            inject.append("for(var k in o){t[k]=o[k];}");
        }
        inject.append("})(");
        inject.append(patchJson != null ? patchJson : "{}").append(',');
        inject.append(name).append(',');
        inject.append(overrideJson != null ? overrideJson : "{}").append(");");
        return js.substring(0, at) + inject + js.substring(at);
    }
}
