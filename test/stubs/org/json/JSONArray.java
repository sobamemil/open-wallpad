package org.json;

import java.util.ArrayList;
import java.util.List;

public class JSONArray {
    private final List<Object> list = new ArrayList<Object>();

    public JSONArray() {}

    JSONArray(List<Object> values) {
        list.addAll(values);
    }

    public int length() {
        return list.size();
    }

    public JSONArray put(Object value) {
        list.add(value == null ? JSONObject.NULL : value);
        return this;
    }

    public JSONArray put(int value) {
        return put(Integer.valueOf(value));
    }

    public JSONArray put(double value) {
        return put(Double.valueOf(value));
    }

    public JSONArray put(boolean value) {
        return put(Boolean.valueOf(value));
    }

    public boolean isNull(int index) {
        Object v = opt(index);
        return v == null || v == JSONObject.NULL;
    }

    public String optString(int index) {
        return optString(index, "");
    }

    public String optString(int index, String fallback) {
        Object v = opt(index);
        if (v == null || v == JSONObject.NULL) return fallback;
        return String.valueOf(v);
    }

    public int optInt(int index, int fallback) {
        Object v = opt(index);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return (int) Math.round(Double.parseDouble(((String) v).trim())); } catch (Exception ignored) {}
        }
        return fallback;
    }

    public double optDouble(int index, double fallback) {
        Object v = opt(index);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (Exception ignored) {}
        }
        return fallback;
    }

    public Object opt(int index) {
        if (index < 0 || index >= list.size()) return null;
        return list.get(index);
    }

    public JSONObject optJSONObject(int index) {
        Object v = opt(index);
        return v instanceof JSONObject ? (JSONObject) v : null;
    }

    public JSONArray optJSONArray(int index) {
        Object v = opt(index);
        return v instanceof JSONArray ? (JSONArray) v : null;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            JSONObject.appendValue(sb, list.get(i));
        }
        return sb.append(']').toString();
    }
}
