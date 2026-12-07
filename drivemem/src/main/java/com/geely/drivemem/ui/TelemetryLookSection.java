package com.geely.drivemem.ui;

import android.app.Activity;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.geely.drivemem.R;
import com.geely.drivemem.art.Skyline;
import com.geely.drivemem.util.CarCaps;
import com.geely.drivemem.util.Style;

import java.util.ArrayList;
import java.util.List;

/** Appearance and theme selection panel of the Config screen. Theme picker,
 * appearance mode (light/dark/auto), and skyline art background settings
 * (enabled, seed, random-per-drive toggle).
 *
 * Extracted from TelemetryActivity.buildLook() so that 2800+ line file
 * stops growing with every new Config section -- one View subclass per
 * section, same pattern DailyStatsView already uses. */
public final class TelemetryLookSection extends LinearLayout {
    private final Activity activity;
    private final SharedPreferences prefs;
    private EditText fSkylineSeed;

    public TelemetryLookSection(Activity activity) {
        super(activity);
        this.activity = activity;
        this.prefs = activity.getSharedPreferences("drivemem", Activity.MODE_PRIVATE);
        setOrientation(VERTICAL);

        // Two columns. Left: light/dark and the skyline art. Right: the
        // theme grid, which is the tallest thing on the page.
        LinearLayout left = ConfigCards.column(activity);
        LinearLayout right = ConfigCards.column(activity);
        addView(ConfigCards.columns(activity, left, right));

        LinearLayout appCard = ConfigCards.card(activity, activity.getString(R.string.cfg_day_night_header));
        ConfigCards.add(left, appCard);
        LinearLayout darkCard = ConfigCards.card(activity, activity.getString(R.string.cfg_dark_mode_header));
        ConfigCards.add(left, darkCard);
        LinearLayout skyCard = ConfigCards.card(activity, activity.getString(R.string.cfg_skyline_header));
        ConfigCards.add(left, skyCard);
        LinearLayout themeCard = ConfigCards.card(activity, activity.getString(R.string.cfg_theme_selection_header));
        ConfigCards.add(right, themeCard);
        LinearLayout driveSideCard = ConfigCards.card(activity, activity.getString(R.string.cfg_drive_side_header));
        ConfigCards.add(right, driveSideCard);

        LinearLayout driveSideRow = new LinearLayout(activity);
        driveSideRow.setOrientation(LinearLayout.HORIZONTAL);
        driveSideRow.addView(driveSideTile(activity, Style.DRIVE_SIDE_LEFT,  activity.getString(R.string.cfg_drive_side_left)));
        driveSideRow.addView(driveSideTile(activity, Style.DRIVE_SIDE_RIGHT, activity.getString(R.string.cfg_drive_side_right)));
        driveSideCard.addView(driveSideRow);
        TextView driveSideNote = new TextView(activity);
        driveSideNote.setTextColor(Style.TEXT_DIM); driveSideNote.setTextSize(14);
        driveSideNote.setPadding(0, Style.dp(activity, 10), 0, 0);
        driveSideNote.setText(activity.getString(R.string.cfg_drive_side_note));
        driveSideCard.addView(driveSideNote);

        // Noturno's own scene (VaporArtView) is a different art path entirely
        // from the skyline (SkylineArtView) every other theme uses -- this
        // toggle only ever affects the skyline, so Noturno always shows its
        // own art regardless of it. See ComfortActivity's art selection.
        //
        // Flipping this recreates the screen (not just saves the pref):
        // the seed config below must appear/disappear with it, not just sit
        // there disabled -- "the config for it" goes away along with the
        // skyline itself, not just the art.
        boolean skylineEnabled = prefs.getBoolean("skyline_enabled", true);
        LinearLayout skylineToggle = toggleRow(activity, activity.getString(R.string.cfg_skyline_label),
            skylineEnabled,
            on -> {
                prefs.edit().putBoolean("skyline_enabled", on).apply();
                // Recreate is handled by TelemetryActivity
            });
        skyCard.addView(skylineToggle);

        if (skylineEnabled) {
            skyCard.addView(sectionLabel(activity, activity.getString(R.string.cfg_skyline_seed_header)));

            boolean randomPerDrive = prefs.getBoolean("skyline_random_per_drive", false);

            fSkylineSeed = field(activity, skyCard, activity.getString(R.string.cfg_skyline_seed_label),
                String.valueOf(prefs.getLong("skyline_seed", Skyline.DEFAULT_SEED)),
                InputType.TYPE_CLASS_NUMBER);
            // Locked while "random every drive" is on: that toggle is the one
            // writing skyline_seed now, on every P->D, so a value typed here
            // would just be overwritten by the next drive anyway.
            // field() already added it to this section -- adding it again threw
            // "The specified child already has a parent" and crashed the screen.
            fSkylineSeed.setEnabled(!randomPerDrive);

            LinearLayout skylineBtnRow = new LinearLayout(activity);
            skylineBtnRow.setOrientation(LinearLayout.HORIZONTAL);
            skylineBtnRow.addView(action(activity, activity.getString(R.string.cfg_skyline_seed_save), Style.ACCENT, () -> {
                if (!fSkylineSeed.isEnabled()) return;   // random-per-drive owns the seed right now
                long seed;
                try { seed = Long.parseLong(fSkylineSeed.getText().toString().trim()); }
                catch (NumberFormatException e) { seed = Skyline.DEFAULT_SEED; }
                prefs.edit().putLong("skyline_seed", seed).apply();
                fSkylineSeed.setText(String.valueOf(seed));
                com.geely.drivemem.util.BigToast.makeText(activity, activity.getString(R.string.cfg_saved), Toast.LENGTH_SHORT).show();
            }));
            skylineBtnRow.addView(action(activity, activity.getString(R.string.cfg_skyline_cycle), 0xFF6A4CFF, () -> {
                if (fSkylineSeed != null && !fSkylineSeed.isEnabled()) return;
                long seed = java.util.concurrent.ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE;
                prefs.edit().putLong("skyline_seed", seed).apply();
                if (fSkylineSeed != null) fSkylineSeed.setText(String.valueOf(seed));
                com.geely.drivemem.util.BigToast.makeText(activity, activity.getString(R.string.cfg_saved), Toast.LENGTH_SHORT).show();
            }));
            skyCard.addView(skylineBtnRow);

            LinearLayout randomToggle = toggleRow(activity, activity.getString(R.string.cfg_skyline_random_per_drive_label),
                randomPerDrive,
                on -> {
                    prefs.edit().putBoolean("skyline_random_per_drive", on).apply();
                    // Recreate is handled by TelemetryActivity
                });
            skyCard.addView(randomToggle);
        }

        // Two groups, each named by what it rules. First the whole car:
        // when its own day/night schedule goes dark, by its own two times,
        // by sunrise and sunset where the car is, or (on a car with 360
        // cameras) by the sun and also where the cameras see little light
        // (controls/SunSchedule). Each tile shows its two times.
        appCard.addView(sectionLabel(activity, activity.getString(R.string.cfg_day_night_car)));
        LinearLayout whenRow = new LinearLayout(activity);
        whenRow.setOrientation(LinearLayout.HORIZONTAL);
        whenRow.addView(scheduleTile(activity, com.geely.drivemem.controls.SunSchedule.CAR, activity.getString(R.string.cfg_follow_car),
            com.geely.drivemem.controls.SunSchedule.carTimes(activity)));
        String[] sunTimes = com.geely.drivemem.controls.SunSchedule.sunTimes(activity);
        whenRow.addView(scheduleTile(activity, com.geely.drivemem.controls.SunSchedule.SUN, activity.getString(R.string.cfg_follow_sun), sunTimes));
        if (com.geely.drivemem.controls.SunSchedule.canFollowLight(activity)) {
            whenRow.addView(scheduleTile(activity, com.geely.drivemem.controls.SunSchedule.LIGHT,
                activity.getString(R.string.cfg_follow_light), sunTimes));
        }
        appCard.addView(whenRow);

        // Then Drive Assist's own screens: always light, always dark, or
        // the same as the car. Not shown for a theme with one look only,
        // where the choice would do nothing.
        if (Style.byId(Style.savedId(activity)).hasLightVariant()) {
            TextView lookLbl = sectionLabel(activity, activity.getString(R.string.cfg_day_night_app));
            lookLbl.setPadding(0, Style.dp(activity, 18), 0, 0);
            appCard.addView(lookLbl);
            LinearLayout appRow = new LinearLayout(activity);
            appRow.setOrientation(LinearLayout.HORIZONTAL);
            appRow.addView(appearanceTile(activity, Style.APPEARANCE_LIGHT, activity.getString(R.string.cfg_appearance_light)));
            appRow.addView(appearanceTile(activity, Style.APPEARANCE_DARK,  activity.getString(R.string.cfg_appearance_dark)));
            appRow.addView(appearanceTile(activity, Style.APPEARANCE_AUTO,  activity.getString(R.string.cfg_appearance_auto)));
            appCard.addView(appRow);
        }

        // Darkest mode (#89, #130): read by the Dashboard on its next onResume,
        // so no recreate is needed. Its settings show only while it is on.
        LinearLayout darkOpts = new LinearLayout(activity);
        darkOpts.setOrientation(LinearLayout.VERTICAL);
        darkOpts.setVisibility(com.geely.drivemem.util.Prefs.getExtraDark(activity) ? View.VISIBLE : View.GONE);
        darkCard.addView(toggleRow(activity, activity.getString(R.string.cfg_extra_dark_label),
            com.geely.drivemem.util.Prefs.getExtraDark(activity),
            on -> {
                com.geely.drivemem.util.Prefs.setExtraDark(activity, on);
                darkOpts.setVisibility(on ? View.VISIBLE : View.GONE);
                com.geely.drivemem.services.DarkestOverlayService.sync(activity);
            }));
        TextView darkNote = new TextView(activity);
        darkNote.setTextColor(Style.TEXT_DIM); darkNote.setTextSize(14);
        darkNote.setText(activity.getString(R.string.cfg_extra_dark_note));
        darkCard.addView(darkNote);
        darkCard.addView(darkOpts);
        // Its own hours (#130): the car's dark mode starts too early for it.
        // One 24 h line with midnight in the middle, two handles.
        darkOpts.addView(new HoursBar(activity,
            com.geely.drivemem.util.Prefs.getExtraDarkStartMin(activity),
            com.geely.drivemem.util.Prefs.getExtraDarkEndMin(activity),
            (start, end) -> {
                com.geely.drivemem.util.Prefs.setExtraDarkStartMin(activity, start);
                com.geely.drivemem.util.Prefs.setExtraDarkEndMin(activity, end);
            }), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // How dark the layer is (Dashboard and every screen alike).
        TextView shadeLbl = Style.label(activity, activity.getString(R.string.cfg_extra_dark_shade));
        shadeLbl.setPadding(0, Style.dp(activity, 8), 0, 0);
        darkOpts.addView(shadeLbl);
        // 0 % the lowest light only, 100 % the screen off (ExtraDark.OFF_PCT).
        darkOpts.addView(new PercentBar(activity,
            com.geely.drivemem.util.Prefs.getExtraDarkShadePct(activity),
            pct -> com.geely.drivemem.util.Prefs.setExtraDarkShadePct(activity, pct)),
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // Over every app (DarkestOverlayService), not only the Dashboard.
        darkOpts.addView(toggleRow(activity, activity.getString(R.string.cfg_extra_dark_global),
            com.geely.drivemem.util.Prefs.getExtraDarkGlobal(activity),
            on -> {
                com.geely.drivemem.util.Prefs.setExtraDarkGlobal(activity, on);
                com.geely.drivemem.services.DarkestOverlayService.sync(activity);
            }));
        // Try: dims at once, in Park and by day too. A touch brings the light
        // back. On every screen: the overlay dims over this screen; else the
        // Dashboard opens already dimmed.
        darkOpts.addView(Style.action(activity, activity.getString(R.string.cfg_extra_dark_try), 0xFF4A6B82, () -> {
            if (com.geely.drivemem.util.Prefs.getExtraDarkGlobal(activity)) {
                android.content.Intent t = new android.content.Intent(activity,
                    com.geely.drivemem.services.DarkestOverlayService.class)
                    .setAction(com.geely.drivemem.services.DarkestOverlayService.ACTION_TRY);
                try { activity.startForegroundService(t); } catch (Throwable ignored) {}
            } else {
                activity.startActivity(new android.content.Intent(activity, ComfortActivity.class)
                    .putExtra(ExtraDark.EXTRA_TRY, true));
            }
        }));

        TextView sub = new TextView(activity);
        sub.setTextColor(Style.TEXT_DIM); sub.setTextSize(14);
        sub.setText(activity.getString(R.string.cfg_theme_sub));
        themeCard.addView(sub);

        // A secret theme still gets a tile while it is the SAVED choice. That is
        // not a loophole in the secret: without it, someone who chose Noturno
        // before it was hidden would open this screen and find nothing selected,
        // with no way to describe the theme they are looking at. BORROWED for the
        // trip it stays hidden — the highlight belongs to the saved choice, which
        // is what comes back when the process dies.
        List<Style.Theme> shown = new ArrayList<>();
        for (Style.Theme t : Style.THEMES)
            if (!Style.secret(t.id) || t.id.equals(Style.savedId(activity))) shown.add(t);

        LinearLayout row = null;
        for (int i = 0; i < shown.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                themeCard.addView(row);
            }
            row.addView(themeTile(activity, shown.get(i)));
        }
        // odd number of themes: fill the empty column so the last one is not stretched
        if (shown.size() % 2 == 1 && row != null) {
            View filler = new View(activity);
            filler.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
            row.addView(filler);
        }

        // The note is about the cabin ambient light; a car without one
        // (CarCaps) gets no note.
        if (CarCaps.lacksAmbient(CarCaps.read(activity))) return;
        TextView note = new TextView(activity);
        note.setTextColor(Style.TEXT_DIM); note.setTextSize(14);
        note.setPadding(0, Style.dp(activity, 14), 0, 0);
        note.setText(activity.getString(Style.FOLLOW_AMBIENT
            ? R.string.cfg_theme_ambient_on : R.string.cfg_theme_ambient_off));
        themeCard.addView(note);
    }

    private View themeTile(Activity activity, final Style.Theme t) {
        // SAVED, not current(). During a transient Noturno current() is Noturno,
        // which has no tile — so the grid would highlight nothing. The grid
        // describes what is written to disk; the borrowed theme is what you are
        // looking at, and those are allowed to disagree for one trip.
        final boolean sel = t.id.equals(Style.savedId(activity));
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackground(sel ? Style.outlinedCard(Style.ACCENT, activity) : Style.card(Style.CARD, activity));
        int p = Style.dp(activity, 10);
        col.setPadding(p, p, p, p);

        // thumbnail drawn at the slot's real size (no stretching)
        final ImageView sw = new ImageView(activity);
        sw.setScaleType(ImageView.ScaleType.FIT_XY);
        sw.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(activity, 104)));
        sw.post(() -> sw.setImageBitmap(Style.themeSwatch(activity, t, sw.getWidth(), sw.getHeight())));
        // Round corners that run with the tile's own: a square picture
        // comes too near the tile's round outline.
        final float swRadius = Math.max(Style.dp(activity, 4), Style.dp(activity, Style.RADIUS_DP) - p);
        sw.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), swRadius);
            }
        });
        sw.setClipToOutline(true);
        col.addView(sw);

        TextView name = new TextView(activity);
        // t.name is a proper name ("Geely", "Noturno"…): not translated, it only gets the selected marker
        name.setText(sel ? activity.getString(R.string.cfg_theme_selected, t.name) : t.name);
        name.setTextColor(sel ? Style.ACCENT : Style.TEXT); name.setTextSize(18);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setPadding(0, Style.dp(activity, 8), 0, 0);
        col.addView(name);

        TextView blurb = new TextView(activity);
        blurb.setText(activity.getString(t.blurbRes));
        blurb.setTextColor(Style.TEXT_DIM); blurb.setTextSize(13);
        col.addView(blurb);

        col.setOnClickListener(v -> pickTheme(activity, t));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = Style.dp(activity, 5);
        lp.setMargins(m, Style.dp(activity, 10), m, 0);
        col.setLayoutParams(lp);
        return col;
    }

    private void pickTheme(Activity activity, Style.Theme t) {
        // Compare against the SAVED theme, not the current one. While the Konami
        // code has us transiently in Noturno, Style.current() IS Noturno — so
        // picking Noturno here would return early and neither persist the choice
        // nor clear the override, leaving the user stuck in an easter egg with no
        // way out through the UI.
        if (t.id.equals(Style.savedId(activity)) && !Style.isTransient()) return;
        Style.save(activity, t.id);
        activity.getIntent().putExtra("section", 2); // SEC_LOOK = 2
        activity.recreate();
    }

    private View appearanceTile(Activity activity, String mode, String label) {
        boolean sel = mode.equals(Style.appearance(activity));
        TextView b = Style.cardButton(activity, label, sel, () -> {
            Style.setAppearance(activity, mode);
            activity.getIntent().putExtra("section", 2); // SEC_LOOK = 2
            activity.recreate();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = Style.dp(activity, 5);
        lp.setMargins(m, Style.dp(activity, 10), m, 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** One of the day/night schedule tiles (a SunSchedule choice): its name,
     * and under it the two times it stands for, when they are known. */
    private View scheduleTile(Activity activity, int choice, String label, String[] times) {
        boolean sel = choice == com.geely.drivemem.controls.SunSchedule.choice(activity);
        int fill = sel ? Style.CARD_ON : Style.CARD;
        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(android.view.Gravity.CENTER);
        col.setBackground(Style.card(fill, activity));
        int pad = Style.dp(activity, 18);
        col.setPadding(pad, pad, pad, pad);
        TextView name = new TextView(activity);
        name.setText(label); name.setTextColor(Style.onFill(fill)); name.setTextSize(18);
        name.setGravity(android.view.Gravity.CENTER);
        col.addView(name);
        if (times != null) {
            TextView when = new TextView(activity);
            when.setText(activity.getString(R.string.cfg_day_night_times, times[0], times[1]));
            when.setTextColor(Style.onFill(fill)); when.setTextSize(26);
            when.setTypeface(null, android.graphics.Typeface.BOLD);
            when.setGravity(android.view.Gravity.CENTER);
            when.setPadding(0, Style.dp(activity, 6), 0, 0);
            col.addView(when);
        }
        col.setOnClickListener(v -> {
            if (choice == com.geely.drivemem.controls.SunSchedule.choice(activity)) return;
            com.geely.drivemem.controls.SunSchedule.set(activity, choice);
            // A moment for modehelper to write the car's settings: the
            // "Car's times" tile reads its times from them.
            col.postDelayed(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                activity.getIntent().putExtra("section", 2); // SEC_LOOK = 2
                activity.recreate();
            }, 700);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        int m = Style.dp(activity, 5);
        lp.setMargins(m, Style.dp(activity, 10), m, 0);
        col.setLayoutParams(lp);
        return col;
    }

    private View driveSideTile(Activity activity, String mode, String label) {
        boolean sel = mode.equals(Style.driveSide(activity));
        TextView b = Style.cardButton(activity, label, sel, () -> {
            if (mode.equals(Style.driveSide(activity))) return;
            Style.setDriveSide(activity, mode);
            activity.getIntent().putExtra("section", 2); // SEC_LOOK = 2
            activity.recreate();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = Style.dp(activity, 5);
        lp.setMargins(m, Style.dp(activity, 10), m, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private LinearLayout toggleRow(Activity activity, String label, boolean on, com.geely.drivemem.controls.GeelySwitch.OnToggle cb) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Style.dp(activity, 8), 0, Style.dp(activity, 8));
        com.geely.drivemem.controls.GeelySwitch sw = new com.geely.drivemem.controls.GeelySwitch(activity);
        sw.setLockSeconds(prefs.getInt("switch_lock_s", com.geely.drivemem.controls.GeelySwitch.DEFAULT_LOCK_S));
        sw.setCheckedSilently(on);
        sw.setOnToggle(cb);
        row.addView(sw);
        TextView lbl = Style.label(activity, label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Style.dp(activity, 14);
        lbl.setLayoutParams(lp);
        row.addView(lbl);
        return row;
    }

    private EditText field(Activity activity, LinearLayout parent, String label, String val, int type) {
        TextView l = new TextView(activity);
        l.setText(label); l.setTextColor(Style.TEXT_DIM); l.setTextSize(14);
        l.setPadding(0, Style.dp(activity, 10), 0, Style.dp(activity, 2));
        parent.addView(l);
        EditText e = new EditText(activity);
        e.setText(val); e.setInputType(type);
        e.setTextColor(Style.TEXT); e.setTextSize(17);
        e.setBackground(Style.card(Style.CARD, activity));
        int p = Style.dp(activity, 12);
        e.setPadding(p, p, p, p);
        parent.addView(e);
        return e;
    }

    private TextView action(Activity activity, String label, int color, Runnable onClick) {
        TextView t = new TextView(activity);
        t.setText(label);
        t.setTextColor(Style.onFill(color));
        t.setTextSize(18);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Style.card(color, activity));
        int pv = Style.dp(activity, 16);
        t.setPadding(pv, pv, pv, pv);
        t.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = Style.dp(activity, 4);
        lp.setMargins(m, Style.dp(activity, 8), m, 0);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView sectionLabel(Activity activity, String label) {
        TextView t = new TextView(activity);
        t.setText(label);
        t.setTextColor(Style.TEXT);
        t.setTextSize(16);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Style.dp(activity, 14);
        lp.bottomMargin = Style.dp(activity, 8);
        t.setLayoutParams(lp);
        return t;
    }
}
