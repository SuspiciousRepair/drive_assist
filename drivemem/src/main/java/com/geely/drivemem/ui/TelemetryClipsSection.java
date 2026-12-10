package com.geely.drivemem.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.StatFs;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.geely.drivemem.R;
import com.geely.drivemem.sensors.DashEvents;
import com.geely.drivemem.sensors.ImuHub;
import com.geely.drivemem.sensors.JoltFeedback;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.util.CarCaps;
import com.geely.drivemem.util.ClipExport;
import com.geely.drivemem.util.ClipRecovery;
import com.geely.drivemem.util.Clips;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dashcam config & clips panel. Left column, two cards: "Dashcam" (mode,
 * live status, storage limit and usage) and "Event triggers" (what saves a
 * clip, and how long the clip is). Right column: the clip list and its
 * actions.
 *
 * Rebuilt on every entry rather than cached: the recorder runs in modehelper
 * and can close or evict segments at any moment. */
public final class TelemetryClipsSection extends LinearLayout {
    private static final int[] LIMIT_PRESETS_GB = {1, 2, 5, 10, 15, 20, 30, 50};
    private static final int[] BUFFER_PRESETS_S = Prefs.DASHCAM_BUFFER_PRESETS_S;
    private static final String[] JOLT_KEYS = {
        ImuHub.JOLT_OFF, ImuHub.JOLT_LOW, ImuHub.JOLT_MEDIUM, ImuHub.JOLT_HIGH
    };

    private static final int FILTER_ALL = 0, FILTER_EVENTS = 1, FILTER_PARKED = 2, FILTER_HELD = 3, FILTER_DIARY = 4;
    private static int activeFilter = FILTER_ALL;

    private final Activity activity;
    private final Runnable onRefresh;
    private final Runnable modeRecheck;
    /** Jolt calibration counts, read off the UI thread; null until read. */
    private volatile JoltFeedback.Stats joltStats;

    public TelemetryClipsSection(Activity activity, Runnable onRefresh) {
        super(activity);
        this.activity = activity;
        this.onRefresh = onRefresh;
        this.modeRecheck = this::refresh;
        setOrientation(VERTICAL);

        LinearLayout leftCol = ConfigCards.column(activity);
        LinearLayout rightCol = ConfigCards.column(activity);
        addView(ConfigCards.columns(activity, leftCol, rightCol));
        List<Clips.Clip> clips = Clips.listWithDiary(activity);

        CarCaps caps = CarCaps.read(activity);
        if (CarCaps.blocksDashcam(caps)) {
            ConfigCards.add(leftCol, CarCapsCard.card(activity, caps));
            addClipList(rightCol, clips);
            return;
        }

        String mode = Clips.shownMode(activity);
        Clips.Status st = Clips.recorderStatus(activity);

        ConfigCards.add(leftCol, buildDashcamCard(mode, st, clips));
        ConfigCards.add(leftCol, buildTriggersCard(mode));

        addClipList(rightCol, clips);
    }

    // ---- Card 1: Dashcam mode + (i) dialog + live status + storage ----

    private LinearLayout buildDashcamCard(String mode, Clips.Status st, List<Clips.Clip> clips) {
        Context c = activity;
        LinearLayout card = ConfigCards.card(c, null);

        // Header row with (i) modes explanation button
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Style.header(c, c.getString(R.string.cfg_nav_clips));
        title.setPadding(0, Style.dp(c, 4), 0, Style.dp(c, 8));
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        head.addView(infoIcon(c.getString(R.string.clips_modes_info_title), this::showModesInfoDialog));
        card.addView(head);

        // 3-pill mode selector: Off | Events | Continuous
        String[] modeKeys = {"off", "events", "continuous"};
        String[] modeLabels = {
            c.getString(R.string.clips_mode_off),
            c.getString(R.string.clips_mode_events),
            c.getString(R.string.clips_mode_continuous)
        };
        card.addView(modePillRow(modeLabels, modeKeys, mode, picked -> {
            DashEvents.setMode(activity, picked);
            if (activity instanceof TelemetryActivity) {
                ((TelemetryActivity) activity).scheduleClipsRecheck();
            }
            refresh();
        }));

        // Live recorder status indicator
        card.addView(statusRow(mode, st));

        addStorageRows(card, clips);
        return card;
    }

