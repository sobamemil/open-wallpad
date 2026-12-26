package com.sobamemil.wallpad;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Pure Java 8 dynamic custom theme pack (.wptheme ZIP) manager.
 * Zero Android imports so JVM unit tests run directly against production logic.
 */
public class ThemePackManager {
    public static final String BUILTIN_ID = "ligne_claire";
    public static final String BUILTIN_NAME = "기본 (리뉴 클레르)";

    public static final int MAX_ZIP_BYTES = 4 * 1024 * 1024;
    public static final int MAX_ENTRIES = 16;
    public static final int MAX_UNCOMPRESSED_BYTES = 12 * 1024 * 1024;
    public static final int MAX_THEME_JSON_BYTES = 64 * 1024;
    public static final int MAX_IMAGE_BYTES = 3 * 1024 * 1024;
    public static final int MAX_CUSTOM_THEMES = 12;

    private static final Pattern ENTRY_NAME_PATTERN =
            Pattern.compile("^[a-z0-9][a-z0-9_-]{0,47}\\.(json|png|webp|jpg)$");
    private static final Pattern THEME_ID_PATTERN =
            Pattern.compile("^[a-z0-9][a-z0-9_-]{1,31}$");
    private static final Pattern HEX_COLOR_PATTERN =
            Pattern.compile("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$");

    private static final String[] COLOR_TOKEN_KEYS = new String[] {
            "bgCanvas", "paperDot", "bgPanel", "bgPanelAlt", "bgInset",
            "ink", "shadowInk", "bgOchre", "ochreInk", "bgOnAmber",
            "bgSage", "bgSky", "bgCoral", "textPrimary", "textSecondary",
            "textMuted", "accentAmber", "accentEmerald", "accentSky", "accentCoral",
            "bulbOffFill", "bulbCapFill", "badgeBg", "heroCaptionBg",
            "lightOnTop", "lightOnBot", "toastWarnBg"
    };

    private static final Set<String> COLOR_TOKEN_KEY_SET =
            Collections.unmodifiableSet(new HashSet<String>(Arrays.asList(COLOR_TOKEN_KEYS)));

    private static final Map<String, String> BUILTIN_DAY_TOKENS;
    private static final Map<String, String> BUILTIN_NIGHT_TOKENS;

    static {
        Map<String, String> day = new LinkedHashMap<String, String>();
        day.put("bgCanvas", "#FAF6EB");
        day.put("paperDot", "#E8DFCB");
        day.put("bgPanel", "#FFFFFF");
        day.put("bgPanelAlt", "#F3EFE2");
        day.put("bgInset", "#F6F2E6");
        day.put("ink", "#1C1917");
        day.put("shadowInk", "#1C1917");
        day.put("bgOchre", "#F7DF75");
        day.put("ochreInk", "#1C1917");
        day.put("bgOnAmber", "#FFF5B8");
        day.put("bgSage", "#E9F5E1");
        day.put("bgSky", "#D8EEFA");
        day.put("bgCoral", "#FCD9CC");
        day.put("textPrimary", "#1C1917");
        day.put("textSecondary", "#4B4640");
        day.put("textMuted", "#706A60");
        day.put("accentAmber", "#E5A910");
        day.put("accentEmerald", "#2E7D32");
        day.put("accentSky", "#1565C0");
        day.put("accentCoral", "#B93815");
        day.put("bulbOffFill", "#FFFFFF");
        day.put("bulbCapFill", "#D6D3D1");
        day.put("badgeBg", "#FFFFFF");
        day.put("heroCaptionBg", "#F0FFFFFF");
        day.put("lightOnTop", "#FFFDF0");
        day.put("lightOnBot", "#FAE078");
        day.put("toastWarnBg", "#991B1B");
        BUILTIN_DAY_TOKENS = Collections.unmodifiableMap(day);

        Map<String, String> night = new LinkedHashMap<String, String>();
        night.put("bgCanvas", "#141B2D");
        night.put("paperDot", "#1E2944");
        night.put("bgPanel", "#1F2A44");
        night.put("bgPanelAlt", "#283454");
        night.put("bgInset", "#182136");
        night.put("ink", "#070A12");
        night.put("shadowInk", "#05070D");
        night.put("bgOchre", "#E6B84C");
        night.put("ochreInk", "#171410");
        night.put("bgOnAmber", "#3B301B");
        night.put("bgSage", "#1D3835");
        night.put("bgSky", "#213656");
        night.put("bgCoral", "#482428");
        night.put("textPrimary", "#F5F1E2");
        night.put("textSecondary", "#C6D0E8");
        night.put("textMuted", "#8E9BBD");
        night.put("accentAmber", "#F5C84B");
        night.put("accentEmerald", "#56C689");
        night.put("accentSky", "#70B5F0");
        night.put("accentCoral", "#F28264");
        night.put("bulbOffFill", "#2B3654");
        night.put("bulbCapFill", "#4A5678");
        night.put("badgeBg", "#182136");
        night.put("heroCaptionBg", "#EB182136");
        night.put("lightOnTop", "#4B3C1B");
        night.put("lightOnBot", "#2D2312");
        night.put("toastWarnBg", "#7F1D1D");
        BUILTIN_NIGHT_TOKENS = Collections.unmodifiableMap(night);
    }

