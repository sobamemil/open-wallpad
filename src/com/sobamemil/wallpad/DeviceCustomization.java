package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure FCIS model storing per-device overrides (custom name, room, hidden, order)
 * and user-selected Home Assistant entities. Zero hardcoded personal entity IDs.
 */
public class DeviceCustomization {
    private static final Pattern ENTITY_ID_PATTERN = Pattern.compile("^[a-z0-9_]+\\.[a-z0-9_]+$");

    public static final String[] DEFAULT_TAB_ORDER = new String[] {
            "home", "lights", "climate", "entry", "energy"
    };

    public static final String[] CORE_WATCHED_ENTITIES = new String[] {
            "sun.sun",
            "sensor.sun_next_rising",
            "sensor.sun_next_setting"
    };

    public static final class DeviceOverride {
        public final String key;
        public final String name;
        public final String room;
        public final boolean hidden;
        public final int order;

        public DeviceOverride(String key, String name, String room, boolean hidden, int order) {
            this.key = key == null ? "" : key.trim();
            this.name = NetworkGuard.sanitizeText(name);
            this.room = normalizeRoom(room);
            this.hidden = hidden;
            this.order = order;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("key", key);
                obj.put("name", name);
                obj.put("room", room);
                obj.put("hidden", hidden);
                obj.put("order", order);
            } catch (Exception ignored) {}
            return obj;
        }

