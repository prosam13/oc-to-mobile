package com.spz.octomobile.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Минимальный JSON-парсер (без зависимостей): объекты → {@link LinkedHashMap},
 * массивы → {@link ArrayList}, целые числа → {@link Long}, дробные → {@link Double},
 * плюс String/Boolean/null.
 * Нужен для разбора SSE-событий и ответов API.
 */
public final class Json {

    private final String src;
    private int pos;

    private Json(String src) {
        this.src = src;
    }

    public static Object parse(String text) {
        if (text == null) {
            return null;
        }
        Json p = new Json(text);
        p.skipWs();
        Object value = p.value();
        return value;
    }

    /** Строковое поле верхнего уровня или null. */
    public static String str(String text, String key) {
        Object v = child(text, key);
        return v == null ? null : String.valueOf(v);
    }

    /** Объект/массив в виде исходного JSON-текста или null. */
    public static String obj(String text, String key) {
        Object v = child(text, key);
        if (v == null) {
            return null;
        }
        if (v instanceof Map || v instanceof List) {
            return render(v);
        }
        return String.valueOf(v);
    }

    private static Object child(String text, String key) {
        Object root = parse(text);
        if (root instanceof Map) {
            return ((Map<?, ?>) root).get(key);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public static String render(Object value) {
        StringBuilder sb = new StringBuilder();
        if (value instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) value).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(quote(e.getKey())).append(':').append(render(e.getValue()));
            }
            sb.append('}');
        } else if (value instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object o : (List<Object>) value) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(render(o));
            }
            sb.append(']');
        } else if (value instanceof String) {
            sb.append(quote((String) value));
        } else if (value == null) {
            sb.append("null");
        } else {
            sb.append(value);
        }
        return sb.toString();
    }

    private static String quote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }

    private Object value() {
        if (pos >= src.length()) {
            return null;
        }
        char c = src.charAt(pos);
        switch (c) {
            case '{':
                return object();
            case '[':
                return array();
            case '"':
                return string();
            case 't':
                expect("true");
                return Boolean.TRUE;
            case 'f':
                expect("false");
                return Boolean.FALSE;
            case 'n':
                expect("null");
                return null;
            default:
                return number();
        }
    }

    private Map<String, Object> object() {
        Map<String, Object> map = new LinkedHashMap<>();
        pos++; // {
        skipWs();
        if (peek() == '}') {
            pos++;
            return map;
        }
        while (true) {
            skipWs();
            String key = string();
            skipWs();
            pos++; // :
            skipWs();
            map.put(key, value());
            skipWs();
            char c = peek();
            pos++;
            if (c == '}') {
                return map;
            }
            if (c != ',') {
                return map; // битый JSON — отдаём то, что успели
            }
        }
    }

    private List<Object> array() {
        List<Object> list = new ArrayList<>();
        pos++; // [
        skipWs();
        if (peek() == ']') {
            pos++;
            return list;
        }
        while (true) {
            skipWs();
            list.add(value());
            skipWs();
            char c = peek();
            pos++;
            if (c == ']') {
                return list;
            }
            if (c != ',') {
                return list;
            }
        }
    }

    private String string() {
        StringBuilder sb = new StringBuilder();
        pos++; // "
        while (pos < src.length()) {
            char c = src.charAt(pos++);
            if (c == '"') {
                break;
            }
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            char esc = src.charAt(pos++);
            switch (esc) {
                case 'n':
                    sb.append('\n');
                    break;
                case 'r':
                    sb.append('\r');
                    break;
                case 't':
                    sb.append('\t');
                    break;
                case 'b':
                    sb.append('\b');
                    break;
                case 'f':
                    sb.append('\f');
                    break;
                case 'u':
                    sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                    pos += 4;
                    break;
                default:
                    sb.append(esc);
            }
        }
        return sb.toString();
    }

    private Object number() {
        int start = pos;
        while (pos < src.length() && "+-0123456789.eE".indexOf(src.charAt(pos)) >= 0) {
            pos++;
        }
        if (start == pos) {
            pos++; // неизвестный символ — пропускаем, чтобы не зациклиться
            return null;
        }
        String s = src.substring(start, pos);
        try {
            // целые без точки/экспоненты — Long (Double теряет точность выше 2^53,
            // это важно для versionCode, timestamp и размеров)
            if (s.indexOf('.') < 0 && s.indexOf('e') < 0 && s.indexOf('E') < 0) {
                return Long.valueOf(s);
            }
            return Double.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void expect(String literal) {
        if (src.startsWith(literal, pos)) {
            pos += literal.length();
        } else {
            pos++;
        }
    }

    private char peek() {
        return pos < src.length() ? src.charAt(pos) : '\0';
    }

    private void skipWs() {
        while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
            pos++;
        }
    }
}