    public static final class ThemePack {
        public final String id;
        public final String name;
        public final String author;
        public final String version;
        public final String description;
        public final boolean hideDefaultArt;
        public final int borderWidth;
        public final int shadowOffset;
        public final Map<String, String> dayHex;
        public final Map<String, String> nightHex;
        public final File heroDayFile;
        public final File heroNightFile;
        public final File packDir;

        public ThemePack(String id, String name, String author, String version, String description,
                         boolean hideDefaultArt, int borderWidth, int shadowOffset,
                         Map<String, String> dayHex, Map<String, String> nightHex,
                         File heroDayFile, File heroNightFile, File packDir) {
            this.id = id;
            this.name = name;
            this.author = author;
            this.version = version;
            this.description = description;
            this.hideDefaultArt = hideDefaultArt;
            this.borderWidth = borderWidth;
            this.shadowOffset = shadowOffset;
            this.dayHex = Collections.unmodifiableMap(new LinkedHashMap<String, String>(dayHex));
            this.nightHex = Collections.unmodifiableMap(new LinkedHashMap<String, String>(nightHex));
            this.heroDayFile = heroDayFile;
            this.heroNightFile = heroNightFile;
            this.packDir = packDir;
        }

        public JSONObject toSummaryJson() {
            return toSummaryJson(false);
        }

        public JSONObject toSummaryJson(boolean active) {
            JSONObject o = new JSONObject();
            putSafe(o, "id", id);
            putSafe(o, "name", name);
            putSafe(o, "author", author);
            putSafe(o, "version", version);
            putSafe(o, "description", description);
            putSafe(o, "builtin", Boolean.FALSE);
            putSafe(o, "hideDefaultArt", Boolean.valueOf(hideDefaultArt));
            putSafe(o, "borderWidth", Integer.valueOf(borderWidth));
            putSafe(o, "shadowOffset", Integer.valueOf(shadowOffset));
            putSafe(o, "hasHeroArt", Boolean.valueOf(heroDayFile != null || heroNightFile != null));
            putSafe(o, "bgCanvas", colorOr(dayHex, "bgCanvas", BUILTIN_DAY_TOKENS.get("bgCanvas")));
            putSafe(o, "bgPanel", colorOr(dayHex, "bgPanel", BUILTIN_DAY_TOKENS.get("bgPanel")));
            putSafe(o, "bgOchre", colorOr(dayHex, "bgOchre", BUILTIN_DAY_TOKENS.get("bgOchre")));
            putSafe(o, "ink", colorOr(dayHex, "ink", BUILTIN_DAY_TOKENS.get("ink")));
            putSafe(o, "active", Boolean.valueOf(active));
            return o;
        }
    }