    private View statusRow(String mode, Clips.Status st) {
        Context c = activity;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Style.dp(c, 10);
        rlp.bottomMargin = Style.dp(c, 4);
        row.setLayoutParams(rlp);

        int dotColor = Style.TEXT_DIM;
        String text = c.getString(R.string.clips_status_stopped);
        if (DashEvents.isManualActive(c) || (st != null && st.isManual())) {
            dotColor = Style.WARN;
            text = c.getString(R.string.clips_status_manual);
        } else if (st != null && st.isWriting()) {
            dotColor = Style.GOOD;
            text = c.getString(R.string.clips_status_recording);
        } else if (st != null && st.isWatching()) {
            dotColor = Style.ACCENT;
            text = c.getString(R.string.clips_status_watching);
        } else if (st != null && st.isStandby()) {
            dotColor = Style.GOOD;
            text = c.getString(R.string.clips_status_standby);
        } else if (st != null && st.isPausedPark()) {
            dotColor = Style.ACCENT;
            text = c.getString(R.string.clips_status_paused_park);
        } else if ("events".equals(mode)) {
            dotColor = Style.GOOD;
            text = c.getString(R.string.clips_status_standby);
        } else if ("continuous".equals(mode)) {
            dotColor = Style.GOOD;
            text = c.getString(R.string.clips_status_recording);
        }
        if (st != null && st.error != null && !st.error.isEmpty() && !st.fresh) {
            dotColor = Style.WARN;
            text = st.error;
        }

        View dot = new View(c);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(dotColor);
        dot.setBackground(gd);
        int ds = Style.dp(c, 10);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ds, ds);
        dlp.setMarginEnd(Style.dp(c, 10));
        row.addView(dot, dlp);