        public static DeviceOverride fromJson(JSONObject obj) {
            if (obj == null) return null;
            String key = obj.optString("key", "").trim();
            if (key.isEmpty()) return null;
            return new DeviceOverride(
                    key,
                    obj.optString("name", ""),
                    obj.optString("room", "common"),
                    obj.optBoolean("hidden", false),
                    obj.optInt("order", 0)
            );
        }
    }

    public static final class HaEntityRef {
        public final String entityId;
        public final String name;
        public final String room;
        public final String category;

        public HaEntityRef(String entityId, String name, String room, String category) {
            this.entityId = entityId == null ? "" : entityId.trim().toLowerCase(Locale.US);
            this.name = NetworkGuard.sanitizeText(name);
            this.room = normalizeRoom(room);
            this.category = category == null ? "" : category.trim().toLowerCase(Locale.US);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("entityId", entityId);
                obj.put("name", name);
                obj.put("room", room);
                obj.put("category", category);
            } catch (Exception ignored) {}
            return obj;
        }

        public static HaEntityRef fromJson(JSONObject obj, String fallbackCategory) {
            if (obj == null) return null;
            String eid = obj.optString("entityId", obj.optString("entity_id", "")).trim().toLowerCase(Locale.US);
            if (!isValidEntityId(eid)) return null;
            String name = obj.optString("name", obj.optString("friendly_name", ""));
            String room = obj.optString("room", "common");
            String cat = obj.optString("category", fallbackCategory);
            return new HaEntityRef(eid, name, room, cat);
        }
    }

    private final Map<String, DeviceOverride> deviceOverrides = new LinkedHashMap<>();
    private final List<HaEntityRef> haLights = new ArrayList<>();
    private final List<HaEntityRef> haCovers = new ArrayList<>();
    private final List<HaEntityRef> haClimates = new ArrayList<>();
    private final List<HaEntityRef> haAppliances = new ArrayList<>();
    private final List<HaEntityRef> haDoorSensors = new ArrayList<>();
    private final List<String> tabOrder = new ArrayList<>();
    private final Set<String> hiddenTabs = new LinkedHashSet<>();

    public boolean showElevatorCard = true;
    public boolean showEntrySection = true;
    public boolean showGasCard = true;

    public String weatherEntity = "";
    public String powerSensorEntity = "";
    public String personEntity = "";
    public String airGradeEntity = "";
    public String pm25Entity = "";
    public String pm10Entity = "";

    public DeviceCustomization() {
        Collections.addAll(tabOrder, DEFAULT_TAB_ORDER);
    }

    public static DeviceCustomization empty() {
        return new DeviceCustomization();
    }

    public static boolean isValidEntityId(String entityId) {
        if (entityId == null) return false;
        return ENTITY_ID_PATTERN.matcher(entityId.trim().toLowerCase(Locale.US)).matches();
    }

    public static String normalizeRoom(String raw) {
        if (raw == null) return "common";
        String r = raw.trim().toLowerCase(Locale.US);
        if (r.isEmpty()) return "common";
        return NetworkGuard.sanitizeText(r);
    }

    public static String deviceKey(String commaxDevice, int num) {
        String cat = commaxDevice == null ? "" : commaxDevice.trim();
        return cat + ":" + num;
    }

    public synchronized Map<String, DeviceOverride> getDeviceOverrides() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(deviceOverrides));
    }

    public synchronized DeviceOverride getDeviceOverride(String key) {
        if (key == null || key.isEmpty()) return null;
        return deviceOverrides.get(key.trim());
    }

    public synchronized DeviceOverride getDeviceOverride(String commaxDevice, int num) {
        return deviceOverrides.get(deviceKey(commaxDevice, num));
    }

    public synchronized void setDeviceOverride(DeviceOverride ov) {
        if (ov == null || ov.key.isEmpty()) return;
        deviceOverrides.put(ov.key, ov);
    }

    public synchronized void removeDeviceOverride(String key) {
        if (key != null) deviceOverrides.remove(key.trim());
    }

    public synchronized List<HaEntityRef> getHaLights() {
        return Collections.unmodifiableList(new ArrayList<>(haLights));
    }

    public synchronized List<HaEntityRef> getHaCovers() {
        return Collections.unmodifiableList(new ArrayList<>(haCovers));
    }

    public synchronized List<HaEntityRef> getHaClimates() {
        return Collections.unmodifiableList(new ArrayList<>(haClimates));
    }

    public synchronized List<HaEntityRef> getHaAppliances() {
        return Collections.unmodifiableList(new ArrayList<>(haAppliances));
    }

    public synchronized List<HaEntityRef> getHaDoorSensors() {
        return Collections.unmodifiableList(new ArrayList<>(haDoorSensors));
    }

    public synchronized void setHaLights(List<HaEntityRef> items) { replaceList(haLights, items); }
    public synchronized void setHaCovers(List<HaEntityRef> items) { replaceList(haCovers, items); }
    public synchronized void setHaClimates(List<HaEntityRef> items) { replaceList(haClimates, items); }
    public synchronized void setHaAppliances(List<HaEntityRef> items) { replaceList(haAppliances, items); }
    public synchronized void setHaDoorSensors(List<HaEntityRef> items) { replaceList(haDoorSensors, items); }

    public synchronized List<String> getTabOrder() {
        return Collections.unmodifiableList(new ArrayList<>(tabOrder));
    }

    public synchronized void setTabOrder(List<String> incoming) {
        List<String> next = new ArrayList<>();
        next.add("home");
        if (incoming != null) {
            for (int i = 0; i < incoming.size(); i++) {
                String t = normalizeTabKey(incoming.get(i));
                if (!t.isEmpty() && !"home".equals(t) && !next.contains(t)) next.add(t);
            }
        }
        for (int i = 0; i < DEFAULT_TAB_ORDER.length; i++) {
            String t = DEFAULT_TAB_ORDER[i];
            if (!next.contains(t)) next.add(t);
        }
        tabOrder.clear();
        tabOrder.addAll(next);
    }

    public synchronized Set<String> getHiddenTabs() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(hiddenTabs));
    }

    public synchronized void setHiddenTabs(Set<String> incoming) {
        hiddenTabs.clear();
        if (incoming == null) return;
        for (String raw : incoming) {
            String t = normalizeTabKey(raw);
            if (!t.isEmpty() && !"home".equals(t)) hiddenTabs.add(t);
        }
    }

    public synchronized boolean isTabHidden(String tabKey) {
        return tabKey != null && !"home".equals(tabKey) && hiddenTabs.contains(tabKey);
    }

    private static String normalizeTabKey(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.US);
        for (int i = 0; i < DEFAULT_TAB_ORDER.length; i++) {
            if (DEFAULT_TAB_ORDER[i].equals(t)) return t;
        }
        return "";
    }

    public synchronized Set<String> getAllWatchedHaEntities() {
        Set<String> set = new LinkedHashSet<>();
        Collections.addAll(set, CORE_WATCHED_ENTITIES);
        addIfValid(set, weatherEntity);
        addIfValid(set, powerSensorEntity);
        addIfValid(set, personEntity);
        addIfValid(set, airGradeEntity);
        addIfValid(set, pm25Entity);
        addIfValid(set, pm10Entity);
        addRefs(set, haLights);
        addRefs(set, haCovers);
        addRefs(set, haClimates);
        addRefs(set, haAppliances);
        addRefs(set, haDoorSensors);
        return set;
    }

    public synchronized JSONObject toJson() {
        JSONObject root = new JSONObject();
        try {
            JSONObject ovMap = new JSONObject();
            for (Map.Entry<String, DeviceOverride> e : deviceOverrides.entrySet()) {
                ovMap.put(e.getKey(), e.getValue().toJson());
            }
            root.put("deviceOverrides", ovMap);
            root.put("haLights", refsToJsonArray(haLights));
            root.put("haCovers", refsToJsonArray(haCovers));
            root.put("haClimates", refsToJsonArray(haClimates));
            root.put("haAppliances", refsToJsonArray(haAppliances));
            root.put("haDoorSensors", refsToJsonArray(haDoorSensors));
            root.put("weatherEntity", safeEntity(weatherEntity));
            root.put("powerSensorEntity", safeEntity(powerSensorEntity));
            root.put("personEntity", safeEntity(personEntity));
            root.put("airGradeEntity", safeEntity(airGradeEntity));
            root.put("pm25Entity", safeEntity(pm25Entity));
            root.put("pm10Entity", safeEntity(pm10Entity));
            JSONArray orderArr = new JSONArray();
            for (int i = 0; i < tabOrder.size(); i++) orderArr.put(tabOrder.get(i));
            root.put("tabOrder", orderArr);
            JSONArray hideArr = new JSONArray();
            for (String ht : hiddenTabs) hideArr.put(ht);
            root.put("hiddenTabs", hideArr);
            root.put("showElevatorCard", showElevatorCard);
            root.put("showEntrySection", showEntrySection);
            root.put("showGasCard", showGasCard);
        } catch (Exception ignored) {}
        return root;
    }

    public String toJsonString() {
        return toJson().toString();
    }

    public static DeviceCustomization fromJsonString(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return empty();
        }
        try {
            return fromJson(new JSONObject(raw));
        } catch (Exception e) {
            return empty();
        }
    }

    public static DeviceCustomization fromJson(JSONObject obj) {
        DeviceCustomization dc = new DeviceCustomization();
        if (obj == null) return dc;

        JSONObject ovMap = obj.optJSONObject("deviceOverrides");
        if (ovMap != null) {
            JSONArray keys = ovMap.names();
            if (keys != null) {
                for (int i = 0; i < keys.length(); i++) {
                    String k = keys.optString(i, "");
                    JSONObject item = ovMap.optJSONObject(k);
                    if (item == null) continue;
                    DeviceOverride ov = DeviceOverride.fromJson(item);
                    if (ov == null && !k.isEmpty()) {
                        ov = new DeviceOverride(
                                k,
                                item.optString("name", ""),
                                item.optString("room", "common"),
                                item.optBoolean("hidden", false),
                                item.optInt("order", 0)
                        );
                    }
                    if (ov != null) {
                        dc.deviceOverrides.put(ov.key, ov);
                    }
                }
            }
        }
        // Also tolerate array form for deviceOverrides
        JSONArray ovArr = obj.optJSONArray("deviceOverrides");
        if (ovArr != null) {
            for (int i = 0; i < ovArr.length(); i++) {
                DeviceOverride ov = DeviceOverride.fromJson(ovArr.optJSONObject(i));
                if (ov != null) dc.deviceOverrides.put(ov.key, ov);
            }
        }

        readRefs(obj.optJSONArray("haLights"), "light", dc.haLights);
        readRefs(obj.optJSONArray("haCovers"), "cover", dc.haCovers);
        readRefs(obj.optJSONArray("haClimates"), "climate", dc.haClimates);
        readRefs(obj.optJSONArray("haAppliances"), "appliance", dc.haAppliances);
        readRefs(obj.optJSONArray("haDoorSensors"), "door", dc.haDoorSensors);

        dc.weatherEntity = safeEntity(obj.optString("weatherEntity", ""));
        dc.powerSensorEntity = safeEntity(obj.optString("powerSensorEntity", ""));
        dc.personEntity = safeEntity(obj.optString("personEntity", ""));
        dc.airGradeEntity = safeEntity(obj.optString("airGradeEntity", ""));
        dc.pm25Entity = safeEntity(obj.optString("pm25Entity", ""));
        dc.pm10Entity = safeEntity(obj.optString("pm10Entity", ""));
        JSONArray orderArr = obj.optJSONArray("tabOrder");
        if (orderArr != null) {
            List<String> orderList = new ArrayList<>();
            for (int i = 0; i < orderArr.length(); i++) orderList.add(orderArr.optString(i, ""));
            dc.setTabOrder(orderList);
        }
        JSONArray hideArr = obj.optJSONArray("hiddenTabs");
        if (hideArr != null) {
            Set<String> hideSet = new LinkedHashSet<>();
            for (int i = 0; i < hideArr.length(); i++) hideSet.add(hideArr.optString(i, ""));
            dc.setHiddenTabs(hideSet);
        }
        dc.showElevatorCard = obj.optBoolean("showElevatorCard", true);
        dc.showEntrySection = obj.optBoolean("showEntrySection", true);
        dc.showGasCard = obj.optBoolean("showGasCard", true);
        return dc;
    }

    private static void replaceList(List<HaEntityRef> target, List<HaEntityRef> source) {
        target.clear();
        if (source == null) return;
        for (int i = 0; i < source.size(); i++) {
            HaEntityRef ref = source.get(i);
            if (ref != null && isValidEntityId(ref.entityId)) {
                target.add(ref);
            }
        }
    }

    private static void readRefs(JSONArray arr, String defaultCategory, List<HaEntityRef> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            Object raw = arr.opt(i);
            if (raw instanceof JSONObject) {
                HaEntityRef ref = HaEntityRef.fromJson((JSONObject) raw, defaultCategory);
                if (ref != null) out.add(ref);
            } else if (raw instanceof String) {
                String eid = ((String) raw).trim().toLowerCase(Locale.US);
                if (isValidEntityId(eid)) {
                    out.add(new HaEntityRef(eid, "", "common", defaultCategory));
                }
            }
        }
    }

    private static JSONArray refsToJsonArray(List<HaEntityRef> refs) {
        JSONArray arr = new JSONArray();
        for (int i = 0; i < refs.size(); i++) {
            arr.put(refs.get(i).toJson());
        }
        return arr;
    }

    private static void addRefs(Set<String> set, List<HaEntityRef> refs) {
        for (int i = 0; i < refs.size(); i++) {
            addIfValid(set, refs.get(i).entityId);
        }
    }

    private static void addIfValid(Set<String> set, String eid) {
        if (isValidEntityId(eid)) {
            set.add(eid.trim().toLowerCase(Locale.US));
        }
    }

    private static String safeEntity(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim().toLowerCase(Locale.US);
        return isValidEntityId(cleaned) ? cleaned : "";
    }
}