    private final File themesDir;

    public ThemePackManager(File themesDir) {
        this.themesDir = themesDir;
    }

    public static boolean isValidThemeId(String id) {
        return id != null && THEME_ID_PATTERN.matcher(id).matches();
    }

    public static boolean isValidHexColor(String hex) {
        return hex != null && HEX_COLOR_PATTERN.matcher(hex).matches();
    }

    public static int parseHexColor(String hex, int fallback) {
        if (!isValidHexColor(hex)) return fallback;
        String raw = hex.substring(1);
        try {
            long val = Long.parseLong(raw, 16);
            if (raw.length() == 6) {
                return (int) (0xFF000000L | val);
            }
            return (int) val;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public synchronized List<ThemePack> listCustomThemes() {
        List<ThemePack> out = new ArrayList<ThemePack>();
        if (themesDir == null || !themesDir.isDirectory()) return out;
        File[] children = themesDir.listFiles();
        if (children == null) return out;
        for (int i = 0; i < children.length; i++) {
            File dir = children[i];
            if (dir == null || !dir.isDirectory()) continue;
            String name = dir.getName();
            if (name.startsWith(".") || !isValidThemeId(name) || isReservedId(name)) continue;
            ThemePack pack = loadPackFromDir(dir);
            if (pack != null && pack.id.equals(name)) {
                out.add(pack);
            }
        }
        Collections.sort(out, new Comparator<ThemePack>() {
            @Override
            public int compare(ThemePack a, ThemePack b) {
                return a.id.compareTo(b.id);
            }
        });
        return out;
    }

    public synchronized ThemePack getThemePack(String id) {
        if (id == null) return null;
        String clean = id.trim().toLowerCase(Locale.US);
        if (isReservedId(clean) || !isValidThemeId(clean)) return null;
        if (themesDir == null || !themesDir.isDirectory()) return null;
        File packDir = new File(themesDir, clean);
        if (!packDir.isDirectory()) return null;
        try {
            String baseCanon = themesDir.getCanonicalPath() + File.separator;
            if (!packDir.getCanonicalPath().startsWith(baseCanon)) return null;
        } catch (IOException e) {
            return null;
        }
        ThemePack pack = loadPackFromDir(packDir);
        return (pack != null && pack.id.equals(clean)) ? pack : null;
    }

    public synchronized ThemePack installThemeZip(byte[] zipBytes) throws IllegalArgumentException, IOException {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new IllegalArgumentException("Empty theme pack archive");
        }
        if (zipBytes.length > MAX_ZIP_BYTES) {
            throw new IllegalArgumentException("Theme pack exceeds 4 MB limit");
        }
        if (themesDir == null) {
            throw new IOException("Themes directory is not configured");
        }
        if (!themesDir.exists() && !themesDir.mkdirs()) {
            throw new IOException("Failed to create themes directory");
        }

        String token = UUID.randomUUID().toString().replace("-", "");
        File stagingDir = new File(themesDir, ".tmp_" + token);
        if (!stagingDir.mkdirs()) {
            throw new IOException("Failed to create staging directory");
        }
        File backupDir = null;
        boolean installed = false;
        try {
            String stagingCanon = stagingDir.getCanonicalPath() + File.separator;
            Set<String> seenNames = new HashSet<String>();
            int entryCount = 0;
            long totalBytes = 0L;
            byte[] themeJsonBytes = null;

            ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes));
            try {
                ZipEntry entry;
                byte[] buf = new byte[8192];
                while ((entry = zis.getNextEntry()) != null) {
                    entryCount++;
                    if (entryCount > MAX_ENTRIES) {
                        throw new IllegalArgumentException("Theme pack has too many entries (max " + MAX_ENTRIES + ")");
                    }
                    if (entry.isDirectory()) {
                        throw new IllegalArgumentException("Directories are not allowed in theme pack");
                    }
                    String entryName = entry.getName();
                    if (entryName == null || !ENTRY_NAME_PATTERN.matcher(entryName).matches()
                            || entryName.contains("..") || entryName.contains("/") || entryName.contains("\\")) {
                        throw new IllegalArgumentException("Invalid entry filename: " + sanitizeForError(entryName));
                    }
                    if (!seenNames.add(entryName)) {
                        throw new IllegalArgumentException("Duplicate entry filename: " + entryName);
                    }

                    boolean isJson = entryName.endsWith(".json");
                    if (isJson && !"theme.json".equals(entryName)) {
                        throw new IllegalArgumentException("Only theme.json is allowed as a JSON entry");
                    }

                    File dest = new File(stagingDir, entryName);
                    String destCanon = dest.getCanonicalPath();
                    if (!destCanon.startsWith(stagingCanon)) {
                        throw new IllegalArgumentException("Path traversal detected in theme pack");
                    }

                    long entryMax = isJson ? MAX_THEME_JSON_BYTES : MAX_IMAGE_BYTES;
                    long entryBytes = 0L;
                    if (isJson) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
                        int n;
                        while ((n = zis.read(buf)) > 0) {
                            entryBytes += n;
                            totalBytes += n;
                            if (entryBytes > entryMax) {
                                throw new IllegalArgumentException("theme.json exceeds 64 KB limit");
                            }
                            if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                                throw new IllegalArgumentException("Theme pack exceeds 12 MB uncompressed limit");
                            }
                            baos.write(buf, 0, n);
                        }
                        themeJsonBytes = baos.toByteArray();
                        FileOutputStream fos = new FileOutputStream(dest);
                        try {
                            fos.write(themeJsonBytes);
                            fos.flush();
                        } finally {
                            fos.close();
                        }
                    } else {
                        String ext = entryName.substring(entryName.lastIndexOf('.') + 1);
                        byte[] header = new byte[12];
                        int headerLen = 0;
                        FileOutputStream fos = new FileOutputStream(dest);
                        try {
                            int n;
                            while ((n = zis.read(buf)) > 0) {
                                entryBytes += n;
                                totalBytes += n;
                                if (entryBytes > entryMax) {
                                    throw new IllegalArgumentException("Image exceeds 3 MB limit: " + entryName);
                                }
                                if (totalBytes > MAX_UNCOMPRESSED_BYTES) {
                                    throw new IllegalArgumentException("Theme pack exceeds 12 MB uncompressed limit");
                                }
                                if (headerLen < header.length) {
                                    int copy = Math.min(n, header.length - headerLen);
                                    System.arraycopy(buf, 0, header, headerLen, copy);
                                    headerLen += copy;
                                }
                                fos.write(buf, 0, n);
                            }
                            fos.flush();
                        } finally {
                            fos.close();
                        }
                        if (!hasValidImageMagic(ext, header, headerLen)) {
                            throw new IllegalArgumentException("Invalid or corrupted image file: " + entryName);
                        }
                    }
                    zis.closeEntry();
                }
            } finally {
                zis.close();
            }

            if (themeJsonBytes == null) {
                throw new IllegalArgumentException("Theme pack is missing theme.json");
            }
            ParsedManifest manifest = parseManifestStrict(new String(themeJsonBytes, StandardCharsets.UTF_8));
            File targetDir = new File(themesDir, manifest.id);
            String themesCanon = themesDir.getCanonicalPath() + File.separator;
            if (!targetDir.getCanonicalPath().startsWith(themesCanon)) {
                throw new IllegalArgumentException("Invalid theme target path");
            }

            boolean replacing = targetDir.exists();
            if (!replacing && listCustomThemes().size() >= MAX_CUSTOM_THEMES) {
                throw new IllegalArgumentException("Maximum number of custom themes reached (" + MAX_CUSTOM_THEMES + ")");
            }

            if (replacing) {
                backupDir = new File(themesDir, ".bak_" + manifest.id + "_" + token);
                if (!targetDir.renameTo(backupDir)) {
                    throw new IOException("Failed to prepare existing theme for replacement");
                }
            }
            if (!stagingDir.renameTo(targetDir)) {
                if (backupDir != null && backupDir.exists()) {
                    backupDir.renameTo(targetDir);
                }
                throw new IOException("Failed to finalize theme installation");
            }
            installed = true;
            if (backupDir != null) {
                deleteRecursive(backupDir);
                backupDir = null;
            }
            ThemePack pack = buildThemePack(manifest, targetDir);
            if (pack == null) {
                throw new IOException("Failed to reload installed theme pack");
            }
            return pack;
        } finally {
            if (!installed && stagingDir.exists()) {
                deleteRecursive(stagingDir);
            }
            if (backupDir != null && backupDir.exists()) {
                deleteRecursive(backupDir);
            }
        }
    }

    public synchronized boolean deleteTheme(String id) {
        if (id == null) return false;
        String clean = id.trim().toLowerCase(Locale.US);
        if (isReservedId(clean) || !isValidThemeId(clean)) return false;
        if (themesDir == null || !themesDir.isDirectory()) return false;
        File targetDir = new File(themesDir, clean);
        if (!targetDir.isDirectory()) return false;
        try {
            String baseCanon = themesDir.getCanonicalPath() + File.separator;
            if (!targetDir.getCanonicalPath().startsWith(baseCanon)) return false;
        } catch (IOException e) {
            return false;
        }
        return deleteRecursive(targetDir);
    }

    public JSONArray listAllThemesJson(String activeId) {
        String active = (activeId == null || activeId.trim().isEmpty())
                ? BUILTIN_ID : activeId.trim().toLowerCase(Locale.US);
        List<ThemePack> custom = listCustomThemes();
        boolean activeExists = BUILTIN_ID.equals(active);
        if (!activeExists) {
            for (int i = 0; i < custom.size(); i++) {
                if (custom.get(i).id.equals(active)) {
                    activeExists = true;
                    break;
                }
            }
        }
        if (!activeExists) active = BUILTIN_ID;

        JSONArray arr = new JSONArray();
        JSONObject builtin = new JSONObject();
        putSafe(builtin, "id", BUILTIN_ID);
        putSafe(builtin, "name", BUILTIN_NAME);
        putSafe(builtin, "author", "Open Wallpad");
        putSafe(builtin, "version", "1.0.0");
        putSafe(builtin, "description", "기본 리뉴 클레르 일러스트 테마");
        putSafe(builtin, "builtin", Boolean.TRUE);
        putSafe(builtin, "hideDefaultArt", Boolean.FALSE);
        putSafe(builtin, "borderWidth", Integer.valueOf(3));
        putSafe(builtin, "shadowOffset", Integer.valueOf(3));
        putSafe(builtin, "hasHeroArt", Boolean.TRUE);
        putSafe(builtin, "bgCanvas", BUILTIN_DAY_TOKENS.get("bgCanvas"));
        putSafe(builtin, "bgPanel", BUILTIN_DAY_TOKENS.get("bgPanel"));
        putSafe(builtin, "bgOchre", BUILTIN_DAY_TOKENS.get("bgOchre"));
        putSafe(builtin, "ink", BUILTIN_DAY_TOKENS.get("ink"));
        putSafe(builtin, "active", Boolean.valueOf(BUILTIN_ID.equals(active)));
        arr.put(builtin);

        for (int i = 0; i < custom.size(); i++) {
            ThemePack p = custom.get(i);
            arr.put(p.toSummaryJson(p.id.equals(active)));
        }
        return arr;
    }

    public String buildWebPaletteCss(String themeId, String effTheme) {
        JSONObject map = buildWebPaletteMap(themeId, effTheme);
        String[] keys = new String[] {
                "--bg", "--card", "--ink", "--muted", "--accent", "--accent-ink",
                "--ok", "--bad", "--line", "--alt", "--input-bg", "--badge-bg",
                "--ok-bg", "--bad-bg"
        };
        StringBuilder sb = new StringBuilder(256);
        for (int i = 0; i < keys.length; i++) {
            String k = keys[i];
            String v = map.optString(k, "");
            if (v.isEmpty()) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(k).append(':').append(v);
        }
        return sb.toString();
    }

    public JSONObject buildWebPaletteMap(String themeId, String effTheme) {
        boolean night = "night".equalsIgnoreCase(effTheme);
        ThemePack pack = getThemePack(themeId);
        if (pack == null) {
            return buildBuiltinWebPaletteMap(night);
        }
        Map<String, String> tokens = night ? pack.nightHex : pack.dayHex;
        Map<String, String> fallback = night ? BUILTIN_NIGHT_TOKENS : BUILTIN_DAY_TOKENS;
        JSONObject out = new JSONObject();
        putSafe(out, "--bg", toCssColor(colorOr(tokens, "bgCanvas", fallback.get("bgCanvas"))));
        putSafe(out, "--card", toCssColor(colorOr(tokens, "bgPanel", fallback.get("bgPanel"))));
        putSafe(out, "--ink", toCssColor(colorOr(tokens, "textPrimary", fallback.get("textPrimary"))));
        putSafe(out, "--muted", toCssColor(colorOr(tokens, "textMuted", fallback.get("textMuted"))));
        putSafe(out, "--accent", toCssColor(colorOr(tokens, "bgOchre", fallback.get("bgOchre"))));
        putSafe(out, "--accent-ink", toCssColor(colorOr(tokens, "ochreInk", fallback.get("ochreInk"))));
        putSafe(out, "--ok", toCssColor(colorOr(tokens, "accentEmerald", fallback.get("accentEmerald"))));
        putSafe(out, "--bad", toCssColor(colorOr(tokens, "accentCoral", fallback.get("accentCoral"))));
        putSafe(out, "--line", toCssColor(colorOr(tokens, "ink", fallback.get("ink"))));
        putSafe(out, "--alt", toCssColor(colorOr(tokens, "bgPanelAlt", fallback.get("bgPanelAlt"))));
        putSafe(out, "--input-bg", toCssColor(colorOr(tokens, "bgInset", fallback.get("bgInset"))));
        putSafe(out, "--badge-bg", toCssColor(colorOr(tokens, "badgeBg", fallback.get("badgeBg"))));
        putSafe(out, "--ok-bg", toCssColor(colorOr(tokens, "bgSage", fallback.get("bgSage"))));
        putSafe(out, "--bad-bg", toCssColor(colorOr(tokens, "bgCoral", fallback.get("bgCoral"))));
        return out;
    }

    private static JSONObject buildBuiltinWebPaletteMap(boolean night) {
        JSONObject out = new JSONObject();
        if (night) {
            putSafe(out, "--bg", "#0f172a");
            putSafe(out, "--card", "#1b263b");
            putSafe(out, "--ink", "#f1ede3");
            putSafe(out, "--muted", "#a9b4c4");
            putSafe(out, "--accent", "#e7a73c");
            putSafe(out, "--accent-ink", "#1b2430");
            putSafe(out, "--ok", "#6ee7b7");
            putSafe(out, "--bad", "#fca5a5");
            putSafe(out, "--line", "#41506b");
            putSafe(out, "--alt", "#24324d");
            putSafe(out, "--input-bg", "#0f172a");
            putSafe(out, "--badge-bg", "#24324d");
            putSafe(out, "--ok-bg", "#133829");
            putSafe(out, "--bad-bg", "#421c1c");
        } else {
            putSafe(out, "--bg", "#f4efe3");
            putSafe(out, "--card", "#fffdf7");
            putSafe(out, "--ink", "#1b2430");
            putSafe(out, "--muted", "#5c6670");
            putSafe(out, "--accent", "#e7a73c");
            putSafe(out, "--accent-ink", "#1b2430");
            putSafe(out, "--ok", "#1f7a53");
            putSafe(out, "--bad", "#b9382c");
            putSafe(out, "--line", "#1b2430");
            putSafe(out, "--alt", "#ece4d3");
            putSafe(out, "--input-bg", "#ffffff");
            putSafe(out, "--badge-bg", "#ffffff");
            putSafe(out, "--ok-bg", "#d7f1e3");
            putSafe(out, "--bad-bg", "#fbe0dc");
        }
        return out;
    }

    private static String toCssColor(String hex) {
        if (!isValidHexColor(hex)) return "#000000";
        String raw = hex.substring(1);
        if (raw.length() == 6) {
            return "#" + raw.toLowerCase(Locale.US);
        }
        int argb = (int) Long.parseLong(raw, 16);
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return String.format(Locale.US, "rgba(%d,%d,%d,%.3f)", r, g, b, a / 255.0);
    }

    private static boolean isReservedId(String id) {
        return BUILTIN_ID.equals(id) || "default".equals(id);
    }

    private static final class ParsedManifest {
        String id;
        String name;
        String author;
        String version;
        String description;
        boolean hideDefaultArt;
        int borderWidth;
        int shadowOffset;
        Map<String, String> dayHex;
        Map<String, String> nightHex;
    }

    private static ParsedManifest parseManifestStrict(String jsonStr) {
        JSONObject obj;
        try {
            obj = new JSONObject(jsonStr);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid theme.json syntax");
        }

        String id = obj.optString("id", "").trim();
        if (!isValidThemeId(id)) {
            throw new IllegalArgumentException("Invalid theme id (must match ^[a-z0-9][a-z0-9_-]{1,31}$)");
        }
        if (isReservedId(id)) {
            throw new IllegalArgumentException("Reserved theme id: " + id);
        }

        String name = cleanText(obj.optString("name", ""), 40);
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Theme name is required");
        }
        String author = cleanText(obj.optString("author", ""), 40);
        String version = cleanText(obj.optString("version", "1.0.0"), 16);
        if (version.isEmpty()) version = "1.0.0";
        String description = cleanText(obj.optString("description", ""), 120);
        boolean hideDefaultArt = obj.optBoolean("hideDefaultArt", false);
        int borderWidth = clampInt(obj.optInt("borderWidth", 3), 0, 4);
        int shadowOffset = clampInt(obj.optInt("shadowOffset", 3), 0, 6);

        JSONObject dayObj = obj.optJSONObject("day");
        if (dayObj == null && obj.has("day") && !obj.isNull("day")) {
            throw new IllegalArgumentException("day palette must be a JSON object");
        }
        Map<String, String> dayHex = parseColorTokens(dayObj, BUILTIN_DAY_TOKENS, "day");

        JSONObject nightObj = obj.optJSONObject("night");
        if (nightObj == null && obj.has("night") && !obj.isNull("night")) {
            throw new IllegalArgumentException("night palette must be a JSON object");
        }
        Map<String, String> nightHex = parseColorTokens(nightObj, dayHex, "night");

        ParsedManifest m = new ParsedManifest();
        m.id = id;
        m.name = name;
        m.author = author;
        m.version = version;
        m.description = description;
        m.hideDefaultArt = hideDefaultArt;
        m.borderWidth = borderWidth;
        m.shadowOffset = shadowOffset;
        m.dayHex = dayHex;
        m.nightHex = nightHex;
        return m;
    }

    private static Map<String, String> parseColorTokens(JSONObject obj, Map<String, String> defaults, String section) {
        Map<String, String> out = new LinkedHashMap<String, String>(defaults);
        if (obj == null) return out;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (!COLOR_TOKEN_KEY_SET.contains(k)) continue;
            Object rawVal = obj.opt(k);
            if (!(rawVal instanceof String)) {
                throw new IllegalArgumentException("Color token '" + section + "." + k + "' must be a hex string");
            }
            String hex = ((String) rawVal).trim();
            if (!isValidHexColor(hex)) {
                throw new IllegalArgumentException("Invalid color token '" + section + "." + k + "'");
            }
            out.put(k, hex.toUpperCase(Locale.US));
        }
        return out;
    }

    private static ThemePack loadPackFromDir(File dir) {
        File manifestFile = new File(dir, "theme.json");
        if (!manifestFile.isFile() || manifestFile.length() <= 0 || manifestFile.length() > MAX_THEME_JSON_BYTES) {
            return null;
        }
        try {
            byte[] raw = readFileBounded(manifestFile, MAX_THEME_JSON_BYTES);
            ParsedManifest m = parseManifestStrict(new String(raw, StandardCharsets.UTF_8));
            return buildThemePack(m, dir);
        } catch (Exception e) {
            return null;
        }
    }

    private static ThemePack buildThemePack(ParsedManifest m, File dir) {
        File heroDay = findHeroFile(dir, "hero_day");
        File heroNight = findHeroFile(dir, "hero_night");
        return new ThemePack(
                m.id, m.name, m.author, m.version, m.description,
                m.hideDefaultArt, m.borderWidth, m.shadowOffset,
                m.dayHex, m.nightHex, heroDay, heroNight, dir);
    }

    private static File findHeroFile(File dir, String baseName) {
        String[] exts = new String[] { ".png", ".webp", ".jpg" };
        for (int i = 0; i < exts.length; i++) {
            File f = new File(dir, baseName + exts[i]);
            if (f.isFile() && f.length() > 0 && f.length() <= MAX_IMAGE_BYTES) {
                return f;
            }
        }
        return null;
    }

    private static boolean hasValidImageMagic(String ext, byte[] h, int len) {
        if ("png".equals(ext)) {
            return len >= 4
                    && (h[0] & 0xFF) == 0x89
                    && (h[1] & 0xFF) == 0x50
                    && (h[2] & 0xFF) == 0x4E
                    && (h[3] & 0xFF) == 0x47;
        }
        if ("jpg".equals(ext)) {
            return len >= 3
                    && (h[0] & 0xFF) == 0xFF
                    && (h[1] & 0xFF) == 0xD8
                    && (h[2] & 0xFF) == 0xFF;
        }
        if ("webp".equals(ext)) {
            return len >= 12
                    && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                    && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P';
        }
        return false;
    }

    private static byte[] readFileBounded(File file, int maxBytes) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) throw new IOException("File exceeds limit");
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        } finally {
            in.close();
        }
    }

    private static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (int i = 0; i < children.length; i++) {
                    deleteRecursive(children[i]);
                }
            }
        }
        return f.delete();
    }

    private static String cleanText(String raw, int maxLen) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) continue;
            sb.append(c);
        }
        String trimmed = sb.toString().trim();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen).trim() : trimmed;
    }

    private static String sanitizeForError(String raw) {
        if (raw == null) return "";
        String cleaned = cleanText(raw, 48);
        return cleaned;
    }

    private static int clampInt(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static String colorOr(Map<String, String> map, String key, String fallback) {
        if (map != null) {
            String v = map.get(key);
            if (isValidHexColor(v)) return v;
        }
        return fallback;
    }

    private static void putSafe(JSONObject obj, String key, Object val) {
        try {
            obj.put(key, val);
        } catch (Exception ignored) {}
    }
}
