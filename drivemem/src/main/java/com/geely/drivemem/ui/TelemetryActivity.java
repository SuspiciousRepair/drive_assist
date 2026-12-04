package com.geely.drivemem.ui;

import com.geely.drivemem.R;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.CarDataHub;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.car.Telemetry;
import com.geely.drivemem.controls.AdbGate;
import com.geely.drivemem.controls.DoorWindow;
import com.geely.drivemem.controls.GeelySwitch;
import com.geely.drivemem.controls.Purge;
import com.geely.drivemem.controls.TurboMode;
import com.geely.drivemem.hvac.ComfortHub;
import com.geely.drivemem.net.AbrpUploader;
import com.geely.drivemem.net.CertImporter;
import com.geely.drivemem.net.MqttReporter;
import com.geely.drivemem.net.MqttTls;
import com.geely.drivemem.net.Updater;
import com.geely.drivemem.services.OutTempService;
import com.geely.drivemem.services.SocIconService;
import com.geely.drivemem.services.TelemetryService;
import com.geely.drivemem.services.WifiIconService;
import com.geely.drivemem.util.Modes;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Drive Assist's settings, in the style of the native ones: the left sidebar picks the
// section and the right-hand panel swaps in-place (no screen change).
//   MQTT | Drive Mode | Menu bar
public class TelemetryActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout content;             // right-hand panel (swapped per section)
    private LinearLayout outer;               // whole-screen root -- background swapped per section, see selectSection()
    // THE ORDER OF THE NAV LIVES HERE AND NOWHERE ELSE. The index is not just a
    // position: it is passed through the "section" intent extra to survive the
    // recreate() a theme change causes, so a renumber done in one place and not
    // the other lands you on the wrong page with no error. Named, it cannot drift.
    // Order = how often you actually touch it while using the car.
    private static final int SEC_DRIVE = 0;   // driving mode
    private static final int SEC_BAR   = 1;   // what shows in the menu bar
    private static final int SEC_LOOK  = 2;   // appearance
    static final int SEC_MQTT  = 3;   // set once and forgotten
    // Doors and glass. Its own section rather than a header buried at the bottom
    // of MQTT: everything here MOVES THE CAR, which is a different kind of
    // setting from a broker address. Appended rather than inserted, because the
    // open section survives a theme change as an intent extra and renumbering
    // would land somebody on the wrong page.
    private static final int SEC_DOORS = 4;
    public static final String EXTRA_SECTION = "section";
    // The dashcam's recordings. A SECTION and not its own screen, so the sidebar
    // is always there to leave by — which is why this one needs no back button
    // while a standalone Activity did.
    public static final int SEC_CLIPS = 5;
    // 6 and 7 were Charging and Stats. Both moved to the main screen's dock
    // and their sections were removed — the numbers stay retired, never
    // reused, by the same "never renumbered" rule.
    // OBD2 dongle — same rule again. Was "OBD2 + ABRP" until ABRP got its
    // own page (SEC_ABRP); the number stayed with the dongle.
    static final int SEC_OBD = 8;
    // 9 was Spotify (removed with the Spotify sign-in): retired, never reused.
    private static final int SEC_SYSTEM = 10;
    // The Integrations page: one sidebar item, one tile per integration
    // (Integrations.ALL). MQTT and OBD above are no longer sidebar
    // items; they are the pages those tiles open.
    private static final int SEC_INTEGRATIONS = 11;
    static final int SEC_ABRP = 12;
    // Car app translations (OemTranslations). Appended, same reason as SEC_DOORS.
    static final int SEC_OEM_TEXT = 14;
    // The music card and its lyrics (TelemetryMusicSection). Appended, same reason as SEC_DOORS.
    static final int SEC_MUSIC = 15;
    // Maintenance schedule, jolt sensitivity, and battery health guide (TelemetryDiarySection).
    public static final int SEC_DIARY = 16;
    // Security: PIN lock & Trusted Phone unlock for Valet Mode and Config. Appended.
    private static final int SEC_SECURITY = 17;
    // Automatic OSM tolls integration (TelemetryTollsSection). Appended.
    static final int SEC_TOLLS = 18;
    // Self-hosted DriveCompanion sync integration (TelemetryCompanionSection). Appended.
    static final int SEC_COMPANION = 19;
    // Multi-finger gestures (TelemetryGesturesSection). Appended.
    static final int SEC_GESTURES = 20;
    // CarPlay night fix (CarplayNightFix). Appended, same reason as SEC_DOORS.
    static final int SEC_CARPLAY_FIX = 21;

    private final List<TextView> navItems = new ArrayList<>();
    private TextView status;                  // recreated by each panel that needs it

    // Section instances kept for post-construction updates (refreshStatus, refreshCertUi)
    private TelemetryMqttSection mqttSection;
    private static final int REQ_CODE_PICK_CERT = 4201;  // used by mqttSection file picker
    private TelemetryClipsSection clipsSection;
    private TelemetryDriveSection driveSection;
    private TelemetryObdSection obdSection;
    private TelemetryAbrpSection abrpSection;
    private TelemetryCompanionSection companionSection;
    private TelemetryIntegrationsSection integrationsSection;
    private TelemetrySystemSection systemSection;
    private TelemetryBarSection barSection;
    private TelemetryLookSection lookSection;

    // Keeps liveDrive/liveRegen actually LIVE. Without this the border was a
    // one-time snapshot (taken on screen-open or right after Apply) that went
    // stale the moment the car changed on its own — reported live: saved
    // Sport, watched the car settle back to Eco a few seconds later, and the
    // card kept showing Sport with fill AND border because nothing was
    // listening. Event, not poll — CarActor's own "car.drive_mode"/
    // "car.regen_mode" watch (registered once, in its constructor) now,
    // not a CarPropertyManager callback this screen registers itself —
    // that used to leak a duplicate watch every time the Drive section was
    // re-visited, since it was only ever unregistered in onDestroy().
    // carActorSubscribed below is what fixes that: subscribe once, ever.
    private final EntityBus.Listener driveListener = (key, reading) -> {
        if (driveSection != null && reading.status == CarActor.Reading.Status.OK && reading.value instanceof Integer) {
            driveSection.updateModeFromCar((Integer) reading.value, -1, true, false);
        }
    };
    private final EntityBus.Listener regenListener = (key, reading) -> {
        if (driveSection != null && reading.status == CarActor.Reading.Status.OK && reading.value instanceof Integer) {
            driveSection.updateModeFromCar(-1, (Integer) reading.value, false, true);
        }
    };
    private boolean carActorSubscribed = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Style.load(this);                 // before any View
        section = getIntent().getIntExtra("section", SEC_DRIVE);   // come back to the same section on recreate
        if (b != null) {                  // a theme change recreates the page: no second PIN
            gateUnlocked = b.getBoolean("gate_unlocked", false);
            gateStoppedAt = b.getLong("gate_stopped_at", 0L);
            gateValetAtUnlock = b.getBoolean("gate_valet", false);
            gateAsking = b.getBoolean("gate_asking", false);
        }

        Style.edgeToEdge(this);
        outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        // Background itself is set per-section in selectSection(), once the
        // initial section is known -- not here.

        // ---- sidebar ----
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        // Sidebar type matches the car's own settings menu (~26-30sp rows), not
        // phone sizes: at 18sp it read far smaller than the OEM menu beside it.
        // 310 wide so "Modo de Condução" fits one line at 26sp; the content
        // panel left over (1920-310-44 = 1566) still holds two ConfigCards
        // columns (2x760+24) and four integration tiles (4x370+3x24).
        side.setLayoutParams(new LinearLayout.LayoutParams(Style.dp(this, 310), ViewGroup.LayoutParams.MATCH_PARENT));
        int sp = Style.dp(this, 12);
        side.setPadding(sp, Style.dp(this, 22) + Style.statusBarHeight(this), sp, sp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Style.backButton(this, this::finish));
        TextView title = Style.title(this, getString(R.string.cfg_title));
        title.setTextSize(26);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Style.dp(this, 12);
        title.setLayoutParams(tlp);
        head.addView(title);
        side.addView(head);
        Style.gap(side, this, 10);

        // The list itself scrolls independently of the fixed title/back
        // row above it — CAR/DISPLAY/INTEGRATIONS plus a 10th item finally
        // ran past what the old unscrollable sidebar could reliably fit.
        ScrollView navScroll = new ScrollView(this);
        navScroll.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.VERTICAL);
        navScroll.addView(nav);
        side.addView(navScroll);

        // Grouped by what a section actually IS, not the order it was
        // added — CAR (controls/reads the car itself), DISPLAY (the app's
        // own look, no external dependency), INTEGRATIONS (talks to an
        // outside device/service/account: a broker, a Bluetooth dongle, a
        // web API).
        nav.addView(sideGroupLabel(getString(R.string.cfg_group_car)));
        nav.addView(navItem(getString(R.string.cfg_nav_drive), SEC_DRIVE));
        nav.addView(navItem(getString(R.string.cfg_nav_doors), SEC_DOORS));
        nav.addView(navItem(getString(R.string.cfg_nav_gestures), SEC_GESTURES));
        nav.addView(navItem(getString(R.string.cfg_nav_diary), SEC_DIARY));
        nav.addView(navItem(getString(R.string.cfg_nav_clips), SEC_CLIPS));

        nav.addView(sideGroupLabel(getString(R.string.cfg_group_display)));
        nav.addView(navItem(getString(R.string.cfg_nav_bar),   SEC_BAR));
        nav.addView(navItem(getString(R.string.cfg_nav_look),  SEC_LOOK));

        // One item for every integration, however many there are: they
        // are tiles on its page (Integrations.ALL), not sidebar rows.
        nav.addView(sideGroupLabel(getString(R.string.cfg_group_app)));
        nav.addView(navItem(getString(R.string.cfg_nav_integrations), SEC_INTEGRATIONS));
        nav.addView(navItem(getString(R.string.cfg_nav_security), SEC_SECURITY));
        nav.addView(navItem(getString(R.string.cfg_nav_system), SEC_SYSTEM));

        // ---- content panel (scrollable) ----
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int cp = Style.dp(this, 22);
        content.setPadding(cp, cp + Style.statusBarHeight(this), cp, cp);
        scroll.addView(content);
        Style.addMirrored(outer, 0, side, scroll);

        setContentView(outer);
        selectSection(section);
    }

    private int section = 0;   // open section (survives the recreate caused by a theme change)

    // Small caption above a cluster of nav items — same idea as Style.header()
    // but sized for the 310dp sidebar rather than the content panel.
    private TextView sideGroupLabel(String label) {
        TextView t = new TextView(this);
        t.setText(label.toUpperCase(java.util.Locale.getDefault()));
        t.setTextColor(Style.blend(Style.TEXT_DIM, Style.TEXT, 0.3f));
        t.setTextSize(15);
        t.setLetterSpacing(0.05f);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Style.dp(this, 14);
        lp.bottomMargin = Style.dp(this, 4);
        t.setLayoutParams(lp);
        return t;
    }

    // Selected sidebar row: a thin accent bar on the left edge plus a faint
    // tinted row background, matching this car's own OEM settings menu
    // (thin blue rail + tinted label, sharp -- no glow) instead of the
    // solid filled pill this used before.
    private android.graphics.drawable.Drawable selectedNavBg() {
        android.graphics.drawable.GradientDrawable row = new android.graphics.drawable.GradientDrawable();
        row.setColor(Style.blend(Style.ACCENT, Style.cardFillColor(), 0.88f));
        android.graphics.drawable.GradientDrawable bar = new android.graphics.drawable.GradientDrawable();
        bar.setColor(Style.ACCENT);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
            new android.graphics.drawable.Drawable[]{row, bar});
        ld.setLayerGravity(1, Gravity.LEFT | Gravity.FILL_VERTICAL);
        ld.setLayerWidth(1, Style.dp(this, 3));
        return ld;
    }

    // sidebar item: stays highlighted while it is the selected one
    private TextView navItem(String label, final int idx) {
        TextView t = new TextView(this);
        t.setText(label); t.setTextSize(26);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMinHeight(Style.dp(this, 64));   // taller buttons, easy to hit
        t.setPadding(Style.dp(this, 14), Style.dp(this, 14), Style.dp(this, 14), Style.dp(this, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Style.dp(this, 8);
        t.setLayoutParams(lp);
        t.setOnClickListener(v -> selectSection(idx));
        t.setTag(idx);   // the section this button opens — NOT its position in
                          // navItems. Doors was appended after Mqtt to keep
                          // SEC_MQTT's value stable, so list order and SEC_*
                          // order differ; the highlight has to key off this,
                          // not off the loop index below.
        navItems.add(t);
        return t;
    }

    // Only these three sections get the OEM car render as their background
    // (see Style.configScreenBg) -- everything else gets a flat fill
    // (Style.configScreenBgSolid), per the owner's explicit choice of which
    // pages should carry it.
    private boolean sectionHasCarBg(int idx) {
        return idx == SEC_DRIVE || idx == SEC_DOORS || idx == SEC_BAR;
    }

    // Top of an integration's own page: back to the tiles, then its icon and
    // name, so the page says which integration it is without the sidebar.
    private View integrationHeader(Integrations.Integration in) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, 0, Style.dp(this, 18));
        row.addView(Style.backButton(this, () -> selectSection(SEC_INTEGRATIONS)));

        ImageView icon = new ImageView(this);
        android.graphics.drawable.GradientDrawable badge = new android.graphics.drawable.GradientDrawable();
        badge.setCornerRadius(Style.dp(this, 12));
        badge.setColor(in.color);
        icon.setBackground(badge);
        int ip = Style.dp(this, 9);
        icon.setPadding(ip, ip, ip, ip);
        icon.setImageResource(in.iconRes);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Style.dp(this, 48), Style.dp(this, 48));
        ilp.leftMargin = Style.dp(this, 16);
        row.addView(icon, ilp);

        TextView name = Style.title(this, getString(in.nameRes));
        name.setTextSize(24);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.leftMargin = Style.dp(this, 14);
        row.addView(name, nlp);
        return row;
    }

    private void selectSection(int idx) {
        section = idx;
        outer.setBackground(sectionHasCarBg(idx) ? Style.configScreenBg(this) : Style.configScreenBgSolid(this));
        // An integration's own page keeps "Integrations" lit in the sidebar.
        int navIdx = Integrations.forSection(idx) != null ? SEC_INTEGRATIONS : idx;
        for (TextView t : navItems) {
            boolean sel = ((Integer) t.getTag() == navIdx);
            t.setBackground(sel ? selectedNavBg() : null);
            t.setTextColor(sel ? Style.ACCENT : Style.TEXT_DIM);
            t.setTypeface(null, sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        }
        // A section that is replaced must not act later (its Record switch
        // re-check). removeAllViews() detaches it; this also covers a section
        // that was never attached to a window.
        if (idx != SEC_CLIPS && content != null) content.removeCallbacks(clipsRecheck);
        if (clipsSection != null) { clipsSection.cancelPending(); clipsSection = null; }
        content.removeAllViews();
        integrationsSection = null;
        obdSection = null;
        abrpSection = null;
        companionSection = null;
        Integrations.Integration integration = Integrations.forSection(idx);
        if (integration != null) content.addView(integrationHeader(integration));
        switch (idx) {
            case SEC_BAR:   barSection = new TelemetryBarSection(this); content.addView(barSection); break;
            case SEC_LOOK:  lookSection = new TelemetryLookSection(this); content.addView(lookSection); break;
            case SEC_MQTT:
                mqttSection = new TelemetryMqttSection(this);
                content.addView(mqttSection);
                break;
            case SEC_DOORS: content.addView(new TelemetryDoorsSection(this)); break;
            case SEC_GESTURES: content.addView(new TelemetryGesturesSection(this)); break;
            case SEC_CLIPS:
                clipsSection = new TelemetryClipsSection(this, () -> selectSection(SEC_CLIPS));
                content.addView(clipsSection);
                break;
            case SEC_INTEGRATIONS:
                integrationsSection = new TelemetryIntegrationsSection(this, this::selectSection);
                content.addView(integrationsSection);
                break;
            case SEC_OBD:
                obdSection = new TelemetryObdSection(this);
                content.addView(obdSection);
                break;
            case SEC_ABRP:
                abrpSection = new TelemetryAbrpSection(this);
                content.addView(abrpSection);
                break;
            case SEC_COMPANION:
                companionSection = new TelemetryCompanionSection(this);
                content.addView(companionSection);
                break;
            case SEC_MUSIC: content.addView(new TelemetryMusicSection(this)); break;
            case SEC_DIARY: content.addView(new TelemetryDiarySection(this, () -> selectSection(SEC_CLIPS))); break;
            case SEC_OEM_TEXT: content.addView(new TelemetryOemTextSection(this)); break;
            case SEC_CARPLAY_FIX: content.addView(new TelemetryCarplayFixSection(this)); break;
            case SEC_TOLLS: content.addView(new TelemetryTollsSection(this)); break;
            case SEC_SECURITY: content.addView(new TelemetrySecuritySection(this)); break;
            case SEC_SYSTEM: systemSection = new TelemetrySystemSection(this); content.addView(systemSection); break;
            default:       // SEC_DRIVE, and the landing page
                driveSection = new TelemetryDriveSection(this);
                content.addView(driveSection);
                if (!carActorSubscribed) {
                    carActorSubscribed = true;
                    EntityBus.subscribe("car.drive_mode", driveListener);
                    EntityBus.subscribe("car.regen_mode", regenListener);
                }
                break;
        }
        // Every page change: the OBD2/ABRP live listeners follow the page, so
        // they stop as soon as you leave it instead of running until onDestroy.
        buildObdListeners();
    }




    // =====================================================================
    // OBD2 dongle and ABRP pages
    // =====================================================================
    // See onDestroy() — unsubscribed there, and re-subscribed fresh each
    // time buildObdListeners() runs (the section can be rebuilt without the
    // Activity being destroyed, same reason driveListener/regenListener need this).
    // One hub listener (CLAUDE.md rule 7) for the OBD/CAN panel: status and
    // values both come from the hub's obd.*, can.* and energy.* keys.
    private com.geely.drivemem.car.EntityBus.Listener energyHubListener;
    private static String[] energyPanelKeys() {
        java.util.List<String> k = new java.util.ArrayList<>();
        java.util.Collections.addAll(k, com.geely.drivemem.sensors.ObdHub.KEYS);
        java.util.Collections.addAll(k, com.geely.drivemem.sensors.CanHub.KEYS);
        k.add(com.geely.drivemem.sensors.EnergyHub.SOURCE);
        return k.toArray(new String[0]);
    }
    private AbrpUploader.Listener abrpDebugListener;
    private com.geely.drivemem.sync.DriveSyncManager.Listener syncDebugListener;

    // Subscribe listeners for the OBD section — UI building happens in
    // TelemetryObdSection.constructor. Listeners are unsubscribed in onDestroy().
    private void buildObdListeners() {
        // Drop whatever the other page subscribed, then subscribe for this one.
        if (energyHubListener != null) {
            for (String k : energyPanelKeys()) com.geely.drivemem.car.EntityBus.unsubscribe(k, energyHubListener);
        }
        if (abrpDebugListener != null) AbrpUploader.unsubscribe(abrpDebugListener);
        if (syncDebugListener != null) {
            com.geely.drivemem.sync.DriveSyncManager.unsubscribe(syncDebugListener);
        }
        energyHubListener = null; abrpDebugListener = null;
        syncDebugListener = null;

        if (abrpSection != null) {
            final TelemetryAbrpSection sec = abrpSection;
            abrpDebugListener = () -> runOnUiThread(sec::updateAbrpDisplay);
            AbrpUploader.subscribe(abrpDebugListener);
            sec.updateAbrpDisplay();
        }
        if (companionSection != null) {
            final TelemetryCompanionSection sec = companionSection;
            syncDebugListener = () -> runOnUiThread(sec::updateSyncDisplay);
            com.geely.drivemem.sync.DriveSyncManager.subscribe(syncDebugListener);
            sec.updateSyncDisplay();
        }
        if (obdSection == null) return;
        final TelemetryObdSection obd = obdSection;

        // OBD/CAN status and values: refreshed from the hub. EntityBus
        // delivers on the car thread and only on change (at most every 2 s
        // per key), so this costs the hub almost nothing.
        energyHubListener = (key, reading) -> runOnUiThread(() -> {
            obd.updateObdStatus(this, Prefs.getObd2Enabled(this));
            obd.updateObdDisplay();
        });
        for (String k : energyPanelKeys()) com.geely.drivemem.car.EntityBus.subscribe(k, energyHubListener);
        obd.updateObdStatus(this, Prefs.getObd2Enabled(this));
        obd.updateObdDisplay();
    }

    private TextView sectionLabel(String text) {
        TextView t = new TextView(this);
        t.setTextColor(Style.TEXT_DIM); t.setTextSize(13);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setText(text);
        return t;
    }

    // =====================================================================
    // MQTT panel (extracted to TelemetryMqttSection)
    // =====================================================================
    // Same Updater the MQTT command uses, so it inherits the same locks: https
    // only, signature must match, and the helper does the install. Progress lands
    // in the status line because there is no other place to watch it from the
    // driver's seat — and there will be no success message, since a successful
    // install kills this process.
    // logMqtt stub: MQTT logging moved to TelemetryMqttSection, but updateCheck()
    // and updateCheckHelper() in TelemetrySystemSection still call this; we keep it as a no-op.
    private void logMqtt(String tag, String msg) {
        // No-op: MQTT-specific logging is now handled by TelemetryMqttSection.
        // System logging (updateCheck, updateCheckHelper) simply doesn't log to MQTT log.
    }


    private LinearLayout toggleRow(String label, boolean on, GeelySwitch.OnToggle cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Style.dp(this, 8), 0, Style.dp(this, 8));
        GeelySwitch sw = new GeelySwitch(this);
        sw.setLockSeconds(Prefs.getSwitchLockS(this, GeelySwitch.DEFAULT_LOCK_S));
        sw.setCheckedSilently(on);
        sw.setOnToggle(cb);
        row.addView(sw);
        TextView lbl = Style.label(this, label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Style.dp(this, 14);
        lbl.setLayoutParams(lp);
        row.addView(lbl);
        return row;
    }

    // =====================================================================
    private EditText field(LinearLayout parent, String label, String val, int type) {
        TextView l = new TextView(this);
        l.setText(label); l.setTextColor(Style.TEXT_DIM); l.setTextSize(14);
        l.setPadding(0, Style.dp(this, 10), 0, Style.dp(this, 2));
        parent.addView(l);
        EditText e = new EditText(this);
        e.setText(val); e.setInputType(type);
        e.setTextColor(Style.TEXT); e.setTextSize(17);
        e.setBackground(Style.card(Style.CARD, this));
        int p = Style.dp(this, 12);
        e.setPadding(p, p, p, p);
        parent.addView(e);
        return e;
    }

    private TextView action(String label, int color, Runnable onClick) {
        TextView t = new TextView(this);
        t.setText(label); t.setTextColor(Style.onFill(color)); t.setTextSize(18);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Style.card(color, this));
        int pv = Style.dp(this, 16);
        t.setPadding(pv, pv, pv, pv);
        t.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = Style.dp(this, 4);
        lp.setMargins(m, Style.dp(this, 8), m, 0);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView button(String label, int color, Runnable onClick) {
        TextView t = new TextView(this);
        t.setText(label); t.setTextColor(Style.onFill(color)); t.setTextSize(15);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Style.card(color, this));
        int ph = Style.dp(this, 18);
        int pv = Style.dp(this, 12);
        t.setPadding(ph, pv, ph, pv);
        t.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int m = Style.dp(this, 4);
        lp.setMargins(m, Style.dp(this, 8), m, 0);
        t.setLayoutParams(lp);
        return t;
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PIN_GATE) {
            gateAsking = false;
            if (resultCode == RESULT_OK) {
                markUnlocked(com.geely.drivemem.state.ValetSession.isActive(this));
            } else {
                finish();
            }
            return;
        }
        if (requestCode == REQ_CODE_PICK_CERT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                InputStream is = getContentResolver().openInputStream(data.getData());
                if (is != null && mqttSection != null) {
                    mqttSection.importCertFromFile(is);
                }
            } catch (Throwable t) {
                com.geely.drivemem.util.BigToast.makeText(this, "Erro ao carregar arquivo selecionado: " + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
        }
    }

    // Refreshes status lines after returning from external activities
    // ---- Security gate ----
    // The page locks itself, so every way in meets the PIN: the cog, the
    // Diary's shortcut, recents, any future link. A button that asked for the
    // PIN would leave all the others open.
    private static final long GATE_RELOCK_MS = 60_000L;
    private boolean gateUnlocked;
    private long gateStoppedAt;        // elapsedRealtime of the last onStop while unlocked
    private boolean gateValetAtUnlock;
    private boolean gateAsking;        // the PIN page is open
    private static final int REQ_PIN_GATE = 7301;

    @Override protected void onStart() {
        super.onStart();
        checkGate();
    }

    @Override protected void onStop() {
        super.onStop();
        if (gateUnlocked) gateStoppedAt = android.os.SystemClock.elapsedRealtime();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("gate_unlocked", gateUnlocked);
        out.putLong("gate_stopped_at", gateStoppedAt);
        out.putBoolean("gate_valet", gateValetAtUnlock);
        out.putBoolean("gate_asking", gateAsking);
    }

    private void checkGate() {
        if (gateAsking) return;
        boolean valet = com.geely.drivemem.state.ValetSession.isActive(this);
        if (gateUnlocked) {
            boolean away = gateStoppedAt > 0
                && android.os.SystemClock.elapsedRealtime() - gateStoppedAt > GATE_RELOCK_MS;
            // Valet started since the unlock: the car changed hands, lock again.
            if (away || (valet && !gateValetAtUnlock)) gateUnlocked = false;
        }
        if (gateUnlocked) {
            showGated(true);
            return;
        }
        switch (com.geely.drivemem.util.SecurityLock.settingsGate(this)) {
            case OPEN:
                markUnlocked(valet);
                return;
            case BLOCKED:
                com.geely.drivemem.util.BigToast.makeText(this, R.string.sec_valet_blocks_settings,
                    android.widget.Toast.LENGTH_SHORT).show();
                finish();
                return;
            case NEED_PIN:
            default:
                // The PIN page is a page of its own, on top of this one.
                showGated(false);
                gateAsking = true;
                startActivityForResult(
                    PinGateActivity.intent(this, R.string.sec_unlock_settings), REQ_PIN_GATE);
        }
    }

    private void markUnlocked(boolean valet) {
        gateUnlocked = true;
        gateStoppedAt = 0L;
        gateValetAtUnlock = valet;
        showGated(true);
    }

    /** Keeps the page blank under the PIN page until the PIN is right. */
    private void showGated(boolean visible) {
        getWindow().getDecorView().setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    @Override protected void onResume() {
        super.onResume();
        if (mqttSection != null) {
            mqttSection.refreshCertUi();
        }
        if (integrationsSection != null) integrationsSection.refresh();
    }

    private final Runnable clipsRecheck = () -> {
        if (section == SEC_CLIPS && !isFinishing() && !isDestroyed()) {
            selectSection(SEC_CLIPS);
        }
    };

    /** Schedules one live re-check of recorder.state after a mode tap (survives refresh). */
    void scheduleClipsRecheck() {
        if (content == null) return;
        content.removeCallbacks(clipsRecheck);
        content.postDelayed(clipsRecheck, com.geely.drivemem.util.Clips.RECHECK_MS);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (content != null) content.removeCallbacks(clipsRecheck);
        if (clipsSection != null) { clipsSection.cancelPending(); clipsSection = null; }
        if (carActorSubscribed) {
            EntityBus.unsubscribe("car.drive_mode", driveListener);
            EntityBus.unsubscribe("car.regen_mode", regenListener);
        }
        if (energyHubListener != null) {
            for (String k : energyPanelKeys()) com.geely.drivemem.car.EntityBus.unsubscribe(k, energyHubListener);
        }
        if (abrpDebugListener != null) AbrpUploader.unsubscribe(abrpDebugListener);
        if (syncDebugListener != null) {
            com.geely.drivemem.sync.DriveSyncManager.unsubscribe(syncDebugListener);
        }
    }
}
