package com.spz.octomobile;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Патч встроенных каталогов плагинов в {@code app_bg.wasm} (opencode 2.6.7):
 * переписывает значения каталожных таблиц русским из ассета {@code plugin_ru.json}
 * внутри того же blob, не меняя размер wasm.
 *
 * <p>Формат таблицы (u32 LE слова): [0]=langs(==1), [1]=keys(K), [2]=nameOff,
 * [3]=nameLen(==2), [4]=entriesOff(==(5+2K)*4); далее per-key пары (offset,len)
 * начиная со слова 5; value-пары начиная со слова entriesOff/4 (=5+2K);
 * offsets относительно начала таблицы; len==0xFFFFFFFF — пропуск. Blob_end —
 * max конец строк имени языка, ключей и значений; header_end=(5+4K)*4.
 */
public final class PluginCatalogPatch {

    private static final String TAG = "OCMobile";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private PluginCatalogPatch() {
    }

    /** Одна таблица из ассета plugin_ru.json. */
    private static final class TableRu {
        final Map<String, String> ru = new LinkedHashMap<>();
        final List<String> p0 = new ArrayList<>();
        final List<String> p1 = new ArrayList<>();
    }

    /** Найденная в wasm валидная таблица (данные сняты с оригинала). */
    private static final class Candidate {
        int off;
        int keys;
        List<String> keyStrings;
        byte[][] keyBytes;
        byte[][] enValues; // null-элемент — пропуск (len==0xFFFFFFFF)
        long blobEnd;
    }

    private static Map<String, TableRu> catalogCache = null;
    private static boolean catalogLoaded = false;

