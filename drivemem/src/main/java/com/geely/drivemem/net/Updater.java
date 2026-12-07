package com.geely.drivemem.net;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import com.geely.drivemem.BuildConfig;
import com.geely.drivemem.util.Prefs;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

// Auto-update: downloads the apk from a URL (HA's /local or custom HTTPS) and installs it via
// ModeHelper (INSTALL_PACKAGES) or root (`su 0 pm install -r`).
public class Updater {
    static final String TAG = "DriveMem";
    // Default public OTA update URL pointing to the latest release on GitHub
    public static final String DEFAULT_URL =
            "https://github.com/SuspiciousRepair/drive_assist/releases/latest/download/drive_assist.apk";
    public static final String ACTION_UPDATE_AVAILABLE = "com.geely.drivemem.UPDATE_AVAILABLE";

    public interface Progress { void step(String s); }

    public static class UpdateInfo {
        public final String versionName;
        public final int versionCode;
        public final String changelog;
        public final String apkUrl;
        // Null for both = this app's own update, exactly as before (dialog
        // falls back to the plain title and BuildConfig.VERSION_NAME). Set
        // both when this UpdateInfo describes a DIFFERENT installed package
        // (e.g. modehelper) — targetLabel is what the dialog titles itself
        // with, currentVersionName is that package's own installed version,
        // not this app's.
        public final String targetLabel;
        public final String currentVersionName;

        public UpdateInfo(String versionName, int versionCode, String changelog, String apkUrl) {
            this(versionName, versionCode, changelog, apkUrl, null, null);
        }

        public UpdateInfo(String versionName, int versionCode, String changelog, String apkUrl,
                           String targetLabel, String currentVersionName) {
            this.versionName = versionName;
            this.versionCode = versionCode;
            this.changelog = changelog;
            this.apkUrl = apkUrl;
            this.targetLabel = targetLabel;
            this.currentVersionName = currentVersionName;
        }
    }

    public interface CheckCallback {
        void onUpdateAvailable(UpdateInfo info);
        void onAlreadyUpToDate(String currentVer);
        void onError(String error);
    }

    // The privileged helper, if it is installed. See its Installer class.
    public static final String HELPER_PKG = "com.geely.modehelper";
    static final String HELPER_INSTALL = "com.geely.modehelper.INSTALL_APK";

    // The lowest ModeHelper versionCode whose own Installer.java accepts an
    // update FOR ITSELF -- earlier builds only ever recognized drivemem as a
    // valid update target and silently reject anything else (safe, but
    // silent: no crash, no feedback, the confirm dialog just does nothing).
    // Below this floor, check() refuses to offer a helper update at all,
    // rather than dangling a prompt that fails after the user confirms it.
    // See v0.2.0's changelog upgrade note -- a one-time `adb install`/
    // installer re-run past this floor is what unblocks it for good.
    public static final int HELPER_MIN_SELF_UPDATE_VC = 29825020;

    /**
     * Checks if a software update is available without immediately installing it.
     * Fetches the release notes and compares version codes.
     */
    public static void check(final Context ctx, final String url, final CheckCallback cb) {
        check(ctx, url, null, cb);
    }

    /**
     * Same as {@link #check(Context, String, CheckCallback)}, but compares
     * against a different installed package's version instead of this app's
     * own — e.g. "com.geely.modehelper", to check for a helper update. Pass
     * null (or this app's own package) for the original self-update behavior.
     */
    /** The URL check()/update() actually resolve "" / "go" / null to — the
     * user's configured drivemem update URL, or DEFAULT_URL. Exposed so a
     * caller can derive a related URL (e.g. swap the filename to check for
     * a modehelper update at the same server) without duplicating this
     * resolution logic. */
    public static String resolveUrl(Context ctx, String url) {
        String u = (url == null) ? "" : url.trim();
        if (u.isEmpty() || u.equalsIgnoreCase("go")) {
            u = Prefs.getUpdateUrl(ctx, DEFAULT_URL);
            if (u.trim().isEmpty()) u = DEFAULT_URL;
        }
        return u;
    }

