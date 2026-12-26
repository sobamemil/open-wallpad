package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Unit + security + live loopback HTTP E2E tests for ThemePackManager & theme endpoints.
 */
public class ThemePackTest {
    private static int passed = 0;
    private static int failed = 0;

    private static final byte[] VALID_PNG_1X1 = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4, (byte) 0x89,
            0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54,
            0x78, (byte) 0x9C, 0x63, 0x00, 0x01, 0x00, 0x00, 0x05, 0x00, 0x01,
            0x0D, 0x0A, 0x2D, (byte) 0xB4,
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
            (byte) 0xAE, 0x42, 0x60, (byte) 0x82
    };

    private interface TestBody { void run() throws Exception; }

    private static final class HttpResp {
        final int code;
        final String headers;
        final String body;
        HttpResp(int code, String headers, String body) {
            this.code = code;
            this.headers = headers;
            this.body = body;
        }
    }

    public static void main(String[] args) {
        test("Valid .wptheme ZIP install, reload from disk, CSS generation, and delete", new TestBody() {
            @Override public void run() throws Exception { testValidInstallReloadAndDelete(); }
        });
        test("Security: Zip Slip, subdirectory, forbidden extension rejected", new TestBody() {
            @Override public void run() throws Exception { testZipSlipAndForbiddenExtensions(); }
        });
        test("Security: Zip Bomb (>12 MB uncompressed) rejected", new TestBody() {
            @Override public void run() throws Exception { testZipBombRejected(); }
        });
        test("Security: reserved/invalid theme IDs rejected", new TestBody() {
            @Override public void run() throws Exception { testInvalidAndReservedThemeIds(); }
        });
        test("Security: CSS injection in color token rejected", new TestBody() {
            @Override public void run() throws Exception { testCssInjectionRejected(); }
        });
        test("Security: fake PNG magic bytes rejected", new TestBody() {
            @Override public void run() throws Exception { testFakePngRejected(); }
        });
        test("Max custom themes cap (12) enforced while overwrite allowed", new TestBody() {
            @Override public void run() throws Exception { testMaxThemesCapAndOverwrite(); }
        });
        test("Disabled themes return 404 and leave six setup tabs", new TestBody() {
            @Override public void run() throws Exception { testLoopbackThemeEndpoints(false); }
        });
        test("Truncated HTTP bodies are rejected", new TestBody() {
            @Override public void run() throws Exception {
                String partial = "POST /api/config HTTP/1.1\r\nContent-Length: 5\r\n\r\n{}";
                try {
                    LocalHttpCodec.readRequest(new java.io.ByteArrayInputStream(partial.getBytes(StandardCharsets.US_ASCII)));
                    throw new AssertionError("Truncated body accepted");
                } catch (LocalHttpCodec.BadRequestException expected) {
                    check(expected.getMessage().contains("body"), "Unexpected parsing error");
                }
            }
        });
        test("Live loopback HTTP E2E: /api/themes upload/list/activate/delete & CSRF/auth guards", new TestBody() {
            @Override public void run() throws Exception { testLoopbackThemeEndpoints(true); }
        });
        System.out.println("ThemePackTest run: " + (passed + failed) + ", passed: " + passed + ", failed: " + failed);
        if (failed > 0) System.exit(1);
    }

    private static void test(String name, TestBody body) {
        try { body.run(); passed++; System.out.println("PASS: " + name); }
        catch (Throwable t) { failed++; System.out.println("FAIL: " + name + " -> " + t); t.printStackTrace(System.out); }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertRejected(ThemePackManager mgr, byte[] zipBytes, String label) {
        try {
            mgr.installThemeZip(zipBytes);
            throw new AssertionError("Expected rejection for: " + label);
        } catch (IllegalArgumentException expected) {
            // Expected
        } catch (IOException io) {
            throw new AssertionError("Expected IllegalArgumentException, got IOException for: " + label + " -> " + io);
        }
    }

    private static File createTempDir(String prefix) throws IOException {
        File dir = File.createTempFile(prefix, "");
        if (!dir.delete() || !dir.mkdirs()) {
            throw new IOException("Could not create temp dir: " + dir);
        }
        return dir;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (int i = 0; i < kids.length; i++) deleteRecursive(kids[i]);
            }
        }
        f.delete();
    }

    private static byte[] buildZip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(baos);
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            ZipEntry ze = new ZipEntry(e.getKey());
            zos.putNextEntry(ze);
            zos.write(e.getValue());
            zos.closeEntry();
        }
        zos.close();
        return baos.toByteArray();
    }

    private static String sampleManifest(String id, String name, String bgCanvas) {
        JSONObject day = new JSONObject()
                .put("bgCanvas", bgCanvas)
                .put("bgPanel", "#101828")
                .put("bgOchre", "#22D3EE")
                .put("ink", "#0F172A")
                .put("textPrimary", "#E2E8F0");
        JSONObject night = new JSONObject()
                .put("bgCanvas", "#060B16")
                .put("bgPanel", "#0B1224")
                .put("bgOchre", "#06B6D4");
        return new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("author", "Test Author")
                .put("version", "1.2.0")
                .put("description", "Custom cyber palette")
                .put("hideDefaultArt", true)
                .put("borderWidth", 2)
                .put("shadowOffset", 4)
                .put("day", day)
                .put("night", night)
                .toString();
    }

    private static void testValidInstallReloadAndDelete() throws Exception {
        File dir = createTempDir("wptheme-valid-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
            entries.put("theme.json", sampleManifest("cyber-neon", "사이버 네온", "#112233").getBytes(StandardCharsets.UTF_8));
            entries.put("hero_day.png", VALID_PNG_1X1);
            ThemePackManager.ThemePack installed = mgr.installThemeZip(buildZip(entries));
            check("cyber-neon".equals(installed.id), "Theme ID mismatch");
            check("사이버 네온".equals(installed.name), "Theme name mismatch");
            check(installed.hideDefaultArt, "hideDefaultArt must be true");
            check(installed.borderWidth == 2 && installed.shadowOffset == 4, "Border/shadow mismatch");
            check(installed.heroDayFile != null && installed.heroDayFile.isFile(), "hero_day.png must exist");

            // Reload from disk via a fresh manager instance
            ThemePackManager reloaded = new ThemePackManager(dir);
            List<ThemePackManager.ThemePack> custom = reloaded.listCustomThemes();
            check(custom.size() == 1 && "cyber-neon".equals(custom.get(0).id), "Reloaded theme list mismatch");
            ThemePackManager.ThemePack got = reloaded.getThemePack("cyber-neon");
            check(got != null && got.heroDayFile != null && got.heroDayFile.isFile(), "getThemePack failed");
            check(reloaded.getThemePack(ThemePackManager.BUILTIN_ID) == null, "Builtin must return null");

            JSONArray all = reloaded.listAllThemesJson("cyber-neon");
            check(all.length() == 2, "Expected builtin + 1 custom");
            check(ThemePackManager.BUILTIN_ID.equals(all.optJSONObject(0).optString("id")), "Builtin first");
            check(all.optJSONObject(0).optBoolean("builtin", false), "Builtin flag true");
            check(!all.optJSONObject(0).optBoolean("active", true), "Builtin inactive");
            check("cyber-neon".equals(all.optJSONObject(1).optString("id")), "Custom second");
            check(all.optJSONObject(1).optBoolean("active", false), "Custom active");
            check(all.optJSONObject(1).optBoolean("hasHeroArt", false), "hasHeroArt true");
            check("#112233".equals(all.optJSONObject(1).optString("bgCanvas")), "bgCanvas swatch mismatch");

            String dayCss = reloaded.buildWebPaletteCss("cyber-neon", "day");
            String nightCss = reloaded.buildWebPaletteCss("cyber-neon", "night");
            check(dayCss.contains("--bg:#112233"), "Day CSS missing --bg:#112233: " + dayCss);
            check(dayCss.contains("--accent:#22d3ee"), "Day CSS missing --accent:#22d3ee: " + dayCss);
            check(nightCss.contains("--bg:#060b16"), "Night CSS missing --bg:#060b16: " + nightCss);

            check(!reloaded.deleteTheme(ThemePackManager.BUILTIN_ID), "Cannot delete builtin");
            check(reloaded.deleteTheme("cyber-neon"), "Delete custom should succeed");
            check(reloaded.listCustomThemes().isEmpty(), "Custom list must be empty after delete");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testZipSlipAndForbiddenExtensions() throws Exception {
        File dir = createTempDir("wptheme-slip-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            byte[] manifest = sampleManifest("safe-theme", "Safe", "#112233").getBytes(StandardCharsets.UTF_8);

            Map<String, byte[]> slip = new LinkedHashMap<String, byte[]>();
            slip.put("theme.json", manifest);
            slip.put("../escape.json", "{}".getBytes(StandardCharsets.UTF_8));
            assertRejected(mgr, buildZip(slip), "Zip Slip ../escape.json");

            Map<String, byte[]> sub = new LinkedHashMap<String, byte[]>();
            sub.put("theme.json", manifest);
            sub.put("sub/file.json", "{}".getBytes(StandardCharsets.UTF_8));
            assertRejected(mgr, buildZip(sub), "Subdirectory sub/file.json");

            Map<String, byte[]> html = new LinkedHashMap<String, byte[]>();
            html.put("theme.json", manifest);
            html.put("evil.html", "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
            assertRejected(mgr, buildZip(html), "Forbidden .html");

            Map<String, byte[]> apk = new LinkedHashMap<String, byte[]>();
            apk.put("theme.json", manifest);
            apk.put("payload.apk", new byte[] { 0x50, 0x4B, 0x03, 0x04 });
            assertRejected(mgr, buildZip(apk), "Forbidden .apk");

            check(mgr.listCustomThemes().isEmpty(), "No themes should remain after rejections");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testZipBombRejected() throws Exception {
        File dir = createTempDir("wptheme-bomb-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            // Build 5 fake-but-header-valid PNGs totaling > 12 MB uncompressed (compresses to tiny ZIP)
            byte[] chunk = new byte[64 * 1024];
            Arrays.fill(chunk, (byte) 0);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            ZipOutputStream zos = new ZipOutputStream(baos);
            ZipEntry tj = new ZipEntry("theme.json");
            zos.putNextEntry(tj);
            zos.write(sampleManifest("bomb-test", "Bomb", "#112233").getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            for (int i = 0; i < 5; i++) {
                ZipEntry ze = new ZipEntry("card_" + i + ".png");
                zos.putNextEntry(ze);
                byte[] hdr = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };
                zos.write(hdr);
                int written = hdr.length;
                int target = 2 * 1024 * 1024 + 700 * 1024; // 2.7 MB each -> 13.5 MB total
                while (written < target) {
                    int step = Math.min(chunk.length, target - written);
                    zos.write(chunk, 0, step);
                    written += step;
                }
                zos.closeEntry();
            }
            zos.close();
            byte[] zipBytes = baos.toByteArray();
            check(zipBytes.length < ThemePackManager.MAX_ZIP_BYTES, "Bomb ZIP should compress well under 4 MB");
            assertRejected(mgr, zipBytes, "Zip Bomb > 12 MB uncompressed");
            check(mgr.listCustomThemes().isEmpty(), "Temp dir cleaned and nothing installed");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testInvalidAndReservedThemeIds() throws Exception {
        File dir = createTempDir("wptheme-ids-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            String[] badIds = new String[] { "ligne_claire", "default", "../bad", "UPPER", "a", "has space" };
            for (int i = 0; i < badIds.length; i++) {
                Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
                entries.put("theme.json", sampleManifest(badIds[i], "Bad", "#112233").getBytes(StandardCharsets.UTF_8));
                assertRejected(mgr, buildZip(entries), "Invalid/reserved ID: " + badIds[i]);
            }
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testCssInjectionRejected() throws Exception {
        File dir = createTempDir("wptheme-css-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            String evil = new JSONObject()
                    .put("id", "evil-css")
                    .put("name", "Evil")
                    .put("day", new JSONObject().put("bgCanvas", "#112233;background:url(x)"))
                    .toString();
            Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
            entries.put("theme.json", evil.getBytes(StandardCharsets.UTF_8));
            assertRejected(mgr, buildZip(entries), "CSS injection in color token");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testFakePngRejected() throws Exception {
        File dir = createTempDir("wptheme-png-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
            entries.put("theme.json", sampleManifest("fake-img", "Fake", "#112233").getBytes(StandardCharsets.UTF_8));
            entries.put("hero_day.png", "not actually a png file".getBytes(StandardCharsets.UTF_8));
            assertRejected(mgr, buildZip(entries), "Fake PNG magic bytes");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testMaxThemesCapAndOverwrite() throws Exception {
        File dir = createTempDir("wptheme-cap-");
        try {
            ThemePackManager mgr = new ThemePackManager(dir);
            for (int i = 0; i < ThemePackManager.MAX_CUSTOM_THEMES; i++) {
                Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
                entries.put("theme.json", sampleManifest("pack-" + i, "Pack " + i, "#223344").getBytes(StandardCharsets.UTF_8));
                mgr.installThemeZip(buildZip(entries));
            }
            check(mgr.listCustomThemes().size() == ThemePackManager.MAX_CUSTOM_THEMES, "Should hold 12 themes");

            // 13th distinct ID rejected
            Map<String, byte[]> extra = new LinkedHashMap<String, byte[]>();
            extra.put("theme.json", sampleManifest("pack-extra", "Extra", "#223344").getBytes(StandardCharsets.UTF_8));
            assertRejected(mgr, buildZip(extra), "13th custom theme");

            // Overwriting existing ID allowed
            Map<String, byte[]> overwrite = new LinkedHashMap<String, byte[]>();
            overwrite.put("theme.json", sampleManifest("pack-0", "Pack 0 Updated", "#556677").getBytes(StandardCharsets.UTF_8));
            ThemePackManager.ThemePack updated = mgr.installThemeZip(buildZip(overwrite));
            check("Pack 0 Updated".equals(updated.name), "Overwrite should update name");
            check(mgr.listCustomThemes().size() == ThemePackManager.MAX_CUSTOM_THEMES, "Count remains 12");
        } finally {
            deleteRecursive(dir);
        }
    }

    private static void testLoopbackThemeEndpoints(boolean enabled) throws Exception {
        File dir = createTempDir("wptheme-http-");
        final ThemePackManager mgr = new ThemePackManager(dir);
        final String[] activeRef = new String[] { Config.DEFAULT_THEME_PACK };
        LocalConfigServer.HostAdapter host = new LocalConfigServer.HostAdapter() {
            @Override public String getSetupPin() { return "482917"; }
            @Override public String regenerateSetupPin() { return "937152"; }
            @Override public JSONObject getSafeConfigJson() { return new JSONObject().put("themePack", activeRef[0]); }
            @Override public boolean applyConfigUpdate(JSONObject update) { return true; }
            @Override public JSONObject getPamDevicesJson() { return new JSONObject(); }
            @Override public JSONObject getHaCatalogJson() { return new JSONObject(); }
            @Override public JSONObject getUpdaterStatusJson() { return new JSONObject(); }
            @Override public JSONObject checkUpdateNow() { return new JSONObject(); }
            @Override public JSONObject startUpdateInstall() { return new JSONObject(); }
            @Override public String getAppVersion() { return "1.0.0"; }
            @Override public String resetToDefaults() { return "246813"; }
            @Override public JSONObject getDiagnosticsJson() { return new JSONObject(); }
            @Override public JSONObject getCrashReportJson() { return new JSONObject(); }
            @Override public JSONObject sendCrashReport() { return new JSONObject(); }
            @Override public void clearCrashReport() {}
            @Override public String getThemePack() { return activeRef[0]; }
            @Override public String getEffTheme() { return "day"; }
            @Override public String setCustomSetupPin(String pin) { return Config.validateCustomSetupPin(pin); }
            @Override public JSONObject getThemesListJson() {
                return new JSONObject()
                        .put("ok", true)
                        .put("activeTheme", activeRef[0])
                        .put("themes", mgr.listAllThemesJson(activeRef[0]))
                        .put("palette", getWebThemePaletteMap());
            }
            @Override public JSONObject uploadThemeZip(byte[] zipBytes) {
                try {
                    ThemePackManager.ThemePack p = mgr.installThemeZip(zipBytes);
                    activeRef[0] = p.id;
                    return new JSONObject()
                            .put("ok", true)
                            .put("theme", p.toSummaryJson(true))
                            .put("activeTheme", p.id)
                            .put("themes", mgr.listAllThemesJson(p.id))
                            .put("palette", getWebThemePaletteMap());
                } catch (Exception e) {
                    return new JSONObject().put("ok", false).put("error", e.getMessage());
                }
            }
            @Override public boolean activateThemePack(String themeId) {
                if (ThemePackManager.BUILTIN_ID.equals(themeId)) {
                    activeRef[0] = ThemePackManager.BUILTIN_ID;
                    return true;
                }
                if (mgr.getThemePack(themeId) == null) return false;
                activeRef[0] = themeId;
                return true;
            }
            @Override public boolean deleteThemePack(String themeId) {
                boolean ok = mgr.deleteTheme(themeId);
                if (ok && activeRef[0].equals(themeId)) {
                    activeRef[0] = ThemePackManager.BUILTIN_ID;
                }
                return ok;
            }
            @Override public String getWebThemePaletteCss() {
                return mgr.buildWebPaletteCss(activeRef[0], "day");
            }
            @Override public JSONObject getWebThemePaletteMap() {
                return mgr.buildWebPaletteMap(activeRef[0], "day");
            }
        };

        LocalConfigServer srv = new LocalConfigServer(host, InetAddress.getByName("127.0.0.1"), 0, true);
        if (enabled || Config.FEATURE_THEME_PACKS) srv.setThemePacksEnabled(enabled);
        srv.startBlockingBind();
        try {
            int port = srv.getPort();
            Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
            entries.put("theme.json", sampleManifest("sunset-gold", "선셋 골드", "#2B193D").getBytes(StandardCharsets.UTF_8));
            entries.put("hero_day.png", VALID_PNG_1X1);
            byte[] zipBytes = buildZip(entries);

            if (!enabled) {
                HttpResp page = sendHttp(port, "GET", "/", null, null, null);
                check(page.code == 200 && page.body.split("data-tab=\"", -1).length == 7, "Expected six tabs");
                check(!page.body.contains("tThemes") && !page.body.contains("테마 팩")
                        && !page.body.contains("/api/themes") && !page.body.contains("btnUploadTheme"),
                        "Theme markup or scripts still exposed");
                check(page.body.contains("applyThemeCss(s.effTheme"), "Day/night sync missing");
                check(sendHttp(port, "GET", "/api/themes", null, null, null).code == 404, "List exposed");
                check(sendHttp(port, "POST", "/api/themes/upload", zipBytes, "application/octet-stream", null).code == 404,
                        "Upload exposed");
                check(sendHeadersOnly(port, "POST", "/api/themes/upload", LocalHttpCodec.MAX_THEME_UPLOAD_BYTES,
                        "text/plain", null).code == 404, "Disabled upload must skip body and content type checks");
                for (String action : new String[]{"activate", "delete"}) {
                    check(sendHttp(port, "POST", "/api/themes/" + action, null, "application/json", null).code == 404,
                            action + " exposed");
                }
                return;
            }

            // Unauthenticated -> 401
            check(sendHttp(port, "POST", "/api/themes/upload", zipBytes, "application/octet-stream", null).code == 401,
                    "Unauthenticated upload must return 401");
            // Wrong Content-Type -> 415
            check(sendHttp(port, "POST", "/api/themes/upload", zipBytes, "text/plain", null).code == 415,
                    "text/plain upload must return 415");
            // Cross-site Sec-Fetch-Site -> 403
            check(sendHttp(port, "POST", "/api/themes/upload", zipBytes, "application/octet-stream",
                    "Sec-Fetch-Site: cross-site").code == 403,
                    "cross-site upload must return 403");

            // Login
            HttpResp auth = sendHttp(port, "POST", "/api/auth",
                    "{\"pin\":\"482917\"}".getBytes(StandardCharsets.UTF_8), "application/json", null);
            check(auth.code == 200, "Auth should succeed");
            String cookie = "";
            for (String line : auth.headers.split("\r\n")) {
                if (line.toLowerCase(Locale.US).startsWith("set-cookie:")) {
                    cookie = line.substring(11).trim().split(";")[0];
                }
            }
            check(!cookie.isEmpty(), "Session cookie must be issued");

            // Authenticated upload -> 200 & auto-activated
            HttpResp up = sendHttp(port, "POST", "/api/themes/upload", zipBytes, "application/octet-stream",
                    "Cookie: " + cookie + "\r\nSec-Fetch-Site: same-origin");
            check(up.code == 200, "Authenticated upload must return 200, got " + up.code + " body=" + up.body);
            JSONObject upJson = new JSONObject(up.body);
            check(upJson.optBoolean("ok", false), "Upload response ok=true");
            check("sunset-gold".equals(upJson.optString("activeTheme")), "Auto-activated sunset-gold");

            // GET /api/themes returns it
            HttpResp list = sendHttp(port, "GET", "/api/themes", null, null, "Cookie: " + cookie);
            check(list.code == 200 && list.body.contains("sunset-gold"), "GET /api/themes must include sunset-gold");

            // GET / HTML contains custom theme CSS color token
            HttpResp index = sendHttp(port, "GET", "/", null, null, null);
            check(index.code == 200 && index.body.contains("#2b193d"), "GET / HTML must contain custom --bg:#2b193d");

            check(index.body.contains("data-tab=\"tThemes\"") && index.body.contains("id=\"tThemes\"")
                    && index.body.contains("btnUploadTheme"), "Theme controls missing");

            // GET /api/state contains themePalette
            HttpResp st = sendHttp(port, "GET", "/api/state", null, null, "Cookie: " + cookie);
            check(st.code == 200 && st.body.contains("\"themePalette\"") && st.body.contains("#2b193d"),
                    "GET /api/state must include themePalette");

            // Activate back to ligne_claire
            HttpResp act = sendHttp(port, "POST", "/api/themes/activate",
                    "{\"id\":\"ligne_claire\"}".getBytes(StandardCharsets.UTF_8), "application/json",
                    "Cookie: " + cookie);
            check(act.code == 200 && "ligne_claire".equals(new JSONObject(act.body).optString("activeTheme")),
                    "Activate back to ligne_claire must succeed");

            // Delete custom theme
            HttpResp del = sendHttp(port, "POST", "/api/themes/delete",
                    "{\"id\":\"sunset-gold\"}".getBytes(StandardCharsets.UTF_8), "application/json",
                    "Cookie: " + cookie);
            check(del.code == 200 && !del.body.contains("sunset-gold"),
                    "Delete sunset-gold must remove it from list");

            // Non-upload route > 256 KB still rejected with 413 (send headers only to avoid TCP RST race on immediate close)
            int tooBigLen = LocalHttpCodec.MAX_BODY_BYTES + 128;
            HttpResp tooBig = sendHeadersOnly(port, "POST", "/api/config", tooBigLen, "application/json", "Cookie: " + cookie);
            check(tooBig.code == 413, "Oversized /api/config must still return 413, got " + tooBig.code);
            // Upload route > 4 MB rejected with 413
            HttpResp tooBigTheme = sendHeadersOnly(port, "POST", "/api/themes/upload",
                    LocalHttpCodec.MAX_THEME_UPLOAD_BYTES + 1, "application/octet-stream", "Cookie: " + cookie);
            check(tooBigTheme.code == 413, "Oversized /api/themes/upload (>4MB) must return 413, got " + tooBigTheme.code);
            // Direct codec check: POST /api/themes/upload allows > 256 KB (e.g. 300 KB)
            byte[] medium = new byte[300 * 1024];
            String mediumReq = "POST /api/themes/upload HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/octet-stream\r\nContent-Length: "
                    + medium.length + "\r\n\r\n";
            ByteArrayOutputStream rawReq = new ByteArrayOutputStream();
            rawReq.write(mediumReq.getBytes(StandardCharsets.US_ASCII));
            rawReq.write(medium);
            LocalHttpCodec.HttpRequest parsed = LocalHttpCodec.readRequest(new java.io.ByteArrayInputStream(rawReq.toByteArray()), true);
            check(parsed != null && parsed.body.length == medium.length, "Codec must allow 300 KB on /api/themes/upload");
        } finally {
            srv.stop();
            deleteRecursive(dir);
        }
    }

    private static HttpResp sendHeadersOnly(int port, String method, String path, int contentLen,
                                            String contentType, String extraHeaders) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        try {
            s.setSoTimeout(4000);
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1:")
                    .append(port).append("\r\n");
            if (extraHeaders != null && !extraHeaders.isEmpty()) req.append(extraHeaders).append("\r\n");
            if (contentType != null && !contentType.isEmpty()) {
                req.append("Content-Type: ").append(contentType).append("\r\n");
            }
            req.append("Content-Length: ").append(contentLen).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            InputStream in = s.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            int split = raw.indexOf("\r\n\r\n");
            String hdrs = split >= 0 ? raw.substring(0, split) : raw;
            String respBody = split >= 0 ? raw.substring(split + 4) : "";
            int sp1 = hdrs.indexOf(' ');
            int sp2 = hdrs.indexOf(' ', sp1 + 1);
            int code = (sp1 > 0 && sp2 > sp1) ? Integer.parseInt(hdrs.substring(sp1 + 1, sp2).trim()) : 0;
            return new HttpResp(code, hdrs, respBody);
        } finally {
            s.close();
        }
    }

    private static HttpResp sendHttp(int port, String method, String path, byte[] body,
                                     String contentType, String extraHeaders) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        try {
            s.setSoTimeout(4000);
            byte[] payload = body == null ? new byte[0] : body;
            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\nHost: 127.0.0.1:")
                    .append(port).append("\r\n");
            if (extraHeaders != null && !extraHeaders.isEmpty()) req.append(extraHeaders).append("\r\n");
            if (contentType != null && !contentType.isEmpty()) {
                req.append("Content-Type: ").append(contentType).append("\r\n");
            }
            if (payload.length > 0 || "POST".equals(method)) {
                req.append("Content-Length: ").append(payload.length).append("\r\n");
            }
            req.append("Connection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload.length > 0) out.write(payload);
            out.flush();

            InputStream in = s.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
            String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            int split = raw.indexOf("\r\n\r\n");
            String hdrs = split >= 0 ? raw.substring(0, split) : raw;
            String respBody = split >= 0 ? raw.substring(split + 4) : "";
            int sp1 = hdrs.indexOf(' ');
            int sp2 = hdrs.indexOf(' ', sp1 + 1);
            int code = (sp1 > 0 && sp2 > sp1) ? Integer.parseInt(hdrs.substring(sp1 + 1, sp2).trim()) : 0;
            return new HttpResp(code, hdrs, respBody);
        } finally {
            s.close();
        }
    }
}
