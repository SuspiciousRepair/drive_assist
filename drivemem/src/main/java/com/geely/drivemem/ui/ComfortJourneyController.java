package com.geely.drivemem.ui;

import com.geely.drivemem.R;
import com.geely.drivemem.car.CarActor;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.sensors.EnergySource;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.state.LiveTrip;
import com.geely.drivemem.state.ParkingCost;
import com.geely.drivemem.state.ParkingState;
import com.geely.drivemem.state.TempTrail;
import com.geely.drivemem.state.TripSession;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.util.AppExecutors;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.SecurityLock;
import com.geely.drivemem.util.Style;

import android.app.Activity;
import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Owns the Home screen Journey card: switches between Driving (live trip +
 * efficiency badge), Parked (stop timer + quick parking cost + temperature
 * trail + Valet start), and Valet (live summary + End button).
 */
final class ComfortJourneyController {
    private final Activity activity;
    private final Handler ui;
    private final boolean driveCardEnabled;
    private final Runnable onRepack;

    private LinearLayout journeyCard;
    private LinearLayout journeyParked, journeyTrip, tripValetStop;
    private TextView tripHero, tripLeft, tripRight;
    private ImageView tripIcon, tripLeftIcon, tripRightIcon;
    private EfficiencyBadgeView tripEff;
    private TextView parkedHero, parkedBattery;
    private TextView parkedCost;
    private long parkedCostFor = -1;
    private ParkingCost.Row parkedCostRow;
    private long parkedStopStartMs;
    private TempRangeView parkedTemp;
    private boolean lastJourneyAvailable;

    private final EntityBus.Listener parkingCostListener;
    private final EntityBus.Listener journeyBusListener;

    ComfortJourneyController(Activity activity, Handler ui, boolean driveCardEnabled,
                             Runnable onRepack, Runnable onValetChanged) {
        this.activity = activity;
        this.ui = ui;
        this.driveCardEnabled = driveCardEnabled;
        this.onRepack = onRepack;
        this.parkingCostListener = (key, reading) -> ui.post(() -> {
            parkedCostFor = -1;
            refresh();
        });
        this.journeyBusListener = (key, reading) -> ui.post(() -> {
            if ("valet.changed".equals(key)) {
                onValetChanged.run();
                return;
            }
            refresh();
        });
    }

    LinearLayout buildCard() {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = Style.dp(activity, 22);
        card.setPadding(pad, pad, pad, pad);
        card.setBackground(Style.card(Style.cardFillColor(), activity));
        card.addView(tripLayout());
        card.addView(parkedLayout());
        journeyCard = card;
        return card;
    }

    void onResume() {
        EntityBus.subscribe("valet.changed", journeyBusListener);
        EntityBus.subscribe("valet.progress", journeyBusListener);
        EntityBus.subscribe("parking.changed", journeyBusListener);
        EntityBus.subscribe(ParkingState.TRAIL_KEY, journeyBusListener);
        EntityBus.subscribe(TripSession.LIVE_KEY, journeyBusListener);
        EntityBus.subscribe(ParkingCost.CHANGED, parkingCostListener);
    }

    void onPause() {
        EntityBus.unsubscribe("valet.changed", journeyBusListener);
        EntityBus.unsubscribe("valet.progress", journeyBusListener);
        EntityBus.unsubscribe("parking.changed", journeyBusListener);
        EntityBus.unsubscribe(ParkingState.TRAIL_KEY, journeyBusListener);
        EntityBus.unsubscribe(TripSession.LIVE_KEY, journeyBusListener);
        EntityBus.unsubscribe(ParkingCost.CHANGED, parkingCostListener);
    }

    static ImageView rowIcon(Context ctx, int res) {
        ImageView i = new ImageView(ctx);
        i.setImageResource(res);
        i.setColorFilter(Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            Style.dp(ctx, 24), Style.dp(ctx, 24));
        lp.rightMargin = Style.dp(ctx, 8);
        i.setLayoutParams(lp);
        return i;
    }

