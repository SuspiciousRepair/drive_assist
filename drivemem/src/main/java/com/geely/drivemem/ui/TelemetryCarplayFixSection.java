package com.geely.drivemem.ui;

import android.app.Activity;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.geely.drivemem.R;
import com.geely.drivemem.controls.CarplayNightFix;
import com.geely.drivemem.util.Style;

/** The "CarPlay night fix" integration page: Turn on and Turn off, with
 * modehelper's state. See controls/CarplayNightFix. */
public final class TelemetryCarplayFixSection extends LinearLayout {
    static final long REFRESH_MS = 2000;

    private final Activity activity;
    private final TextView status;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            CarplayNightFix.refresh(activity, (s, code) -> show(s));
            postDelayed(this, REFRESH_MS);
        }
    };

    public TelemetryCarplayFixSection(Activity activity) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);

        LinearLayout col = ConfigCards.column(activity);
        addView(ConfigCards.columns(activity, col));
        LinearLayout card = ConfigCards.card(activity, activity.getString(R.string.int_cpfix_name));
        ConfigCards.add(col, card);

        status = new TextView(activity);
        status.setTextColor(Style.TEXT); status.setTextSize(16);
        status.setTypeface(null, android.graphics.Typeface.BOLD);
        card.addView(status);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(Style.button(activity, activity.getString(R.string.cfg_cpfix_turn_on), Style.ACCENT,
            () -> CarplayNightFix.turnOn(activity, this::afterAction)));
        row.addView(Style.button(activity, activity.getString(R.string.cfg_cpfix_turn_off), 0xFF8A3A3A,
            () -> CarplayNightFix.turnOff(activity, this::afterAction)));
        card.addView(row);
        card.addView(ConfigCards.hint(activity, activity.getString(R.string.cfg_cpfix_hint)));

        CarplayNightFix.Status last = CarplayNightFix.last();
        if (last != null) show(last);
    }

    private void afterAction(CarplayNightFix.Status s, String code) {
        if ("busy".equals(code) && !CarplayNightFix.BUSY.equals(s.state)) {
            status.setText(activity.getString(R.string.cfg_oem_st_busy));
            return;
        }
        show(s);
    }

    private void show(CarplayNightFix.Status s) {
        status.setText(text(s));
    }

    private String text(CarplayNightFix.Status s) {
        switch (s.state) {
            case CarplayNightFix.NO_HELPER:
                return activity.getString(R.string.cfg_lock_sound_needs_helper);
            case CarplayNightFix.BUSY:
                switch (s.step) {
                    case "remove": return activity.getString(R.string.cfg_oem_st_remove);
                    // The helper restarts the car's service only in Park.
                    case "park": return activity.getString(R.string.cfg_cpfix_st_park);
                    default: return activity.getString(R.string.cfg_oem_st_mount);
                }
            case CarplayNightFix.ON:
                return activity.getString(R.string.cfg_cpfix_st_on);
            case CarplayNightFix.ERROR:
                switch (s.result) {
                    case "adb": return activity.getString(R.string.cfg_oem_st_err_adb);
                    case "none": return activity.getString(R.string.cfg_cpfix_st_none);
                    case "crash": return activity.getString(R.string.cfg_cpfix_st_crash);
                    default: return activity.getString(R.string.cfg_oem_st_err_other);
                }
            default:
                return activity.getString(R.string.cfg_cpfix_st_off);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(tick);
        post(tick);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }
}
