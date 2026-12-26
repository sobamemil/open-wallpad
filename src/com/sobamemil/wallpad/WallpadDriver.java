package com.sobamemil.wallpad;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.List;

/**
 * Multi-vendor wallpad driver abstraction.
 * Implementations encapsulate vendor-specific discovery, event subscriptions, and device control
 * (e.g., Commax PAM, future Kocom/Samsung/Hyundai/Bestin drivers, or generic Android tablets).
 */
public interface WallpadDriver {
    String getDriverId();
    String getVendorName();
    String getVendorLabelKo();
    String getModelLabel();
    boolean hasNativeVendorHome();
    boolean hasNativeCctv();

    void addListener(PamManager.Listener listener);
    void setCustomization(DeviceCustomization dc);
    void start();
    void stop();
    boolean isConnected();
    void loadDevices();

    List<PamManager.DeviceState> getAllDevices();
    List<PamManager.DeviceState> getDevicesByCategory(String category);
    PamManager.DeviceState findDevice(String category, int deviceNumber);
    PamManager.DeviceState getDeviceByUuid(String rootUuid);

    boolean sendCommand(String rootUuid, String subUuid, String sort, String value);
    boolean sendByDevice(String commaxDevice, int deviceNumber, String sort, String value);
    boolean sendByCategory(String category, int num, String value, String... candidateSorts);

    JSONObject buildUiSnapshot();
    JSONArray buildDiagnosticsSchema();
}

/**
 * Auto-detects the active wallpad vendor driver at runtime and falls back cleanly
 * to {@link GenericTabletDriver} on generic Android tablets.
 */
final class WallpadDriverFactory {
    static final String DRIVER_COMMAX = "commax";
    static final String DRIVER_GENERIC = "generic";
    private static final String COMMAX_PAM_PACKAGE = "com.commax.pam.service";
    private static final String COMMAX_DB_PATH = "/data/commax/app/var/cmxdb.db";

    private WallpadDriverFactory() {}

    static String selectDriverId(boolean hasCommaxPam, boolean hasCommaxDb) {
        return (hasCommaxPam || hasCommaxDb) ? DRIVER_COMMAX : DRIVER_GENERIC;
    }

    static WallpadDriver create(Context context) {
        boolean hasPam = isPackageInstalled(context, COMMAX_PAM_PACKAGE);
        boolean hasDb = isReadableFile(COMMAX_DB_PATH);
        if (DRIVER_COMMAX.equals(selectDriverId(hasPam, hasDb))) {
            return new PamManager(context);
        }
        return new GenericTabletDriver();
    }

    private static boolean isPackageInstalled(Context context, String pkg) {
        if (context == null || pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = context.getPackageManager();
            return pm != null && pm.getPackageInfo(pkg, 0) != null;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isReadableFile(String path) {
        if (path == null || path.isEmpty()) return false;
        try {
            File f = new File(path);
            return f.exists() && f.canRead();
        } catch (Exception ignored) {
            return false;
        }
    }
}