    static TextView rowValue(Context ctx) {
        TextView t = new TextView(ctx);
        t.setTextColor(Style.TEXT);
        t.setTextSize(22);
        t.setTypeface(null, Typeface.BOLD);
        t.setSingleLine(true);
        return t;
    }

    private View tripLayout() {
        journeyTrip = new LinearLayout(activity);
        journeyTrip.setOrientation(LinearLayout.HORIZONTAL);
        journeyTrip.setBaselineAligned(false);

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout line1 = new LinearLayout(activity);
        line1.setGravity(Gravity.CENTER_VERTICAL);
        tripIcon = rowIcon(activity, R.drawable.ic_car);
        line1.addView(tripIcon);
        tripHero = new TextView(activity);
        tripHero.setTextColor(Style.TEXT);
        tripHero.setTextSize(30);
        tripHero.setTypeface(null, Typeface.BOLD);
        tripHero.setSingleLine(true);
        line1.addView(tripHero, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        left.addView(line1);

        LinearLayout line2 = new LinearLayout(activity);
        line2.setGravity(Gravity.CENTER_VERTICAL);
        line2.setPadding(0, Style.dp(activity, 8), 0, 0);
        tripLeftIcon = rowIcon(activity, R.drawable.ic_battery);
        line2.addView(tripLeftIcon);
        tripLeft = rowValue(activity);
        line2.addView(tripLeft);
        line2.addView(new View(activity), new LinearLayout.LayoutParams(Style.dp(activity, 20), 1));
        tripRightIcon = rowIcon(activity, R.drawable.ic_flash);
        line2.addView(tripRightIcon);
        tripRight = rowValue(activity);
        line2.addView(tripRight);
        left.addView(line2);
        journeyTrip.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout right = new FrameLayout(activity);
        tripEff = new EfficiencyBadgeView(activity);
        right.addView(tripEff, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        tripValetStop = new LinearLayout(activity);
        tripValetStop.setOrientation(LinearLayout.VERTICAL);
        tripValetStop.setGravity(Gravity.CENTER);
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(Style.dp(activity, 18));
        fill.setColor(Style.PURPLE);
        tripValetStop.setBackground(fill);
        ImageView shield = new ImageView(activity);
        shield.setImageResource(R.drawable.ic_shield_car);
        shield.setColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN);
        tripValetStop.addView(shield, new LinearLayout.LayoutParams(
            Style.dp(activity, 32), Style.dp(activity, 32)));
        TextView stop = new TextView(activity);
        stop.setText(R.string.valet_end_short);
        stop.setTextColor(0xFFFFFFFF);
        stop.setTextSize(18);
        stop.setTypeface(null, Typeface.BOLD);
        stop.setGravity(Gravity.CENTER);
        stop.setSingleLine(true);
        stop.setPadding(0, Style.dp(activity, 4), 0, 0);
        tripValetStop.addView(stop);
        tripValetStop.setOnClickListener(v -> {
            if (!ValetSession.isActive(activity)) {
                refresh();
                return;
            }
            Runnable endValet = () -> {
                long valetRow = ValetSession.activeRowId(activity);
                boolean ended = ValetSession.isActive(activity) && ValetSession.stop(activity);
                refresh();
                if (ended && CarState.isParked()) {
                    ParkingCostDialog.offerAfterValet(activity, valetRow);
                }
            };
            if (SecurityLock.needsUnlockForValet(activity)) {
                PinDialog.requireUnlock(activity, R.string.sec_unlock_valet, endValet);
            } else {
                endValet.run();
            }
        });
        right.addView(tripValetStop, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
            Style.dp(activity, 140), ViewGroup.LayoutParams.MATCH_PARENT);
        rlp.leftMargin = Style.dp(activity, 16);
        journeyTrip.addView(right, rlp);
        return journeyTrip;
    }

    private View parkedLayout() {
        journeyParked = new LinearLayout(activity);
        journeyParked.setOrientation(LinearLayout.HORIZONTAL);
        journeyParked.setBaselineAligned(false);

        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout line1 = new LinearLayout(activity);
        line1.setGravity(Gravity.CENTER_VERTICAL);
        line1.addView(rowIcon(activity, R.drawable.ic_parking));
        parkedHero = new TextView(activity);
        parkedHero.setTextColor(Style.TEXT);
        parkedHero.setTextSize(30);
        parkedHero.setTypeface(null, Typeface.BOLD);
        parkedHero.setSingleLine(true);
        line1.addView(parkedHero);
        line1.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        parkedCost = new TextView(activity);
        parkedCost.setTextSize(22);
        parkedCost.setTypeface(null, Typeface.BOLD);
        parkedCost.setSingleLine(true);
        parkedCost.setGravity(Gravity.CENTER);
        parkedCost.setMinHeight(Style.dp(activity, 48));
        parkedCost.setMinWidth(Style.dp(activity, 64));
        parkedCost.setPadding(Style.dp(activity, 14), 0, Style.dp(activity, 14), 0);
        parkedCost.setVisibility(View.GONE);
        parkedCost.setOnClickListener(v -> {
            if (parkedStopStartMs <= 0) return;
            ParkingCostDialog.open(activity, parkedStopStartMs, null, null, parkedCostRow, () -> {
                parkedCostFor = -1;
                refresh();
            });
        });
        line1.addView(parkedCost);
        left.addView(line1);

        LinearLayout line2 = new LinearLayout(activity);
        line2.setGravity(Gravity.CENTER_VERTICAL);
        line2.setPadding(0, Style.dp(activity, 8), 0, 0);
        line2.addView(rowIcon(activity, R.drawable.ic_battery));
        parkedBattery = new TextView(activity);
        parkedBattery.setTextColor(Style.TEXT);
        parkedBattery.setTextSize(22);
        parkedBattery.setTypeface(null, Typeface.BOLD);
        parkedBattery.setSingleLine(true);
        line2.addView(parkedBattery);
        line2.addView(new View(activity), new LinearLayout.LayoutParams(Style.dp(activity, 20), 1));
        line2.addView(rowIcon(activity, R.drawable.ic_thermometer));
        parkedTemp = new TempRangeView(activity);
        line2.addView(parkedTemp, new LinearLayout.LayoutParams(0, Style.dp(activity, 32), 1f));
        left.addView(line2);
        journeyParked.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout valet = new LinearLayout(activity);
        valet.setOrientation(LinearLayout.VERTICAL);
        valet.setGravity(Gravity.CENTER);
        valet.setPadding(0, Style.dp(activity, 8), 0, Style.dp(activity, 8));
        GradientDrawable g = Style.card(Style.cardFillColor(), activity);
        g.setStroke(Style.dp(activity, 2), Style.PURPLE);
        valet.setBackground(g);
        ImageView shield = new ImageView(activity);
        shield.setImageResource(R.drawable.ic_shield_car);
        shield.setColorFilter(Style.PURPLE, PorterDuff.Mode.SRC_IN);
        valet.addView(shield, new LinearLayout.LayoutParams(
            Style.dp(activity, 32), Style.dp(activity, 32)));
        TextView label = new TextView(activity);
        label.setText(R.string.valet_short);
        label.setTextColor(Style.TEXT);
        label.setTextSize(16);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setPadding(0, Style.dp(activity, 4), 0, 0);
        valet.addView(label);
        valet.setOnClickListener(v -> {
            if (CarState.isParked()) ValetSession.start(activity);
            refresh();
        });
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
            Style.dp(activity, 140), ViewGroup.LayoutParams.MATCH_PARENT);
        vlp.leftMargin = Style.dp(activity, 16);
        journeyParked.addView(valet, vlp);
        return journeyParked;
    }

