package rwtas.movie;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dependency-free RFC 8259 JSON parser and compact deterministic writer targeting Java 8.
 * Keeps {@code rw-tas-agent.jar} lightweight with zero third-party serialization bloat.
 */
public final class MinimalJson {

    private MinimalJson() {
    }

    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON input is null");
        }
        Parser parser = new Parser(text);
        Object value = parser.parseValue();
        parser.skipWhitespace();
        if (!parser.eof()) {
            throw new IllegalArgumentException("Trailing characters at position " + parser.pos);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        Object v = parse(text);
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        return (Map<String, Object>) v;
    }

    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder(128);
        writeValue(sb, value);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void writeValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean) {
            sb.append(((Boolean) value).booleanValue() ? "true" : "false");
        } else if (value instanceof Float) {
            float f = ((Float) value).floatValue();
            if (Float.isNaN(f) || Float.isInfinite(f)) {
                sb.append("null");
            } else {
                // Float.toString guarantees shortest exact IEEE-754 float round-trip.
                sb.append(Float.toString(f));
            }
        } else if (value instanceof Double) {
            double d = ((Double) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                sb.append("null");
            } else {
                sb.append(Double.toString(d));
            }
        } else if (value instanceof RawFloatNumber) {
            sb.append(((RawFloatNumber) value).raw);
        } else if (value instanceof Number) {
            sb.append(value.toString());
        } else if (value instanceof String) {
            writeEscapedString(sb, (String) value);
        } else if (value instanceof Map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeEscapedString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeValue(sb, e.getValue());
            }
            sb.append('}');
        } else if (value instanceof List) {
            sb.append('[');
            List<?> list = (List<?>) value;
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                writeValue(sb, list.get(i));
            }
            sb.append(']');
        } else {
            writeEscapedString(sb, value.toString());
        }
    }

    public static void writeEscapedString(StringBuilder sb, String s) {
        sb.append('"');
        int len = s.length();
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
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
                        sb.append(String.format("\\u%04x", Integer.valueOf((int) c)));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    // Typed accessor helpers for decoded Map<String, Object>
    public static String getString(Map<String, Object> m, String key, String defaultValue) {
        Object v = m.get(key);
        return v instanceof String ? (String) v : defaultValue;
    }

    public static int getInt(Map<String, Object> m, String key, int defaultValue) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).intValue() : defaultValue;
    }

    public static Integer getNullableInt(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number ? Integer.valueOf(((Number) v).intValue()) : null;
    }

    public static long getLong(Map<String, Object> m, String key, long defaultValue) {
        Object v = m.get(key);
        return v instanceof Number ? ((Number) v).longValue() : defaultValue;
    }

    public static Long getNullableLong(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number ? Long.valueOf(((Number) v).longValue()) : null;
    }

    public static float getFloat(Map<String, Object> m, String key, float defaultValue) {
        Object v = m.get(key);
        if (v instanceof Number) {
            return ((Number) v).floatValue();
        }
        return defaultValue;
    }

    public static Float getNullableFloat(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof Number) {
            return Float.valueOf(((Number) v).floatValue());
        }
        return null;
    }

    public static boolean getBoolean(Map<String, Object> m, String key, boolean defaultValue) {
        Object v = m.get(key);
        return v instanceof Boolean ? ((Boolean) v).booleanValue() : defaultValue;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> getObject(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Map ? (Map<String, Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> getArray(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof List ? (List<Object>) v : null;
    }

    private static final class Parser {
        final String s;
        final int len;
        int pos;

        Parser(String s) {
            this.s = s;
            this.len = s.length();
            this.pos = 0;
        }

        boolean eof() {
            return pos >= len;
        }

        void skipWhitespace() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue() {
            skipWhitespace();
            if (eof()) {
                throw new IllegalArgumentException("Unexpected end of JSON input");
            }
            char c = s.charAt(pos);
            switch (c) {
                case '{':
                    return parseObject();
                case '[':
                    return parseArray();
                case '"':
                    return parseString();
                case 't':
                    expectLiteral("true");
                    return Boolean.TRUE;
                case 'f':
                    expectLiteral("false");
                    return Boolean.FALSE;
                case 'n':
                    expectLiteral("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected character '" + c + "' at position " + pos);
            }
        }

        private Map<String, Object> parseObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            skipWhitespace();
            if (!eof() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (eof() || s.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected string key at position " + pos);
                }
                String key = parseString();
                skipWhitespace();
                if (eof() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at position " + pos);
                }
                pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (eof()) {
                    throw new IllegalArgumentException("Unterminated JSON object");
                }
                char sep = s.charAt(pos);
                if (sep == ',') {
                    pos++;
                } else if (sep == '}') {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("Expected ',' or '}' at position " + pos);
                }
            }
        }

        private List<Object> parseArray() {
            pos++; // '['
            List<Object> list = new ArrayList<Object>();
            skipWhitespace();
            if (!eof() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (eof()) {
                    throw new IllegalArgumentException("Unterminated JSON array");
                }
                char sep = s.charAt(pos);
                if (sep == ',') {
                    pos++;
                } else if (sep == ']') {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("Expected ',' or ']' at position " + pos);
                }
            }
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new IllegalArgumentException("Unterminated escape sequence");
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"':
                            sb.append('"');
                            break;
                        case '\\':
                            sb.append('\\');
                            break;
                        case '/':
                            sb.append('/');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (pos + 4 > len) {
                                throw new IllegalArgumentException("Truncated \\u escape at position " + pos);
                            }
                            int code = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Invalid escape '\\" + esc + "' at position " + (pos - 1));
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                throw new IllegalArgumentException("Invalid number at position " + start);
            }
            while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                pos++;
            }
            boolean isFloat = false;
            if (pos < len && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IllegalArgumentException("Invalid decimal fraction at position " + pos);
                }
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= len || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IllegalArgumentException("Invalid exponent at position " + pos);
                }
                while (pos < len && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            String numStr = s.substring(start, pos);
            if (isFloat) {
                return new RawFloatNumber(numStr);
            }
            try {
                return Long.valueOf(Long.parseLong(numStr));
            } catch (NumberFormatException e) {
                return new RawFloatNumber(numStr);
            }
        }

        private void expectLiteral(String lit) {
            if (!s.startsWith(lit, pos)) {
                throw new IllegalArgumentException("Expected '" + lit + "' at position " + pos);
            }
            pos += lit.length();
        }
    }

    /**
     * Preserves the exact decimal text of a parsed JSON floating-point number so
     * {@link #floatValue()} uses {@link Float#parseFloat(String)} directly without
     * intermediate {@code double -> float} double-rounding.
     */
    private static final class RawFloatNumber extends Number {
        private static final long serialVersionUID = 1L;
        final String raw;
        final double asDouble;

        RawFloatNumber(String raw) {
            this.raw = raw;
            this.asDouble = Double.parseDouble(raw);
        }

        @Override
        public int intValue() {
            return (int) asDouble;
        }

        @Override
        public long longValue() {
            return (long) asDouble;
        }

        @Override
        public float floatValue() {
            return Float.parseFloat(raw);
        }

        @Override
        public double doubleValue() {
            return asDouble;
        }

        @Override
        public String toString() {
            return raw;
        }
    }
}
