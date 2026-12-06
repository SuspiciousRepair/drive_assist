package com.geely.drivemem.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.geely.drivemem.R;
import com.geely.drivemem.sensors.EventLearner;
import com.geely.drivemem.sensors.ImuFilter;
import com.geely.drivemem.sensors.SensorEvent;
import com.geely.drivemem.sensors.SensorEventStore;
import com.geely.drivemem.state.CarDiary;
import com.geely.drivemem.util.BigToast;
import com.geely.drivemem.util.Clips;
import com.geely.drivemem.util.DiaryClipTrimmer;
import com.geely.drivemem.util.Style;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Scrollable Sensor & Dashcam Events inbox modal (1920x1080 @ 1.0 density).
 *
 * Replaces the rigid single-item binary Log/Dismiss pending-jolt banner with a
 * calm, reviewable list where the driver can:
 * - Inspect tentative non-definitive classifications, telemetry, and 3-second
 *   16 Hz IMU waveforms.
 * - Correct or confirm what each event really was in 1 tap (feeding the
 *   on-device pattern learner immediately).
 * - Import any event into Car Diary (prefilled with telemetry + optional 5 s
 *   trimmed dashcam clip) or play its matching dashcam clip directly. */
public final class SensorEventsDialog {
    private SensorEventsDialog() {}

    private static final int TOUCH_DP = 60;
    private static final int CHIP_H_DP = 52;
    private static final int FILTER_ALL = 0;
    private static final int FILTER_UNREVIEWED = 1;
    private static final int FILTER_LABELED = 2;
    private static final int FILTER_DIARY = 3;

    public static Dialog show(Context c, List<CarDiary.DueStatus> dueList, Runnable onChanged) {
        return new Controller(c, dueList, onChanged).show();
    }

    /** Localized, non-definitive label for a tentative prediction. */
    public static String predictedLabelText(Context c, SensorEvent.PredictedLabel label) {
        if (label == null) {
            return c.getString(R.string.sensor_pred_sudden_jolt);
        }
        switch (label) {
            case POSSIBLE_IMPACT:
                return c.getString(R.string.sensor_pred_possible_impact);
            case SHARP_BUMP:
                return c.getString(R.string.sensor_pred_sharp_bump);
            case SPEED_BUMP:
                return c.getString(R.string.sensor_pred_speed_bump);
            case CURB_SCRAPE:
                return c.getString(R.string.sensor_pred_curb_scrape);
            case HARD_BRAKE:
                return c.getString(R.string.sensor_pred_hard_brake);
            case EMERGENCY_BRAKE:
                return c.getString(R.string.sensor_pred_emergency_brake);
            case NORMAL_DRIVING:
                return c.getString(R.string.sensor_pred_normal_driving);
            case SUDDEN_JOLT:
            default:
                return c.getString(R.string.sensor_pred_sudden_jolt);
        }
    }

    /** Localized 1-tap ground-truth label text. */
    public static String userLabelText(Context c, SensorEvent.UserLabel label) {
        if (label == null) {
            return "";
        }
        switch (label) {
            case HARD_BRAKE:
                return c.getString(R.string.sensor_lbl_hard_brake);
            case POTHOLE_BUMP:
                return c.getString(R.string.sensor_lbl_pothole_bump);
            case SPEED_BUMP:
                return c.getString(R.string.sensor_lbl_speed_bump);
            case CURB_SCRAPE:
                return c.getString(R.string.sensor_lbl_curb_scrape);
            case REAL_IMPACT:
                return c.getString(R.string.sensor_lbl_real_impact);
            case NORMAL_DRIVING:
            default:
                return c.getString(R.string.sensor_lbl_normal_driving);
        }
    }

    /** Localized effective label for display on banners, lists, and prefilled notes. */
    public static String effectiveLabelText(Context c, SensorEvent ev) {
        if (ev == null) {
            return c.getString(R.string.sensor_pred_sudden_jolt);
        }
        if (ev.userLabel != null) {
            return userLabelText(c, ev.userLabel);
        }
        return predictedLabelText(c, ev.predictedLabel);
    }

