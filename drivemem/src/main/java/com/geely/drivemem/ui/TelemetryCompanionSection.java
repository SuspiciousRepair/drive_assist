package com.geely.drivemem.ui;

import android.app.Activity;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.geely.drivemem.R;
import com.geely.drivemem.sync.DriveSyncManager;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * DriveCompanion settings & live DriveSync v1 status page in Config -> Integrations.
 */
public final class TelemetryCompanionSection extends LinearLayout {
    private final Activity activity;
    private final EditText fUrl;
    private final EditText fVehicleId;
    private final EditText fToken;
    private final TextView actionStatus;
    private final LinearLayout statusFields;
    private final TextView logText;

    public TelemetryCompanionSection(Activity activity) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);

        LinearLayout leftCol = ConfigCards.column(activity);
        LinearLayout rightCol = ConfigCards.column(activity);
        addView(ConfigCards.columns(activity, leftCol, rightCol));

        LinearLayout left = ConfigCards.card(
            activity, activity.getString(R.string.companion_header));
        ConfigCards.add(leftCol, left);

        left.addView(Style.toggleRow(activity,
            activity.getString(R.string.companion_enable_label),
            Prefs.getSyncEnabled(activity),
            on -> {
                Prefs.setSyncEnabled(activity, on);
                DriveSyncManager.onConfigChanged(activity);
            }));

        left.addView(ConfigCards.hint(
            activity, activity.getString(R.string.companion_enable_hint)));

        fUrl = Style.field(activity, left,
            activity.getString(R.string.companion_field_url),
            Prefs.getSyncServerUrl(activity),
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        fVehicleId = Style.field(activity, left,
            activity.getString(R.string.companion_field_vehicle_id),
            Prefs.getSyncVehicleId(activity),
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        left.addView(ConfigCards.hint(activity,
            activity.getString(R.string.companion_vehicle_id_hint,
                DriveSyncManager.resolvedVehicleId(activity))));

        fToken = Style.field(activity, left,
            activity.getString(R.string.companion_field_token),
            Prefs.getSyncApiToken(activity),
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        actionStatus = new TextView(activity);
        actionStatus.setTextColor(Style.TEXT_DIM);
        actionStatus.setTextSize(13);
        actionStatus.setPadding(0, Style.dp(activity, 8), 0, 0);
        left.addView(actionStatus);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(HORIZONTAL);
        row.setPadding(0, Style.dp(activity, 6), 0, 0);
        row.addView(Style.button(activity,
            activity.getString(R.string.companion_btn_save_test),
            Style.ACCENT,
            () -> {
                saveFields();
                DriveSyncManager.onConfigChanged(activity);
                actionStatus.setText(activity.getString(R.string.companion_test_sending));
                DriveSyncManager.testConnect(activity, (ok, detail) -> {
                    actionStatus.setText(activity.getString(
                        ok ? R.string.companion_test_ok : R.string.companion_test_fail,
                        detail));
                    updateSyncDisplay();
                });
            }));
        row.addView(Style.button(activity,
            activity.getString(R.string.companion_btn_sync_now),
            Style.CARD_HI,
            () -> {
                saveFields();
                DriveSyncManager.onConfigChanged(activity);
                DriveSyncManager.syncNow(activity);
                updateSyncDisplay();
            }));
        left.addView(row);

        LinearLayout right = ConfigCards.card(
            activity, activity.getString(R.string.companion_status_header));
        ConfigCards.add(rightCol, right);

        statusFields = new LinearLayout(activity);
        statusFields.setOrientation(VERTICAL);
        right.addView(statusFields);

        TextView logHeader = sectionLabel(activity,
            activity.getString(R.string.companion_log_header));
        logHeader.setPadding(0, Style.dp(activity, 14), 0, 4);
        right.addView(logHeader);

        ScrollView logScroll = new ScrollView(activity);
        logScroll.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(activity, 240)));
        logText = new TextView(activity);
        logText.setTextColor(Style.TEXT_DIM);
        logText.setTextSize(11);
        logText.setTypeface(android.graphics.Typeface.MONOSPACE);
        logScroll.addView(logText);
        right.addView(logScroll);
    }

    private void saveFields() {
        Prefs.setSyncServerUrl(activity, fUrl.getText().toString().trim());
        Prefs.setSyncVehicleId(activity, fVehicleId.getText().toString().trim());
        Prefs.setSyncApiToken(activity, fToken.getText().toString().trim());
    }

    /** Refreshes the live status summary and recent activity log from {@link DriveSyncManager}. */
    public void updateSyncDisplay() {
        List<String> lines = new ArrayList<>();
        lines.add("Vehicle ID: " + DriveSyncManager.resolvedVehicleId(activity));
        String server = DriveSyncManager.lastServerId();
        if (server != null && !server.isEmpty()) {
            lines.add("Server ID: " + server);
        }
        lines.add("Committed seq: " + DriveSyncManager.lastCommittedSeq());

        long lastAt = DriveSyncManager.lastAttemptAtMs();
        if (DriveSyncManager.isSyncing()) {
            lines.add(activity.getString(R.string.companion_status_syncing));
        } else if (lastAt > 0) {
            String ts = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(lastAt));
            if (DriveSyncManager.lastAttemptOk()) {
                lines.add(activity.getString(R.string.companion_status_ok,
                    ts, DriveSyncManager.lastChangesSent()));
                int inbox = DriveSyncManager.lastInboxApplied();
                if (inbox > 0) {
                    lines.add("Inbox applied: " + inbox);
                }
            } else {
                String err = String.valueOf(DriveSyncManager.lastErrorDetail());
                lines.add(activity.getString(R.string.companion_status_fail, ts, err));
            }
        } else {
            lines.add(activity.getString(R.string.companion_status_idle));
        }
        setDebugLines(statusFields, lines);

        StringBuilder sb = new StringBuilder();
        for (String line : DriveSyncManager.recentLog()) {
            sb.append(line).append('\n');
        }
        logText.setText(sb.length() > 0 ? sb.toString() : "—");
    }

    private static TextView sectionLabel(Activity activity, String text) {
        TextView t = new TextView(activity);
        t.setTextColor(Style.TEXT_DIM);
        t.setTextSize(13);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setText(text);
        return t;
    }

    private static void setDebugLines(LinearLayout container, List<String> lines) {
        container.removeAllViews();
        for (String line : lines) {
            TextView t = new TextView(container.getContext());
            t.setTextColor(Style.TEXT);
            t.setTextSize(13);
            t.setText(line);
            container.addView(t);
        }
    }
}
