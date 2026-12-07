package com.geely.drivemem.ui;

import com.geely.drivemem.R;

import com.geely.drivemem.art.ArtView;
import com.geely.drivemem.art.PanelCardView;
import com.geely.drivemem.art.SkylineArtView;
import com.geely.drivemem.art.VaporArtView;
import com.geely.drivemem.car.AmbientLight;
import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.controls.KonamiView;
import com.geely.drivemem.controls.Purge;
import com.geely.drivemem.controls.QuickButtons;
import com.geely.drivemem.controls.TurboMode;
import com.geely.drivemem.hvac.ComfortHub;
import com.geely.drivemem.hvac.ComfortRuler;
import com.geely.drivemem.hvac.EffortTable;
import com.geely.drivemem.net.AbrpUploader;
import com.geely.drivemem.sensors.CanEnergyReader;
import com.geely.drivemem.sensors.CanHub;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.GateState;
import com.geely.drivemem.state.PanelState;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.util.BootReceiver;
import com.geely.drivemem.util.CarMediaSessions;
import com.geely.drivemem.util.LayoutWait;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.net.Updater;
import com.geely.drivemem.util.Style;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Main climate control screen with CarPlay-style card layout. Displays
 * HVAC controls (temperature, fan, recirculation), window purge, turbo/regen
 * mode, music playback, charging status, gate access, and HA context cards. */