    /** CloudFlare caches /local with 31-day max-age. Appends a timestamp
     * query to force a MISS at the edge, unless the URL already carries a
     * query of its own (an announced "?v=<code>" URL is meant to be stable
     * — see build.sh and check()'s own remoteVc parsing below, which needs
     * that param left alone). The one place this decision is made — check()
     * and update() both call it, so a manually-typed bare URL (the
     * "update_url" field in Config) is protected the same way in both,
     * instead of only at install time like before. */
    public static String cacheBust(String u) {
        return (u.indexOf('?') < 0) ? u + "?t=" + System.currentTimeMillis() : u;
    }

    /** Whether update() must refuse to install right now, and the Portuguese
     * status string to report if so; null means safe to proceed. force
     * bypasses both checks (an explicit, opt-in override -- same as it
     * already bypassed the motion check alone before this).
     *
     * Installing replaces the app process mid-run (see CLAUDE.md's notes on
     * what that already does to the app's own alarms/watchdog) -- while a
     * real charge is in progress, that disruption reached the vehicle's own
     * charging session too: a public DCFC station's own receipt showed a
     * session stopped at ~12 minutes, mid-charge, right after an OTA
     * install landed (2026-09-23). Blocked the same way "vehicle in
     * motion" already was. ChargeSession.isCharging() alone can be false
     * during a brief pause/renegotiation grace period or signal desync, so we
     * also check isSessionActive(), isChargeGraceScheduled(), and activeRowId(). */
    public static String installBlockedReason(boolean force) {
        if (force) return null;
        if (!com.geely.drivemem.state.CarState.isParked()) return "bloqueado: veículo em movimento";
        if (com.geely.drivemem.state.ChargeSession.isCharging()
                || com.geely.drivemem.state.ChargeSession.isSessionActive()
                || com.geely.drivemem.state.ChargeSession.isChargeGraceScheduled()
                || com.geely.drivemem.state.ChargeSession.activeRowId() > 0) {
            return "bloqueado: veículo carregando";
        }
        return null;
    }

    private static final Pattern FORCE_PARAM =
        Pattern.compile("[?&]force(?:=(?:1|true))?(?:&|$)", Pattern.CASE_INSENSITIVE);

    /** Whether an update command asks to skip the Park/charging checks: the
     * word "force" (see {@link #isForceWord}) or a URL with the query
     * parameter force, force=1 or force=true. "force" anywhere else in a URL
     * (https://salesforce.example/...) does not count. */
    public static boolean isForcedUpdate(String raw) {
        if (raw == null) return false;
        if (isForceWord(raw)) return true;
        String u = raw.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        int q = u.indexOf('?');
        return q >= 0 && FORCE_PARAM.matcher(u.substring(q)).find();
    }

    /** "force" alone, or as a separate word before or after the URL. */
    static boolean isForceWord(String raw) {
        if (raw == null) return false;
        String s = raw.trim().toLowerCase(java.util.Locale.US);
        return s.equals("force") || s.startsWith("force ") || s.endsWith(" force");
    }

    /** The URL (or "go", or "") left once the word "force" is taken away.
     * "" means the configured update URL. */
    static String stripForceWord(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (!isForceWord(s)) return s;
        if (s.equalsIgnoreCase("force")) return "";
        if (s.regionMatches(true, 0, "force ", 0, 6)) s = s.substring(6).trim();
        if (s.regionMatches(true, s.length() - 6, " force", 0, 6))
            s = s.substring(0, s.length() - 6).trim();
        return s;
    }

