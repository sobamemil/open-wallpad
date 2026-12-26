package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/**
 * No-op {@link WallpadDriver} for generic Android tablets and non-Commax devices.
 * Performs zero vendor DB, BroadcastReceiver, or AIDL calls.
 */
public class GenericTabletDriver implements WallpadDriver {
    private volatile DeviceCustomization customization = DeviceCustomization.empty();

    @Override public String getDriverId() { return WallpadDriverFactory.DRIVER_GENERIC; }
    @Override public String getVendorName() { return "Generic"; }
    @Override public String getVendorLabelKo() { return ""; }
    @Override public String getModelLabel() { return "Android Tablet"; }
    @Override public boolean hasNativeVendorHome() { return false; }
    @Override public boolean hasNativeCctv() { return false; }
    @Override public void addListener(PamManager.Listener listener) {}
    @Override public void setCustomization(DeviceCustomization dc) {
        this.customization = (dc != null) ? dc : DeviceCustomization.empty();
    }
    public DeviceCustomization getCustomization() { return customization; }
    @Override public void start() {}
    @Override public void stop() {}
    @Override public boolean isConnected() { return false; }
    @Override public void loadDevices() {}
    @Override public List<PamManager.DeviceState> getAllDevices() { return Collections.emptyList(); }
    @Override public List<PamManager.DeviceState> getDevicesByCategory(String category) { return Collections.emptyList(); }
    @Override public PamManager.DeviceState findDevice(String category, int deviceNumber) { return null; }
    @Override public PamManager.DeviceState getDeviceByUuid(String rootUuid) { return null; }
    @Override public boolean sendCommand(String rootUuid, String subUuid, String sort, String value) { return false; }
    @Override public boolean sendByDevice(String commaxDevice, int deviceNumber, String sort, String value) { return false; }
    @Override public boolean sendByCategory(String category, int num, String value, String... candidateSorts) { return false; }

    @Override
    public JSONObject buildUiSnapshot() {
        JSONObject root = new JSONObject();
        try {
            root.put("pamBound", false);
            root.put("lights", new JSONArray());
            root.put("lightsOn", 0);
            root.put("mainSwitch", new JSONObject());
            root.put("heaters", new JSONArray());
            root.put("heatersActive", 0);
            root.put("aircons", new JSONArray());
            root.put("airconsActive", 0);
            root.put("curtains", new JSONArray());
            root.put("doorLock", new JSONObject());
            root.put("doorLocks", new JSONArray());
            root.put("airQuality", new JSONObject());
            root.put("fan", new JSONObject());
            root.put("airCleaner", new JSONObject());
            root.put("gas", new JSONObject());
            root.put("outlets", new JSONArray());
            root.put("outletsOn", 0);
            root.put("totalPowerW", 0.0);
            root.put("securityZones", new JSONArray());
            root.put("awayMode", new JSONObject());
            root.put("preventMode", new JSONObject());
            root.put("rawDevices", new JSONArray());

            JSONObject caps = new JSONObject();
            caps.put("hasLights", false);
            caps.put("hasDimmers", false);
            caps.put("hasMainSwitch", false);
            caps.put("hasHeaters", false);
            caps.put("hasAircons", false);
            caps.put("hasCurtains", false);
            caps.put("hasDoorLock", false);
            caps.put("hasFan", false);
            caps.put("hasAirCleaner", false);
            caps.put("hasGas", false);
            caps.put("hasOutlets", false);
            caps.put("hasAirQuality", false);
            caps.put("hasSecurityZones", false);
            caps.put("hasAwayMode", false);
            caps.put("hasPreventMode", false);
            root.put("capabilities", caps);
        } catch (Exception ignored) {}
        return root;
    }

    @Override
    public JSONArray buildDiagnosticsSchema() {
        return new JSONArray();
    }
}