        TextView lbl = new TextView(c);
        lbl.setText(text);
        lbl.setTextColor(Style.TEXT);
        lbl.setTextSize(15f);
        row.addView(lbl);
        return row;
    }

    // ---- (i) next to an option: one readable window per option ----

    /** A small (i) to put right after an option's name. */
    private ImageView infoIcon(String what, Runnable onTap) {
        Context c = activity;
        ImageView info = new ImageView(c);
        info.setImageResource(R.drawable.ic_info_outline);
        info.setColorFilter(Style.TEXT_DIM, android.graphics.PorterDuff.Mode.SRC_IN);
        info.setContentDescription(what);
        int ip = Style.dp(c, 12);
        info.setPadding(ip, ip, ip, ip);
        info.setOnClickListener(v -> onTap.run());
        info.setLayoutParams(new LinearLayout.LayoutParams(Style.dp(c, 48), Style.dp(c, 48)));
        return info;
    }

    /** Puts an (i) right after the name of a toggle row. */
    private LinearLayout withInfo(LinearLayout toggleRow, String name, Runnable onTap) {
        toggleRow.addView(infoIcon(name, onTap));
        // Same height and gap as a stepper row, so the card reads as one list.
        toggleRow.setMinimumHeight(Style.dp(activity, ConfigCards.STEP_ROW_DP));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Style.dp(activity, 6);
        toggleRow.setLayoutParams(lp);
        return toggleRow;
    }

    /** Puts an (i) right after the name of a stepper row (the name is its first child). */
    private LinearLayout stepWithInfo(LinearLayout stepRow, String name, Runnable onTap) {
        stepRow.getChildAt(0).setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stepRow.addView(infoIcon(name, onTap), 1);
        stepRow.addView(new View(activity), 2, new LinearLayout.LayoutParams(0, 1, 1f));
        return stepRow;
    }

    private void showModesInfoDialog() {
        // Each paragraph is "Name — text": the name goes bold.
        SpannableStringBuilder body = new SpannableStringBuilder(
            activity.getString(R.string.clips_modes_info_body));
        int start = 0;
        while (start < body.length()) {
            int end = body.toString().indexOf("\n\n", start);
            if (end < 0) end = body.length();
            int dash = body.toString().indexOf(" — ", start);
            if (dash > start && dash < end) {
                body.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), start, dash, 0);
                body.setSpan(new android.text.style.ForegroundColorSpan(Style.TEXT), start, dash, 0);
            }
            start = end + 2;
        }
        showInfo(activity.getString(R.string.clips_modes_info_title), body);
    }

    private void showJoltInfo() {
        Context c = activity;
        SpannableStringBuilder body = new SpannableStringBuilder(c.getString(R.string.cfg_diary_jolt_hint));
        com.geely.drivemem.sensors.EventLearner learner =
            com.geely.drivemem.sensors.SensorEventStore.learner();
        if (learner != null) {
            body.append("\n\n").append(learner.isActive()
                ? c.getString(R.string.sensor_learner_active, learner.sampleCount())
                : c.getString(R.string.sensor_learner_warming,
                    learner.sampleCount(), com.geely.drivemem.sensors.EventLearner.MIN_SAMPLES_TO_ACTIVATE));
        }
        JoltFeedback.Stats js = joltStats;
        if (js != null && js.total() > 0) {
            body.append("\n\n").append(CarDiaryView.fill(
                c.getString(R.string.cfg_diary_jolt_fb_summary,
                    js.dismissedCount, CarDiaryView.MARK_1, js.loggedCount),
                Style.valueWithUnit(String.format(Locale.getDefault(), "%.2f", js.maxDismissedG),
                    null, "g", Style.UNIT_SCALE_ROW)));
        }
        showInfo(c.getString(R.string.clips_trigger_impact), body);
    }

    /** The info window: the option's name as the title, then text sized for the panel. */
    private void showInfo(String title, CharSequence body) {
        Context c = activity;
        Dialog dialog = new Dialog(c);
        dialog.setCanceledOnTouchOutside(true);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(VERTICAL);
        int pad = Style.dp(c, 36);
        root.setPadding(pad, pad, pad, Style.dp(c, 28));
        root.setBackground(Style.card(Style.cardFillColor(), c));
        root.addView(Style.title(c, title));

        TextView text = new TextView(c);
        text.setText(body);
        text.setTextColor(Style.TEXT_DIM);
        text.setTextSize(24f);
        text.setLineSpacing(Style.dp(c, 8), 1f);
        android.widget.ScrollView scroll = new android.widget.ScrollView(c);
        scroll.addView(text);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Style.dp(c, 20);
        slp.bottomMargin = Style.dp(c, 24);
        root.addView(scroll, slp);

        LinearLayout foot = new LinearLayout(c);
        foot.setOrientation(HORIZONTAL);
        foot.setGravity(Gravity.END);
        TextView ok = Style.cardButton(c, c.getString(android.R.string.ok), true, dialog::dismiss);
        ok.setMinWidth(Style.dp(c, 200));
        foot.addView(ok);
        root.addView(foot);

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setLayout(Style.dp(c, 960), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.CENTER);
        }
        dialog.show();
    }

    // ---- Card 2: Event triggers (consolidated from Maintenance) ----

    private LinearLayout buildTriggersCard(String mode) {
        Context c = activity;
        LinearLayout card = ConfigCards.card(c, c.getString(R.string.clips_triggers_title));

        if (ImuHub.hasSensor(c)) {
            String curSens = Prefs.getDiaryJoltSensitivity(c);
            int curIdx = joltIndex(curSens);
            CharSequence[] labels = {
                c.getString(R.string.cfg_diary_off),
                TelemetryDiarySection.nameFigure(c.getString(R.string.cfg_diary_jolt_low)),
                TelemetryDiarySection.nameFigure(c.getString(R.string.cfg_diary_jolt_medium)),
                TelemetryDiarySection.nameFigure(c.getString(R.string.cfg_diary_jolt_high))
            };
            boolean isOff = curIdx == 0;
            TextView valBox = ConfigCards.valueBox(c, labels[curIdx], isOff);
            Runnable down = curIdx > 0 ? () -> {
                Prefs.setDiaryJoltSensitivity(c, JOLT_KEYS[curIdx - 1]);
                refresh();
            } : null;
            Runnable up = curIdx < JOLT_KEYS.length - 1 ? () -> {
                Prefs.setDiaryJoltSensitivity(c, JOLT_KEYS[curIdx + 1]);
                refresh();
            } : null;
            String joltName = c.getString(R.string.clips_trigger_impact);
            card.addView(stepWithInfo(ConfigCards.stepRow(c, joltName, valBox, down, up),
                joltName, this::showJoltInfo));

            if (isOff && "events".equals(mode)) {
                TextView warn = ConfigCards.hint(c, c.getString(R.string.clips_trigger_impact_off_warn));
                warn.setTextColor(Style.WARN);
                card.addView(warn);
            }

            // Calibration feedback from Car Diary verdicts: read here, shown in the (i) window.
            com.geely.drivemem.util.AppExecutors.runIo(() -> joltStats = JoltFeedback.readStats(c));
        }

        // The two steppers sit together; the toggles follow.
        addBufferRows(card, mode);

        String brakeName = c.getString(R.string.clips_trigger_brake);
        card.addView(withInfo(Style.toggleRow(activity, brakeName,
            Prefs.getDashcamBrakeTrigger(c), enabled -> Prefs.setDashcamBrakeTrigger(c, enabled)),
            brakeName, () -> showInfo(brakeName, c.getString(R.string.clips_trigger_brake_hint))));

        // Movement while parked is a trigger too.
        String parkName = c.getString(R.string.cfg_park_monitor_label);
        LinearLayout parkRow = Style.toggleRow(activity, parkName,
            Prefs.getParkedMonitoring(c), enabled -> {
                Prefs.setParkedMonitoring(c, enabled);
                activity.sendBroadcast(com.geely.drivemem.controls.HelperProof.attach(activity,
                    new Intent("com.geely.modehelper.PARKED_MONITORING")
                    .setClassName("com.geely.modehelper",
                        "com.geely.modehelper.ParkedMonitoringReceiver")
                    .putExtra("on", enabled ? 1 : 0)));
            });
        if ("off".equals(mode)) parkRow.setAlpha(0.55f);
        card.addView(withInfo(parkRow, parkName,
            () -> showInfo(parkName, c.getString(R.string.clips_park_awake_note))));

        String manualName = c.getString(R.string.clips_trigger_manual);
        card.addView(withInfo(Style.toggleRow(activity, manualName,
            Prefs.getDashcamManualBtn(c), enabled -> Prefs.setDashcamManualBtn(c, enabled)),
            manualName, () -> showInfo(manualName, c.getString(R.string.clips_trigger_manual_hint))));

        return card;
    }

    /** Position of `sec` in BUFFER_PRESETS_S, or 0 when it is not a preset. */
    private static int presetIndex(int sec) {
        for (int i = 0; i < BUFFER_PRESETS_S.length; i++) if (BUFFER_PRESETS_S[i] == sec) return i;
        return 0;
    }

    /** Clip window (Events mode): ±6, ±10 or ±30 s around each automatic event. */
    private void addBufferRows(LinearLayout card, String mode) {
        Context c = activity;
        if ("events".equals(mode)) {
            int bufS = Prefs.getDashcamBufferSec(c);
            final int idx = presetIndex(bufS);
            CharSequence valText = Style.valueWithUnit("± " + BUFFER_PRESETS_S[idx],
                Style.TEXT, "s", Style.UNIT_SCALE_ROW);
            TextView valBox = ConfigCards.valueBox(c, valText, false);
            Runnable down = idx > 0 ? () -> {
                DashEvents.setBufferSec(activity, BUFFER_PRESETS_S[idx - 1]);
                refresh();
            } : null;
            Runnable up = idx < BUFFER_PRESETS_S.length - 1 ? () -> {
                DashEvents.setBufferSec(activity, BUFFER_PRESETS_S[idx + 1]);
                refresh();
            } : null;
            String bufName = c.getString(R.string.clips_buffer_label);
            int bufNow = BUFFER_PRESETS_S[idx];
            card.addView(stepWithInfo(ConfigCards.stepRow(c, bufName, valBox, down, up), bufName,
                () -> showInfo(bufName, c.getString(R.string.clips_buffer_hint, bufNow))));
        }
    }

    // ---- Storage limit stepper + usage bar (part of card 1) ----

    private void addStorageRows(LinearLayout card, List<Clips.Clip> clips) {
        Context c = activity;

        // Storage limit stepper row (replaces legacy EditText + Save)
        int limitGb = Prefs.getDashcamLimitGb(c);
        int downTarget = limitNeighbour(limitGb, -1);
        int upTarget = limitNeighbour(limitGb, +1);
        TextView limitBox = ConfigCards.valueBox(c,
            Style.valueWithUnit(String.valueOf(limitGb), Style.TEXT, "GB", Style.UNIT_SCALE_ROW), false);
        limitBox.setOnClickListener(v -> showCustomLimitDialog(limitGb));
        card.addView(ConfigCards.stepRow(c, c.getString(R.string.clips_storage_limit_label), limitBox,
            downTarget > 0 ? () -> applyLimitGb(downTarget) : null,
            upTarget > 0 ? () -> applyLimitGb(upTarget) : null));

        // Storage usage bar + breakdown
        long usedBytes = Clips.usedBytes(c);
        long heldBytes = Clips.heldBytes(c);
        long freeBytes = new StatFs(Clips.dir(c).getAbsolutePath()).getAvailableBytes();
        long limitBytes = Math.max(1L, limitGb) * 1024L * 1024 * 1024;
        float pct = Math.max(0f, Math.min(1f, (float) usedBytes / (float) limitBytes));

        LinearLayout track = new LinearLayout(c);
        track.setOrientation(HORIZONTAL);
        GradientDrawable tBg = new GradientDrawable();
        tBg.setCornerRadius(Style.dp(c, 4));
        tBg.setColor(Style.CARD_HI);
        track.setBackground(tBg);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(c, 8));
        tlp.topMargin = Style.dp(c, 10);
        tlp.bottomMargin = Style.dp(c, 8);
        View fill = new View(c);
        GradientDrawable fBg = new GradientDrawable();
        fBg.setCornerRadius(Style.dp(c, 4));
        fBg.setColor(pct >= 0.9f ? Style.WARN : Style.ACCENT);
        fill.setBackground(fBg);
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0.02f, pct)));
        if (pct < 1f) {
            track.addView(new View(c), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, Math.max(0f, 1f - pct)));
        }
        card.addView(track, tlp);

        card.addView(ConfigCards.hint(c, c.getString(R.string.clips_usage,
            clips.size(), Clips.mb(usedBytes), Clips.mb(heldBytes), Clips.mb(freeBytes))));

    }

    private void applyLimitGb(int gb) {
        gb = Math.max(1, Math.min(500, gb));
        Prefs.setDashcamLimitGb(activity, gb);
        Intent i = new Intent("com.geely.modehelper.SET_MODE").setPackage("com.geely.modehelper");
        i.putExtra("dashcam_limit_gb", gb);
        activity.sendBroadcast(com.geely.drivemem.controls.HelperProof.attach(activity, i));
        refresh();
    }

    private void showCustomLimitDialog(int currentGb) {
        if (!CarState.isParked()) return;
        Context c = activity;
        Dialog dialog = new Dialog(c);
        dialog.setCanceledOnTouchOutside(true);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(VERTICAL);
        int pad = Style.dp(c, 28);
        root.setPadding(pad, pad, pad, pad);
        root.setBackground(Style.card(Style.cardFillColor(), c));
        root.addView(Style.title(c, c.getString(R.string.clips_limit_label)));

        EditText in = new EditText(c);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        in.setText(String.valueOf(currentGb));
        in.setSelectAllOnFocus(true);
        in.setTextColor(Style.TEXT);
        in.setTextSize(34f);
        in.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = Style.dp(c, 16);
        ilp.bottomMargin = Style.dp(c, 20);
        root.addView(in, ilp);

        LinearLayout foot = new LinearLayout(c);
        foot.setOrientation(HORIZONTAL);
        foot.addView(Style.cardButton(c, c.getString(R.string.cfg_diary_cancel), false, dialog::dismiss));
        foot.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        foot.addView(Style.cardButton(c, c.getString(android.R.string.ok), true, () -> {
            int gb = -1;
            try { gb = Integer.parseInt(in.getText().toString().trim()); } catch (NumberFormatException ignored) {}
            dialog.dismiss();
            if (gb >= 1) {
                applyLimitGb(gb);
                com.geely.drivemem.util.BigToast.makeText(activity, activity.getString(R.string.cfg_saved), Toast.LENGTH_SHORT).show();
            }
        }));
        root.addView(foot);

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setLayout(Style.dp(c, 520), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
        in.requestFocus();
    }

    // ---- Right Column: Filter chips + Labeled Clips ----

    private void addClipList(LinearLayout rightCol, List<Clips.Clip> clips) {
        Context c = activity;
        LinearLayout headRow = new LinearLayout(c);
        headRow.setOrientation(HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView listHeader = Style.header(c, c.getString(R.string.clips_list_header));
        headRow.addView(listHeader, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView eventsBtn = Style.cardButton(activity, c.getString(R.string.sensor_events_btn), false,
            () -> SensorEventsDialog.show(activity, null, this::refresh));
        LinearLayout.LayoutParams evLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        evLp.setMarginEnd(Style.dp(c, 10));
        headRow.addView(eventsBtn, evLp);
        headRow.addView(heldUsbButton(clips));
        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hrLp.bottomMargin = Style.dp(c, 6);
        rightCol.addView(headRow, hrLp);

        int nAll = clips.size(), nEvents = 0, nParked = 0, nHeld = 0, nDiary = 0;
        for (Clips.Clip x : clips) {
            if (x.type == Clips.ClipType.DIARY) nDiary++;
            if (x.isEvent()) nEvents++;
            if (x.type == Clips.ClipType.PARKED) nParked++;
            if (x.held) nHeld++;
        }

        LinearLayout filterRow = new LinearLayout(c);
        filterRow.setOrientation(HORIZONTAL);
        filterRow.addView(filterChip(c.getString(R.string.clips_filter_all, nAll), FILTER_ALL));
        filterRow.addView(filterChip(c.getString(R.string.clips_filter_events, nEvents), FILTER_EVENTS));
        filterRow.addView(filterChip(c.getString(R.string.clips_filter_parked, nParked), FILTER_PARKED));
        filterRow.addView(filterChip(c.getString(R.string.clips_filter_held, nHeld), FILTER_HELD));
        // Only when there is one: a trim with no motion sensor has no diary clips.
        if (nDiary > 0) filterRow.addView(filterChip(c.getString(R.string.clips_filter_diary, nDiary), FILTER_DIARY));
        else if (activeFilter == FILTER_DIARY) activeFilter = FILTER_ALL;
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.bottomMargin = Style.dp(c, 8);
        rightCol.addView(filterRow, flp);

        List<Clips.Clip> filtered = new ArrayList<>();
        for (Clips.Clip x : clips) {
            if (activeFilter == FILTER_EVENTS && !x.isEvent()) continue;
            if (activeFilter == FILTER_PARKED && x.type != Clips.ClipType.PARKED) continue;
            if (activeFilter == FILTER_HELD && !x.held) continue;
            if (activeFilter == FILTER_DIARY && x.type != Clips.ClipType.DIARY) continue;
            filtered.add(x);
        }
        if (filtered.isEmpty()) {
            rightCol.addView(Style.label(c, c.getString(R.string.clips_none)));
            return;
        }
        for (Clips.Clip x : filtered) rightCol.addView(clipRow(activity, x));
    }

    /** "Copy held clips to USB": an action on the list, so it sits in the list header. */
    private View heldUsbButton(List<Clips.Clip> clips) {
        Context c = activity;
        int heldCount = 0;
        for (Clips.Clip x : clips) if (x.held && x.playable()) heldCount++;
        String usbLabel = heldCount > 0
            ? c.getString(R.string.clips_usb_held_count, heldCount)
            : c.getString(R.string.clips_usb_held);
        TextView heldUsb = Style.cardButton(activity, usbLabel, false, () -> {
            List<Clips.Clip> held = new ArrayList<>();
            for (Clips.Clip x : Clips.list(activity)) if (x.held && x.playable()) held.add(x);
            if (held.isEmpty()) {
                com.geely.drivemem.util.BigToast.makeText(activity, activity.getString(R.string.clips_usb_no_held), Toast.LENGTH_LONG).show();
                return;
            }
            exportToUsb(activity, held);
        });
        return heldUsb;
    }

    private View filterChip(String text, int filterId) {
        Context c = activity;
        boolean sel = activeFilter == filterId;
        TextView b = new TextView(c);
        b.setText(text);
        b.setTextSize(15f);
        b.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
        int fill = sel ? Style.ACCENT : Style.CARD;
        b.setTextColor(sel ? Style.onFill(Style.ACCENT) : Style.TEXT_DIM);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Style.dp(c, 22));
        bg.setColor(fill);
        if (!sel) bg.setStroke(Style.dp(c, 1), Style.tileStrokeColor());
        b.setBackground(bg);
        b.setPadding(Style.dp(c, 14), Style.dp(c, 10), Style.dp(c, 14), Style.dp(c, 10));
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(v -> {
            activeFilter = filterId;
            refresh();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Style.dp(c, 8));
        b.setLayoutParams(lp);
        return b;
    }

    private View modePillRow(String[] labels, String[] keys, String current, java.util.function.Consumer<String> onPick) {
        Context c = activity;
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Style.dp(c, 16));
        bg.setColor(Style.CARD_HI);
        bg.setStroke(Style.dp(c, 1), Style.tileStrokeColor());
        row.setBackground(bg);
        int p = Style.dp(c, 4);
        row.setPadding(p, p, p, p);
        for (int i = 0; i < keys.length; i++) {
            final String key = keys[i];
            boolean sel = key.equals(current);
            TextView pill = new TextView(c);
            pill.setText(labels[i]);
            pill.setTextSize(18f);
            pill.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            pill.setGravity(Gravity.CENTER);
            pill.setSingleLine(true);
            GradientDrawable pBg = new GradientDrawable();
            pBg.setCornerRadius(Style.dp(c, 13));
            pBg.setColor(sel ? Style.ACCENT : 0x00000000);
            pill.setBackground(pBg);
            pill.setTextColor(sel ? Style.onFill(Style.ACCENT) : Style.TEXT_DIM);
            pill.setOnClickListener(v -> { if (!sel) onPick.accept(key); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Style.dp(c, 52), 1f);
            if (i > 0) lp.setMarginStart(Style.dp(c, 4));
            row.addView(pill, lp);
        }
        return row;
    }

    /** Formats a localized badge label for any clip class + impact direction. */
    public static String clipTypeLabel(Context c, Clips.Clip clip) {
        switch (clip.type) {
            case EMERGENCY_BRAKE: return c.getString(R.string.clips_badge_brake);
            case CRASH:           return c.getString(R.string.clips_badge_crash);
            case MANUAL:          return c.getString(R.string.clips_badge_manual);
            case PARKED:          return c.getString(R.string.clips_badge_parked);
            case VALET:           return c.getString(R.string.clips_badge_valet);
            case DIARY:           return c.getString(R.string.clips_badge_diary);
            case IMPACT:
                if (clip.direction == Clips.Direction.BUMP) return c.getString(R.string.clips_badge_bump);
                String dir = directionLabel(c, clip.direction);
                return dir != null ? c.getString(R.string.clips_badge_impact_dir, dir)
                                   : c.getString(R.string.clips_badge_impact);
            default:              return c.getString(R.string.clips_badge_drive);
        }
    }

    public static String directionLabel(Context c, Clips.Direction d) {
        if (d == null) return null;
        switch (d) {
            case FRONT: return c.getString(R.string.clips_dir_front);
            case REAR:  return c.getString(R.string.clips_dir_rear);
            case LEFT:  return c.getString(R.string.clips_dir_left);
            case RIGHT: return c.getString(R.string.clips_dir_right);
            case BUMP:  return c.getString(R.string.clips_dir_bump);
            default:    return null;
        }
    }

    public static String directionLabel(Context c, String dir) {
        if (dir == null) return null;
        switch (dir) {
            case "front": return c.getString(R.string.clips_dir_front);
            case "rear":  return c.getString(R.string.clips_dir_rear);
            case "left":  return c.getString(R.string.clips_dir_left);
            case "right": return c.getString(R.string.clips_dir_right);
            case "bump":  return c.getString(R.string.clips_dir_bump);
            default:      return null;
        }
    }

    private View badgePill(Context c, String text, int fg, int bgFill) {
        TextView b = new TextView(c);
        b.setText(text);
        b.setTextSize(13f);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(fg);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(Style.dp(c, 12));
        gd.setColor(bgFill);
        b.setBackground(gd);
        b.setPadding(Style.dp(c, 10), Style.dp(c, 3), Style.dp(c, 10), Style.dp(c, 3));
        b.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(Style.dp(c, 6));
        b.setLayoutParams(lp);
        return b;
    }

    private View clipTypeBadge(Context c, Clips.Clip clip) {
        String label = clipTypeLabel(c, clip);
        int fg, bg;
        switch (clip.type) {
            case EMERGENCY_BRAKE:
            case CRASH:
                fg = 0xFFFF6B6B;
                bg = 0x33FF4444;
                break;
            case IMPACT:
                fg = Style.WARN;
                bg = (Style.WARN & 0x00FFFFFF) | 0x30000000;
                break;
            case MANUAL:
                fg = Style.ACCENT;
                bg = (Style.ACCENT & 0x00FFFFFF) | 0x30000000;
                break;
            case PARKED:
                fg = 0xFF64B5F6;
                bg = 0x2664B5F6;
                break;
            case VALET:
                fg = 0xFFCE93D8;
                bg = 0x26CE93D8;
                break;
            default:
                fg = Style.TEXT_DIM;
                bg = Style.CARD_HI;
                break;
        }
        return badgePill(c, label, fg, bg);
    }

    static void exportToUsb(Activity activity, List<Clips.Clip> clips) {
        long bytes = 0;
        for (Clips.Clip c : clips) bytes += c.bytes;
        com.geely.drivemem.util.BigToast.makeText(activity, activity.getString(R.string.clips_usb_copying, clips.size(), Clips.mb(bytes)),
            Toast.LENGTH_LONG).show();
        ClipExport.toUsb(activity, clips, (r, n) -> activity.runOnUiThread(() -> {
            String text;
            switch (r) {
                case OK:       text = activity.getString(R.string.clips_usb_done, n); break;
                case NO_DRIVE: text = activity.getString(R.string.clips_usb_no_drive); break;
                case NO_SPACE: text = activity.getString(R.string.clips_usb_no_space); break;
                default:       text = activity.getString(R.string.clips_usb_failed); break;
            }
            com.geely.drivemem.util.BigToast.makeText(activity, text, Toast.LENGTH_LONG).show();
        }));
    }

    /** Drops the pending mode re-check. The Activity calls this when replacing
     * this section and in its own teardown. */
    public void cancelPending() {
        removeCallbacks(modeRecheck);
    }

    @Override protected void onDetachedFromWindow() {
        cancelPending();
        super.onDetachedFromWindow();
    }

    private void refresh() {
        onRefresh.run();
    }

    private static int joltIndex(String key) {
        for (int i = 0; i < JOLT_KEYS.length; i++) if (JOLT_KEYS[i].equals(key)) return i;
        return 2; // medium
    }

    static int limitNeighbour(int curGb, int dir) {
        for (int i = 0; i < LIMIT_PRESETS_GB.length; i++) {
            if (LIMIT_PRESETS_GB[i] == curGb) {
                int n = i + dir;
                return (n >= 0 && n < LIMIT_PRESETS_GB.length) ? LIMIT_PRESETS_GB[n] : -1;
            }
        }
        if (dir > 0) {
            for (int v : LIMIT_PRESETS_GB) if (v > curGb) return v;
        } else {
            for (int i = LIMIT_PRESETS_GB.length - 1; i >= 0; i--) if (LIMIT_PRESETS_GB[i] < curGb) return LIMIT_PRESETS_GB[i];
        }
        return -1;
    }

    private View clipRow(Activity activity, final Clips.Clip c) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(c.held ? Style.outlinedCard(Style.ACCENT, activity)
                                  : Style.card(Style.CARD, activity));
        int p = Style.dp(activity, 14);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Style.dp(activity, 10);
        card.setLayoutParams(lp);

        if (c.thumb.exists()) {
            ImageView shot = new ImageView(activity);
            shot.setImageBitmap(android.graphics.BitmapFactory.decodeFile(c.thumb.getAbsolutePath()));
            shot.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams ip =
                new LinearLayout.LayoutParams(Style.dp(activity, 136), Style.dp(activity, 58));
            ip.setMarginEnd(Style.dp(activity, 14));
            shot.setLayoutParams(ip);
            card.addView(shot);
        }

        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean pendingHold = c.kind == Clips.Kind.RECORDING && Clips.isPending(activity, c);
        String star = (c.held || pendingHold) ? "  ★" : "";
        TextView title = Style.header(activity, c.title() + star);
        title.setPadding(0, 0, 0, Style.dp(activity, 4));
        text.addView(title);

        // Distinct color-coded label pills row
        LinearLayout badgeRow = new LinearLayout(activity);
        badgeRow.setOrientation(HORIZONTAL);
        badgeRow.setGravity(Gravity.CENTER_VERTICAL);
        badgeRow.addView(clipTypeBadge(activity, c));
        if (c.kind == Clips.Kind.RECORDING) {
            badgeRow.addView(badgePill(activity, "● " + activity.getString(R.string.clips_recording),
                0xFFFF6B6B, 0x33FF4444));
        } else if (c.kind == Clips.Kind.ORPHAN) {
            badgeRow.addView(badgePill(activity, "⚠ " + activity.getString(R.string.clips_orphan),
                Style.WARN, (Style.WARN & 0x00FFFFFF) | 0x30000000));
        }
        text.addView(badgeRow);

        TextView sub = Style.label(activity, c.subtitle());
        sub.setPadding(0, Style.dp(activity, 4), 0, 0);
        text.addView(sub);
        card.addView(text);

        // A Car Diary clip is kept and deleted with its diary entry: no
        // Hold and no Delete here.
        final boolean diary = c.type == Clips.ClipType.DIARY;
        if (c.playable()) {
            card.addView(Style.cardButton(activity, activity.getString(R.string.clips_play), false,
                () -> activity.startActivity(new Intent(activity, ClipPlayerActivity.class)
                        .putExtra(ClipPlayerActivity.EXTRA_PATH, c.mp4.getAbsolutePath()))));
            if (!diary) card.addView(Style.cardButton(activity,
                activity.getString(c.held ? R.string.clips_release : R.string.clips_hold), c.held,
                () -> { Clips.hold(activity, c, !c.held); refresh(); }));
            card.addView(Style.cardButton(activity, activity.getString(R.string.clips_usb), false,
                () -> exportToUsb(activity, java.util.Collections.singletonList(c))));
        } else if (c.kind == Clips.Kind.RECORDING) {
            final boolean pending = pendingHold;
            card.addView(Style.cardButton(activity,
                activity.getString(pending ? R.string.clips_release : R.string.clips_hold), pending,
                () -> {
                    if (pending) Clips.clearPending(activity, c); else Clips.markPending(activity, c);
                    refresh();
                }));
        } else if (c.kind == Clips.Kind.ORPHAN) {
            card.addView(Style.cardButton(activity, activity.getString(R.string.clips_recover), false, () -> {
                com.geely.drivemem.util.BigToast.makeText(activity, activity.getString(R.string.clips_recovering), Toast.LENGTH_SHORT).show();
                ClipRecovery.recover(activity, c.mp4, (ok, message) -> {
                    com.geely.drivemem.util.BigToast.makeText(activity, ok
                        ? activity.getString(R.string.clips_recover_ok)
                        : activity.getString(R.string.clips_recover_failed, message), Toast.LENGTH_LONG).show();
                    refresh();
                });
            }));
        }
        if (c.kind != Clips.Kind.RECORDING && !diary) {
            card.addView(Style.cardButton(activity, activity.getString(R.string.clips_delete), false, () ->
                new AlertDialog.Builder(activity)
                    .setTitle(activity.getString(R.string.clips_delete_q, c.title()))
                    .setMessage(c.subtitle())
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.clips_delete,
                        (d, w) -> { Clips.delete(c); refresh(); })
                    .show()));
        }
        return card;
    }
}