    private static final class Controller {
        private final Context c;
        private final List<CarDiary.DueStatus> dueList;
        private final Runnable onChanged;
        private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

        private Dialog dialog;
        private Dialog childDialog;
        private TextView learnerBadge;
        private LinearLayout filterHost;
        private LinearLayout listHost;
        private int activeFilter = FILTER_ALL;
        private long expandedEventId = -1L;
        private int loadGen;
        private List<SensorEvent> allEvents = Collections.emptyList();
        private Map<Long, File> clipFiles = Collections.emptyMap();

        Controller(Context c, List<CarDiary.DueStatus> dueList, Runnable onChanged) {
            this.c = c;
            this.dueList = dueList;
            this.onChanged = onChanged;
        }

        Dialog show() {
            LinearLayout sheet = new LinearLayout(c);
            sheet.setOrientation(LinearLayout.VERTICAL);
            sheet.setBackground(roundedRect(Style.CARD, Style.tileStrokeColor(), 1, 28));
            int pad = Style.dp(c, 24);
            sheet.setPadding(pad, pad, pad, pad);

            // Header: Title + Learner status pill + Close button
            LinearLayout head = new LinearLayout(c);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView title = new TextView(c);
            title.setText(c.getString(R.string.sensor_events_title));
            title.setTextColor(Style.TEXT);
            title.setTextSize(26f);
            title.setTypeface(null, Typeface.BOLD);
            title.setSingleLine(true);
            head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            learnerBadge = new TextView(c);
            learnerBadge.setTextSize(16f);
            learnerBadge.setTypeface(null, Typeface.BOLD);
            learnerBadge.setSingleLine(true);
            learnerBadge.setPadding(Style.dp(c, 16), Style.dp(c, 10), Style.dp(c, 16), Style.dp(c, 10));
            LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lbLp.rightMargin = Style.dp(c, 16);
            head.addView(learnerBadge, lbLp);

            LinearLayout closeBtn = new LinearLayout(c);
            closeBtn.setGravity(Gravity.CENTER);
            closeBtn.setBackground(roundedRect(Color.TRANSPARENT, withAlpha(Style.TEXT, 0.16f), 1, 99));
            ImageView closeIco = new ImageView(c);
            closeIco.setImageResource(R.drawable.ic_close);
            closeIco.setColorFilter(Style.TEXT, PorterDuff.Mode.SRC_IN);
            closeBtn.addView(closeIco, new LinearLayout.LayoutParams(Style.dp(c, 24), Style.dp(c, 24)));
            closeBtn.setOnClickListener(v -> {
                if (dialog != null) {
                    dialog.dismiss();
                }
            });
            head.addView(closeBtn, new LinearLayout.LayoutParams(
                Style.dp(c, TOUCH_DP), Style.dp(c, TOUCH_DP)));
            sheet.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // Filter bar
            filterHost = new LinearLayout(c);
            filterHost.setOrientation(LinearLayout.HORIZONTAL);
            filterHost.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            fLp.topMargin = Style.dp(c, 16);
            fLp.bottomMargin = Style.dp(c, 14);
            sheet.addView(filterHost, fLp);

            // Scrollable events list
            ScrollView scroll = new ScrollView(c);
            scroll.setVerticalScrollBarEnabled(true);
            listHost = new LinearLayout(c);
            listHost.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(listHost, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            dialog = new Dialog(c);
            dialog.setCanceledOnTouchOutside(true);
            dialog.setContentView(sheet);
            dialog.setOnDismissListener(d -> {
                loadGen++;
                dismissChildDialog();
            });
            Window win = dialog.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                DisplayMetrics dm = c.getResources().getDisplayMetrics();
                int w = Math.min(Style.dp(c, 1520), (int) (dm.widthPixels * 0.92f));
                int h = Math.min(Style.dp(c, 860), (int) (dm.heightPixels * 0.86f));
                win.setLayout(w, h);
            }
            dialog.show();
            reload();
            return dialog;
        }

