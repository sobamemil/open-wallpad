package org.json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JSONObject {
    public static final Object NULL = new Object() {
        @Override
        public String toString() {
            return "null";
        }
    };

    private final Map<String, Object> map = new LinkedHashMap<String, Object>();

    public JSONObject() {}

    public JSONObject(String json) {
        Object parsed = new Parser(json == null ? "" : json).parse();
        if (!(parsed instanceof JSONObject)) {
            throw new RuntimeException("Not a JSON object");
        }
        map.putAll(((JSONObject) parsed).map);
    }

    JSONObject(Map<String, Object> values) {
        map.putAll(values);
    }

    public JSONObject put(String key, Object value) {
        map.put(key, value == null ? NULL : value);
        return this;
    }

    public JSONObject put(String key, boolean value) {
        return put(key, Boolean.valueOf(value));
    }

    public JSONObject put(String key, int value) {
        return put(key, Integer.valueOf(value));
    }

    public JSONObject put(String key, long value) {
        return put(key, Long.valueOf(value));
    }

    public JSONObject put(String key, double value) {
        return put(key, Double.valueOf(value));
    }

    public int length() {
        return map.size();
    }

    public boolean has(String key) {
        return map.containsKey(key);
    }

    public boolean isNull(String key) {
        return !map.containsKey(key) || map.get(key) == null || map.get(key) == NULL;
    }

    public Object get(String key) {
        Object v = map.get(key);
        if (v == null) throw new RuntimeException("No value for " + key);
        return v;
    }

    public String getString(String key) {
        Object v = get(key);
        return v == NULL ? null : String.valueOf(v);
    }

    public String optString(String key) {
        return optString(key, "");
    }

    public String optString(String key, String fallback) {
        Object v = map.get(key);
        if (v == null || v == NULL) return fallback;
        return String.valueOf(v);
    }

    public boolean optBoolean(String key) {
        return optBoolean(key, false);
    }

    public boolean optBoolean(String key, boolean fallback) {
        Object v = map.get(key);
        if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        if (v instanceof String) {
            String s = ((String) v).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return fallback;
    }

    public long optLong(String key, long fallback) {
        Object v = map.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try { return Long.parseLong(((String) v).trim()); } catch (Exception ignored) {}
        }
        return fallback;
    }

    public double optDouble(String key, double fallback) {
        Object v = map.get(key);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (Exception ignored) {}
        }
        return fallback;
    }

    public Object opt(String key) {
        return map.get(key);
    }

    public int optInt(String key) {
        return optInt(key, 0);
    }

    public int optInt(String key, int fallback) {
        Object v = map.get(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return (int) Math.round(Double.parseDouble(((String) v).trim())); } catch (Exception ignored) {}
        }
        return fallback;
    }

    public JSONArray names() {
        if (map.isEmpty()) return null;
        JSONArray arr = new JSONArray();
        for (String k : map.keySet()) arr.put(k);
        return arr;
    }

    public java.util.Iterator<String> keys() {
        return map.keySet().iterator();
    }

    public JSONObject optJSONObject(String key) {
        Object v = map.get(key);
        return v instanceof JSONObject ? (JSONObject) v : null;
    }

    public JSONArray optJSONArray(String key) {
        Object v = map.get(key);
        return v instanceof JSONArray ? (JSONArray) v : null;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            appendString(sb, e.getKey());
            sb.append(':');
            appendValue(sb, e.getValue());
        }
        return sb.append('}').toString();
    }

    static void appendValue(StringBuilder sb, Object value) {
        if (value == null || value == NULL) {
            sb.append("null");
        } else if (value instanceof String) {
            appendString(sb, (String) value);
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value.toString());
        } else if (value instanceof JSONObject) {
            sb.append(value.toString());
        } else if (value instanceof JSONArray) {
            sb.append(value.toString());
        } else {
            appendString(sb, String.valueOf(value));
        }
    }

    static void appendString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    static final class Parser {
        private final String s;
        private int pos = 0;

        Parser(String s) {
            this.s = s;
        }

        Object parse() {
            Object v = parseValue();
            skipWhitespace();
            if (pos != s.length()) throw error("Trailing characters");
            return v;
        }

        private Object parseValue() {
            skipWhitespace();
            if (pos >= s.length()) throw error("Unexpected end");
            char c = s.charAt(pos);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return NULL; }
            return parseNumber();
        }

        private JSONObject parseObject() {
            Map<String, Object> values = new LinkedHashMap<String, Object>();
            pos++;
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return new JSONObject(values);
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) throw error("Expected object key");
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue();
                values.put(key, value == null ? NULL : value);
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return new JSONObject(values);
                }
                expect(',');
            }
        }

        private JSONArray parseArray() {
            List<Object> values = new ArrayList<Object>();
            pos++;
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return new JSONArray(values);
            }
            while (true) {
                values.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return new JSONArray(values);
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw error("Bad escape");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw error("Bad unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw error("Bad escape");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw error("Unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
            }
            if (start == pos) throw error("Expected value");
            String token = s.substring(start, pos);
            try {
                return isFloat ? Double.valueOf(token) : Long.valueOf(token);
            } catch (NumberFormatException e) {
                throw error("Bad number");
            }
        }

        private void skipWhitespace() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        private boolean peek(char expected) {
            return pos < s.length() && s.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (!peek(expected)) throw error("Expected '" + expected + "'");
            pos++;
        }

        private RuntimeException error(String message) {
            return new RuntimeException(message + " at position " + pos);
        }
    }
}