    public static void check(final Context ctx, final String url, final String targetPkg, final CheckCallback cb) {
        com.geely.drivemem.util.AppExecutors.runNet(() -> {
            try {
                String u = resolveUrl(ctx, url);
                if (!u.startsWith("https://")) {
                    if (cb != null) cb.onError("URL must start with https://");
                    return;
                }
                u = cacheBust(u);

                int curVc;
                String curVn;
                // Null for a self-update, exactly as before this method took a
                // targetPkg at all -- UpdateInfo below only tags itself with a
                // target label when this check is genuinely for a different
                // installed package.
                String targetLabel = null;
                if (targetPkg == null || targetPkg.equals(ctx.getPackageName())) {
                    curVc = BuildConfig.VERSION_CODE;
                    curVn = BuildConfig.VERSION_NAME;
                } else {
                    targetLabel = HELPER_PKG.equals(targetPkg) ? "ModeHelper" : targetPkg;
                    // A public PackageInfo query — no special permission needed to
                    // read another installed app's own versionCode/versionName.
                    PackageInfo self;
                    try {
                        self = ctx.getPackageManager().getPackageInfo(targetPkg, 0);
                    } catch (PackageManager.NameNotFoundException e) {
                        if (cb != null) cb.onError(targetPkg + " is not installed");
                        return;
                    }
                    curVc = self.versionCode;
                    curVn = self.versionName;
                    if (HELPER_PKG.equals(targetPkg) && curVc < HELPER_MIN_SELF_UPDATE_VC) {
                        if (cb != null) cb.onError("ModeHelper " + curVn
                            + " predates self-update support -- reinstall drive_assist_installer.apk once");
                        return;
                    }
                }

                // Every check compares with what is really installed. A
                // version the driver put off with "Later" stays quiet only on
                // the home screen (autoPrompts); a check from Config shows it.
                int effectiveVc = curVc;

                // 1. Check if the URL carries a version query parameter (?v=...)
                int remoteVc = -1;
                Matcher m = Pattern.compile("[?&]v=([0-9]+)").matcher(u);
                if (m.find()) {
                    try { remoteVc = Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
                }

                if (remoteVc > 0 && remoteVc <= effectiveVc) {
                    if (cb != null) cb.onAlreadyUpToDate(curVn);
                    return;
                }

                // 2. Fetch changelog from the server, GitHub, or APK
                String changelog = fetchChangelog(ctx, u);

                // 3. Resolve remote version name
                String remoteVn = remoteVc > 0 ? "build " + remoteVc : "Update";
                if (changelog != null && !changelog.isEmpty()) {
                    Matcher vm = Pattern.compile("\\[v([0-9.]+)\\]").matcher(changelog);
                    if (vm.find()) remoteVn = "v" + vm.group(1);
                }

                if (remoteVc > 0 && remoteVc > effectiveVc) {
                    if (cb != null) cb.onUpdateAvailable(new UpdateInfo(remoteVn, remoteVc, changelog, u, targetLabel, curVn));
                    return;
                }

                // 4. If remote version code wasn't specified in URL, check APK directly
                File checkApk = new File(ctx.getCacheDir(), "check-update.apk");
                try {
                    boolean downloaded = downloadFile(u, checkApk, 15000);
                    if (downloaded && checkApk.exists()) {
                        PackageManager pm = ctx.getPackageManager();
                        PackageInfo pi = pm.getPackageArchiveInfo(checkApk.getAbsolutePath(), 0);
                        if (pi != null) {
                            remoteVc = pi.versionCode;
                            if (pi.versionName != null) remoteVn = pi.versionName;

                            // Read bundled changelog from APK if available
                            String apkChangelog = readZipAsset(checkApk, "assets/changelog.txt");
                            if (apkChangelog != null && !apkChangelog.isEmpty()) {
                                changelog = apkChangelog;
                            }

                            if (remoteVc <= effectiveVc) {
                                if (cb != null) cb.onAlreadyUpToDate(curVn);
                                return;
                            }
                        }
                    }
                } finally {
                    com.geely.drivemem.util.FileOps.deleteQuietly(checkApk);
                }

                if (cb != null) {
                    cb.onUpdateAvailable(new UpdateInfo(remoteVn, remoteVc > 0 ? remoteVc : effectiveVc + 1, changelog, u, targetLabel, curVn));
                }
            } catch (Throwable t) {
                Log.w(TAG, "check error: " + t);
                if (cb != null) cb.onError(t.getMessage() != null ? t.getMessage() : String.valueOf(t));
            }
        });
    }

    private static String fetchChangelog(Context ctx, String updateUrl) {
        // Attempt 1: Fetch changelog.txt from the same directory as updateUrl on the update server
        if (updateUrl != null && updateUrl.startsWith("http")) {
            String clean = updateUrl.split("\\?")[0];
            int lastSlash = clean.lastIndexOf('/');
            if (lastSlash > 0) {
                String clUrl = clean.substring(0, lastSlash + 1) + "changelog.txt";
                String result = httpGetText(clUrl);
                if (result != null && !result.trim().isEmpty()) return result.trim();
            }
        }

        // Attempt 2: Read bundled assets/changelog.txt from the local APK
        try (InputStream in = ctx.getAssets().open("changelog.txt");
             BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append("\n");
            return sb.toString().trim();
        } catch (Throwable ignored) {}

        return "• Performance improvements and bug fixes.";
    }

    private static String httpGetText(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "Drive Assist");
            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream();
                     BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append("\n");
                    return sb.toString().trim();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "httpGetText failed: " + t);
        } finally {
            if (conn != null) conn.disconnect();
        }
        return null;
    }

    private static String readZipAsset(File zipFile, String entryPath) {
        try (ZipFile zf = new ZipFile(zipFile)) {
            ZipEntry ze = zf.getEntry(entryPath);
            if (ze != null) {
                try (InputStream in = zf.getInputStream(ze);
                     BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append("\n");
                    return sb.toString().trim();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "readZipAsset failed: " + t);
        }
        return null;
    }

    private static boolean downloadFile(String urlStr, File out, int timeoutMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("User-Agent", "Drive Assist");
            if (c.getResponseCode() != 200) return false;
            try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "downloadFile failed: " + t);
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static final long AUTO_CHECK_INTERVAL_MS = 24L * 3600 * 1000;

    /** Whether the home screen may open the update window by itself for
     * {@code remoteVc}. After "Later" on version N (laterVc = N) it stays
     * closed for N and older; a newer version opens it again. The driver's
     * own check in Config does not ask this: it always shows the window. */
    public static boolean autoPrompts(int remoteVc, int laterVc) {
        return remoteVc > laterVc;
    }

    /** Unattended update check against whatever URL is configured -- for
     * most installs, nobody: that's what makes it resolve to DEFAULT_URL,
     * the GitHub Releases download, same as a manual "Check Update" tap.
     * Without this, an install with no private MQTT/HA of its own only
     * ever finds out about a new release if someone remembers to press
     * that button. Throttled to once a day (SharedPrefs timestamp, so it
     * survives a process restart) and called from ComfortActivity.onResume
     * -- opening the app is already the moment BootReceiver re-arms the
     * watchdog, same "cheap, idempotent, do it whenever the screen opens"
     * shape. Silent on already-up-to-date or error: the only visible
     * effect, if any, is the same Park-gated UpdateDialog a manual check
     * or MQTT command already produces. */
    public static void autoCheckIfDue(final Context ctx) {
        long last = Prefs.getAutoUpdateLastCheckMs(ctx);
        long now = System.currentTimeMillis();
        if (now - last < AUTO_CHECK_INTERVAL_MS) return;
        Prefs.setAutoUpdateLastCheckMs(ctx, now);

        check(ctx, null, new CheckCallback() {
            @Override public void onUpdateAvailable(UpdateInfo info) { broadcastAvailable(ctx, info); }
            @Override public void onAlreadyUpToDate(String currentVer) {}
            @Override public void onError(String error) {}
        });

        // Same filename-swap TelemetryActivity.updateCheckHelper() already
        // uses for the manual button -- one more automatic consumer of the
        // same derivation, not a second one to keep in sync.
        String base = resolveUrl(ctx, null);
        int slash = base.lastIndexOf('/');
        if (slash < 0) return;
        String helperUrl = base.substring(0, slash + 1) + "modehelper.apk";
        check(ctx, helperUrl, HELPER_PKG, new CheckCallback() {
            @Override public void onUpdateAvailable(UpdateInfo info) { broadcastAvailable(ctx, info); }
            @Override public void onAlreadyUpToDate(String currentVer) {}
            @Override public void onError(String error) {}
        });
    }

    private static void broadcastAvailable(Context ctx, UpdateInfo info) {
        Intent it = new Intent(ACTION_UPDATE_AVAILABLE);
        it.putExtra("versionName", info.versionName);
        it.putExtra("versionCode", info.versionCode);
        it.putExtra("changelog", info.changelog);
        it.putExtra("url", info.apkUrl);
        if (info.targetLabel != null) it.putExtra("targetLabel", info.targetLabel);
        if (info.currentVersionName != null) it.putExtra("currentVersionName", info.currentVersionName);
        ctx.sendBroadcast(it);
    }

    /** Same delivery mechanism as {@link #update}, but for ModeHelper: swaps
     * the filename to drive_assist_installer.apk before handing the URL
     * over, so modehelper installs the standalone installer instead of
     * modehelper.apk directly. The installer bundles fresh copies of BOTH
     * drivemem and modehelper and refreshes them together -- simpler and
     * more robust than modehelper "self-updating", and the only way an
     * update ever reaches modehelper at all: nothing delivered THROUGH
     * modehelper can fix modehelper's own rule about what it accepts, so
     * this only works once modehelper is already new enough to accept the
     * installer package in the first place (see HELPER_MIN_SELF_UPDATE_VC,
     * already checked by check() before this is ever reachable). Callers
     * that already know they're updating the helper should call this
     * instead of update() directly -- one place doing the URL swap, not
     * one per call site. */
    public static void updateHelper(final Context ctx, final String helperApkUrl, final Progress p) {
        boolean force = isForcedUpdate(helperApkUrl);
        String u = helperApkUrl;
        // The word comes off before the filename swap. With no URL of its
        // own, a forced command means the configured one.
        if (isForceWord(u)) u = resolveUrl(ctx, stripForceWord(u));
        int slash = (u == null) ? -1 : u.lastIndexOf('/');
        if (slash >= 0) {
            String rest = u.substring(slash + 1);
            int q = rest.indexOf('?');
            String query = q >= 0 ? rest.substring(q) : "";
            u = u.substring(0, slash + 1) + "drive_assist_installer.apk" + query;
        }
        startUpdate(ctx, u, HELPER_PKG, force, p);
    }

    public static void update(final Context ctx, final String url, final Progress p) {
        startUpdate(ctx, stripForceWord(url), null, isForcedUpdate(url), p);
    }

    /** True only when `url` matches `lastUrl`, is not forced, and -- when the
     * URL carries `?v=<vc>` -- the target package is already at `>= vc` (so an
     * install that modehelper blocked when the car left Park can retry later). */
    static boolean alreadyAppliedUrl(String url, String lastUrl, int installedVc, boolean force) {
        if (force || url == null || !url.equals(lastUrl)) return false;
        Matcher m = Pattern.compile("[?&]v=([0-9]+)").matcher(url);
        if (m.find()) {
            try {
                int remoteVc = Integer.parseInt(m.group(1));
                if (remoteVc > 0 && installedVc > 0 && remoteVc > installedVc) return false;
            } catch (Exception ignored) {}
        }
        return true;
    }

    private static int installedVersionCode(Context ctx, String targetPkg) {
        if (targetPkg == null || targetPkg.equals(ctx.getPackageName())) {
            return BuildConfig.VERSION_CODE;
        }
        try {
            return ctx.getPackageManager().getPackageInfo(targetPkg, 0).versionCode;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void startUpdate(final Context ctx, final String url, final String targetPkg,
                                    final boolean force, final Progress p) {
        com.geely.drivemem.util.AppExecutors.runNet(() -> {
            try {
                String u = (url == null) ? "" : url.trim();
                if (u.isEmpty() || u.equalsIgnoreCase("go")) {
                    u = Prefs.getUpdateUrl(ctx, DEFAULT_URL);
                    if (u.trim().isEmpty()) u = DEFAULT_URL;
                }
                if (!u.startsWith("https://")) { p.step("erro: URL precisa ser https"); return; }

                String blocked = installBlockedReason(force);
                if (blocked != null) {
                    if (p != null) p.step(blocked);
                    Log.w(TAG, "Update blocked: " + blocked);
                    return;
                }

                u = cacheBust(u);

                // Has this URL already been applied? Retained MQTT commands are
                // redelivered on every reconnect, so this check avoids repeated
                // downloads/installs of the same APK while still allowing a
                // blocked ?v=<vc> update (or an explicit force) to retry.
                if (alreadyAppliedUrl(u, Prefs.getUpdateLastUrl(ctx),
                        installedVersionCode(ctx, targetPkg), force)) {
                    p.step("já aplicado"); return;
                }

                // Delegate to the helper if installed: modehelper runs as uid
                // system with INSTALL_PACKAGES and can install silently. Hand
                // over the URL, not the file, because modehelper cannot read
                // Drive Assist's 0700-owned cache directory. Record the URL BEFORE
                // delegating to prevent an install loop: a successful install
                // replaces this process mid-call, so the recorded URL is the
                // only way to detect if this URL was already applied.
                if (helperPresent(ctx)) {
                    // Recorded BEFORE handing over, not after: a successful
                    // install kills this process mid-call.
                    Prefs.setUpdateLastUrl(ctx, u);
                    p.step("entregue ao helper de sistema");
                    Intent i = new Intent(HELPER_INSTALL).setPackage(HELPER_PKG);
                    i.putExtra("url", u);
                    if (force) i.putExtra("force", force);
                    ctx.sendBroadcast(com.geely.drivemem.controls.HelperProof.attach(ctx, i));
                    return;
                }
                p.step("sem helper — tentando root");

                p.step("baixando");
                File out = new File(ctx.getCacheDir(), "update.apk");
                HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                c.setConnectTimeout(15000); c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "Drive Assist");
                int code = c.getResponseCode();
                if (code != 200) { p.step("erro: HTTP " + code); return; }
                long total = 0;
                try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[8192]; int n;
                    while ((n = in.read(buf)) > 0) { fo.write(buf, 0, n); total += n; }
                }
                // validate the PK "magic" (zip/apk) before trying to install
                byte[] head = new byte[2];
                try (FileInputStream fi = new FileInputStream(out)) { if (fi.read(head) < 2) head[0] = 0; }
                if (head[0] != 'P' || head[1] != 'K') { p.step("erro: arquivo nao e apk"); return; }

                // Compare the downloaded APK's hash with the installed one to
                // verify they are identical. This catches relabeled APKs and
                // CloudFlare cache issues more reliably than version comparison.
                String mine = sha256(new File(ctx.getPackageCodePath()));
                String got  = sha256(out);
                if (mine != null && mine.equals(got)) {
                    Prefs.setUpdateLastUrl(ctx, u);
                    p.step("já instalado (" + got.substring(0, 8) + ")");
                    return;
                }
                Log.i(TAG, "update: installed=" + mine + " downloaded=" + got);

                p.step("instalando (" + (total / 1024) + " KB)");
                Process pr = Runtime.getRuntime().exec(new String[]{"su", "0", "pm", "install", "-r", out.getAbsolutePath()});
                String res = readAll(pr.getInputStream()) + " " + readAll(pr.getErrorStream());
                pr.waitFor();
                Log.i(TAG, "update pm install: " + res);
                boolean ok = res.toLowerCase(java.util.Locale.ROOT).contains("success");
                if (ok) Prefs.setUpdateLastUrl(ctx, u);
                p.step(ok ? "OK — atualizado" : "erro: " + res.trim());
            } catch (Throwable t) { Log.w(TAG, "update error: " + t); p.step("erro: " + t); }
        });
    }

    // SHA-256 of a file, in hex; null if it cannot be read
    public static String sha256(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) { Log.w(TAG, "sha256: " + t); return null; }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] u = new byte[512]; int n;
        while ((n = in.read(u)) > 0) b.write(u, 0, n);
        return b.toString("UTF-8").trim();
    }

    // Is the privileged helper installed? Its absence is a normal state, not an
    // error: a unit without it simply falls back to the root path, which is what
    // shipped before.
    private static boolean helperPresent(Context ctx) {
        try { ctx.getPackageManager().getPackageInfo(HELPER_PKG, 0); return true; }
        catch (Throwable t) { return false; }
    }
}
