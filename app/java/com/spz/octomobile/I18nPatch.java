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

    /** Хвост чанка локали: `export{e as dict};` — имя объекта словаря. */
    private static final Pattern EXPORT = Pattern.compile("export\\{([A-Za-z_$][\\w$]*) as dict\\}");

    private static String cachedJson;

    private I18nPatch() {
    }

    /** Чанк русской локали: /_assets/ru-<hash>.js (базовый и feature-словари). */
    public static boolean isRussianChunk(String path) {
        return path != null && path.startsWith("/_assets/ru-") && path.endsWith(".js");
    }

    /** Наши переводы как JSON-объект (читается из assets один раз). */
    public static synchronized String json(Context ctx) {
        if (cachedJson != null) {
            return cachedJson;
        }
        try (InputStream in = ctx.getAssets().open(ASSET)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            cachedJson = new String(buf.toByteArray(), UTF8).trim();
            Log.i(TAG, "i18n: словарь патча загружен, " + cachedJson.getBytes(UTF8).length + " байт");
            return cachedJson;
        } catch (Exception e) {
            Log.w(TAG, "i18n: не удалось прочитать " + ASSET + ": " + e);
            return null;
        }
    }

    /**
     * Вставляет недостающие ключи в чанк локали.
     *
     * Патчим только полные словари базовой локали (`export{X as dict}`) — у них ключи
     * с точками, как в нашем JSON. Feature-чанки (WSL, SSH, файлы, перемещение сессии
     * и т.п.) экспортируют плоский словарь как `export{X as default}` и собираются под
     * свой namespace; добавлять туда ключи с полными путями нельзя. Для них возвращаем
     * null — вызывающий код отдаст ресурс WebView без подмены.
     */
    public static String apply(String js, String patchJson) {
        if (js == null || patchJson == null) {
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
        // Только отсутствующие ключи: перевод из upstream всегда важнее нашего.
        String inject = "(function(p,t){for(var k in p){if(!(k in t)){t[k]=p[k];}}})("
                + patchJson + "," + name + ");";
        return js.substring(0, at) + inject + js.substring(at);
    }
}