    void refresh() {
        if (journeyCard == null) return;
        boolean valet = ValetSession.isActive(activity);
        boolean parked = CarState.isParked();
        boolean driving = !parked && TripSession.isTripActive();
        boolean visible = ComfortCardVisibility.showJourneyCard(
            valet, parked, driveCardEnabled, driving, ChargeSession.isCharging());
        journeyCard.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            if (lastJourneyAvailable) {
                lastJourneyAvailable = false;
                onRepack.run();
            }
            return;
        }

        boolean gray = Prefs.getCardGrayscale(activity);
        tripEff.setGrayscale(gray);
        parkedTemp.setGrayscale(gray);
        boolean parkedView = !valet && !driving;
        journeyParked.setVisibility(parkedView ? View.VISIBLE : View.GONE);
        journeyTrip.setVisibility(parkedView ? View.GONE : View.VISIBLE);
        tripEff.setVisibility(valet ? View.GONE : View.VISIBLE);
        tripValetStop.setVisibility(valet ? View.VISIBLE : View.GONE);
        tripLeftIcon.setVisibility(valet ? View.GONE : View.VISIBLE);
        tripRightIcon.setVisibility(valet ? View.GONE : View.VISIBLE);
        if (valet) {
            bindValet();
        } else if (driving) {
            bindDriving();
        } else {
            bindParked();
        }
        if (!lastJourneyAvailable) {
            lastJourneyAvailable = true;
            onRepack.run();
        }
    }

    private void bindValet() {
        ValetSession.Snapshot s = ValetSession.snapshot(activity);
        tripIcon.setImageResource(R.drawable.ic_shield_car);
        tripIcon.setColorFilter(Style.PURPLE, PorterDuff.Mode.SRC_IN);
        SpannableStringBuilder hero = new SpannableStringBuilder(Style.valueWithUnit(
            String.format(Locale.getDefault(), "%.1f", s.distanceKm), null, "km", Style.UNIT_SCALE_ROW));
        Style.appendUnit(hero, "   " + SessionText.duration(System.currentTimeMillis() - s.startMs)
            + " · " + activity.getString(R.string.session_since, formatClock(s.startMs)), 0.6f);
        tripHero.setText(hero);
        tripLeft.setText(labelled(R.string.session_stat_max_speed,
            Style.valueWithUnit(String.format(Locale.getDefault(), "%.0f", s.maxSpeedKmh), null, "km/h",
                Style.UNIT_SCALE_ROW)));
        tripRight.setText(labelled(R.string.session_stat_max_power, s.maxPowerKw == null
            ? "—"
            : Style.valueWithUnit(String.format(Locale.getDefault(), "%.1f", s.maxPowerKw), null, "kW",
                Style.UNIT_SCALE_ROW)));
    }

    private void bindDriving() {
        tripIcon.setImageResource(R.drawable.ic_car);
        tripIcon.setColorFilter(Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
        CarActor.Reading liveR = CarActor.get(activity).get(TripSession.LIVE_KEY);
        LiveTrip t = liveR.status == CarActor.Reading.Status.OK && liveR.value instanceof LiveTrip
            ? (LiveTrip) liveR.value : LiveTrip.NONE;
        if (!t.isOpen()) {
            tripHero.setText(R.string.value_calculating);
            tripLeft.setText("—");
            tripRight.setText("—");
            tripEff.setValue(Double.NaN, false);
            return;
        }
        SpannableStringBuilder hero = new SpannableStringBuilder(Style.valueWithUnit(
            String.format(Locale.getDefault(), "%.1f", t.distanceKm()), null, "km", Style.UNIT_SCALE_ROW));
        Style.appendUnit(hero, "   " + SessionText.duration(t.drivingMs())
            + " · " + activity.getString(R.string.session_since, formatClock(t.startMs)), 0.6f);
        tripHero.setText(hero);
        if (t.socStart >= 0 && t.socEnd >= 0) {
            tripLeft.setText(Style.percentRange(t.socStart, t.socEnd, Style.UNIT_SCALE_ROW));
        } else {
            tripLeft.setText("—");
        }
        SpannableStringBuilder energy = new SpannableStringBuilder(Style.valueWithUnit(
            String.format(Locale.getDefault(), "%.2f", t.netKwh()), null, "kWh", Style.UNIT_SCALE_ROW));
        Style.appendUnit(energy, " " + activity.getString(R.string.energy_net_short), Style.UNIT_SCALE_ROW);
        tripRight.setText(DailyStatsView.withEnergySourceMark(energy, t.source));
        tripEff.setValue(t.efficiencyKwh100km(),
            t.source == EnergySource.ESTIMATED || t.source == EnergySource.MIXED);
    }

    private void bindParked() {
        ParkingState.Snapshot s = ParkingState.snapshot(activity);
        SpannableStringBuilder hero = new SpannableStringBuilder(s.startMs > 0
            ? SessionText.duration(System.currentTimeMillis() - s.startMs)
            : activity.getString(R.string.value_unavailable));
        if (s.startMs > 0) {
            Style.appendUnit(hero, "   " + activity.getString(R.string.session_since, formatClock(s.startMs)), 0.6f);
        }
        parkedHero.setText(hero);
        updateParkedCost(s.startMs);
        if (s.startSoc != null && s.currentSoc != null) {
            parkedBattery.setText(Style.percentRange(s.startSoc, s.currentSoc, Style.UNIT_SCALE_ROW));
        } else if (s.currentSoc != null) {
            parkedBattery.setText(Style.valueWithUnit(String.valueOf(s.currentSoc), null, "%",
                Style.UNIT_SCALE_ROW));
        } else {
            parkedBattery.setText(R.string.value_unavailable);
        }
        CarActor.Reading trailR = CarActor.get(activity).get(ParkingState.TRAIL_KEY);
        TempTrail trail = trailR.status == CarActor.Reading.Status.OK && trailR.value instanceof TempTrail
            ? (TempTrail) trailR.value : TempTrail.EMPTY;
        Number nowT = cachedNumber("telemetry.outside_temp");
        parkedTemp.setValues(trail.min(), trail.max(), nowT == null ? Float.NaN : nowT.floatValue());
    }

    private void updateParkedCost(long parkStartMs) {
        if (parkedCost == null) return;
        if (parkStartMs <= 0) { parkedCost.setVisibility(View.GONE); return; }
        if (parkStartMs == parkedCostFor) return;
        parkedCostFor = parkStartMs;
        final Context app = activity.getApplicationContext();
        AppExecutors.runIo(() -> {
            long stopStart = ParkingCost.stopStart(app, parkStartMs);
            ParkingCost.Row row = ParkingCost.forGap(app, stopStart, System.currentTimeMillis());
            ui.post(() -> {
                if (parkedCostFor != parkStartMs) return;
                parkedStopStartMs = stopStart;
                parkedCostRow = row;
                if (row != null) {
                    parkedCost.setText(Style.moneyWithUnit(row.cost, Style.ACCENT, Style.UNIT_SCALE_ROW));
                    parkedCost.setTextColor(Style.TEXT);
                } else {
                    SpannableStringBuilder sb = new SpannableStringBuilder("+ ");
                    Style.appendUnit(sb, Prefs.currencySymbol(), 1f);
                    parkedCost.setText(sb);
                    parkedCost.setTextColor(Style.TEXT_DIM);
                }
                parkedCost.setVisibility(View.VISIBLE);
            });
        });
    }

    private CharSequence labelled(int labelRes, CharSequence value) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        Style.appendUnit(sb, activity.getString(labelRes) + " ", 0.68f);
        sb.append(value);
        return sb;
    }

    private Number cachedNumber(String key) {
        CarActor.Reading r = CarActor.get(activity).get(key);
        return r.status == CarActor.Reading.Status.OK && r.value instanceof Number ? (Number) r.value : null;
    }

    private static String formatClock(long ms) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ms));
    }
}
