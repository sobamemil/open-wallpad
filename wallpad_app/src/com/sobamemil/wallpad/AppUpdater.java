package com.sobamemil.wallpad;

import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * GitHub Releases APK updater with strict HTTPS/host validation, SHA-256 verification,
 * Device Owner silent install, and API-25 safe content:// 1-tap interactive install.
 */
public class AppUpdater {
    private static final String TAG = "AppUpdater";
    private static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final long MAX_APK_BYTES = 60L * 1024L * 1024L;
    private static final int MAX_REDIRECTS = 5;
    private static final String APK_MIME_TYPE = "application/vnd.android.package-archive";

    public interface Listener {
        void onUpdaterStatusChanged();
    }

    public static final class ReleaseInfo {
        public final String tagName, version, apkUrl, apkName, sha256Url, releaseNotes;
        public final long apkSizeBytes;
        public ReleaseInfo(String tagName, String version, String apkUrl, String apkName,
                           String sha256Url, String releaseNotes, long apkSizeBytes) {
            this.tagName = tagName; this.version = version; this.apkUrl = apkUrl;
            this.apkName = apkName; this.sha256Url = sha256Url;
            this.releaseNotes = releaseNotes; this.apkSizeBytes = apkSizeBytes;
        }
    }

    private final Context context;
    private final Config config;
    private final Listener listener;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) { Thread t = new Thread(r, "AppUpdater"); t.setDaemon(true); return t; }
    });

    private volatile boolean running = false, updateAvailable = false, downloading = false;
    private volatile int progressPct = 0;
    private volatile String currentVersion = "1.0.0", latestVersion = "", statusMessage = "대기 중", releaseNotes = "", lastError = "";
    private volatile ReleaseInfo latestRelease = null;

    public AppUpdater(Context context, Config config, Listener listener) {
        this.context = context.getApplicationContext();
        this.config = config;
        this.listener = listener;
        this.currentVersion = readInstalledVersion(this.context);
    }

    // ---------- Pure FCIS Static Helpers ----------

    public static boolean isValidGithubRepo(String repo) {
        return repo != null && repo.trim().matches("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
    }

    public static int compareSemVer(String a, String b) {
        String[] splitA = splitPreRelease(stripLeadingV(a));
        String[] splitB = splitPreRelease(stripLeadingV(b));
        int[] coreA = parseCoreNumbers(splitA[0]), coreB = parseCoreNumbers(splitB[0]);
        for (int i = 0; i < Math.max(coreA.length, coreB.length); i++) {
            int cmp = Integer.compare(i < coreA.length ? coreA[i] : 0, i < coreB.length ? coreB[i] : 0);
            if (cmp != 0) return cmp;
        }
        boolean preA = !splitA[1].isEmpty(), preB = !splitB[1].isEmpty();
        return preA == preB ? splitA[1].compareTo(splitB[1]) : (preA ? -1 : 1);
    }

    public static ReleaseInfo parseReleaseJson(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(json);
            String tag = root.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;
            String apkUrl = "", apkName = "", shaUrl = "";
            long apkSize = 0L;
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "").trim();
                    String url = a.optString("browser_download_url", "").trim();
                    String lower = name.toLowerCase(Locale.US);
                    if (lower.endsWith(".apk") && apkUrl.isEmpty()) {
                        apkName = sanitizeApkFileName(name); apkUrl = url; apkSize = a.optLong("size", 0L);
                    } else if ((lower.endsWith(".sha256") || lower.endsWith(".sha256.txt")) && shaUrl.isEmpty()) {
                        shaUrl = url;
                    }
                }
            }
            return apkUrl.isEmpty() ? null : new ReleaseInfo(tag, stripLeadingV(tag), apkUrl, apkName, shaUrl, root.optString("body", "").trim(), apkSize);
        } catch (Exception e) { return null; }
    }

    public static boolean isReleaseIntegrityReady(ReleaseInfo rel) {
        return rel != null
                && rel.sha256Url != null
                && !rel.sha256Url.trim().isEmpty()
                && NetworkGuard.isAllowedGithubAssetUrl(rel.sha256Url);
    }

    public static String parseSha256Text(String text, String apkFileName) {
        if (text == null || text.trim().isEmpty()) return "";
        String[] lines = text.split("\\r?\\n");
        String firstValid = "", lowerName = apkFileName == null ? "" : apkFileName.toLowerCase(Locale.US);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            String candidate = line.split("\\s+")[0].toLowerCase(Locale.US);
            if (!candidate.matches("^[0-9a-f]{64}$")) continue;
            if (firstValid.isEmpty()) firstValid = candidate;
            if (!lowerName.isEmpty() && line.toLowerCase(Locale.US).contains(lowerName)) return candidate;
        }
        return firstValid;
    }

    public static boolean verifySignerDigestMatch(byte[] installedCertDer, byte[] candidateCertDer) {
        if (installedCertDer == null || installedCertDer.length == 0
                || candidateCertDer == null || candidateCertDer.length == 0) {
            return false;
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] installedDigest = md.digest(installedCertDer);
            md.reset();
            byte[] candidateDigest = md.digest(candidateCertDer);
            return MessageDigest.isEqual(installedDigest, candidateDigest);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean verifySha256(File file, String expectedHex) {
        if (file == null || !file.isFile() || expectedHex == null) return false;
        String cleanExpected = expectedHex.trim().toLowerCase(Locale.US);
        if (!cleanExpected.matches("^[0-9a-f]{64}$")) return false;
        FileInputStream fis = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            fis = new FileInputStream(file);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) md.update(buf, 0, n);
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (int i = 0; i < digest.length; i++) sb.append(String.format(Locale.US, "%02x", Integer.valueOf(digest[i] & 0xFF)));
            return MessageDigest.isEqual(cleanExpected.getBytes(StandardCharsets.US_ASCII), sb.toString().getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            return false;
        } finally {
            if (fis != null) try { fis.close(); } catch (IOException ignored) {}
        }
    }

    private static String stripLeadingV(String version) {
        if (version == null) return "0.0.0";
        String s = version.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s.isEmpty() ? "0.0.0" : s;
    }

    private static String[] splitPreRelease(String v) {
        int plus = v.indexOf('+');
        if (plus >= 0) v = v.substring(0, plus);
        int dash = v.indexOf('-');
        return dash < 0 ? new String[] { v, "" } : new String[] { v.substring(0, dash), v.substring(dash + 1) };
    }

    private static int[] parseCoreNumbers(String core) {
        String[] parts = core.split("\\.");
        int[] nums = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { nums[i] = Integer.parseInt(parts[i].trim()); } catch (Exception e) { nums[i] = 0; }
        }
        return nums;
    }

    private static String sanitizeApkFileName(String raw) {
        String cleaned = raw.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.toLowerCase(Locale.US).endsWith(".apk") ? cleaned : (cleaned + ".apk");
    }

    // ---------- Runtime Updater Lifecycle ----------

    public String getCurrentVersion() {
        return currentVersion;
    }

    public boolean isDeviceOwner() {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null && dpm.isDeviceOwnerApp(context.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    public JSONObject getStatusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("currentVersion", currentVersion);
            o.put("latestVersion", latestVersion);
            o.put("updateAvailable", updateAvailable);
            o.put("downloading", downloading);
            o.put("progressPct", progressPct);
            o.put("statusMessage", statusMessage);
            o.put("releaseNotes", releaseNotes);
            o.put("isDeviceOwner", isDeviceOwner());
            o.put("lastError", lastError);
        } catch (Exception ignored) {}
        return o;
    }

    public void start() {
        if (running) return;
        running = true;
        scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                String repo = config.getGithubRepo();
                if (isValidGithubRepo(repo)) {
                    checkNow();
                    if (updateAvailable && config.isAutoUpdateEnabled() && isDeviceOwner()) {
                        downloadAndInstall();
                    }
                }
            }
        }, 30000L, CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        running = false;
        scheduler.shutdownNow();
    }

    public void checkNowAsync() {
        if (!running) return;
        try {
            scheduler.execute(new Runnable() {
                @Override public void run() { checkNow(); }
            });
        } catch (Exception ignored) {}
    }

    public void downloadAndInstallAsync() {
        if (!running) return;
        try {
            scheduler.execute(new Runnable() {
                @Override public void run() { downloadAndInstall(); }
            });
        } catch (Exception ignored) {}
    }

    public synchronized JSONObject checkNow() {
        String repo = config.getGithubRepo();
        if (!isValidGithubRepo(repo)) {
            latestVersion = "";
            updateAvailable = false;
            latestRelease = null;
            lastError = "";
            statusMessage = "GitHub 저장소 미설정";
            notifyListener();
            return getStatusJson();
        }
        String apiUrl = "https://api.github.com/repos/" + repo.trim() + "/releases/latest";
        if (!NetworkGuard.isAllowedHttpsUrl(apiUrl)) {
            lastError = "허용되지 않은 URL";
            statusMessage = "업데이트 확인 실패";
            notifyListener();
            return getStatusJson();
        }
        try {
            statusMessage = "업데이트 확인 중...";
            lastError = "";
            notifyListener();
            String body = httpGetString(apiUrl, true);
            ReleaseInfo info = parseReleaseJson(body);
            if (info == null) {
                throw new IOException("APK 릴리즈 정보를 찾을 수 없습니다.");
            }
            latestRelease = info;
            latestVersion = info.version;
            releaseNotes = info.releaseNotes;
            updateAvailable = compareSemVer(info.version, currentVersion) > 0;
            statusMessage = updateAvailable
                    ? ("새 버전 v" + info.version + " 사용 가능")
                    : ("최신 버전 (v" + currentVersion + ") 사용 중");
        } catch (Exception e) {
            lastError = e.getMessage() != null ? e.getMessage() : "조회 실패";
            statusMessage = formatCheckFailureMessage(lastError);
            Log.w(TAG, "Update check failed: " + lastError);
        }
        notifyListener();
        return getStatusJson();
    }

    public synchronized JSONObject downloadAndInstall() {
        if (downloading) return getStatusJson();
        if (latestRelease == null) checkNow();
        ReleaseInfo rel = latestRelease;
        if (rel == null || !updateAvailable) {
            return getStatusJson();
        }
        if (!NetworkGuard.isAllowedGithubAssetUrl(rel.apkUrl)) {
            lastError = "허용되지 않은 APK 다운로드 호스트";
            statusMessage = "다운로드 차단됨";
            notifyListener();
            return getStatusJson();
        }
        if (!isReleaseIntegrityReady(rel)) {
            lastError = "SHA-256 체크섬 파일이 없어 업데이트를 차단했습니다.";
            statusMessage = "무결성 검증 불가";
            notifyListener();
            return getStatusJson();
        }
        downloading = true;
        progressPct = 0;
        lastError = "";
        statusMessage = "APK 다운로드 중...";
        notifyListener();

        File updatesDir = ApkFileProvider.getUpdatesDir(context);
        if (!updatesDir.exists()) updatesDir.mkdirs();
        File[] stale = updatesDir.listFiles();
        if (stale != null) {
            for (int i = 0; i < stale.length; i++) {
                if (stale[i] != null && stale[i].isFile()) stale[i].delete();
            }
        }
        String safeVer = rel.version != null ? rel.version.replaceAll("[^0-9A-Za-z._-]", "") : "latest";
        String targetName = "wallpad-home-v" + safeVer + ".apk";
        File partFile = new File(updatesDir, targetName + ".part");
        File apkFile = new File(updatesDir, targetName);
        try {
            String expectedSha = parseSha256Text(httpGetString(rel.sha256Url, false), rel.apkName);
            if (expectedSha.isEmpty()) {
                throw new SecurityException("유효한 SHA-256 체크섬을 찾을 수 없습니다.");
            }
            downloadGithubFile(rel.apkUrl, partFile);
            if (!verifySha256(partFile, expectedSha)) {
                partFile.delete();
                throw new SecurityException("SHA-256 무결성 검증 실패");
            }
            if (apkFile.exists()) apkFile.delete();
            if (!partFile.renameTo(apkFile)) {
                throw new IOException("다운로드 파일 교체 실패");
            }
            verifyCandidateApkMatchesInstalled(apkFile);
            progressPct = 100;
            if (config.isAutoUpdateEnabled() && isDeviceOwner()) {
                statusMessage = "무터치 자동 설치 중...";
                notifyListener();
                installSilentDeviceOwner(apkFile);
            } else {
                statusMessage = "설치 화면 여는 중...";
                notifyListener();
                launchInteractiveInstall(apkFile);
            }
        } catch (Exception e) {
            partFile.delete();
            apkFile.delete();
            lastError = e.getMessage() != null ? e.getMessage() : "다운로드 실패";
            statusMessage = "업데이트 실패";
            Log.w(TAG, "Update download/install failed: " + lastError);
        } finally {
            downloading = false;
            notifyListener();
        }
        return getStatusJson();
    }

    private void downloadGithubFile(String initialUrl, File outFile) throws IOException {
        HttpURLConnection conn = openGithubConnection(initialUrl, false);
        InputStream is = null;
        FileOutputStream fos = null;
        try {
            long totalLen = conn.getContentLengthLong();
            if (totalLen > MAX_APK_BYTES) {
                throw new IOException("APK 크기 초과 (최대 60MB)");
            }
            is = conn.getInputStream();
            fos = new FileOutputStream(outFile);
            byte[] buf = new byte[16384];
            long received = 0L;
            int n;
            int lastPct = -1;
            while ((n = is.read(buf)) > 0) {
                received += n;
                if (received > MAX_APK_BYTES) throw new IOException("APK 크기 초과 (최대 60MB)");
                fos.write(buf, 0, n);
                if (totalLen > 0) {
                    int pct = (int) Math.min(99L, (received * 100L) / totalLen);
                    if (pct >= lastPct + 5) {
                        lastPct = pct;
                        progressPct = pct;
                        notifyListener();
                    }
                }
            }
            fos.flush();
        } finally {
            if (fos != null) try { fos.close(); } catch (IOException ignored) {}
            if (is != null) try { is.close(); } catch (IOException ignored) {}
            conn.disconnect();
        }
    }

    static String formatCheckFailureMessage(String err) {
        if (err != null && err.contains("HTTP 404")) {
            return "릴리즈 없음 (저장소 공개 여부 확인)";
        }
        String shortErr = (err == null || err.trim().isEmpty()) ? "조회 실패" : err.trim();
        if (shortErr.length() > 48) {
            shortErr = shortErr.substring(0, 48) + "...";
        }
        return "확인 실패 (" + shortErr + ")";
    }

    static boolean isAllowedLoopbackHttpUrl(String urlStr) {
        if (urlStr == null) return false;
        try {
            URI uri = new URI(urlStr.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
            String host = NetworkGuard.normalizeHost(uri.getHost());
            return "127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host);
        } catch (Exception e) {
            return false;
        }
    }

    static HttpURLConnection openHttpConnectionWithRedirects(String startUrl, boolean isApi,
                                                             boolean allowLoopbackForTest,
                                                             String userAgent) throws IOException {
        String cur = startUrl;
        String ua = (userAgent == null || userAgent.trim().isEmpty()) ? "OpenWallpadUpdater" : userAgent;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            boolean allowed = allowLoopbackForTest
                    ? (isAllowedLoopbackHttpUrl(cur) || NetworkGuard.isAllowedGithubAssetUrl(cur))
                    : NetworkGuard.isAllowedGithubAssetUrl(cur);
            if (!allowed) {
                throw new SecurityException("Blocked disallowed redirect/host");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(cur).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", ua);
            if (hop == 0 && isApi) {
                conn.setRequestProperty("Accept", "application/vnd.github+json");
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new IOException("Invalid redirect");
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    static String httpGetString(String urlStr, boolean isApi,
                                boolean allowLoopbackForTest, String userAgent) throws IOException {
        HttpURLConnection conn = openHttpConnectionWithRedirects(urlStr, isApi, allowLoopbackForTest, userAgent);
        InputStream is = null;
        try {
            is = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n, total = 0;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > 524288) throw new IOException("Response too large");
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            if (is != null) try { is.close(); } catch (IOException ignored) {}
            conn.disconnect();
        }
    }

    private HttpURLConnection openGithubConnection(String startUrl, boolean isApi) throws IOException {
        return openHttpConnectionWithRedirects(startUrl, isApi, false, "OpenWallpadUpdater/" + currentVersion);
    }

    private String httpGetString(String urlStr, boolean isApi) throws IOException {
        return httpGetString(urlStr, isApi, false, "OpenWallpadUpdater/" + currentVersion);
    }

    @SuppressWarnings("deprecation")
    private void verifyCandidateApkMatchesInstalled(File apkFile) throws SecurityException {
        PackageManager pm = context.getPackageManager();
        String expectedPkg = context.getPackageName();
        PackageInfo archiveInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), PackageManager.GET_SIGNATURES);
        if (archiveInfo == null || archiveInfo.packageName == null) {
            apkFile.delete();
            throw new SecurityException("APK 패키지 정보를 읽을 수 없습니다.");
        }
        if (!expectedPkg.equals(archiveInfo.packageName)) {
            apkFile.delete();
            throw new SecurityException("APK 패키지명 불일치 (" + archiveInfo.packageName + ")");
        }
        if (archiveInfo.signatures == null || archiveInfo.signatures.length == 0
                || archiveInfo.signatures[0] == null) {
            apkFile.delete();
            throw new SecurityException("APK 서명 정보가 없습니다.");
        }
        PackageInfo installedInfo;
        try {
            installedInfo = pm.getPackageInfo(expectedPkg, PackageManager.GET_SIGNATURES);
        } catch (Exception e) {
            apkFile.delete();
            throw new SecurityException("설치된 앱 서명 정보를 읽을 수 없습니다.");
        }
        if (installedInfo == null || installedInfo.signatures == null
                || installedInfo.signatures.length == 0 || installedInfo.signatures[0] == null) {
            apkFile.delete();
            throw new SecurityException("설치된 앱 서명 정보가 없습니다.");
        }
        if (installedInfo.signatures.length != archiveInfo.signatures.length) {
            apkFile.delete();
            throw new SecurityException("APK 서명 인증서 개수가 일치하지 않습니다.");
        }
        for (int i = 0; i < installedInfo.signatures.length; i++) {
            if (installedInfo.signatures[i] == null || archiveInfo.signatures[i] == null
                    || !verifySignerDigestMatch(installedInfo.signatures[i].toByteArray(),
                    archiveInfo.signatures[i].toByteArray())) {
                apkFile.delete();
                throw new SecurityException("APK 서명 인증서가 설치된 앱과 일치하지 않습니다.");
            }
        }
    }

    private void launchInteractiveInstall(File apkFile) {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            int allowed = 0;
            try {
                allowed = android.provider.Settings.Secure.getInt(
                        context.getContentResolver(),
                        android.provider.Settings.Secure.INSTALL_NON_MARKET_APPS, 0);
            } catch (Exception ignored) {}
            if (allowed != 1) {
                lastError = "알 수 없는 출처 허용 필요 (ADB 1회 설정)";
                statusMessage = "알 수 없는 출처 허용 필요";
                notifyListener();
                return;
            }
        }
        Uri uri = ApkFileProvider.buildApkUri(apkFile.getName());
        Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
        intent.setDataAndType(uri, APK_MIME_TYPE);
        intent.setClipData(ClipData.newRawUri("apk", uri));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
        intent.putExtra(Intent.EXTRA_RETURN_RESULT, false);
        PackageManager pm = context.getPackageManager();
        if (pm != null && intent.resolveActivity(pm) == null) {
            intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, APK_MIME_TYPE);
            intent.setClipData(ClipData.newRawUri("apk", uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
        statusMessage = "설치 화면에서 설치를 완료하세요.";
    }

    private void installSilentDeviceOwner(File apkFile) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        FileInputStream fis = null;
        OutputStream out = null;
        try {
            fis = new FileInputStream(apkFile);
            out = session.openWrite("wallpad_update", 0, apkFile.length());
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
            session.fsync(out);
            out.close();
            out = null;
            Intent statusIntent = new Intent(context, BootReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(context, sessionId, statusIntent, PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(pi.getIntentSender());
            statusMessage = "자동 설치 요청 완료";
        } catch (IOException e) {
            session.abandon();
            throw e;
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            if (fis != null) try { fis.close(); } catch (IOException ignored) {}
            session.close();
        }
    }

    private static String readInstalledVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return (pi.versionName != null && !pi.versionName.isEmpty()) ? pi.versionName : "1.0.0";
        } catch (Exception e) { return "1.0.0"; }
    }

    private void notifyListener() {
        if (listener != null) try { listener.onUpdaterStatusChanged(); } catch (Exception ignored) {}
    }
}