public class ComfortActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    // Config > Look > Extra dark (#89): dims this screen at night while driving.
    private final ExtraDark extraDark = new ExtraDark(this, ui);
    /** Config's Darkest mode Try button opened this screen. */
    private boolean tryDarkest;
    private TextView hint;
    // elements that follow the colour of the cabin ambient light
    private ArtView art;
    private boolean fullBleed;
    private PanelCardView card;      // HA context card's WebView
    private LinearLayout panelCard;  // the card it lives in -- see panelCard()
    private TextView closeBtn;       // X to dismiss the card
    private boolean lastPanelAvailable = false;
    private String currentPayload = "";
    private String shownPayload = null;   // the card actually on screen (null = none)
    // comfort ruler: the on-screen scale + the step logic
    private ComfortRuler comfortRuler;
    private TextView bigOutside;
    private android.widget.ImageView scaleView;
    private android.widget.ImageView recircBtn;
    private boolean recircOn = false;
    private android.widget.ImageView windDirIcon;
    private android.widget.ImageView rearDefrostIcon;
    private android.widget.ImageView rearDefrostBtn;   // a switch tile, when a button slot has it
    /** The Climate card's switch tiles: what Config > Gestures picked for its
     * buttons (GestureActions.buttonSlots), and that list as built. */
    private LinearLayout switchRow;
    private String switchSlotsAtBuild;
    private int currentWindDir = 0;
    private boolean rearDefrostOn = false;
    // Status sidebar (left edge): connection state only, no
    // control surface — see statusSidebar()/refreshStatusSidebar().
    private static final int MODE_CARDS = 0;
    private static final int MODE_DRIVING_STATS = 1;
    private static final int MODE_DIARY = 3;
    private int mainViewMode = MODE_CARDS;

    private android.widget.ImageView haStatusIcon, abrpStatusIcon, obd2StatusIcon, dashStatusIcon;
    private LinearLayout statusCluster;
    private android.widget.ImageView cardsDockIcon, statsDockIcon, diaryDockIcon, phoneDockIcon;
    /** The Climate card's Record tile (the "Dashcam clip" action), when picked. */
    private LinearLayout dashClipTile;
    private android.widget.ImageView dashClipIcon;
    private TextView dashClipTimer;
    private volatile Boolean cachedHas360;
    private volatile com.geely.drivemem.util.Clips.Status cachedDashStatus;
    private volatile String cachedDashMode;
    private final java.util.concurrent.atomic.AtomicBoolean dashReadBusy = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final com.geely.drivemem.sensors.DashEvents.Listener dashStateListener =
        () -> ui.post(this::restartDashRecTick);
    private final Runnable dashRecTick = new Runnable() {
        @Override public void run() {
            pollDashStatusAsync();
            // The seconds are only for the Record tile's timer.
            if (isManualCached() && dashClipTile != null && dashClipTile.isAttachedToWindow()) {
                ui.postDelayed(this, 1000);
            }
        }
    };
    /** A gesture or the floating panel can start the recording too: the
     * tile's timer counts from any start, not only from its own touch. */
    private void restartDashRecTick() {
        ui.removeCallbacks(dashRecTick);
        ui.post(dashRecTick);
    }
    private View diaryBadgeDot;
    private DailyStatsView dailyStatsView;
    private FrameLayout statsContainer;
    private CarDiaryView carDiaryView;
    private FrameLayout diaryContainer;
    private FrameLayout konamiZone;
    // purge: one button, both directions. The Purge object holds where each pane
    // was before it moved, so closing puts them back rather than shutting them.
    private android.widget.ImageView purgeBtn;
    // Real per-area readings, kept only to answer "is ANY window still open"
    // without re-reading the car — filled by car.window_pos pushes.
    private final java.util.Map<Integer, Integer> windowPos = new java.util.HashMap<>();
    private final Purge purge = Purge.shared();
    private boolean purgeOpen = false;

    /** Gate card: shown only while HA says the gate is reachable. */
    private GateCard gateCard;

    /** Turbo card: up to three buttons side by side, picked in Config >
     * Drive (issue #15): Turbo (30s Sport-mode boost with a countdown bar),
     * Regen (Strong-Regen toggle or level cycle) and AVAS (on/off). They
     * share one outer card and visibility rule (driving-only). TurboMode
     * itself is process-wide (see its header comment). */
    private android.widget.ImageView turboBarView;
    private LinearLayout turboCardView;   // visibility gated on CarState — driving only, see the listener below
    private boolean lastTurboVisible = false;   // same "did it actually change" tracking as gate/music, see onResume
    private boolean turboEnabledAtBuild;   // so onResume can notice a Config change and recreate()
    private boolean skylineEnabledAtBuild; // same idea, for "Show skyline art"
    private long skylineSeedAtBuild;       // and for the fixed/chosen seed
    // Regen and AVAS buttons: taps, icons and hub listeners, shared with the floating panel.
    private final QuickButtons quickButtons = new QuickButtons(this, ui);
    /** The same Regen and AVAS logic for the Climate card's picked buttons
     * (Config > Gestures): they show the state, as the Turbo card's do. */
    private final QuickButtons cardButtons = new QuickButtons(this, ui);
    private android.widget.ImageView turboTile;
    private String turboSlotsAtBuild;     // which buttons the card was built with, see ComfortCardVisibility.turboCardSlots

    private ComfortMusicController musicController;
    private ComfortChargeController chargeController;
    private ComfortJourneyController journeyController;
    private String currencyAtBuild;
    private boolean driveCardEnabledAtBuild;

    // The column flow: kept as fields, not onCreate locals, because Portão's
    // visibility changes AFTER the initial pack (HA answers over MQTT a beat
    // later) and needs a full re-pack when it does — see repackColumns() and
    // the gate listener. `cards` is the same three LinearLayouts every time;
    // repacking never rebuilds a card, only where it lands.
    private LinearLayout band, columns;
    private java.util.List<LinearLayout> cards;
    private boolean lastGateAvailable = false;

    // Both, not just the id: Config may change only Appearance (not the
    // theme itself) while this screen is paused, e.g. after returning from
    // picking Light/Dark/Auto, and a theme id alone can no longer stand in
    // for what this screen actually looks like.
    private String themeId;       // theme this screen was drawn with
    private boolean themeLight;   // ...and which of its Palettes
    private boolean rhdAtBuild;   // ...and whether RHD mirroring was active

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        takeTryDarkest(getIntent());
        Style.load(this);                  // before any View: the palette rules the drawing
        themeId = Style.current().id;
        themeLight = Style.LIGHT;
        rhdAtBuild = Style.RHD;
        currencyAtBuild = Prefs.getCurrency(this);
        turboEnabledAtBuild = Prefs.getTurboEnabled(this);
        turboSlotsAtBuild = turboSlotsFromPrefs();
        skylineEnabledAtBuild = Prefs.getSkylineEnabled(this);
        skylineSeedAtBuild = Prefs.getSkylineSeed(this, com.geely.drivemem.art.Skyline.DEFAULT_SEED);
        // BORROWED, not owned: the ruler belongs to the process now, so an MQTT
        // tap works with this screen closed. See ComfortHub.
        comfortRuler = ComfortHub.get(this);
        ComfortHub.addListener(rulerListener);

        // EVERY art full-bleeds now: it takes the WHOLE SCREEN and itself gives
        // the left back to the theme's background (a horizontal veil), so the
        // scene passes underneath the controls and vanishes, with no hard edge
        // in the middle of the screen. This is the ONLY place theme and art meet.
        //
        // The skyline can be turned off in Settings; Noturno's own scene
        // (VaporArtView) is a different art path and always shows regardless
        // -- the toggle only ever hides the skyline other themes use.
        boolean noturno = Style.ART == Style.ART_VAPOR;
        boolean showSkyline = noturno || Prefs.getSkylineEnabled(this);
        art = noturno ? new VaporArtView(this) : (showSkyline ? new SkylineArtView(this) : null);
        fullBleed = art != null && art.fullBleed();

        Style.edgeToEdge(this);
        FrameLayout screen = new FrameLayout(this);
        screen.setBackground(Style.screenBg());

        if (fullBleed) {
            screen.addView(art, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        // THE APP BAND: ONE ROW, THREE EQUAL COLUMNS, ONE SCROLL. Commands
        // (cards) prefer the left columns, the pop-up (art + HA window) prefers
        // the rightmost one — but all three live in the SAME HorizontalScrollView,
        // as equal-width members of the SAME `columns` row. Nothing is a special
        // fixed sibling exempt from scrolling: if cards ever need a third column,
        // the row simply gets wider than the band and the whole thing scrolls,
        // pop-up included, instead of the pop-up holding a reserved slot the
        // cards have to squeeze around (that mismatch — the art column sized to
        // a literal screen third while the card columns were sized to fit the
        // padded band — is what clipped the Turbo card's top edge).
        band = new LinearLayout(this);
        band.setOrientation(LinearLayout.HORIZONTAL);
        int padH = Style.dp(this, Style.COLUMN_GAP_DP), padV = Style.dp(this, Style.CARD_GAP_DP);
        // Top clearance: statusBarHeight() keeps content below the system
        // status bar; padTop is additional breathing room above the cards,
        // separate from padV so they can be adjusted independently.
        int padTop = Style.dp(this, 12);
        // Background (art/screenBg) runs full screen under the status bar;
        // the actual cards start below it, extra padding on top only.
        // Left padding also clears the status sidebar (added below, outside
        // this scrolling row) so the Clima card never sits under it — its
        // own edge margin + width + a card-to-card gap (not the wider padH,
        // see statusSidebar()), replacing padH entirely on this one side.
        int sidebarClearance = Style.dp(this, SIDEBAR_EDGE_MARGIN_DP + SIDEBAR_WIDTH_DP + SIDEBAR_CARD_GAP_DP);
        Style.setDriverPadding(band, sidebarClearance, padTop + Style.statusBarHeight(this), padH, padV);

        columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        columns.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        android.widget.HorizontalScrollView hscroll = new android.widget.HorizontalScrollView(this);
        hscroll.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hscroll.setHorizontalScrollBarEnabled(false);
        hscroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hscroll.addView(columns);
        band.addView(hscroll);

        // Clima, Portão, Turbo are packed in conceptual order, but their
        // actual layout position changes: packColumns() re-runs whenever
        // Portão's visibility changes, allowing Turbo to reclaim its slot
        // when Portão is hidden. This reflowing avoids leaving gaps.
        cards = new java.util.ArrayList<>();
        cards.add(climaCard());
        gateCard = new GateCard(this);
        gateCard.setOnHintListener(msg -> hint.setText(msg));
        lastGateAvailable = gateVisible();
        gateCard.setVisibility(lastGateAvailable ? View.VISIBLE : View.GONE);
        cards.add(gateCard);
        if (ComfortCardVisibility.turboCardBuilt(turboEnabledAtBuild, turboSlotsAtBuild)) {
            cards.add(turboCard());
            lastTurboVisible = turboCardView.getVisibility() == View.VISIBLE;
        }
        driveCardEnabledAtBuild = Prefs.getDriveCardEnabled(this);
        Runnable safeRepack = () -> { if (columns != null) repackColumns(); };
        journeyController = new ComfortJourneyController(
            this, ui, driveCardEnabledAtBuild, safeRepack, this::applyValetLockdown);
        chargeController = new ComfortChargeController(
            this, ui, safeRepack, journeyController::refresh);
        musicController = new ComfortMusicController(
            this, ui, safeRepack, () -> panelCard != null && panelCard.getVisibility() == View.VISIBLE);
        cards.add(chargeController.buildCard());
        cards.add(journeyController.buildCard());
        cards.add(musicController.buildCard());
        // Last, on purpose: the HA context panel used to be a fixed rightmost
        // column the art drew a window around. It's an ordinary card now,
        // lowest packing priority, so it only claims a column when there's
        // room left — the middle one if little else is showing, the third if
        // the first two fill up — same re-flow
        // Gate/Music/Charge already get from repackColumns(). See
        // panelCard() and historical/ARTE.md for what this replaced.
        panelCard = panelCard();
        cards.add(panelCard);

        repackColumns();
        screen.addView(band, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Daily Statistics view on home screen (swappable with band cards)
        statsContainer = new FrameLayout(this);
        Style.setDriverPadding(statsContainer, sidebarClearance, padTop + Style.statusBarHeight(this), padH, padV);
        // No ScrollView here: the view scrolls by itself, under its own
        // header row, which stays in place.
        dailyStatsView = new DailyStatsView(this, null);
        statsContainer.addView(dailyStatsView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        statsContainer.setVisibility(View.GONE);
        screen.addView(statsContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Car Diary & Battery Health view on home screen (swappable with band cards)
        diaryContainer = new FrameLayout(this);
        Style.setDriverPadding(diaryContainer, sidebarClearance, padTop + Style.statusBarHeight(this), padH, padV);
        android.widget.ScrollView diaryScroll = new android.widget.ScrollView(this);
        diaryScroll.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        diaryScroll.setVerticalScrollBarEnabled(false);
        diaryScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // No badge callback: the badge follows CarDiary.EVENT_CHANGED itself
        // (diaryBusListener), so the screen's own load need not trigger it.
        carDiaryView = new CarDiaryView(this, null);
        diaryScroll.addView(carDiaryView);
        diaryContainer.addView(diaryScroll);
        diaryContainer.setVisibility(View.GONE);
        screen.addView(diaryContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Status sidebar: a fixed strip pinned to the driver's edge, OUTSIDE
        // `band`'s scrolling row on purpose — unlike the cards, it must
        // never scroll out of view. band's own driver-side padding (above) already
        // clears this width.
        LinearLayout sidebar = statusSidebar();
        FrameLayout.LayoutParams sidebarLp = new FrameLayout.LayoutParams(
            Style.dp(this, SIDEBAR_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT, Style.driverGravity());
        Style.setDriverMargin(sidebarLp, Style.dp(this, SIDEBAR_EDGE_MARGIN_DP), 0);
        sidebarLp.topMargin = padTop + Style.statusBarHeight(this);
        sidebarLp.bottomMargin = padV;
        screen.addView(sidebar, sidebarLp);

        // The hidden Konami pad: pinned to the passenger third of the
        // SCREEN (right third in LHD, left third in RHD, matching the open art),
        // not to wherever panelCard happens to be packed — the code
        // is muscle memory, so its location
        // must never move with the card layout. A plain fixed overlay on
        // `screen`, outside `band`'s scrolling row entirely, on purpose: it
        // does not scroll, does not track any card's position, and simply
        // sits on top of whatever's physically there.
        // It only WATCHES taps, it never takes them: KonamiView counts each
        // ACTION_DOWN and declines it, so the tap still reaches the card
        // underneath. When the cards fill the open third (enough of them
        // enabled), a consuming pad here made their buttons dead. It can't
        // go below `band` instead -- band's HorizontalScrollView claims every
        // ACTION_DOWN, even on empty space, so the pad would never see one.
        // Only offered outside Noturno; there is nowhere to go from
        // there, and it is not installed at all, so a second run is
        // impossible.
        if (Style.ART != Style.ART_VAPOR) {
            konamiZone = new FrameLayout(this);
            konamiZone.addView(new KonamiView(this, this::konamiUnlock),
                new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // width filled in by sizeKonamiZone() below -- band has no real
            // width yet on this very first pass, same reason repackColumns()
            // itself retries via post().
            FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, Style.passengerGravity());
            Style.setDriverMargin(klp, 0, padH);
            klp.topMargin = padTop + Style.statusBarHeight(this);
            klp.bottomMargin = padV;
            screen.addView(konamiZone, klp);
            sizeKonamiZone(konamiZone);
        }

        extraDark.attach(screen);   // last child: the shade is above everything
        setContentView(screen);

        CarActor.get(this).runOnCarThread(() -> {
            CarAccess c = CarActor.get(this).rawAccess();
            boolean ok = c.isReady() || c.connect(getApplicationContext());
            // Does NOT touch the setpoint just because the screen was opened —
            // that surprised the user (whoever had set 28 C saw the value pulled
            // back).
            ui.post(() -> { if (ok) refresh(); else hint.setText(getString(R.string.ac_connect_failed)); });
        });
    }

    // Column width is (band's inner width - 2 gaps) / 3 — a REAL measurement
    // of the band, not a guessed dp figure, shared with the fixed Konami
    // zone (onCreate) so the two never drift apart. 0 (not yet measured) is
    // a valid answer here — every caller already has to handle it (see
    // repackColumns()'s own retry, and sizeKonamiZone() below).
    private int columnWidth() {
        int gapH = Style.dp(this, Style.COLUMN_GAP_DP);
        int bandInnerW = band.getWidth() - band.getPaddingLeft() - band.getPaddingRight();
        return (bandInnerW - 2 * gapH) / 3;
    }

    // band has no real width on the very first onCreate pass — same reason
    // repackColumns() waits via LayoutWait. Runs once; the zone's width
    // never needs to change again after that (it does not track cards at all).
    private void sizeKonamiZone(FrameLayout zone) {
        int w = columnWidth();
        // Waits on `screen` (zone's parent), NOT `band`: LayoutWait keeps one
        // action per view and repackColumns() already waits on `band`, so
        // sharing it silently dropped this one and left the zone 0 px wide.
        if (w <= 0) { LayoutWait.onNextLayout((View) zone.getParent(), () -> sizeKonamiZone(zone)); return; }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) zone.getLayoutParams();
        lp.width = w;
        zone.setLayoutParams(lp);
    }

    // Packs `cards` (Clima, Portão, Turbo, Music, Charge, the HA panel —
    // always that conceptual order, panel last/lowest priority) into
    // equal-width columns inside `columns`, left to right, a new column
    // whenever the next card would run past the available height — past
    // three columns' worth the shared HorizontalScrollView (see onCreate)
    // scrolls the whole row instead of anyone getting squeezed.
    //
    // RE-ENTRANT ON PURPOSE, and self-healing against stale measurements --
    // see Style.packIntoColumns()'s own header, which does the actual
    // packing now (2026-09-13: extracted so any other screen needing this
    // same "flow like HTML columns" behavior has a standard view to reuse
    // instead of copying this). This wrapper only owns what's specific to
    // ComfortActivity: reading `columns`'/`band`'s real measured size, and
    // waiting via LayoutWait until that's actually available (band has no
    // real width on the very first onCreate pass; blindly reposting on
    // `columns` instead of waiting for a real layout pass spun the main
    // thread at 100% CPU whenever this screen itself was backgrounded --
    // GitHub issue #5).
    private void repackColumns() {
        int availH = columns.getHeight();
        int colW = columnWidth();
        if (availH <= 0 || colW <= 0) {
            // Wait on whichever one isn't ready -- columnWidth() depends on
            // band, so if that's the zero one, columns' own height being
            // fine doesn't help; only wait on columns when band already has
            // a real width and columns' own height is the actual blocker.
            LayoutWait.onNextLayout(colW <= 0 ? band : columns, this::repackColumns);
            return;
        }
        boolean jumbo = musicController.preparePack();
        if (jumbo) {
            musicController.detachJumbo();
            java.util.List<LinearLayout> others = new java.util.ArrayList<>(cards);
            others.remove(musicController.cardView());
            int n = Style.packIntoColumns(this, columns, others, colW, availH, cols -> {
                if (!musicController.placeJumbo(columns, cols, colW, availH)) packNormal(colW, availH);
            });
            if (musicController.placeJumbo(columns, n, colW, availH)) return;
        }
        packNormal(colW, availH);
    }

    private void packNormal(int colW, int availH) {
        musicController.detachJumbo();
        Style.packIntoColumns(this, columns, cards, colW, availH);
    }

    // The Clima card: title, outside temp, the effort scale, the two ask tiles
    // (cooler/warmer) and the two switch tiles (recirculate/purge), the cog to
    // Config. See the handoff README, "Clima card", for every number here.
    private LinearLayout climaCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        // 26, not the handoff's 38 — see the ScrollView comment in onCreate:
        // with Turbo added, 38 everywhere left no room before the car's own
        // bottom bar without scrolling. This trims "air" (padding, gaps), not
        // the ❄/☀ and switch tiles — those are touch targets, not whitespace.
        int pad = Style.dp(this, 26);
        c.setPadding(pad, pad, pad, pad);
        c.setBackground(Style.card(Style.cardFillColor(), this));

        // The outside reading up front: it is the only thermometer this car has.
        LinearLayout tempRow = new LinearLayout(this);
        tempRow.setOrientation(LinearLayout.HORIZONTAL);
        tempRow.setGravity(Gravity.BOTTOM);       // approximates the mock's baseline align
        bigOutside = new TextView(this);
        bigOutside.setTextColor(Style.TEXT); bigOutside.setTextSize(112);
        bigOutside.setLetterSpacing(-0.04f);
        // "--" (no reading) and "°" do NOT go to strings.xml: they are a marker
        // and a unit, the same in any language — and the "--" is already born
        // inside fmt().
        bigOutside.setText("--°");
        tempRow.addView(bigOutside);
        TextView outsideLbl = new TextView(this);
        outsideLbl.setTextColor(Style.TEXT_DIM); outsideLbl.setTextSize(26);
        outsideLbl.setText(getString(R.string.ac_outside_label));
        outsideLbl.setPadding(Style.dp(this, 16), 0, 0, Style.dp(this, 16));
        tempRow.addView(outsideLbl);
        c.addView(tempRow);

        // The effort scale: drawn into a Bitmap, same idiom as the old ruler —
        // needs the width already measured, redrawn only when something in it
        // actually changed (see redrawScale()).
        // The bar is 15 high with 18 of air above and below, as before. The
        // view is taller than the bar: it is the touch area, and nothing of
        // it shows. It goes 30 up over the foot of the outside reading (not a
        // touch target) and stops short of the ask tiles below.
        scaleView = new android.widget.ImageView(this);
        LinearLayout.LayoutParams scaleLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(this, SCALE_TOUCH_UP + 18 + SCALE_H + 18));
        scaleLp.topMargin = -Style.dp(this, SCALE_TOUCH_UP);
        scaleView.setLayoutParams(scaleLp);
        scaleView.setPadding(0, Style.dp(this, SCALE_TOUCH_UP + 18), 0, Style.dp(this, 18));
        scaleView.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
        scaleView.setOnTouchListener(this::onScaleTouch);
        c.addView(scaleView);

        // Ask row: glyph only, no text label, no coloured outline — side carries
        // the direction, icons tinted Style.TEXT to match the other buttons in
        // this card. No debounce, on purpose: a locked-out button would only
        // make the user fight it. What avoids the jolt is not sending
        // contradictory writes, not delaying the tap (see ComfortRuler).
        LinearLayout askRow = new LinearLayout(this);
        askRow.setOrientation(LinearLayout.HORIZONTAL);
        askRow.addView(iconTileVector(R.drawable.ic_snowflake, Style.TEXT, +1), tileLp(96, 0));
        askRow.addView(iconTileVector(R.drawable.ic_weather_sunny, Style.TEXT, -1), tileLp(96, 14));
        c.addView(askRow);
        Style.gap(c, this, 18);

        // Switch row: at first recirculation and the window purge, living with
        // the climate conversation instead of a separate commands column. The
        // owner picks what each tile is (Config > Gestures): the three tiles
        // with a state are built here in any case, and fillSwitchRow() puts
        // the picked ones in the row.
        switchRow = new LinearLayout(this);
        switchRow.setOrientation(LinearLayout.HORIZONTAL);
        recircBtn = iconSwitchTile(R.drawable.ic_hvac_cycle_on, 10);
        recircBtn.setOnClickListener(v ->
            com.geely.drivemem.gesture.GestureActions.toggleRecirc(this, now -> ui.post(() -> {
                if (now != null) setRecirc(now);   // only move it if the car agreed
                hint.setText(now == null ? getString(R.string.ac_recirc_refused)
                    : now ? getString(R.string.ac_recirc_on)
                          : getString(R.string.ac_recirc_off));
            })));
        purgeBtn = iconSwitchTile(R.drawable.ic_window_lower, 7);
        purgeBtn.setOnClickListener(v -> {
            purgeBtn.setEnabled(false);      // the glass takes seconds; one press is one move
            // Which way it acts is read from the glass, not remembered
            // (GestureActions.togglePurge). The icon follows car.window_pos
            // pushes (windowPosListener), not this click.
            com.geely.drivemem.gesture.GestureActions.togglePurge(this, (was, moved) -> ui.post(() -> {
                hint.setText(was == null ? getString(R.string.purge_unreadable)
                    : moved == 0 ? getString(R.string.purge_nothing)
                    : was ? getString(R.string.purge_closing)
                          : getString(R.string.purge_opening));
                purgeBtn.setEnabled(true);
            }));
        });
        // The rear defroster. Without its tile the footer icon below shows the
        // state, but can only turn the defroster off.
        rearDefrostBtn = iconSwitchTile(R.drawable.ic_hvac_rear_defrost, 10);
        rearDefrostBtn.setOnClickListener(v ->
            com.geely.drivemem.gesture.GestureActions.toggleRearDefrost(this, now -> ui.post(() -> {
                if (now != null) setRearDefrost(now);  // only move it if the car agreed
                hint.setText(now == null ? getString(R.string.ac_rear_defrost_refused)
                    : now ? getString(R.string.ac_rear_defrost_on)
                          : getString(R.string.ac_rear_defrost_off));
            })));
        fillSwitchRow();
        c.addView(switchRow);
        Style.gap(c, this, 18);

        // Footer: airflow direction, rear defroster, and status hint text
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);

        windDirIcon = new android.widget.ImageView(this);
        windDirIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams windLp = new LinearLayout.LayoutParams(Style.dp(this, 36), Style.dp(this, 36));
        windLp.rightMargin = Style.dp(this, 8);
        windDirIcon.setLayoutParams(windLp);
        windDirIcon.setVisibility(View.GONE);
        footer.addView(windDirIcon);

        rearDefrostIcon = new android.widget.ImageView(this);
        rearDefrostIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        rearDefrostIcon.setImageResource(R.drawable.ic_hvac_rear_defrost);
        LinearLayout.LayoutParams rearLp = new LinearLayout.LayoutParams(Style.dp(this, 36), Style.dp(this, 36));
        rearLp.rightMargin = Style.dp(this, 8);
        rearDefrostIcon.setLayoutParams(rearLp);
        rearDefrostIcon.setVisibility(View.GONE);
        rearDefrostIcon.setOnClickListener(v -> {
            final boolean want = !rearDefrostOn;
            CarActor.get(this).runOnCarThread(() -> {
                boolean ok = CarActor.get(this).rawAccess().setRearDefrost(want);
                if (ok) ui.post(() -> setRearDefrost(want));
            });
        });
        footer.addView(rearDefrostIcon);

        hint = new TextView(this);
        hint.setTextColor(Style.TEXT_DIM); hint.setTextSize(20);
        footer.addView(hint);
        c.addView(footer);

        setRecirc(false);
        setPurge(false);          // drawn dim; the first read corrects it if not
        setRearDefrost(false);
        return c;
    }

    /** Left-edge status rail: one rounded card containing status icons
     * (HA/MQTT, ABRP, OBD2) arranged CarPlay-dock style. Room is reserved
     * below for future stat icons, before the settings cog at the bottom. */
    // 104 wide, 12 from the edge: the same pill CarPlay's own dock draws on
    // this panel (its border measured at x=12 and x=114 in a screenshot; the
    // 4..11 px outside it is CarPlay's screen rim, not the dock), so the two
    // line up when the driver goes from one to the other.
    static final int SIDEBAR_WIDTH_DP = 104;
    static final int SIDEBAR_EDGE_MARGIN_DP = 12;
    static final int DOCK_BUTTON_DP = 76;
    // Same rhythm as the gap BETWEEN the three main cards (repackColumns'
    // own gapH), not the wider screen-edge inset (padH) — that mismatch is
    // exactly what made the gap to Clima read as too big.
    static final int SIDEBAR_CARD_GAP_DP = Style.COLUMN_GAP_DP;

    private LinearLayout statusSidebar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        bar.setPadding(0, Style.dp(this, 20), 0, Style.dp(this, 14));
        bar.setBackground(Style.card(Style.cardFillColor(), this));

        // Status area at top of sidebar: HA/MQTT, ABRP, OBD2, and Dashcam.
        // Arranged as one row for <=3 active icons or a clean 2x2 grid for 4.
        haStatusIcon = statusIcon(R.drawable.ic_home_assistant);
        abrpStatusIcon = statusIcon(R.drawable.ic_route);
        obd2StatusIcon = statusIcon(R.drawable.ic_bluetooth);
        dashStatusIcon = statusIcon(R.drawable.ic_dashcam);
        dashStatusIcon.setOnClickListener(v -> startActivity(
            new Intent(this, TelemetryActivity.class)
                .putExtra(TelemetryActivity.EXTRA_SECTION, TelemetryActivity.SEC_CLIPS)));

        statusCluster = new LinearLayout(this);
        statusCluster.setOrientation(LinearLayout.VERTICAL);
        statusCluster.setGravity(Gravity.CENTER_HORIZONTAL);
        bar.addView(statusCluster, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Flexible spacers above and below keep the dock icons vertically
        // clustered around the middle of the rail (no extra wrapper box).
        View spacerTop = new View(this);
        bar.addView(spacerTop, new LinearLayout.LayoutParams(0, 0, 1f));

        // CarPlay-style tight dock cluster: Home · Stats · Diary · CarPlay
        cardsDockIcon = createDockButton(R.drawable.ic_cards_view, () -> setMainViewMode(MODE_CARDS));
        statsDockIcon = createDockButton(R.drawable.ic_chart_bar, () -> setMainViewMode(MODE_DRIVING_STATS));
        diaryDockIcon = createDockButton(R.drawable.ic_diary, () -> setMainViewMode(MODE_DIARY));

        // Wrap diary dock button with an iOS-style notification dot overlay
        FrameLayout diaryWrap = new FrameLayout(this);
        int dockSize = Style.dp(this, DOCK_BUTTON_DP);
        LinearLayout.LayoutParams dwLp = new LinearLayout.LayoutParams(dockSize, dockSize);
        dwLp.gravity = Gravity.CENTER_HORIZONTAL;
        diaryDockIcon.setLayoutParams(new FrameLayout.LayoutParams(dockSize, dockSize));
        diaryWrap.addView(diaryDockIcon);
        diaryBadgeDot = new View(this);
        android.graphics.drawable.GradientDrawable dotBg = new android.graphics.drawable.GradientDrawable();
        dotBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        dotBg.setColor(Style.WARN);
        diaryBadgeDot.setBackground(dotBg);
        int dotPx = Style.dp(this, 10);
        FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(dotPx, dotPx, Gravity.TOP | Gravity.END);
        dotLp.topMargin = Style.dp(this, 6);
        dotLp.rightMargin = Style.dp(this, 6);
        diaryBadgeDot.setVisibility(View.GONE);
        diaryWrap.addView(diaryBadgeDot, dotLp);

        bar.addView(cardsDockIcon);
        Style.gap(bar, this, 10);
        bar.addView(statsDockIcon);
        Style.gap(bar, this, 10);
        bar.addView(diaryWrap, dwLp);

        // Fourth button: goes to the phone's screen (CarPlay). Shown only
        // while a phone is connected (updateDockButtons). Its gap is its own
        // top margin, so nothing is left behind while it is hidden.
        // moveTaskToBack: the CarPlay screen is not a full, opaque window, so
        // this screen stays "started" behind it. AppForeground then still
        // says we are in front, and the floating button stays hidden over
        // CarPlay. With our task moved back, this screen stops, as it does
        // when the driver gets to CarPlay from the car's own home screen.
        phoneDockIcon = createDockButton(R.drawable.ic_phone_projection, () -> {
            if (com.geely.drivemem.state.CarplayState.openScreen(this)) moveTaskToBack(true);
        });
        ((LinearLayout.LayoutParams) phoneDockIcon.getLayoutParams()).topMargin = Style.dp(this, 10);
        phoneDockIcon.setColorFilter(Style.TEXT_DIM);
        phoneDockIcon.setVisibility(View.GONE);
        bar.addView(phoneDockIcon);

        // Flexible breathing space separating the middle cluster from the bottom controls
        View spacerBottom = new View(this);
        bar.addView(spacerBottom, new LinearLayout.LayoutParams(0, 0, 1f));

        // Config asks for the PIN itself when it opens (TelemetryActivity.checkGate).
        bar.addView(Style.cogButton(this,
            () -> startActivity(new Intent(this, TelemetryActivity.class))));

        refreshStatusSidebar();
        return bar;
    }

    private android.widget.ImageView createDockButton(int drawableRes, Runnable onClick) {
        android.widget.ImageView v = new android.widget.ImageView(this);
        v.setImageResource(drawableRes);
        v.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int pad = Style.dp(this, 16);
        v.setPadding(pad, pad, pad, pad);
        int size = Style.dp(this, DOCK_BUTTON_DP);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        v.setLayoutParams(lp);
        if (onClick != null) {
            v.setOnClickListener(view -> onClick.run());
        }
        return v;
    }

    private void setMainViewMode(int mode) {
        if (ValetSession.isActive(this) && mode != MODE_CARDS) return;
        if (mainViewMode == mode) return;
        mainViewMode = mode;
        if (mainViewMode == MODE_DRIVING_STATS) {
            band.setVisibility(View.GONE);
            statsContainer.setVisibility(View.VISIBLE);
            if (diaryContainer != null) diaryContainer.setVisibility(View.GONE);
            if (konamiZone != null) konamiZone.setVisibility(View.GONE);
            if (dailyStatsView != null) dailyStatsView.refresh();
        } else if (mainViewMode == MODE_DIARY) {
            band.setVisibility(View.GONE);
            statsContainer.setVisibility(View.GONE);
            if (diaryContainer != null) diaryContainer.setVisibility(View.VISIBLE);
            if (konamiZone != null) konamiZone.setVisibility(View.GONE);
            // CarDiaryView reloads by itself when it becomes visible.
        } else {
            statsContainer.setVisibility(View.GONE);
            if (diaryContainer != null) diaryContainer.setVisibility(View.GONE);
            band.setVisibility(View.VISIBLE);
            if (konamiZone != null) konamiZone.setVisibility(View.VISIBLE);
        }
        updateDockButtons();
        recomputeDiaryBadge();
    }

    private void updateDockButtons() {
        if (cardsDockIcon == null || statsDockIcon == null) return;
        int dockVis = ComfortCardVisibility.showDockStats(ValetSession.isActive(this)) ? View.VISIBLE : View.GONE;
        statsDockIcon.setVisibility(dockVis);
        if (diaryDockIcon != null && diaryDockIcon.getParent() instanceof View) {
            ((View) diaryDockIcon.getParent()).setVisibility(dockVis);
        }
        if (phoneDockIcon != null) {
            CarActor.Reading cp = CarActor.get(this).get(com.geely.drivemem.state.CarplayState.HUB_KEY);
            boolean phone = cp.status == CarActor.Reading.Status.OK && cp.value instanceof Number
                && ((Number) cp.value).intValue() == 1;
            phoneDockIcon.setVisibility(ComfortCardVisibility.showDockPhone(ValetSession.isActive(this), phone)
                ? View.VISIBLE : View.GONE);
        }
        cardsDockIcon.setBackground(Style.card(mainViewMode == MODE_CARDS ? Style.CARD_ON : 0x00000000, this, 22));
        cardsDockIcon.setColorFilter(mainViewMode == MODE_CARDS ? Style.onFill(Style.CARD_ON) : Style.TEXT_DIM);

        statsDockIcon.setBackground(Style.card(mainViewMode == MODE_DRIVING_STATS ? Style.CARD_ON : 0x00000000, this, 22));
        statsDockIcon.setColorFilter(mainViewMode == MODE_DRIVING_STATS ? Style.onFill(Style.CARD_ON) : Style.TEXT_DIM);

        if (diaryDockIcon != null) {
            diaryDockIcon.setBackground(Style.card(mainViewMode == MODE_DIARY ? Style.CARD_ON : 0x00000000, this, 22));
            diaryDockIcon.setColorFilter(mainViewMode == MODE_DIARY ? Style.onFill(Style.CARD_ON) : Style.TEXT_DIM);
        }
    }

    private boolean isManualCached() {
        Boolean opt = com.geely.drivemem.sensors.DashEvents.optimisticManualActive();
        if (opt != null) return opt;
        com.geely.drivemem.util.Clips.Status st = cachedDashStatus;
        return st != null && st.isManual();
    }

    private long manualSinceCached() {
        if (!isManualCached()) return 0L;
        com.geely.drivemem.util.Clips.Status st = cachedDashStatus;
        if (st != null && st.isManual() && st.manualSinceMs > 0) return st.manualSinceMs;
        return com.geely.drivemem.sensors.DashEvents.localManualSinceMs();
    }

    /** Reads CarCaps + recorder.state off the UI thread so taps never stall on /sdcard I/O. */
    private void pollDashStatusAsync() {
        if (!dashReadBusy.compareAndSet(false, true)) return;
        final Context app = getApplicationContext();
        com.geely.drivemem.util.AppExecutors.runIo(() -> {
            try {
                if (cachedHas360 == null) {
                    cachedHas360 = !com.geely.drivemem.util.CarCaps.blocksDashcam(
                        com.geely.drivemem.util.CarCaps.read(app));
                }
                if (Boolean.TRUE.equals(cachedHas360)) {
                    cachedDashStatus = com.geely.drivemem.util.Clips.recorderStatus(app);
                    cachedDashMode = com.geely.drivemem.util.Clips.shownMode(app);
                } else {
                    cachedDashStatus = null;
                    cachedDashMode = "off";
                }
            } catch (Throwable ignored) {
            } finally {
                dashReadBusy.set(false);
            }
            ui.post(() -> {
                refreshDashClipTile();
                refreshStatusSidebar();
            });
        });
    }

    /** The Record tile: a manual long recording, held in keep/. One tap
     * starts it, the next stops it; while it runs the tile shows the stop
     * square and the time. */
    private View dashClipTile() {
        if (dashClipTile == null) {
            LinearLayout t = new LinearLayout(this);
            t.setOrientation(LinearLayout.VERTICAL);
            t.setGravity(Gravity.CENTER);
            t.setBackground(Style.tile(this));
            dashClipIcon = new android.widget.ImageView(this);
            dashClipIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            t.addView(dashClipIcon, new LinearLayout.LayoutParams(Style.dp(this, 48), Style.dp(this, 48)));
            dashClipTimer = new TextView(this);
            dashClipTimer.setTextColor(Style.ACCENT);
            dashClipTimer.setTextSize(20f);
            dashClipTimer.setTypeface(null, android.graphics.Typeface.BOLD);
            dashClipTimer.setGravity(Gravity.CENTER);
            dashClipTimer.setVisibility(View.GONE);
            t.addView(dashClipTimer);
            t.setOnClickListener(v -> {
                boolean started = com.geely.drivemem.sensors.DashEvents.toggleManual(this);
                com.geely.drivemem.util.BigToast.makeText(this,
                    getString(started ? R.string.clips_manual_started : R.string.clips_manual_stopped),
                    android.widget.Toast.LENGTH_SHORT).show();
                refreshDashClipTile();
                refreshDashStatusIcon();
                ui.removeCallbacks(dashRecTick);
                ui.postDelayed(dashRecTick, 1000);
            });
            dashClipTile = t;
        }
        refreshDashClipTile();
        return dashClipTile;
    }

    private void refreshDashClipTile() {
        if (dashClipIcon == null) return;
        boolean active = isManualCached();
        dashClipIcon.setImageResource(active ? R.drawable.ic_stop_square : R.drawable.ic_dashcam);
        // The accent, as on the status camera: no red for recording.
        dashClipIcon.setColorFilter(active ? Style.ACCENT : Style.TEXT, android.graphics.PorterDuff.Mode.SRC_IN);
        ViewGroup.LayoutParams lp = dashClipIcon.getLayoutParams();
        lp.width = lp.height = Style.dp(this, active ? 30 : 48);
        dashClipIcon.setLayoutParams(lp);
        if (active) {
            long since = manualSinceCached();
            long sec = since > 0 ? Math.max(0L, (System.currentTimeMillis() - since) / 1000L) : 0L;
            dashClipTimer.setText(com.geely.drivemem.services.DashcamStatusIcon.formatTimer(sec));
            dashClipTimer.setVisibility(View.VISIBLE);
        } else {
            dashClipTimer.setVisibility(View.GONE);
        }
    }

    /** Pure: the status camera's colour, one hue and no red. The full
     * accent while a clip is written; a washed-out accent while the
     * cameras are on and nothing is written (armed), like the empty part
     * of the battery; dim when the cameras are paused in Park. */
    static int dashStatusTint(boolean writing, boolean paused, int accent, int dim) {
        if (writing) return accent;
        if (paused) return dim;
        return (accent & 0x00FFFFFF) | 0x73000000;   // 45 % of the accent
    }

    private boolean refreshDashStatusIcon() {
        if (dashStatusIcon == null) return false;
        if (!Boolean.TRUE.equals(cachedHas360)) {
            dashStatusIcon.setVisibility(View.GONE);
            return false;
        }
        com.geely.drivemem.util.Clips.Status st = cachedDashStatus;
        boolean manual = isManualCached();
        String mode = cachedDashMode != null ? cachedDashMode : Prefs.getDashcamMode(this);
        boolean active = manual || (st != null && (st.isWriting() || st.isStandby() || st.isWatching() || st.isPausedPark()))
            || !"off".equals(mode);
        if (!active) {
            dashStatusIcon.setVisibility(View.GONE);
            return false;
        }
        dashStatusIcon.setVisibility(View.VISIBLE);
        boolean writing = manual || (st != null && st.isWriting());
        boolean paused = !writing && st != null && st.isPausedPark();
        dashStatusIcon.setColorFilter(dashStatusTint(writing, paused, Style.ACCENT, Style.TEXT_DIM));
        return true;
    }

    // Diary dock badge. The answer is cached; it is worked out again only on
    // resume, on a tab change and when the diary changes (diaryBusListener),
    // never on the 10 s status poll, and always on the diary worker thread
    // (CarDiary.runAsync), never on the hub thread: it reads the database.
    private boolean diaryBadgeShown;
    private boolean diaryBadgeBusy, diaryBadgeAgain;
    private final EntityBus.Listener diaryBusListener = (key, reading) -> ui.post(this::recomputeDiaryBadge);
    private final EntityBus.Listener phoneBusListener = (key, reading) -> ui.post(this::updateDockButtons);

    /** Shows the cached answer. Cheap; safe to call from any refresh. */
    private void applyDiaryBadge() {
        if (diaryBadgeDot != null) diaryBadgeDot.setVisibility(diaryBadgeShown ? View.VISIBLE : View.GONE);
    }

    /** Works the badge out again, off the hub and UI threads. Calls made while
     * one is running are folded into a single run after it. UI thread only. */
    private void recomputeDiaryBadge() {
        applyDiaryBadge();
        if (diaryBadgeDot == null) return;
        if (diaryBadgeBusy) { diaryBadgeAgain = true; return; }
        diaryBadgeBusy = true;
        final Context app = getApplicationContext();
        com.geely.drivemem.state.CarDiary.runAsync(() -> {
            boolean show = diaryBadgeShown;
            try {
                show = com.geely.drivemem.state.CarDiary.hasAttentionDot(app);
            } catch (Throwable ignored) {
                // Keep the last answer.
            }
            final boolean result = show;
            ui.post(() -> {
                diaryBadgeBusy = false;
                diaryBadgeShown = result;
                applyDiaryBadge();
                if (diaryBadgeAgain) {
                    diaryBadgeAgain = false;
                    recomputeDiaryBadge();
                }
            });
        });
    }

    private android.widget.ImageView statusIcon(int drawableRes) {
        android.widget.ImageView v = new android.widget.ImageView(this);
        v.setImageResource(drawableRes);
        // FIT_CENTER, not CENTER_INSIDE: CENTER_INSIDE never draws a vector
        // past its own declared dp size (24dp here), no matter how much
        // room the ImageView has — that was the actual "icon too small"
        // bug, not the padding. FIT_CENTER scales the vector's viewport to
        // fill the available space instead.
        v.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int pad = Style.dp(this, 1);
        v.setPadding(pad, pad, pad, pad);
        return v;
    }

    private LinearLayout.LayoutParams statusIconLp(int leftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            Style.dp(this, 30), Style.dp(this, 30));
        lp.leftMargin = Style.dp(this, leftGap);
        return lp;
    }

    /** The icons layoutStatusCluster() last placed, in order. */
    private java.util.List<android.widget.ImageView> statusClusterShown;

    // Connection state only — same ACCENT/TEXT_DIM tinting convention as
    // Turbo's regen glyph. Polled on the existing 10s rulerPoll cadence
    // (see refresh()) and once more on any GateState.Listener fire, which
    // is what makes the HA/MQTT icon react to a WiFi drop immediately
    // instead of waiting for the next poll.
    private void refreshStatusSidebar() {
        if (haStatusIcon == null || statusCluster == null) return;

        // Each icon only exists on screen when its service is actually
        // turned on — an icon for a service you never enabled is noise,
        // not status.
        java.util.List<android.widget.ImageView> visible = new java.util.ArrayList<>(4);
        boolean haOn = Prefs.getTeleEnabled(this);
        haStatusIcon.setVisibility(haOn ? View.VISIBLE : View.GONE);
        if (haOn) {
            haStatusIcon.setColorFilter(GateState.connected() ? Style.ACCENT : Style.TEXT_DIM);
            visible.add(haStatusIcon);
        }

        boolean abrpOn = Prefs.getAbrpEnabled(this);
        abrpStatusIcon.setVisibility(abrpOn ? View.VISIBLE : View.GONE);
        if (abrpOn) {
            abrpStatusIcon.setColorFilter(AbrpUploader.lastAttemptOk() ? Style.ACCENT : Style.TEXT_DIM);
            visible.add(abrpStatusIcon);
        }

        boolean obd2On = Prefs.getObd2Enabled(this);
        obd2StatusIcon.setVisibility(obd2On ? View.VISIBLE : View.GONE);
        if (obd2On) {
            obd2StatusIcon.setColorFilter(com.geely.drivemem.sensors.ObdHub.connected(CarActor.get(this)) ? Style.ACCENT : Style.TEXT_DIM);
            visible.add(obd2StatusIcon);
        }

        if (refreshDashStatusIcon()) {
            visible.add(dashStatusIcon);
        }

        layoutStatusCluster(visible);
        updateDockButtons();
        applyDiaryBadge();
    }

    /** Packs 1..3 status icons into a single row (30 dp) or 4 icons into a balanced
     * 2x2 grid (28 dp) so everything fits inside the 110 dp sidebar cleanly. */
    private void layoutStatusCluster(java.util.List<android.widget.ImageView> visible) {
        // The 10 s poll calls this: the same icons in the same order stay
        // where they are (docs/STYLE-GUIDE.md, "A screen changes only what
        // changed").
        if (visible.equals(statusClusterShown)) return;
        statusClusterShown = new java.util.ArrayList<>(visible);
        statusCluster.removeAllViews();
        for (android.widget.ImageView v : visible) {
            if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
        }
        if (visible.isEmpty()) return;
        if (visible.size() <= 3) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < visible.size(); i++) {
                row.addView(visible.get(i), statusIconLp(i == 0 ? 0 : 4));
            }
            statusCluster.addView(row);
        } else {
            int size = Style.dp(this, 28);
            int hGap = Style.dp(this, 8);
            int vGap = Style.dp(this, 4);
            for (int r = 0; r < 2; r++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                for (int col = 0; col < 2; col++) {
                    int idx = r * 2 + col;
                    if (idx >= visible.size()) break;
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                    if (col > 0) lp.leftMargin = hGap;
                    row.addView(visible.get(idx), lp);
                }
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (r > 0) rlp.topMargin = vGap;
                statusCluster.addView(row, rlp);
            }
        }
    }

    // Gate availability: available() (HA's zone call — "is the car home")
    // gates the card; connected() (this car's own broker link) ALSO gates
    // it, on purpose, not just the button — this is a security control,
    // not a convenience one, so a stale "available" the car can no longer
    // verify (Wi-Fi dropped after HA last said yes) must hide the card.
    // See gateVisible().
    private boolean gateVisible() {
        return ComfortCardVisibility.showGateCard(GateState.available(), GateState.connected(),
            ValetSession.isActive(this));
    }


    private String turboSlotsFromPrefs() {
        return ComfortCardVisibility.turboCardSlots(
            Prefs.getTurboCardShows(this, Prefs.CARD_TURBO),
            Prefs.getTurboCardShows(this, Prefs.CARD_REGEN),
            Prefs.getTurboCardShows(this, Prefs.CARD_AVAS));
    }

    // Turbo card: one outer card, one background, one visibility rule, split
    // into up to three mini cards picked in Config > Drive (issue #15):
    //  - Turbo: title + lightning glyph, and a bar that's always there —
    //    full when idle (ready), draining during a boost.
    //  - Regen: Strong-Regen toggle (press once for High, again to go back
    //    to Config's own regen default), or Low -> Mid -> High cycle.
    //  - AVAS: the pedestrian warning sound, on/off. modehelper flips it
    //    and reports the state back (AvasState): Drive Assist cannot read it.
    // Every button has the same title row + 10dp bar slot, so all of them
    // land at the same height whichever ones are shown.
    private LinearLayout turboCard() {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.HORIZONTAL);
        int pad = Style.dp(this, 26);   // trimmed from the handoff's 38 — see climaCard()
        t.setPadding(pad, pad, pad, pad);
        t.setBackground(Style.card(Style.cardFillColor(), this));

        String slots = turboSlotsAtBuild;
        for (int i = 0; i < slots.length(); i++) {
            if (i > 0) {
                // Thin divider so the buttons read as mini cards, not one
                // wide accidental row.
                View divider = new View(this);
                LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(Style.dp(this, 1), ViewGroup.LayoutParams.MATCH_PARENT);
                divLp.leftMargin = Style.dp(this, 22);
                divLp.rightMargin = Style.dp(this, 22);
                divider.setBackgroundColor(Style.TEXT_DIM);
                divider.getBackground().setAlpha(60);
                t.addView(divider, divLp);
            }
            char slot = slots.charAt(i);
            if (slot == 'T') t.addView(turboHalf(), slotLp());
            else if (slot == 'R') t.addView(regenHalf(), slotLp());
            else if (slot == 'A') t.addView(avasHalf(), slotLp());
        }

        // Only means anything while driving — hidden while parked, per
        // whatever CarState already knows at build time; the listener (see
        // below) keeps it in sync as gear actually changes. All buttons
        // share this one rule.
        t.setVisibility(ComfortCardVisibility.showTurboCard(turboEnabledAtBuild, CarState.isParked(),
            ValetSession.isActive(this)) ? View.VISIBLE : View.GONE);
        turboCardView = t;
        quickButtons.refresh();
        cardButtons.refresh();
        return t;
    }

    private LinearLayout.LayoutParams slotLp() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    // One mini card: bold title on the left, glyph on the right.
    private LinearLayout slotHalf(String titleText, View glyph, View.OnClickListener tap) {
        LinearLayout half = new LinearLayout(this);
        half.setOrientation(LinearLayout.VERTICAL);
        half.setOnClickListener(tap);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(titleText);
        title.setTextColor(Style.TEXT); title.setTextSize(28);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setSingleLine(true);
        // Three buttons leave ~150 dp per title: Thai's Regen label
        // ("การคืนพลังงาน") does not fit at 28 sp, so a long label shrinks
        // (down to 16 sp) instead of being cut. Fixed height = one line at
        // 28 sp (font padding included), so autosize has a bound and every button stays level.
        android.graphics.Paint.FontMetricsInt fm = title.getPaint().getFontMetricsInt();
        int titleH = fm.bottom - fm.top;   // with font padding, or autosize shrinks every title
        title.setAutoSizeTextTypeUniformWithConfiguration(16, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        row.addView(title, new LinearLayout.LayoutParams(0, titleH, 1f));
        if (glyph instanceof TextView) {
            ((TextView) glyph).setTextSize(34);
            row.addView(glyph);
        } else {
            row.addView(glyph, new LinearLayout.LayoutParams(Style.dp(this, 36), Style.dp(this, 36)));
        }
        half.addView(row);
        return half;
    }

    // The 10dp bar slot under every title: Turbo's countdown bar, or a
    // spacer of the same size for the buttons that have no countdown.
    private LinearLayout.LayoutParams barSlotLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(this, 10));
        lp.topMargin = Style.dp(this, 12);
        return lp;
    }

    private LinearLayout turboHalf() {
        TextView glyph = new TextView(this);
        // "⚡" is an icon, not prose — same as Sport mode's glyph in Config.
        glyph.setText("⚡"); glyph.setTextColor(Style.ACCENT);
        LinearLayout half = slotHalf(getString(R.string.turbo_title), glyph, v -> TurboMode.get(this).start());
        turboBarView = new android.widget.ImageView(this);
        // ALWAYS visible, fixed height — never GONE. It used to hide while
        // idle, which changed the Turbo card's height at runtime; packColumns()
        // only measures once, at build time, so the card grew taller than its
        // reserved slot the moment a boost started, and everything after it
        // got squeezed. Full (ready) when idle, draining while a boost runs —
        // same View, same size, always, no layout surprise either way.
        // Thinner than the effort scale (10dp not 15) and a smaller top margin
        // (12dp not 20) — a decoration, not a touch target, so it is the first
        // thing trimmed to make room. Width follows this button only —
        // redrawTurboBar() reads its actual width at draw time.
        turboBarView.setLayoutParams(barSlotLp());
        half.addView(turboBarView);
        return half;
    }

    private LinearLayout regenHalf() {
        android.widget.ImageView glyph = new android.widget.ImageView(this);
        glyph.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        quickButtons.bindRegen(glyph);
        LinearLayout half = slotHalf(getString(R.string.regen_boost_title), glyph, v -> quickButtons.onRegenTap());
        View spacer = new View(this);
        spacer.setLayoutParams(barSlotLp());
        half.addView(spacer);
        return half;
    }

    private LinearLayout avasHalf() {
        android.widget.ImageView icon = new android.widget.ImageView(this);
        icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        quickButtons.bindAvas(icon);
        LinearLayout half = slotHalf(getString(R.string.avas_title), icon, v -> quickButtons.onAvasTap());
        View spacer = new View(this);
        spacer.setLayoutParams(barSlotLp());
        half.addView(spacer);
        return half;
    }

    // Switch tile shell: same faint fill/hairline as the ask tiles. setRecirc/
    // setPurge repaint it lit (accent fill) or unlit (Style.tile()).
    private TextView switchTile(String label) {
        TextView t = new TextView(this);
        t.setText(label); t.setTextColor(Style.TEXT); t.setTextSize(25);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Style.tile(this));
        return t;
    }

    // Same shell as switchTile, a vector icon instead of a text label —
    // setRecirc() swaps the drawable and tints it the same way switchTile's
    // text used to be tinted. FIT_CENTER, not CENTER_INSIDE — see
    // statusIcon()'s comment, same bug made this icon render tiny inside a
    // much bigger tile.
    private android.widget.ImageView iconSwitchTile(int drawableRes, int padDp) {
        android.widget.ImageView v = new android.widget.ImageView(this);
        v.setImageResource(drawableRes);
        v.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int pad = Style.dp(this, padDp);
        v.setPadding(pad, pad, pad, pad);
        v.setBackground(Style.tile(this));
        return v;
    }

    /** Puts the picked tiles in the Climate card's switch row, in order. */
    private void fillSwitchRow() {
        java.util.List<String> slots = com.geely.drivemem.gesture.GestureActions.buttonSlots(this);
        switchSlotsAtBuild = slots.toString();
        switchRow.removeAllViews();
        cardButtons.bindRegen(null);
        cardButtons.bindAvas(null);
        turboTile = null;
        for (String action : slots) {
            switchRow.addView(actionTile(action), tileLp(96, switchRow.getChildCount() == 0 ? 0 : 14));
        }
        switchRow.setVisibility(slots.isEmpty() ? View.GONE : View.VISIBLE);
        setRearDefrost(rearDefrostOn);   // its footer icon shows only while its tile is not in the row
    }

    /** The tile of one action: the four with a state of their own, else a
     * plain tile that runs the action (the same code as a finger gesture). */
    private View actionTile(String action) {
        switch (action) {
            case com.geely.drivemem.gesture.GestureActions.RECIRC: return recircBtn;
            case com.geely.drivemem.gesture.GestureActions.PURGE: return purgeBtn;
            case com.geely.drivemem.gesture.GestureActions.REAR_DEFROST: return rearDefrostBtn;
            case com.geely.drivemem.gesture.GestureActions.DASHCAM_CLIP: return dashClipTile();
            default: break;
        }
        android.widget.ImageView v = iconSwitchTile(com.geely.drivemem.gesture.GestureActions.icon(action), 24);
        v.setColorFilter(Style.TEXT, android.graphics.PorterDuff.Mode.SRC_IN);
        switch (action) {
            // Regen and AVAS have a state: the tile shows it and taps go
            // through QuickButtons, as on the Turbo card.
            case com.geely.drivemem.gesture.GestureActions.REGEN:
                cardButtons.bindRegen(v);
                v.setOnClickListener(view -> cardButtons.onRegenTap());
                return v;
            case com.geely.drivemem.gesture.GestureActions.AVAS:
                cardButtons.bindAvas(v);
                v.setOnClickListener(view -> cardButtons.onAvasTap());
                return v;
            case com.geely.drivemem.gesture.GestureActions.TURBO:
                turboTile = v;
                showTurboTile(TurboMode.get(this).active());
                break;
            default: break;
        }
        v.setOnClickListener(view -> com.geely.drivemem.gesture.GestureActions.runAction(this, action));
        return v;
    }

    /** The Turbo tile on the Climate card is in the accent colour while a boost runs. */
    private void showTurboTile(boolean active) {
        if (turboTile != null) turboTile.setColorFilter(active ? Style.ACCENT : Style.TEXT, android.graphics.PorterDuff.Mode.SRC_IN);
    }

    // Vector icon ask tile: like iconSwitchTile but with a tap listener for
    // climate direction changes (cooler/warmer). Color is applied as a tint
    // filter (PorterDuff.Mode.SRC_IN).
    private android.widget.ImageView iconTileVector(int drawableRes, int color, int dir) {
        android.widget.ImageView v = new android.widget.ImageView(this);
        v.setImageResource(drawableRes);
        v.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int pad = Style.dp(this, 28);
        v.setPadding(pad, pad, pad, pad);
        v.setBackground(Style.tile(this));
        v.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN);
        v.setOnClickListener(view -> comfortRuler.tap(dir));
        return v;
    }

    // flex:1, height h, with the row's 14dp gap split as a leading margin on
    // every tile after the first (leftMargin 0 on the first, 14dp from then on).
    private LinearLayout.LayoutParams tileLp(int h, int leftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Style.dp(this, h), 1f);
        lp.leftMargin = Style.dp(this, leftGap);
        return lp;
    }

    // The code came in. Rearm the entry BEFORE recreate(): the fresh
    // VaporArtView reads introPlayed while it is being measured, so setting it
    // afterwards would arrive too late and the car would simply be there.
    private void konamiUnlock() {
        VaporArtView.playIntro();
        Style.setTransient(this, "noturno");
        recreate();
    }

    // the answer to a tap: hint text and scale only, no trip to the car (the
    // 10 s refresh takes care of the real values)
    private void syncRuler() {
        hint.setText(comfortRuler.status());
        redrawScale();
        setWindDirection(comfortRuler.direction());
    }

    // the scale is drawn into a Bitmap, so it needs the width already measured;
    // approx is part of the key, same reasoning as the old ruler's range check
    private int scalePointer = Integer.MIN_VALUE, scaleW = -1;
    private boolean scaleApprox = false;
    private boolean scaleDefrosting = false;

    private static final int SCALE_H = 15, SCALE_TOUCH_UP = 30;
    private static final int NO_MARK = Integer.MIN_VALUE;
    // The mark under the finger while it is on the bar; NO_MARK otherwise.
    private int scaleFinger = NO_MARK;
    private boolean scaleFingerCold;
    private float scaleDownX;

    // A touch on the bar goes to the mark under the finger. The bar follows
    // the finger while it slides; the ruler gets the mark when the finger
    // lifts, so one touch is one write to the car. The side (cool or warm) is
    // the one the bar shows when the finger comes down.
    private boolean onScaleTouch(View v, android.view.MotionEvent e) {
        int w = v.getWidth();
        if (w <= 0) return false;
        switch (e.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                scaleFingerCold = comfortRuler.pointer() >= 0;
                scaleDownX = e.getX();
                updateScaleFinger(v, e, w);
                return true;
            case android.view.MotionEvent.ACTION_MOVE:
                updateScaleFinger(v, e, w);
                return true;
            case android.view.MotionEvent.ACTION_UP:
                if (scaleFinger != NO_MARK) comfortRuler.set(scaleFinger);
                // The bar keeps the finger's mark; the ruler's answer
                // (syncRuler) finds it already drawn.
                scaleFinger = NO_MARK;
                return true;
            case android.view.MotionEvent.ACTION_CANCEL:
                scaleFinger = NO_MARK;
                redrawScale();
                return true;
            default:
                return true;
        }
    }

    private void updateScaleFinger(View v, android.view.MotionEvent e, int w) {
        // A slide along the bar is ours; an up-down move stays the
        // page's (it then cancels this touch and nothing is set).
        if (Math.abs(e.getX() - scaleDownX)
                > android.view.ViewConfiguration.get(this).getScaledTouchSlop()) {
            v.getParent().requestDisallowInterceptTouchEvent(true);
        }
        scaleFinger = EffortTable.markAt(e.getX(), w,
            Style.dp(this, Style.EFFORT_GAP_DP), scaleFingerCold);
        redrawScale();
    }

    private void redrawScale() {
        if (scaleView == null) return;
        int w = scaleView.getWidth();
        if (w <= 0) { LayoutWait.onNextLayout(scaleView, this::redrawScale); return; }
        boolean finger = scaleFinger != NO_MARK;
        int level = finger ? scaleFinger : comfortRuler.pointer();
        boolean approx = !finger && comfortRuler.approx();
        boolean defrosting = comfortRuler.defrosting();
        // Standing still nothing moved: with no change, there is nothing to
        // redraw (the 10 s poll used to allocate a new Bitmap every time for
        // exactly this reason).
        if (level == scalePointer && w == scaleW && approx == scaleApprox
                && defrosting == scaleDefrosting) return;
        scalePointer = level; scaleW = w; scaleApprox = approx; scaleDefrosting = defrosting;
        scaleView.setImageBitmap(Style.effortScale(this, w, Style.dp(this, SCALE_H), level, approx, defrosting));
    }

    // held as a field so onDestroy can drop exactly this subscription
    private final Runnable rulerListener = this::syncRuler;

    // relaxing back in the silence, memory of the band and detection of a manual adjustment
    private final Runnable rulerPoll = new Runnable() {
        @Override public void run() {
            comfortRuler.maintenance();
            refresh();
            ui.postDelayed(this, 10000);
        }
    };

    private void refresh() {
        refreshStatusSidebar();
        pollDashStatusAsync();
        journeyController.refresh();
        // Outside temp already lives in CarActor's own cache (kept fresh by
        // its always-on 15s poll, independent of this screen) — no need for
        // a live read of our own any more.
        CarActor.Reading tr = CarActor.get(this).get("telemetry.outside_temp");
        final String ftxt = (tr.status == CarActor.Reading.Status.OK)
            ? fmt(((Number) tr.value).floatValue()) + "°" : "--°";
        // setText invalidates even with identical text, and standing still
        // these two come out the same from reading to reading
        if (!ftxt.contentEquals(bigOutside.getText())) bigOutside.setText(ftxt);
        redrawScale();
        CarActor.get(this).runOnCarThread(() -> {
            CarAccess c = CarActor.get(this).rawAccess();
            if (!c.isReady()) return;
            // the car is the authority: a change made on its own AC screen
            // has to move this button too
            Boolean rc = c.readHvacFlag(CarAccess.HVAC_RECIRC_ON);
            if (rc != null) { final boolean frc = rc; ui.post(() -> setRecirc(frc)); }
            // Same authority argument as recirculation: a window moved on the
            // native panel, or shut by the car on lock, has to move this label.
            Boolean po = purge.anyOpen(c, Purge.targetsFromPrefs(Prefs.file(this)));
            if (po != null) { final boolean fpo = po; ui.post(() -> setPurge(fpo)); }
            Boolean pwr = c.readHvacFlag(CarAccess.HVAC_POWER_ON);
            Integer dir = c.readIntRaw(EffortTable.DIR_PROP, 0);
            final int fdir = (pwr != null && pwr && dir != null) ? dir : 0;
            ui.post(() -> setWindDirection(fdir));
            Boolean rd = c.readRearDefrost();
            if (rd != null) { final boolean frd = rd; ui.post(() -> setRearDefrost(frd)); }
        });
    }

    private String fmt(float v) { return Float.isNaN(v) ? "--" : String.format(java.util.Locale.US, "%.0f", v); }

    // applies the ambient light colour to every detail that follows it.
    // A theme that does not follow the cabin (Noturno) uses its own accent — at
    // night the whole point of it is precisely NOT to carry the cabin's
    // blue/violet light onto the screen.
    private int lastAmbient = 0;

    private void applyAmbient(int rgb) {
        int raw = 0xFF000000 | (rgb & 0xFFFFFF);
        // The art always receives the REAL cabin colour and decides what to do
        // with it: Noturno does not let the cabin rule the CONTROLS (no blue in
        // your face at night), but the panel's city does follow the car's RGB.
        // (Both arts already filter a repeated colour, so this does not redraw.)
        if (art != null) art.setAmbient(raw);
        // Skip repeat work: the sensor often reports the same reading back to
        // back, and setColorFilter/RippleDrawable.setColor invalidate even
        // when the value is identical.
        int c = Style.FOLLOW_AMBIENT ? raw : Style.ACCENT;
        if (c == lastAmbient) return;
        lastAmbient = c;
        if (card != null) card.setAccent(c);
        setRecirc(recircOn);
        setRearDefrost(rearDefrostOn);
        setPurge(purgeOpen);
        redrawTurboBar(turboBarFraction < 0 ? 1f : turboBarFraction);
        if (gateCard != null) gateCard.setAccent(c);
        if (windDirIcon != null && currentWindDir != 0) {
            windDirIcon.setColorFilter(Style.TEXT, android.graphics.PorterDuff.Mode.SRC_IN);
        }
    }

    // HA context panel -> re-posted on the UI thread
    private final PanelState.Listener panelListener = json -> ui.post(() -> showPanel(json));

    // Gate availability/state -> re-posted on the UI thread. The card's
    // visibility IS the availability cue (see the handoff); the lamp is static.
    // A re-pack only on an actual CHANGE in the combined visibility — `state`
    // (open/opening/...) fires this listener too, far more often, and never
    // moves whether Portão is in the flow at all, only what its own label
    // says. Fires on a `connected()` change too (GateState.fire() does not
    // distinguish), which is exactly what hides the card the instant Wi-Fi
    // drops, not just when HA's own availability changes.
    private final GateState.Listener gateListener = (available, state) ->
        ui.post(() -> {
            boolean visible = gateVisible();
            if (gateCard != null) {
                gateCard.setVisibility(visible ? View.VISIBLE : View.GONE);
                gateCard.refreshStatus();
            }
            refreshStatusSidebar();   // connected() just changed; don't wait for the next poll
            if (visible != lastGateAvailable) {
                lastGateAvailable = visible;
                if (columns != null) repackColumns();
            }
        });

    /** In Valet Mode, hide every card except Climate + Valet and block Stats/Config. */
    private void applyValetLockdown() {
        boolean valet = ValetSession.isActive(this);
        if (valet && mainViewMode != MODE_CARDS) setMainViewMode(MODE_CARDS);
        updateDockButtons();
        // Valet Mode leaves only the climate buttons on the card.
        if (switchRow != null
                && !com.geely.drivemem.gesture.GestureActions.buttonSlots(this).toString().equals(switchSlotsAtBuild)) {
            fillSwitchRow();
        }
        boolean gateNow = gateVisible();
        if (gateCard != null) {
            gateCard.setVisibility(gateNow ? View.VISIBLE : View.GONE);
            if (gateNow) gateCard.refreshStatus();
        }
        lastGateAvailable = gateNow;
        if (turboCardView != null) {
            boolean turboNow = ComfortCardVisibility.showTurboCard(turboEnabledAtBuild, CarState.isParked(), valet);
            turboCardView.setVisibility(turboNow ? View.VISIBLE : View.GONE);
            lastTurboVisible = turboNow;
        }
        musicController.applyValetState(valet);
        showPanel(PanelState.get());
        chargeController.checkRetainedCharge();
        journeyController.refresh();
        if (columns != null) repackColumns();
    }

    private Updater.UpdateInfo pendingUpdate = null;
    private android.app.AlertDialog activeUpdateDialog = null;

    private void promptUpdateIfParked(Updater.UpdateInfo info) {
        if (info == null) return;
        // The driver said "Later" to this version: wait for a newer one, or
        // for the driver's own check in Config.
        if (!Updater.autoPrompts(info.versionCode,
                Prefs.getUpdateLaterVc(this, info.targetLabel != null))) {
            pendingUpdate = null;
            return;
        }
        pendingUpdate = info;

        // VEHICLE SAFETY: strictly forbid popups while car is in motion or not in Park (P)
        if (!CarState.isParked()) {
            android.util.Log.i("ComfortActivity", "Update (" + info.versionName + ") deferred: vehicle is driving / not in park.");
            return;
        }

        if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) return;

        activeUpdateDialog = UpdateDialog.show(this, info, () -> {
            pendingUpdate = null;
            activeUpdateDialog = null;
            Updater.Progress step = s -> android.util.Log.i("ComfortActivity", "Update step: " + s);
            // Rule: always install via updateHelper(), which updates drivemem and modehelper together.
            // Invariant: prevents consecutive update prompts for co-versioned companion packages.
            // See docs/incidents.md#2026-09-21-double-update-prompt
            Updater.updateHelper(getApplicationContext(), info.apkUrl, step);
        }, () -> {
            // Driver declined/dismissed
            pendingUpdate = null;
            activeUpdateDialog = null;
        });
    }

    // Turbo only means anything while driving; Charging only while parked —
    // re-derive both from their own current state whenever gear changes,
    // since a gear change and a charging/turbo change are independent events.
    private final CarState.Listener carStateListener = parked -> ui.post(() -> {
        boolean valet = ValetSession.isActive(this);
        if (turboCardView != null) {
            boolean visible = ComfortCardVisibility.showTurboCard(turboEnabledAtBuild, parked, valet);
            if ((turboCardView.getVisibility() == View.VISIBLE) != visible) {
                turboCardView.setVisibility(visible ? View.VISIBLE : View.GONE);
                lastTurboVisible = visible;
                if (columns != null) repackColumns();
            }
        }
        chargeController.onCarStateChanged(parked, valet);
        journeyController.refresh();

        if (!parked) {
            // "Random every drive": a fresh seed on every P->D edge, applied
            // live to the already-running SkylineArtView -- no recreate(),
            // no flash. Persisted too, so the next cold launch (or a resume
            // after this one) starts from the same city until the next P->D.
            if (art instanceof com.geely.drivemem.art.SkylineArtView
                    && Prefs.getSkylineRandomPerDrive(this)) {
                long newSeed = java.util.concurrent.ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE;
                Prefs.setSkylineSeed(this, newSeed);
                skylineSeedAtBuild = newSeed;   // this IS the change; onResume must not re-recreate for it
                ((com.geely.drivemem.art.SkylineArtView) art).reroll(newSeed);
            }
            // DRIVING SAFETY: immediately dismiss any active dialogs if vehicle leaves Park!
            if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) {
                try { activeUpdateDialog.dismiss(); } catch (Throwable ignored) {}
                activeUpdateDialog = null;
            }
            BackupDialogs.dismissOffer();
        } else {
            // SAFELY PARKED: present pending update if one was deferred while driving
            if (pendingUpdate != null && (activeUpdateDialog == null || !activeUpdateDialog.isShowing())) {
                promptUpdateIfParked(pendingUpdate);
            }
        }
    });

    // TurboMode already calls back on the UI thread — no ui.post needed here.
    // Full (1f) while idle, not hidden — see the comment on turboBarView.
    private final TurboMode.Listener turboListener = (active, fraction) -> {
        redrawTurboBar(active ? fraction : 1f);
        showTurboTile(active);
    };

    private float turboBarFraction = -1f;
    private int turboBarW = -1;
    private int turboBarColor = 0;

    private void redrawTurboBar(float fraction) {
        if (turboBarView == null) return;
        int w = turboBarView.getWidth();
        if (w <= 0) { LayoutWait.onNextLayout(turboBarView, () -> redrawTurboBar(fraction)); return; }
        int color = Style.FOLLOW_AMBIENT ? lastAmbient : Style.ACCENT;
        if (color == 0) color = Style.ACCENT;
        if (fraction == turboBarFraction && w == turboBarW && color == turboBarColor) return;
        turboBarFraction = fraction; turboBarW = w; turboBarColor = color;
        turboBarView.setImageBitmap(Style.turboBar(this, w, turboBarView.getHeight(), fraction, color));
    }

    // HA context panel card: an ordinary card, using the same
    // Style.card(cardFillColor()) shell every other card uses — no more
    // art-drawn window/glass, see ARTE.md/historical for what this replaced.
    // A plain LinearLayout (matching `cards`' element type) wrapping a
    // FrameLayout, so the dismiss X can overlay the WebView's top-right
    // corner instead of needing its own row. Starts GONE: nothing to show
    // until the first real payload arrives (see showPanel()).
    private LinearLayout panelCard() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(Style.card(Style.cardFillColor(), this));
        outer.setVisibility(View.GONE);

        FrameLayout inner = new FrameLayout(this);
        card = new PanelCardView(this);
        // WRAP_CONTENT height: a WebView does not always settle on the right
        // one immediately (see PanelCardView.setOnLoaded()), so this card's
        // slot is re-measured (repackColumns()) once the content, and again
        // once a late-loading image, actually finish.
        inner.addView(card, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setOnLoaded(() -> { if (outer.getVisibility() == View.VISIBLE) repackColumns(); });

        // X to dismiss the card. Always present in the layout (unlike the
        // old window's card, this card is never visible without also having
        // real content, so there is no "card up, X not yet needed" state).
        closeBtn = new TextView(this);
        // "✕" is an icon (close), not prose: the same glyph in any language.
        closeBtn.setText("✕");
        closeBtn.setTextColor(Style.TEXT_ON); closeBtn.setTextSize(22);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setBackground(Style.card(Style.LIGHT ? 0x66FFFFFF : 0x66000000, this));
        FrameLayout.LayoutParams xlp = new FrameLayout.LayoutParams(
            Style.dp(this, 50), Style.dp(this, 50), Gravity.TOP | Gravity.END);
        xlp.topMargin = Style.dp(this, 12); xlp.rightMargin = Style.dp(this, 12);
        closeBtn.setLayoutParams(xlp);
        closeBtn.setOnClickListener(v -> dismissCard());
        inner.addView(closeBtn);

        outer.addView(inner, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return outer;
    }

    // Shows the card when HA sends HTML; an empty payload ("", "{}", null)
    // hides it. An ordinary card — just setVisibility() + repackColumns() on
    // an actual change, same idiom as Gate/Music/Charge, no more art
    // crossfade/window-open choreography (there is no window to open, and
    // blanking the art no longer matters since this card never sat on top of
    // it exclusively).
    private void showPanel(String payload) {
        String s = (payload == null) ? "" : payload.trim();
        currentPayload = s;
        boolean empty = s.isEmpty() || s.equals("{}");
        // Show only if there IS content AND this panel has not been dismissed.
        // Dismissal matches by panel identity (PanelState.dismissKey), so live
        // refreshes of a dismissed card (new camera image URL, token, timestamp
        // or wait time) stay dismissed until HA clears the panel or pushes a
        // different one.
        boolean has = ComfortCardVisibility.showPanelCard(empty, PanelState.isDismissed(s),
            ValetSession.isActive(this));
        if (has) {
            // THE CARD ALREADY UP DOES NOT ARRIVE AGAIN — HA republishing an
            // unchanged payload (or this screen resuming) must not reload it.
            if (panelCard.getVisibility() == View.VISIBLE && s.equals(shownPayload)) {
                return;
            }
            shownPayload = s;
            card.setCardHtml(s);
        } else {
            closeCard();
            return;
        }
        if (has != lastPanelAvailable) {
            lastPanelAvailable = has;
            panelCard.setVisibility(View.VISIBLE);
            musicController.clearLyricsAsk();   // a new panel takes the room again
            repackColumns();
        }
    }

    // X: dismisses the current card by its panel identity (persisted locally so
    // live refreshes, retained replays, and restarts do not bring it back) and
    // notifies HA on drivemem/<vin>/panel/dismissed when connected.
    private void dismissCard() {
        PanelState.dismiss(currentPayload);
        closeCard();
    }

    private void closeCard() {
        shownPayload = null;   // nothing on screen: the next card enters for real
        if (card != null) {
            card.clear();
        }
        if (!lastPanelAvailable) {
            return;
        }
        lastPanelAvailable = false;
        panelCard.setVisibility(View.GONE);
        repackColumns();
    }

    // Fed by CarActor's registerPoll (started in onResume, stopped in
    // onPause below) instead of this screen owning its own CarAccess +
    // Thread + postDelayed loop. Listener callbacks arrive on CarActor's
    // own thread — bounced to `ui` here, same as every other subscriber.
    private final EntityBus.Listener ambientColorListener = (key, reading) -> {
        if (reading.status == CarActor.Reading.Status.OK)
            ui.post(() -> applyAmbient((Integer) reading.value));
    };
    // Brightness rides along as its own poll now rather than the same
    // binder round trip as colour — CarActor doesn't batch arbitrary raw
    // reads the way Telemetry.read() batches its own field list, and two
    // 4s polls cost nothing extra weighed against the code this replaces.
    private final EntityBus.Listener ambientBrightnessListener = (key, reading) -> {
        if (reading.status == CarActor.Reading.Status.OK)
            ui.post(() -> { if (art != null) art.setAmbientBrightness((Integer) reading.value); });
    };
    // Pushed the instant recirculation is toggled from the CAR'S OWN AC
    // screen (car.hvac_recirc, armed in CarActor.armDiscreteWatches) — a
    // press made from Drive Assist itself already updates the icon synchronously
    // in the click listener; this is for catching up with the OTHER side.
    private final EntityBus.Listener hvacRecircListener = (key, reading) -> {
        if (reading.status == CarActor.Reading.Status.OK)
            ui.post(() -> setRecirc((Boolean) reading.value));
    };
    private final EntityBus.Listener hvacDirectionListener = (key, reading) -> {
        if (reading.status == CarActor.Reading.Status.OK && reading.value instanceof Integer)
            ui.post(() -> setWindDirection((Integer) reading.value));
    };
    private final EntityBus.Listener hvacRearDefrostListener = (key, reading) -> {
        if (reading.status == CarActor.Reading.Status.OK) {
            final boolean on = (reading.value instanceof Boolean) ? (Boolean) reading.value
                : (reading.value instanceof Number) && ((Number) reading.value).intValue() != 0;
            ui.post(() -> setRearDefrost(on));
        }
    };
    // Pushed the instant a pane's own position changes (car.window_pos,
    // armed in CarActor.armDiscreteWatches) — value is {area, position},
    // same shape as car.door_pos. Recomputes "any window still open" from
    // real per-area readings, same rule Purge itself uses (Purge.isOpen).
    private final EntityBus.Listener windowPosListener = (key, reading) -> {
        if (reading.status != CarActor.Reading.Status.OK) return;
        int[] av = (int[]) reading.value;
        ui.post(() -> {
            windowPos.put(av[0], av[1]);
            boolean open = false;
            java.util.Map<Integer, Integer> targets = Purge.targetsFromPrefs(Prefs.file(this));
            for (java.util.Map.Entry<Integer, Integer> e : windowPos.entrySet())
                if (Purge.isOpen(e.getKey(), e.getValue(), targets)) { open = true; break; }
            setPurge(open);
        });
    };
    // speed -> art (faster = faster waves). The 1 s VHAL poll, unless the CAN
    // reader is live: then the art gets CAN's speed on every change (below),
    // and this tick only re-feeds CAN's last value. CAN sends changes only, so
    // once the car stops nothing more arrives — the tick is what lets the
    // art's acceleration settle back to zero.
    private final EntityBus.Listener speedListener = (key, reading) -> {
        if (reading.status == CarActor.Reading.Status.OK) {
            Float can = CanEnergyReader.liveSpeedKmh();
            float s = can != null ? can : ((Number) reading.value).floatValue();
            // The motor power too: null once the reader is no longer live,
            // which hands the pedal back to the speed.
            Float kw = CanEnergyReader.liveDriveKw();
            ui.post(() -> { if (art != null) { art.setDrivePower(kw); art.setSpeed(s); } });
        }
    };

    // CAN speed -> art, up to ~10 Hz while moving. One Runnable and a volatile,
    // not a lambda per sample: posted at most once until the UI has run it.
    private volatile float canKmh;
    private final java.util.concurrent.atomic.AtomicBoolean canKmhPosted =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable applyCanKmh = () -> {
        canKmhPosted.set(false);
        if (art != null) art.setSpeed(canKmh);
    };
    private final CanEnergyReader.SpeedListener canSpeedListener = kmh -> {
        canKmh = kmh;
        if (canKmhPosted.compareAndSet(false, true)) ui.post(applyCanKmh);
    };

    // CAN drive motor power -> art (the wheel glow: push and regen), on every
    // change. Same shape as the speed: one Runnable, posted at most once.
    private volatile Float canDriveKw;
    private final java.util.concurrent.atomic.AtomicBoolean canDrivePosted =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable applyCanDrive = () -> {
        canDrivePosted.set(false);
        if (art != null) art.setDrivePower(canDriveKw);
    };
    private final CanEnergyReader.DriveListener canDriveListener = kw -> {
        canDriveKw = kw;
        if (canDrivePosted.compareAndSet(false, true)) ui.post(applyCanDrive);
    };

    // Head-unit IMU -> art (Noturno suspension bounce & cornering roll), 16 Hz
    // while driving. Same single-Runnable coalesce pattern as CAN speed/drive.
    private volatile float imuAxG, imuAyG, imuAzG;
    private final java.util.concurrent.atomic.AtomicBoolean imuPosted =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable applyImu = () -> {
        imuPosted.set(false);
        if (art != null) art.setImu(imuAxG, imuAyG, imuAzG);
    };
    private final com.geely.drivemem.sensors.ImuHub.Listener imuListener = (ax, ay, az) -> {
        imuAxG = ax; imuAyG = ay; imuAzG = az;
        if (imuPosted.compareAndSet(false, true)) ui.post(applyImu);
    };

    // brake pedal -> art (brake lamps). Injected by the CAN reader the moment
    // it changes, so this is the one art input that is not 1 s late.
    private final EntityBus.Listener brakeListener = (key, reading) -> {
        boolean on = isPressed(reading);
        ui.post(() -> { if (art != null) art.setBraking(on); });
    };

    private static boolean isPressed(CarActor.Reading r) {
        return r != null && r.status == CarActor.Reading.Status.OK
            && r.value instanceof Number && ((Number) r.value).intValue() == 1;
    }

    private void startCarActorPolls() {
        CarActor a = CarActor.get(this);
        // ambient_color/ambient_brightness are CarActor's own always-on polls
        // now (see its constructor) — only subscribe here, nothing to
        // register/unregister for them.
        a.registerPoll("telemetry.speed", 1000, c -> {
            Float v = c.readSpeed();
            return (v != null) ? CarActor.Reading.ok(v) : CarActor.Reading.error("read failed");
        });
        EntityBus.subscribe("telemetry.ambient_color", ambientColorListener);
        EntityBus.subscribe("telemetry.ambient_brightness", ambientBrightnessListener);
        EntityBus.subscribe("telemetry.speed", speedListener);
        EntityBus.subscribe(CanHub.BRAKE, brakeListener);
        CanEnergyReader.setSpeedListener(canSpeedListener);
        CanEnergyReader.setDriveListener(canDriveListener);
        com.geely.drivemem.sensors.ImuHub.setListener(imuListener);
        if (art != null) art.setBraking(isPressed(a.get(CanHub.BRAKE)));   // no replay on the bus
        EntityBus.subscribe("car.window_pos", windowPosListener);
        EntityBus.subscribe("car.hvac_recirc", hvacRecircListener);
        EntityBus.subscribe("car.hvac_direction", hvacDirectionListener);
        EntityBus.subscribe("car.hvac_rear_defrost", hvacRearDefrostListener);
        quickButtons.start();
        cardButtons.start();

        // Subscriptions above cover future changes only. EntityBus does not
        // replay past values, so ask the car directly for current state to
        // avoid race conditions where the screen comes up without the current
        // ambient color/brightness already applied.
        a.runOnCarThread(() -> {
            CarAccess c = a.rawAccess();
            // The hub's colour already knows the light's mode (#17); read the
            // car only when the hub has nothing yet.
            CarActor.Reading hubCol = a.get("telemetry.ambient_color");
            Integer col = (hubCol.status == CarActor.Reading.Status.OK && hubCol.value instanceof Integer)
                ? (Integer) hubCol.value
                : AmbientLight.effective(c.readAmbientMode(), c.readAmbientColor(),
                    c.readIntRaw(com.geely.drivemem.util.Modes.PROP_DRIVE, 0));
            Integer bri = c.readAmbientBrightness();
            ui.post(() -> {
                if (col != null) applyAmbient(col);
                if (bri != null && art != null) art.setAmbientBrightness(bri);
            });
        });
    }

    private void stopCarActorPolls() {
        CarActor a = CarActor.get(this);
        a.unregisterPoll("telemetry.speed");
        EntityBus.unsubscribe("telemetry.ambient_color", ambientColorListener);
        EntityBus.unsubscribe("telemetry.ambient_brightness", ambientBrightnessListener);
        EntityBus.unsubscribe("telemetry.speed", speedListener);
        EntityBus.unsubscribe(CanHub.BRAKE, brakeListener);
        CanEnergyReader.clearSpeedListener(canSpeedListener);
        CanEnergyReader.clearDriveListener(canDriveListener);
        com.geely.drivemem.sensors.ImuHub.clearListener(imuListener);
        quickButtons.stop();
        cardButtons.stop();
        EntityBus.unsubscribe("car.window_pos", windowPosListener);
        EntityBus.unsubscribe("car.hvac_recirc", hvacRecircListener);
        EntityBus.unsubscribe("car.hvac_direction", hvacDirectionListener);
        EntityBus.unsubscribe("car.hvac_rear_defrost", hvacRearDefrostListener);
    }

    // singleInstance: Config's Try button reaches a running Dashboard here.
    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        takeTryDarkest(i);
    }

    /** The Darkest mode gesture (GestureActions.DARKEST): dim now. */
    public void darkestNow() { extraDark.tryNow(); }

    /** Reads the Try extra once, then drops it, so a later recreate() (theme
     * change) does not dim again. */
    private void takeTryDarkest(Intent i) {
        if (i == null || !i.getBooleanExtra(ExtraDark.EXTRA_TRY, false)) return;
        tryDarkest = true;
        i.removeExtra(ExtraDark.EXTRA_TRY);
    }

    @Override protected void onResume() {
        super.onResume();
        // theme OR appearance changed on the Config screen -> redraw this
        // whole screen (see the themeId/themeLight comment above)
        Style.load(this);
        if (!Style.current().id.equals(themeId) || Style.LIGHT != themeLight || Style.RHD != rhdAtBuild) {
            recreate();
            return;
        }
        if (!Prefs.getCurrency(this).equals(currencyAtBuild)) { recreate(); return; }
        // same idea: the Turbo toggle in Config only takes effect on the next
        // build of this screen, same as a theme change
        if (Prefs.getTurboEnabled(this) != turboEnabledAtBuild) { recreate(); return; }
        if (!turboSlotsFromPrefs().equals(turboSlotsAtBuild)) { recreate(); return; }
        // The Climate card's buttons changed in Config (or Valet Mode did): the row only.
        if (switchRow != null
                && !com.geely.drivemem.gesture.GestureActions.buttonSlots(this).toString().equals(switchSlotsAtBuild)) {
            fillSwitchRow();
        }
        if (Prefs.getDriveCardEnabled(this) != driveCardEnabledAtBuild) { recreate(); return; }
        // Same mistake as the skyline comment above describes, made fresh:
        // musicLargeCardAtBuild was read once at onCreate with no onResume
        // check, so toggling Config > Music > "Large card" and coming
        // back to Home did nothing -- reported live. Same fix, same pattern.
        if (musicController.needsRecreateOnResume()) { recreate(); return; }
        // Same again for the skyline settings. This was previously missing
        // the "skyline_enabled" half entirely -- the toggle saved fine but
        // nothing ever told this already-running screen to rebuild art, so
        // the skyline just kept showing.
        boolean curSkylineEnabled = Prefs.getSkylineEnabled(this);
        long curSkylineSeed = Prefs.getSkylineSeed(this, com.geely.drivemem.art.Skyline.DEFAULT_SEED);
        if (curSkylineEnabled != skylineEnabledAtBuild || curSkylineSeed != skylineSeedAtBuild) {
            recreate();
            return;
        }
        // Opening the screen re-arms the watchdog. Alarms are canceled on
        // install and force-stop; only opening the screen always arrives,
        // making it the fallback to restore the monitoring chain. ensureAll
        // is idempotent: it's a no-op if already running.
        try {
            BootReceiver.scheduleWatchdog(this);
            BootReceiver.ensureAll(this);
        } catch (Throwable t) { android.util.Log.w(CarAccess.TAG, "resume ensure: " + t); }
        // After a restore: say what came back. After a fresh install: offer
        // the newest backup once (Park only, closed on leaving Park).
        try { BackupDialogs.onResume(this); }
        catch (Throwable t) { android.util.Log.w(CarAccess.TAG, "resume backup: " + t); }
        startCarActorPolls();
        extraDark.resume();
        if (tryDarkest) { tryDarkest = false; extraDark.tryNow(); }
        ui.removeCallbacks(rulerPoll);
        ui.post(rulerPoll);
        PanelState.setListener(panelListener);
        showPanel(PanelState.get());
        GateState.setListener(gateListener);
        // Availability can have changed while this screen was paused (car
        // drove home, or away, with the screen off) — same "did it actually
        // change" re-pack the listener does, not just a visibility flip.
        boolean nowVisible = gateVisible();
        if (gateCard != null) {
            gateCard.setVisibility(nowVisible ? View.VISIBLE : View.GONE);
            gateCard.refreshStatus();
        }
        if (nowVisible != lastGateAvailable) {
            lastGateAvailable = nowVisible;
            if (columns != null) repackColumns();
        }
        TurboMode turbo = TurboMode.get(this);
        turbo.setListener(turboListener);
        turboBarFraction = -1f; turboBarW = -1;   // force one redraw even if the fraction matches
        turboListener.onTurbo(turbo.active(), turbo.fraction());
        // The Regen and AVAS icons follow the hub while this screen is up
        // (QuickButtons); the hub does not replay, so show its values now.
        quickButtons.refresh();
        cardButtons.refresh();
        musicController.onResume();
        CarState.addListener(carStateListener);
        chargeController.onResume();
        journeyController.onResume();
        EntityBus.subscribe(com.geely.drivemem.state.CarDiary.EVENT_CHANGED, diaryBusListener);
        EntityBus.subscribe(com.geely.drivemem.state.CarplayState.HUB_KEY, phoneBusListener);
        com.geely.drivemem.sensors.DashEvents.addListener(dashStateListener);
        // A Home Assistant button or gesture with no broker: say so, on any
        // screen (a gesture also runs over CarPlay). App context, set once.
        final Context appCtx = getApplicationContext();
        com.geely.drivemem.state.HaAction.setOnNotSent(() -> ui.post(() ->
            com.geely.drivemem.util.BigToast.makeText(appCtx, R.string.ha_action_not_sent, android.widget.Toast.LENGTH_SHORT).show()));
        ui.removeCallbacks(dashRecTick);
        ui.post(dashRecTick);
        recomputeDiaryBadge();
        // Same "did it actually change while this screen was away" re-check
        // as the gate and music cards just above, and the same reason: a
        // park↔drive edge (and therefore Turbo's own visibility) can happen
        // while Config was open. carStateListener already reacts to that
        // edge live, but only while this screen is actually subscribed and
        // the edge fires cleanly; missing a repack here left Turbo visible
        // but never packed back into columns, showing with no margin around
        // it (reported 2026-09-21: parked -> opened Config -> car started
        // driving -> back to Home, Portão/Turbo had no gap between them).
        if (turboCardView != null) {
            boolean turboVisible = ComfortCardVisibility.showTurboCard(turboEnabledAtBuild, CarState.isParked(),
                ValetSession.isActive(this));
            if (turboVisible != lastTurboVisible) {
                lastTurboVisible = turboVisible;
                turboCardView.setVisibility(turboVisible ? View.VISIBLE : View.GONE);
                if (columns != null) repackColumns();
            }
        }
        applyValetLockdown();
        // Phone music: the links to the car's players stay up while the app
        // runs, not only on this screen. A new link knows nothing of a player
        // that already went quiet (CarPlay after the cable is pulled), so
        // re-linking on every return brought that song's card back.
        if (Prefs.getBtMusic(this)) CarMediaSessions.start(this); else CarMediaSessions.stop();
        try {
            registerReceiver(updateReceiver, new IntentFilter(Updater.ACTION_UPDATE_AVAILABLE));
        } catch (Throwable ignored) {}
        Updater.autoCheckIfDue(this);
        if (CarState.isParked() && pendingUpdate != null && (activeUpdateDialog == null || !activeUpdateDialog.isShowing())) {
            promptUpdateIfParked(pendingUpdate);
        }
    }

    private final BroadcastReceiver updateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !Updater.ACTION_UPDATE_AVAILABLE.equals(intent.getAction())) return;
            String vn = intent.getStringExtra("versionName");
            int vc = intent.getIntExtra("versionCode", 0);
            String cl = intent.getStringExtra("changelog");
            String url = intent.getStringExtra("url");
            // Present only for a non-self update (e.g. modehelper) — see
            // MqttReporter.doCmdUpdateHelper(). Absent extras fall through
            // to the two nulls UpdateInfo's short constructor already uses,
            // so this app's own update prompt is unchanged.
            String targetLabel = intent.getStringExtra("targetLabel");
            String currentVersionName = intent.getStringExtra("currentVersionName");
            promptUpdateIfParked(new Updater.UpdateInfo(vn, vc, cl, url, targetLabel, currentVersionName));
        }
    };

    // Extra dark (#89): every touch restarts its quiet time, and the touch
    // that wakes a dimmed screen is not passed on to the buttons under it.
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) {
        if (extraDark.onTouch(e)) return true;
        return super.dispatchTouchEvent(e);
    }

    @Override protected void onPause() {
        super.onPause();
        extraDark.pause();
        chargeController.onPause();
        journeyController.onPause();
        musicController.onPause();
        EntityBus.unsubscribe(com.geely.drivemem.state.CarDiary.EVENT_CHANGED, diaryBusListener);
        EntityBus.unsubscribe(com.geely.drivemem.state.CarplayState.HUB_KEY, phoneBusListener);
        com.geely.drivemem.sensors.DashEvents.removeListener(dashStateListener);
        ui.removeCallbacks(dashRecTick);
        try { unregisterReceiver(updateReceiver); } catch (Throwable ignored) {}
        if (activeUpdateDialog != null && activeUpdateDialog.isShowing()) {
            try { activeUpdateDialog.dismiss(); } catch (Throwable ignored) {}
            activeUpdateDialog = null;
        }
        if (gateCard != null) gateCard.onPause();
        TurboMode.get(this).setListener(null);
        CarState.removeListener(carStateListener);
        stopCarActorPolls();
        ui.removeCallbacks(rulerPoll);
        PanelState.setListener(null);
        GateState.setListener(null);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        stopCarActorPolls();
        ui.removeCallbacks(rulerPoll);
        // NOT shutdown(): the ruler outlives this screen and shares
        // CarActor's one connection. Only the subscription is ours to drop.
        ComfortHub.removeListener(rulerListener);
    }

    // Same lit/unlit language as recirculation, and the same reason: the button
    // says what it will DO next, so it has to know what the glass is doing now.
    // Reads on a worker thread — WINDOW_POS is a car property, not a local flag,
    // and it answers unavailable with the car asleep.
    private void refreshPurge() {
        if (purgeBtn == null) return;
        CarActor.get(this).runOnCarThread(() -> {
            Boolean open = purge.anyOpen(CarActor.get(this).rawAccess(),
                    Purge.targetsFromPrefs(Prefs.file(this)));
            if (open == null) return;        // asleep or unreadable: leave the label alone
            ui.post(() -> setPurge(open));
        });
    }

    // Icon showing intended action: open arrow when closed, close arrow
    // when open. Window position has no natural state drawing, so the
    // icon indicates the next action.
    private void setPurge(boolean open) {
        purgeOpen = open;
        if (purgeBtn == null) return;
        int accent = Style.FOLLOW_AMBIENT ? lastAmbient : Style.ACCENT;
        if (accent == 0) accent = Style.ACCENT;
        purgeBtn.setImageResource(open ? R.drawable.ic_window_raise : R.drawable.ic_window_lower);
        purgeBtn.setColorFilter(open ? Style.onFill(accent) : Style.TEXT);
        purgeBtn.setBackground(open ? Style.card(accent, this, Style.RADIUS_DP - 8) : Style.tile(this));
    }

    // Icon showing current state: car+loop icon lit while recirculating,
    // car outline dim while on outside air. Plays a one-shot animation on
    // state change; subsequent ambient polls re-tint only.
    private void setRecirc(boolean on) {
        if (recircBtn == null) return;
        boolean stateChanged = (on != recircOn);
        recircOn = on;

        // The static icon at rest: ic_hvac_cycle_off while on, ic_hvac_cycle_on while off.
        int staticIcon = on ? R.drawable.ic_hvac_cycle_off : R.drawable.ic_hvac_cycle_on;
        int accent = Style.FOLLOW_AMBIENT ? lastAmbient : Style.ACCENT;
        if (accent == 0) accent = Style.ACCENT;
        int colorFilter = on ? Style.onFill(accent) : Style.TEXT;
        android.graphics.drawable.Drawable bgDrawable = on ? Style.card(accent, this, Style.RADIUS_DP - 8) : Style.tile(this);

        if (stateChanged && recircBtn.getDrawable() != null) {
            // State changed: play the opposite state's animation, then settle
            // on the static icon for the new state. The opposite resource plays
            // during transition to the target state.
            int animRes = on ? R.drawable.recirc_anim_off : R.drawable.recirc_anim_on;
            recircBtn.setImageResource(animRes);
            recircBtn.setColorFilter(colorFilter);
            recircBtn.setBackground(bgDrawable);

            final android.graphics.drawable.Drawable animDrawable = recircBtn.getDrawable();
            if (animDrawable instanceof android.graphics.drawable.AnimatedImageDrawable) {
                android.graphics.drawable.AnimatedImageDrawable anim = (android.graphics.drawable.AnimatedImageDrawable) animDrawable;
                anim.setRepeatCount(0);
                anim.start();
                anim.registerAnimationCallback(new android.graphics.drawable.Animatable2.AnimationCallback() {
                    @Override public void onAnimationEnd(android.graphics.drawable.Drawable d) {
                        // Animation finished: show the static icon for the final state.
                        recircBtn.setImageResource(staticIcon);
                        ((android.graphics.drawable.AnimatedImageDrawable) animDrawable).clearAnimationCallbacks();
                    }
                });
            } else {
                // Animation resource failed to load or is not animated: fall back to static icon.
                recircBtn.setImageResource(staticIcon);
            }
        } else {
            // No state change or first call: set the static icon and re-tint.
            recircBtn.setImageResource(staticIcon);
            recircBtn.setColorFilter(colorFilter);
            recircBtn.setBackground(bgDrawable);
        }
    }

    private void setWindDirection(int dir) {
        currentWindDir = dir;
        if (windDirIcon == null) return;
        int resId = 0;
        switch (dir) {
            case EffortTable.DIR_FACE: // 1
                resId = R.drawable.ic_hvac_dir_face;
                break;
            case EffortTable.DIR_FEET: // 2
                resId = R.drawable.ic_hvac_dir_feet;
                break;
            case EffortTable.DIR_FACE_FEET: // 3
                resId = R.drawable.ic_hvac_dir_face_feet;
                break;
            case EffortTable.DIR_GLASS: // 4
                resId = R.drawable.ic_hvac_dir_defrost;
                break;
            case EffortTable.DIR_GLASS_FEET: // 6
                resId = R.drawable.ic_hvac_dir_defrost_feet;
                break;
            case 7:
                resId = R.drawable.ic_hvac_dir_all;
                break;
            default:
                resId = 0;
                break;
        }
        if (resId != 0) {
            windDirIcon.setImageResource(resId);
            windDirIcon.setColorFilter(Style.TEXT, android.graphics.PorterDuff.Mode.SRC_IN);
            windDirIcon.setVisibility(View.VISIBLE);
        } else {
            windDirIcon.setVisibility(View.GONE);
        }
    }

    private void setRearDefrost(boolean on) {
        rearDefrostOn = on;
        if (rearDefrostIcon == null || rearDefrostBtn == null) return;
        // One place shows it: the tile when a button slot has it (Config >
        // Gestures), else the small footer icon, which is there only while it
        // is on.
        boolean tile = rearDefrostBtn.getParent() != null;
        rearDefrostIcon.setVisibility(!tile && on ? View.VISIBLE : View.GONE);
        int accent = Style.FOLLOW_AMBIENT ? lastAmbient : Style.ACCENT;
        if (accent == 0) accent = Style.ACCENT;
        rearDefrostBtn.setColorFilter(on ? Style.onFill(accent) : Style.TEXT);
        rearDefrostBtn.setBackground(on ? Style.card(accent, this, Style.RADIUS_DP - 8) : Style.tile(this));
    }
}