        private void dismissChildDialog() {
            if (childDialog != null) {
                try {
                    childDialog.dismiss();
                } catch (Throwable ignored) {
                    // Best-effort dismiss
                }
                childDialog = null;
            }
        }

        private void reload() {
            final int gen = ++loadGen;
            final Context app = c.getApplicationContext();
            CarDiary.runAsync(() -> {
                List<SensorEvent> events = SensorEventStore.readRecent(app, 120);
                List<Clips.Clip> clips = Clips.list(app);
                Map<Long, File> resolvedClips = new HashMap<>();
                for (SensorEvent ev : events) {
                    File f = resolveEventClip(app, ev, clips);
                    if (f != null) {
                        resolvedClips.put(ev.id, f);
                    }
                }
                EventLearner learner = SensorEventStore.learner();
                main.post(() -> {
                    if (gen != loadGen || dialog == null || !dialog.isShowing()) {
                        return;
                    }
                    allEvents = events;
                    clipFiles = resolvedClips;
                    if (expandedEventId < 0L && !events.isEmpty() && events.get(0).waveform != null) {
                        expandedEventId = events.get(0).id;
                    }
                    renderLearnerBadge(learner);
                    renderFilters();
                    renderList();
                });
            });
        }

        private static File resolveEventClip(Context app, SensorEvent ev, List<Clips.Clip> clips) {
            if (ev.clipName != null) {
                File diaryClip = DiaryClipTrimmer.resolveClip(app, ev.clipName);
                if (diaryClip != null && diaryClip.exists()) {
                    return diaryClip;
                }
            }
            if (clips == null || clips.isEmpty()) {
                return null;
            }
            for (Clips.Clip clip : clips) {
                if (!clip.playable() || clip.mp4 == null || !clip.mp4.exists()) {
                    continue;
                }
                long durMs = clip.seconds > 5 ? clip.seconds * 1000L : 5 * 60_000L;
                if (ev.tsMs >= clip.whenMs - 3_000L && ev.tsMs <= clip.whenMs + durMs + 3_000L) {
                    return clip.mp4;
                }
            }
            return null;
        }

        private void renderLearnerBadge(EventLearner learner) {
            int n = learner != null ? learner.sampleCount() : 0;
            boolean active = learner != null && learner.isActive();
            if (active) {
                learnerBadge.setText(c.getString(R.string.sensor_learner_active, n));
                learnerBadge.setTextColor(Style.GOOD);
                learnerBadge.setBackground(roundedRect(withAlpha(Style.GOOD, 0.16f), Style.GOOD, 1, 99));
            } else {
                learnerBadge.setText(c.getString(R.string.sensor_learner_warming,
                    n, EventLearner.MIN_SAMPLES_TO_ACTIVATE));
                learnerBadge.setTextColor(Style.TEXT_DIM);
                learnerBadge.setBackground(roundedRect(wellFill(), Style.tileStrokeColor(), 1, 99));
            }
        }

        private void renderFilters() {
            filterHost.removeAllViews();
            int nAll = allEvents.size();
            int nUnrev = 0;
            int nLabeled = 0;
            int nDiary = 0;
            for (SensorEvent ev : allEvents) {
                if (ev.needsAttention()) {
                    nUnrev++;
                }
                if (ev.isLabeled()) {
                    nLabeled++;
                }
                if (ev.isInDiary()) {
                    nDiary++;
                }
            }
            filterHost.addView(filterChip(c.getString(R.string.sensor_filter_all, nAll), FILTER_ALL));
            filterHost.addView(filterChip(c.getString(R.string.sensor_filter_review, nUnrev), FILTER_UNREVIEWED));
            filterHost.addView(filterChip(c.getString(R.string.sensor_filter_labeled, nLabeled), FILTER_LABELED));
            filterHost.addView(filterChip(c.getString(R.string.sensor_filter_diary, nDiary), FILTER_DIARY));
        }