    /** Ленивая загрузка ассета plugin_ru.json (один раз на процесс). */
    private static synchronized Map<String, TableRu> catalog(Context ctx) throws Exception {
        if (catalogLoaded) {
            return catalogCache;
        }
        catalogLoaded = true;
        InputStream in = ctx.getAssets().open("plugin_ru.json");
        String text;
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
            }
            text = new String(buf.toByteArray(), UTF8);
        } finally {
            in.close();
        }
        Map<String, TableRu> map = new LinkedHashMap<>();
        JSONArray tables = new JSONObject(text).getJSONArray("tables");
        for (int i = 0; i < tables.length(); i++) {
            JSONObject t = tables.getJSONObject(i);
            TableRu tr = new TableRu();
            JSONObject ru = t.optJSONObject("ru");
            if (ru != null) {
                java.util.Iterator<String> it = ru.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    tr.ru.put(key, ru.optString(key, ""));
                }
            }
            JSONArray p0 = t.optJSONArray("p0");
            if (p0 != null) {
                for (int j = 0; j < p0.length(); j++) {
                    tr.p0.add(p0.optString(j, ""));
                }
            }
            JSONArray p1 = t.optJSONArray("p1");
            if (p1 != null) {
                for (int j = 0; j < p1.length(); j++) {
                    tr.p1.add(p1.optString(j, ""));
                }
            }
            String fp = t.optString("fp", "");
            if (!fp.isEmpty()) {
                map.put(fp, tr);
            }
        }
        catalogCache = map;
        return map;
    }

    /**
     * Патчит каталоги плагинов в копии wasm. При любой ошибке парсинга/ассета
     * возвращает оригинал.
     */
    public static byte[] apply(byte[] wasm, Context ctx) {
        if (wasm == null || wasm.length == 0) {
            return wasm;
        }
        try {
            Map<String, TableRu> catalog = catalog(ctx);
            if (catalog == null) {
                return wasm;
            }
            List<Candidate> candidates = scan(wasm);
            byte[] out = wasm.clone();
            int patched = 0;
            for (Candidate c : candidates) {
                String fp = c.keys + "|" + c.keyStrings.get(0) + "|"
                        + c.keyStrings.get(c.keys - 1);
                TableRu tr = catalog.get(fp);
                if (tr == null) {
                    continue;
                }
                if (patchTable(out, c, tr)) {
                    patched++;
                }
            }
            Log.i(TAG, "wasm: каталоги плагинов пропатчены, таблиц " + patched);
            return out;
        } catch (Exception e) {
            Log.w(TAG, "PluginCatalogPatch: " + e);
            return wasm;
        }
    }

    /** Скан wasm по сигнатуре (как scan_tables.py). Шаг 1 байт. */
    private static List<Candidate> scan(byte[] wasm) {
        List<Candidate> result = new ArrayList<>();
        int len = wasm.length;
        for (int i = 0; i + 24 <= len; i++) {
            if (wasm[i] != 1 || wasm[i + 1] != 0 || wasm[i + 2] != 0 || wasm[i + 3] != 0) {
                continue;
            }
            long langs = u32(wasm, i);
            if (langs != 1) {
                continue;
            }
            long keysL = u32(wasm, i + 4);
            if (keysL < 1 || keysL > 400) {
                continue;
            }
            int keys = (int) keysL;
            long nameOff = u32(wasm, i + 8);
            long nameLen = u32(wasm, i + 12);
            long entriesOff = u32(wasm, i + 16);
            if (nameLen != 2 || entriesOff != (5 + 2L * keys) * 4) {
                continue;
            }
            int headerEnd = (5 + 4 * keys) * 4;
            if (i + headerEnd > len) {
                continue;
            }
            if (nameOff + 2 > len - i) {
                continue;
            }
            int nameAt = (int) (i + nameOff);
            if (wasm[nameAt] != 'e' || wasm[nameAt + 1] != 'n') {
                continue;
            }
            // Ключи: ASCII 32..126, len 1..200, отсортированы.
            List<String> keyStrings = new ArrayList<>(keys);
            byte[][] keyBytes = new byte[keys][];
            long blobEnd = nameOff + 2;
            boolean ok = true;
            for (int k = 0; k < keys && ok; k++) {
                long ko = u32(wasm, i + (5 + 2 * k) * 4);
                long kl = u32(wasm, i + (5 + 2 * k) * 4 + 4);
                if (kl == 0 || kl > 200 || ko + kl > len - i) {
                    ok = false;
                    break;
                }
                int at = (int) (i + ko);
                byte[] kb = new byte[(int) kl];
                System.arraycopy(wasm, at, kb, 0, (int) kl);
                for (byte b : kb) {
                    if (b < 32 || b >= 127) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) {
                    break;
                }
                String s = new String(kb, UTF8);
                if (!keyStrings.isEmpty()
                        && keyStrings.get(keyStrings.size() - 1).compareTo(s) > 0) {
                    ok = false;
                    break;
                }
                keyStrings.add(s);
                keyBytes[k] = kb;
                blobEnd = Math.max(blobEnd, ko + kl);
            }
            if (!ok) {
                continue;
            }
            // Значения: валидный UTF-8, len<=4000, 0xFFFFFFFF — пропуск.
            int ew = 5 + 2 * keys;
            byte[][] enValues = new byte[keys][];
            for (int k = 0; k < keys && ok; k++) {
                long vo = u32(wasm, i + (ew + 2 * k) * 4);
                long vl = u32(wasm, i + (ew + 2 * k) * 4 + 4);
                if (vl == 0xFFFFFFFFL) {
                    enValues[k] = null;
                    continue;
                }
                if (vl > 4000 || vo + vl > len - i) {
                    ok = false;
                    break;
                }
                int at = (int) (i + vo);
                byte[] vb = new byte[(int) vl];
                System.arraycopy(wasm, at, vb, 0, (int) vl);
                if (!isValidUtf8(vb)) {
                    ok = false;
                    break;
                }
                enValues[k] = vb;
                blobEnd = Math.max(blobEnd, vo + vl);
            }
            if (!ok || blobEnd < headerEnd || i + blobEnd > len) {
                continue;
            }
            Candidate c = new Candidate();
            c.off = i;
            c.keys = keys;
            c.keyStrings = keyStrings;
            c.keyBytes = keyBytes;
            c.enValues = enValues;
            c.blobEnd = blobEnd;
            result.add(c);
        }
        return result;
    }

    /**
     * Перестраивает blob одной таблицы: "en", затем ключи, затем значения.
     * Аллокация значений строго: сначала p0, затем p1, затем остальные ключи
     * в порядке таблицы (P2).
     */
    private static boolean patchTable(byte[] out, Candidate c, TableRu tr) {
        int keys = c.keys;
        int headerEnd = (5 + 4 * keys) * 4;
        long sumKeyLens = 0;
        for (byte[] kb : c.keyBytes) {
            sumKeyLens += kb.length;
        }
        long budget = c.blobEnd - headerEnd - 2 - sumKeyLens;
        if (budget < 0) {
            return false;
        }
        Map<String, Integer> indexByKey = new HashMap<>();
        for (int k = 0; k < keys; k++) {
            if (!indexByKey.containsKey(c.keyStrings.get(k))) {
                indexByKey.put(c.keyStrings.get(k), k);
            }
        }
        byte[][] chosen = new byte[keys][];
        long remaining = budget;
        // p0, затем p1: ru из ассета если есть и влезает, иначе en если влезает,
        // иначе пустая строка.
        List<List<String>> priority = new ArrayList<>(2);
        priority.add(tr.p0);
        priority.add(tr.p1);
        for (List<String> group : priority) {
            for (String key : group) {
                Integer idxBox = indexByKey.get(key);
                if (idxBox == null) {
                    continue;
                }
                int idx = idxBox;
                if (chosen[idx] != null) {
                    continue;
                }
                byte[] picked = null;
                String ru = tr.ru.get(key);
                if (ru != null) {
                    byte[] ruBytes = ru.getBytes(UTF8);
                    if (ruBytes.length <= remaining) {
                        picked = ruBytes;
                    }
                }
                if (picked == null) {
                    byte[] en = c.enValues[idx];
                    if (en != null && en.length <= remaining) {
                        picked = en;
                    }
                }
                if (picked == null) {
                    picked = new byte[0];
                }
                chosen[idx] = picked;
                remaining -= picked.length;
            }
        }
        // P2: остальные ключи в порядке таблицы — en если влезает, иначе пусто.
        for (int k = 0; k < keys; k++) {
            if (chosen[k] != null) {
                continue;
            }
            byte[] en = c.enValues[k];
            byte[] picked = (en != null && en.length <= remaining) ? en : new byte[0];
            chosen[k] = picked;
            remaining -= picked.length;
        }
        // Перестройка blob в [off+headerEnd, off+blobEnd).
        // Проверка до записи: бюджет гарантирует cur<=blobEnd, но страхуемся.
        long totalLen = headerEnd + 2 + sumKeyLens;
        for (byte[] v : chosen) {
            totalLen += v.length;
        }
        if (totalLen > c.blobEnd) {
            return false;
        }
        int cur = headerEnd;
        putU32(out, c.off + 8, headerEnd); // nameOff
        putU32(out, c.off + 12, 2);        // nameLen остаётся 2
        out[c.off + cur] = 'e';
        out[c.off + cur + 1] = 'n';
        cur += 2;
        int[] keyRel = new int[keys];
        for (int k = 0; k < keys; k++) {
            keyRel[k] = cur;
            System.arraycopy(c.keyBytes[k], 0, out, c.off + cur, c.keyBytes[k].length);
            cur += c.keyBytes[k].length;
        }
        int[] valueRel = new int[keys];
        for (int k = 0; k < keys; k++) {
            valueRel[k] = cur;
            if (chosen[k].length > 0) {
                System.arraycopy(chosen[k], 0, out, c.off + cur, chosen[k].length);
            }
            cur += chosen[k].length;
        }
        if (cur > c.blobEnd) {
            return false;
        }
        for (int k = 0; k < keys; k++) {
            putU32(out, c.off + (5 + 2 * k) * 4, keyRel[k]);
            putU32(out, c.off + (5 + 2 * k) * 4 + 4, c.keyBytes[k].length);
        }
        int ew = 5 + 2 * keys;
        for (int k = 0; k < keys; k++) {
            putU32(out, c.off + (ew + 2 * k) * 4, valueRel[k]);
            putU32(out, c.off + (ew + 2 * k) * 4 + 4, chosen[k].length);
        }
        return true;
    }

    private static boolean isValidUtf8(byte[] bytes) {
        try {
            CharsetDecoder decoder = UTF8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            decoder.decode(ByteBuffer.wrap(bytes));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static long u32(byte[] data, int off) {
        return (data[off] & 0xFFL)
                | ((data[off + 1] & 0xFFL) << 8)
                | ((data[off + 2] & 0xFFL) << 16)
                | ((data[off + 3] & 0xFFL) << 24);
    }

    private static void putU32(byte[] data, int off, long value) {
        data[off] = (byte) value;
        data[off + 1] = (byte) (value >>> 8);
        data[off + 2] = (byte) (value >>> 16);
        data[off + 3] = (byte) (value >>> 24);
    }
}