        private View filterChip(String text, int id) {
            boolean sel = activeFilter == id;
            TextView tv = new TextView(c);
            tv.setText(text);
            tv.setTextSize(18f);
            tv.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            tv.setTextColor(sel ? Style.onFill(Style.ACCENT) : Style.TEXT_DIM);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setPadding(Style.dp(c, 20), 0, Style.dp(c, 20), 0);
            tv.setBackground(sel
                ? roundedRect(Style.ACCENT, 0, 0, 99)
                : roundedRect(wellFill(), Style.tileStrokeColor(), 1, 99));
            tv.setOnClickListener(v -> {
                if (activeFilter != id) {
                    activeFilter = id;
                    renderFilters();
                    renderList();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Style.dp(c, CHIP_H_DP));
            lp.rightMargin = Style.dp(c, 10);
            tv.setLayoutParams(lp);
            return tv;
        }

        private void renderList() {
            listHost.removeAllViews();
            List<SensorEvent> shown = new ArrayList<>();
            for (SensorEvent ev : allEvents) {
                if (activeFilter == FILTER_UNREVIEWED && !ev.needsAttention()) {
                    continue;
                }
                if (activeFilter == FILTER_LABELED && !ev.isLabeled()) {
                    continue;
                }
                if (activeFilter == FILTER_DIARY && !ev.isInDiary()) {
                    continue;
                }
                shown.add(ev);
            }
            if (shown.isEmpty()) {
                TextView empty = new TextView(c);
                empty.setText(c.getString(R.string.sensor_events_empty));
                empty.setTextColor(Style.TEXT_DIM);
                empty.setTextSize(20f);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(Style.dp(c, 24), Style.dp(c, 80), Style.dp(c, 24), Style.dp(c, 80));
                listHost.addView(empty);
                return;
            }
            SimpleDateFormat fmt = new SimpleDateFormat("d MMM · HH:mm", Locale.getDefault());
            for (int i = 0; i < shown.size(); i++) {
                View card = buildEventCard(shown.get(i), fmt);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    lp.topMargin = Style.dp(c, Style.CARD_GAP_DP);
                }
                listHost.addView(card, lp);
            }
        }

        private View buildEventCard(SensorEvent ev, SimpleDateFormat fmt) {
            boolean expanded = ev.id == expandedEventId;
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            int stroke = ev.needsAttention() ? Style.WARN : Style.tileStrokeColor();
            int strokeDp = ev.needsAttention() ? 2 : 1;
            card.setBackground(roundedRect(Style.CARD_HI, stroke, strokeDp, 18));
            int px = Style.dp(c, 20);
            int py = Style.dp(c, 16);
            card.setPadding(px, py, px, py);

            // Row 1: Classification pill + direction/source + timestamp + G & speed figures
            LinearLayout top = new LinearLayout(c);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            int badgeColor = labelColor(ev.effectiveLabel());
            String lblText = (ev.isLabeled() ? "✓ " : "") + effectiveLabelText(c, ev);
            top.addView(badgePill(lblText, badgeColor));

            String dirLbl = TelemetryClipsSection.directionLabel(c, ev.direction);
            if (dirLbl != null && !"bump".equals(ev.direction)) {
                top.addView(badgePill(dirLbl, Style.TEXT_DIM));
            }
            if (SensorEvent.SOURCE_ESC_BRAKE.equals(ev.source)) {
                top.addView(badgePill("ESC", Style.DANGER));
            } else if (ev.features.brakePedal != null && ev.features.brakePedal == 1) {
                top.addView(badgePill(c.getString(R.string.sensor_tag_brake), Style.ACCENT));
            } else if (ev.features.driveKw != null && ev.features.driveKw <= -15f) {
                top.addView(badgePill(c.getString(R.string.sensor_tag_regen), Style.PURPLE));
            }

            TextView when = new TextView(c);
            when.setText(fmt.format(new Date(ev.tsMs)));
            when.setTextColor(Style.TEXT_DIM);
            when.setTextSize(18f);
            when.setSingleLine(true);
            when.setPadding(Style.dp(c, 8), 0, Style.dp(c, 12), 0);
            top.addView(when, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            SpannableStringBuilder metrics = new SpannableStringBuilder();
            if (ev.maxG() > 0.05f) {
                metrics.append(Style.valueWithUnit(
                    String.format(Locale.getDefault(), "%.2f", ev.maxG()),
                    Style.TEXT, "g", Style.UNIT_SCALE_ROW));
            }
            if (ev.features.speedKmh != null) {
                if (metrics.length() > 0) {
                    metrics.append("  ·  ");
                }
                metrics.append(Style.valueWithUnit(
                    String.format(Locale.getDefault(), "%.0f", ev.features.speedKmh),
                    Style.TEXT, "km/h", Style.UNIT_SCALE_ROW));
            }
            TextView metricsTv = new TextView(c);
            metricsTv.setText(metrics);
            metricsTv.setTextSize(20f);
            metricsTv.setTypeface(null, Typeface.BOLD);
            metricsTv.setSingleLine(true);
            top.addView(metricsTv);
            card.addView(top);

            // Row 2: Concise physics telemetry detail line (tap to toggle waveform)
            TextView detail = new TextView(c);
            detail.setText(buildPhysicsLine(ev));
            detail.setTextColor(Style.TEXT_DIM);
            detail.setTextSize(17f);
            detail.setSingleLine(true);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = Style.dp(c, 6);
            card.addView(detail, dlp);

            View.OnClickListener toggleExpand = v -> {
                if (ev.waveform != null && !ev.waveform.isEmpty()) {
                    expandedEventId = (expandedEventId == ev.id) ? -1L : ev.id;
                    renderList();
                }
            };
            top.setOnClickListener(toggleExpand);
            detail.setOnClickListener(toggleExpand);

            // Optional 3-second 16 Hz IMU waveform mini-graph
            if (expanded && ev.waveform != null && !ev.waveform.isEmpty()) {
                float[][] pts = ImuFilter.parseWaveform(ev.waveform);
                if (pts.length >= 2) {
                    WaveformSparkView spark = new WaveformSparkView(c, pts);
                    LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(c, 74));
                    wlp.topMargin = Style.dp(c, 10);
                    card.addView(spark, wlp);
                }
            }

            // Row 3: 1-tap ground-truth label chips (2 rows x 3 cols for clean 1920x1080 targets)
            TextView prompt = new TextView(c);
            prompt.setText(c.getString(R.string.sensor_events_what_was_it));
            prompt.setTextColor(Style.TEXT_DIM);
            prompt.setTextSize(16f);
            prompt.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.topMargin = Style.dp(c, 12);
            card.addView(prompt, plp);

            SensorEvent.UserLabel[] labels = SensorEvent.UserLabel.values();
            LinearLayout chipGrid = new LinearLayout(c);
            chipGrid.setOrientation(LinearLayout.VERTICAL);
            int gap = Style.dp(c, 8);
            for (int r = 0; r < labels.length; r += 3) {
                LinearLayout row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int col = 0; col < 3; col++) {
                    if (col > 0) {
                        row.addView(new View(c), new LinearLayout.LayoutParams(gap, 1));
                    }
                    int idx = r + col;
                    if (idx < labels.length) {
                        row.addView(labelChip(ev, labels[idx]),
                            new LinearLayout.LayoutParams(0, Style.dp(c, CHIP_H_DP), 1f));
                    } else {
                        row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
                    }
                }
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = Style.dp(c, 8);
                chipGrid.addView(row, rlp);
            }
            card.addView(chipGrid);

            // Row 4: Actions (Import to Diary / Play clip / Map / Delete)
            LinearLayout actions = new LinearLayout(c);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.topMargin = Style.dp(c, 14);

            if (ev.isInDiary()) {
                actions.addView(badgePill("✓ " + c.getString(R.string.sensor_btn_in_diary), Style.GOOD));
            } else {
                TextView importBtn = Style.cardButton(c, c.getString(R.string.sensor_btn_import_diary), true, () -> {
                    dismissChildDialog();
                    childDialog = DiaryEntryDialog.showForSensorEvent(c, ev, dueList, () -> {
                        reload();
                        if (onChanged != null) {
                            onChanged.run();
                        }
                    });
                });
                actions.addView(importBtn);
            }

            File clip = clipFiles.get(ev.id);
            if (clip != null && clip.exists()) {
                TextView playBtn = Style.cardButton(c, c.getString(R.string.sensor_btn_play_clip), false, () ->
                    c.startActivity(new Intent(c, ClipPlayerActivity.class)
                        .putExtra(ClipPlayerActivity.EXTRA_PATH, clip.getAbsolutePath())));
                LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pl.leftMargin = Style.dp(c, 10);
                actions.addView(playBtn, pl);
            }

            if (ev.lat != null && ev.lon != null) {
                TextView mapBtn = Style.cardButton(c, c.getString(R.string.diary_btn_map), false,
                    () -> showMapDialog(ev));
                LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ml.leftMargin = Style.dp(c, 10);
                actions.addView(mapBtn, ml);
            }

            if (!ev.reviewed && !ev.isLabeled() && !ev.isInDiary()) {
                TextView ackBtn = Style.cardButton(c, c.getString(R.string.sensor_btn_mark_ok), false, () ->
                    SensorEventStore.markReviewed(c, ev.id, () -> main.post(() -> {
                        reload();
                        if (onChanged != null) {
                            onChanged.run();
                        }
                    })));
                LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                okLp.leftMargin = Style.dp(c, 10);
                actions.addView(ackBtn, okLp);
            }

            ImageView delBtn = new ImageView(c);
            delBtn.setImageResource(R.drawable.ic_delete_outline);
            delBtn.setColorFilter(Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
            delBtn.setBackground(Style.card(Style.CARD, c, 14));
            int dp = Style.dp(c, 16);
            delBtn.setPadding(dp, dp, dp, dp);
            delBtn.setContentDescription(c.getString(R.string.diary_btn_delete));
            LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(
                Style.dp(c, TOUCH_DP), Style.dp(c, TOUCH_DP));
            delLp.leftMargin = Style.dp(c, 10);
            delBtn.setOnClickListener(v -> SensorEventStore.delete(c, ev.id, () -> main.post(() -> {
                reload();
                if (onChanged != null) {
                    onChanged.run();
                }
            })));
            actions.addView(delBtn, delLp);

            card.addView(actions, alp);
            return card;
        }

        private View labelChip(SensorEvent ev, SensorEvent.UserLabel label) {
            boolean selected = ev.userLabel == label;
            TextView tv = new TextView(c);
            tv.setText(userLabelText(c, label));
            tv.setTextSize(17f);
            tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            tv.setTextColor(selected ? Style.onFill(Style.ACCENT) : Style.TEXT);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(Style.dp(c, 12), 0, Style.dp(c, 12), 0);
            tv.setBackground(selected
                ? roundedRect(Style.ACCENT, 0, 0, 14)
                : roundedRect(wellFill(), Style.tileStrokeColor(), 1, 14));
            tv.setOnClickListener(v -> SensorEventStore.setUserLabel(c, ev.id, label, () -> main.post(() -> {
                BigToast.makeText(c, c.getString(R.string.sensor_labeled_toast, userLabelText(c, label)),
                    Toast.LENGTH_SHORT).show();
                reload();
                if (onChanged != null) {
                    onChanged.run();
                }
            })));
            return tv;
        }

        private CharSequence buildPhysicsLine(SensorEvent ev) {
            SensorEvent.Features f = ev.features;
            SpannableStringBuilder sb = new SpannableStringBuilder();
            sb.append("X ");
            sb.append(Style.valueWithUnit(String.format(Locale.US, "%+.2f", f.peakXG),
                null, "g", Style.UNIT_SCALE_ROW));
            sb.append("  ·  Y ");
            sb.append(Style.valueWithUnit(String.format(Locale.US, "%+.2f", f.peakYG),
                null, "g", Style.UNIT_SCALE_ROW));
            sb.append("  ·  Z ");
            sb.append(Style.valueWithUnit(String.format(Locale.US, "%+.2f", f.peakZG),
                null, "g", Style.UNIT_SCALE_ROW));
            if (Math.abs(f.meanXG) >= 0.05f) {
                sb.append("  ·  μX ");
                sb.append(Style.valueWithUnit(String.format(Locale.US, "%+.2f", f.meanXG),
                    null, "g", Style.UNIT_SCALE_ROW));
            }
            if (f.canDvDt != null) {
                sb.append("  ·  dv/dt ");
                sb.append(Style.valueWithUnit(String.format(Locale.US, "%+.1f", f.canDvDt),
                    null, "m/s²", Style.UNIT_SCALE_ROW));
            }
            if (f.pulseSamples > 0) {
                sb.append("  ·  ").append(c.getString(R.string.sensor_pulse_samples, f.pulseSamples));
            }
            if (ev.predictedConf != null && ev.predictedConf > 0f && !ev.isLabeled()) {
                sb.append("  ·  ").append(c.getString(R.string.sensor_learned_conf,
                    Math.round(ev.predictedConf * 100f)));
            }
            return sb;
        }

        private void showMapDialog(SensorEvent ev) {
            if (ev.lat == null || ev.lon == null) {
                return;
            }
            dismissChildDialog();
            Dialog dlg = new Dialog(c);
            dlg.setCanceledOnTouchOutside(true);

            LinearLayout root = new LinearLayout(c);
            root.setOrientation(LinearLayout.VERTICAL);
            int pad = Style.dp(c, 22);
            root.setPadding(pad, pad, pad, pad);
            root.setBackground(Style.card(Style.cardFillColor(), c));

            LinearLayout head = new LinearLayout(c);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = Style.title(c, effectiveLabelText(c, ev));
            title.setTextSize(22f);
            head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView sub = new TextView(c);
            sub.setText(new SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(new Date(ev.tsMs))
                + "  ·  " + String.format(Locale.US, "%.5f, %.5f", ev.lat, ev.lon));
            sub.setTextColor(Style.TEXT_DIM);
            sub.setTextSize(18f);
            sub.setSingleLine(true);
            head.addView(sub);
            root.addView(head);

            RouteView map = new RouteView(c);
            map.setLocationPin(ev.lat, ev.lon, "!");
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(c, 420));
            mlp.topMargin = Style.dp(c, 14);
            root.addView(map, mlp);

            dlg.setContentView(root);
            Window win = dlg.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setLayout(Style.dp(c, 860), ViewGroup.LayoutParams.WRAP_CONTENT);
            }
            childDialog = dlg;
            dlg.show();
        }

        private View badgePill(String text, int color) {
            TextView b = new TextView(c);
            b.setText(text);
            b.setTextSize(16f);
            b.setTypeface(null, Typeface.BOLD);
            b.setTextColor(color);
            b.setSingleLine(true);
            b.setPadding(Style.dp(c, 14), Style.dp(c, 6), Style.dp(c, 14), Style.dp(c, 6));
            b.setBackground(roundedRect(withAlpha(color, 0.16f), 0, 0, 14));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = Style.dp(c, 8);
            b.setLayoutParams(lp);
            return b;
        }

        private int labelColor(SensorEvent.PredictedLabel lbl) {
            if (lbl == null) {
                return Style.WARN;
            }
            switch (lbl) {
                case POSSIBLE_IMPACT:
                case EMERGENCY_BRAKE:
                    return Style.DANGER;
                case SUDDEN_JOLT:
                case SHARP_BUMP:
                case CURB_SCRAPE:
                    return Style.WARN;
                case HARD_BRAKE:
                    return Style.ACCENT;
                case SPEED_BUMP:
                case NORMAL_DRIVING:
                default:
                    return Style.GOOD;
            }
        }

        private GradientDrawable roundedRect(int fill, int stroke, int strokeDp, int radiusDp) {
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.RECTANGLE);
            g.setCornerRadius(Style.dp(c, radiusDp));
            g.setColor(fill);
            if (stroke != 0 && strokeDp > 0) {
                g.setStroke(Style.dp(c, strokeDp), stroke);
            }
            return g;
        }

        private int wellFill() {
            return Style.blend(Style.cardFillColor(), Style.BG_BOTTOM, 0.35f);
        }

        private static int withAlpha(int color, float alpha) {
            int a = Math.max(0, Math.min(255, Math.round(255f * alpha)));
            return (color & 0x00FFFFFF) | (a << 24);
        }
    }

    /** Lightweight 3-second 16 Hz IMU waveform sparkline (ax = accent, az = warn, ay = dim). */
    private static final class WaveformSparkView extends View {
        private final float[][] pts;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        WaveformSparkView(Context c, float[][] pts) {
            super(c);
            this.pts = pts;
            bgPaint.setColor(Style.blend(Style.cardFillColor(), Style.BG_BOTTOM, 0.45f));
            axisPaint.setColor(Style.tileStrokeColor());
            axisPaint.setStrokeWidth(Style.dp(c, 1));
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(Style.dp(c, 2));
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            textPaint.setTextSize(Style.dp(c, 13));
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0 || pts.length < 2) {
                return;
            }
            float r = Style.dp(getContext(), 12);
            canvas.drawRoundRect(0, 0, w, h, r, r, bgPaint);

            float padX = Style.dp(getContext(), 12);
            float padY = Style.dp(getContext(), 10);
            float midY = h * 0.5f;
            canvas.drawLine(padX, midY, w - padX, midY, axisPaint);

            float maxAbs = 1.0f;
            for (float[] p : pts) {
                maxAbs = Math.max(maxAbs, Math.max(Math.abs(p[0]), Math.max(Math.abs(p[1]), Math.abs(p[2]))));
            }
            float spanX = w - 2f * padX;
            float scaleY = (h * 0.5f - padY) / maxAbs;

            drawAxis(canvas, 1, withAlpha(Style.TEXT_DIM, 0.55f), padX, spanX, midY, scaleY);
            drawAxis(canvas, 2, Style.WARN, padX, spanX, midY, scaleY);
            drawAxis(canvas, 0, Style.ACCENT, padX, spanX, midY, scaleY);

            // Compact inline legend
            float ly = Style.dp(getContext(), 18);
            float lx = padX + Style.dp(getContext(), 4);
            textPaint.setColor(Style.ACCENT);
            canvas.drawText("X", lx, ly, textPaint);
            textPaint.setColor(Style.WARN);
            canvas.drawText("Z", lx + Style.dp(getContext(), 22), ly, textPaint);
            textPaint.setColor(Style.TEXT_DIM);
            canvas.drawText("Y", lx + Style.dp(getContext(), 44), ly, textPaint);
        }

        private void drawAxis(Canvas canvas, int col, int color,
                              float padX, float spanX, float midY, float scaleY) {
            path.reset();
            int n = pts.length;
            for (int i = 0; i < n; i++) {
                float x = padX + (spanX * i) / (n - 1);
                float y = midY - pts[i][col] * scaleY;
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            linePaint.setColor(color);
            canvas.drawPath(path, linePaint);
        }

        private static int withAlpha(int color, float alpha) {
            int a = Math.max(0, Math.min(255, Math.round(255f * alpha)));
            return (color & 0x00FFFFFF) | (a << 24);
        }
    }
}
