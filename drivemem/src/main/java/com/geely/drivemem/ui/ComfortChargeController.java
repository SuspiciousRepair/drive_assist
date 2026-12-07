package com.geely.drivemem.ui;

import com.geely.drivemem.R;
import com.geely.drivemem.car.EntityBus;
import com.geely.drivemem.state.CarState;
import com.geely.drivemem.state.ChargeSession;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Owns the Home screen Charging card: live charging progress and retained
 * finished-charge card with cost entry dialog.
 */
final class ComfortChargeController {
    private final Activity activity;
    private final Handler ui;
    private final Runnable onRepack;
    private final Runnable onJourneyChanged;

    private LinearLayout chargeCard;
    private LinearLayout chargeActiveLayout;
    private ChargeSessionCard chargeCompletedLayout;
    private ImageView chargeActiveIcon;
    private TextView chargeActiveHero, chargeActiveSoc, chargeActiveEnergy;
    private ChargePowerBadgeView chargePowerBadge;
    private ChargeSession.Summary retainedChargeSession;
    private boolean lastChargeAvailable;
    private AlertDialog activeCostDialog;

    private final ChargeSession.ProgressListener chargeListener = new ChargeSession.ProgressListener() {
        @Override public void onProgress(int socStart, int socNow, long startWallMs, long nowWallMs) {
            ui.post(() -> {
                if (ComfortCardVisibility.showActiveCharging(
                        CarState.isParked(), true, ValetSession.isActive(activity))) {
                    showCharging(socStart, socNow, startWallMs, nowWallMs);
                } else {
                    hideCharging();
                }
                onJourneyChanged.run();
            });
        }

        @Override public void onCompleted(ChargeSession.Summary s) {
            ui.post(() -> {
                boolean parked = CarState.isParked();
                boolean costed = ComfortCardVisibility.dismissWhenCosted(s != null, s == null ? null : s.cost);
                if (ComfortCardVisibility.showCompletedCharging(
                        s != null, ValetSession.isActive(activity), parked, costed)) {
                    showCompletedCharging(s);
                } else {
                    if (costed || ComfortCardVisibility.dismissOnLeavingPark(parked, s != null)) {
                        ChargeSession.dismissSession(activity, s.id);
                    }
                    hideCharging();
                }
                onJourneyChanged.run();
            });
        }

        @Override public void onIdle() {
            ui.post(() -> {
                checkRetainedCharge();
                onJourneyChanged.run();
            });
        }
    };

    private final EntityBus.Listener chargeBusListener;

    ComfortChargeController(Activity activity, Handler ui, Runnable onRepack,
                            Runnable onJourneyChanged) {
        this.activity = activity;
        this.ui = ui;
        this.onRepack = onRepack;
        this.onJourneyChanged = onJourneyChanged;
        this.chargeBusListener = (key, reading) -> ui.post(this::checkRetainedCharge);
    }

    LinearLayout buildCard() {
        LinearLayout m = new LinearLayout(activity);
        m.setOrientation(LinearLayout.VERTICAL);
        int pad = Style.dp(activity, 22);
        m.setPadding(pad, pad, pad, pad);
        m.setBackground(Style.card(Style.cardFillColor(), activity));
        m.setVisibility(View.GONE);

        chargeActiveLayout = new LinearLayout(activity);
        chargeActiveLayout.setOnClickListener(v -> activity.startActivity(ChargeDetailActivity.live(activity)));
        chargeActiveLayout.setOrientation(LinearLayout.HORIZONTAL);
        chargeActiveLayout.setBaselineAligned(false);

        LinearLayout activeLeft = new LinearLayout(activity);
        activeLeft.setOrientation(LinearLayout.VERTICAL);
        activeLeft.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout activeLine1 = new LinearLayout(activity);
        activeLine1.setGravity(Gravity.CENTER_VERTICAL);
        chargeActiveIcon = ComfortJourneyController.rowIcon(activity, R.drawable.ic_power_plug);
        activeLine1.addView(chargeActiveIcon);
        chargeActiveHero = new TextView(activity);
        chargeActiveHero.setTextColor(Style.TEXT);
        chargeActiveHero.setTextSize(30);
        chargeActiveHero.setTypeface(null, Typeface.BOLD);
        chargeActiveHero.setSingleLine(true);
        activeLine1.addView(chargeActiveHero,
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        activeLeft.addView(activeLine1);

        LinearLayout activeLine2 = new LinearLayout(activity);
        activeLine2.setGravity(Gravity.CENTER_VERTICAL);
        activeLine2.setPadding(0, Style.dp(activity, 8), 0, 0);
        activeLine2.addView(ComfortJourneyController.rowIcon(activity, R.drawable.ic_battery));
        chargeActiveSoc = ComfortJourneyController.rowValue(activity);
        activeLine2.addView(chargeActiveSoc);
        activeLine2.addView(new View(activity), new LinearLayout.LayoutParams(Style.dp(activity, 20), 1));
        activeLine2.addView(ComfortJourneyController.rowIcon(activity, R.drawable.ic_flash));
        chargeActiveEnergy = ComfortJourneyController.rowValue(activity);
        activeLine2.addView(chargeActiveEnergy);
        activeLeft.addView(activeLine2);

        chargeActiveLayout.addView(activeLeft,
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        chargePowerBadge = new ChargePowerBadgeView(activity);
        LinearLayout.LayoutParams activeRightLp = new LinearLayout.LayoutParams(
            Style.dp(activity, 140), ViewGroup.LayoutParams.MATCH_PARENT);
        activeRightLp.leftMargin = Style.dp(activity, 16);
        chargeActiveLayout.addView(chargePowerBadge, activeRightLp);
        m.addView(chargeActiveLayout);

        chargeCompletedLayout = new ChargeSessionCard(activity);
        chargeCompletedLayout.setVisibility(View.GONE);
        chargeCompletedLayout.setOnOpen(() -> {
            if (retainedChargeSession != null && retainedChargeSession.id > 0) {
                activity.startActivity(ChargeDetailActivity.intent(activity, retainedChargeSession.id));
            }
        });
        chargeCompletedLayout.setOnCost(() -> {
            if (retainedChargeSession != null) {
                activeCostDialog = ChargeCostDialog.show(activity, retainedChargeSession.id,
                    retainedChargeSession.kwh, retainedChargeSession.socStart,
                    retainedChargeSession.socEnd, retainedChargeSession.cost, () -> {
                        retainedChargeSession = ChargeSession.getLatestUndismissed(activity);
                        checkRetainedCharge();
                    }, () -> {
                        if (retainedChargeSession != null) {
                            ChargeSession.dismissSession(activity, retainedChargeSession.id);
                            retainedChargeSession = null;
                        }
                        hideCharging();
                    });
            }
        });
        chargeCompletedLayout.setOnClose(this::dismissFinishedCharge);
        m.addView(chargeCompletedLayout);

        chargeCard = m;
        return m;
    }

    void onResume() {
        ChargeSession.setProgressListener(chargeListener);
        checkRetainedCharge();
        EntityBus.subscribe("charge.cost_updated", chargeBusListener);
        EntityBus.subscribe("charge.dismissed", chargeBusListener);
        EntityBus.subscribe("charge.completed", chargeBusListener);
    }

    void onPause() {
        EntityBus.unsubscribe("charge.cost_updated", chargeBusListener);
        EntityBus.unsubscribe("charge.dismissed", chargeBusListener);
        EntityBus.unsubscribe("charge.completed", chargeBusListener);
        if (activeCostDialog != null && activeCostDialog.isShowing()) {
            try { activeCostDialog.dismiss(); } catch (Throwable ignored) {}
            activeCostDialog = null;
        }
    }

    void onCarStateChanged(boolean parked, boolean valet) {
        if (ComfortCardVisibility.showActiveCharging(parked, ChargeSession.isCharging(), valet)) {
            showCharging(ChargeSession.currentSocStart(), ChargeSession.currentSocEnd(),
                ChargeSession.currentStartWallMs(), System.currentTimeMillis());
        } else if (retainedChargeSession != null && ComfortCardVisibility.showCompletedCharging(
                true, valet, parked,
                ComfortCardVisibility.dismissWhenCosted(true, retainedChargeSession.cost))) {
            showCompletedCharging(retainedChargeSession);
        } else {
            checkRetainedCharge();
        }
    }

    void checkRetainedCharge() {
        boolean valet = ValetSession.isActive(activity);
        if (ComfortCardVisibility.showActiveCharging(
                CarState.isParked(), ChargeSession.isCharging(), valet)) {
            showCharging(ChargeSession.currentSocStart(), ChargeSession.currentSocEnd(),
                ChargeSession.currentStartWallMs(), System.currentTimeMillis());
        } else {
            ChargeSession.Summary s = ChargeSession.getLatestUndismissed(activity);
            boolean parked = CarState.isParked();
            boolean costed = ComfortCardVisibility.dismissWhenCosted(s != null, s == null ? null : s.cost);
            if (ComfortCardVisibility.showCompletedCharging(s != null, valet, parked, costed)) {
                showCompletedCharging(s);
            } else {
                if (costed || ComfortCardVisibility.dismissOnLeavingPark(parked, s != null)) {
                    ChargeSession.dismissSession(activity, s.id);
                    retainedChargeSession = null;
                }
                hideCharging();
            }
        }
    }

    private void showCharging(int socStart, int socNow, long startWallMs, long nowWallMs) {
        if (chargeCard == null) return;
        retainedChargeSession = null;
        boolean wasVisible = lastChargeAvailable;
        lastChargeAvailable = true;
        chargeCard.setVisibility(View.VISIBLE);

        chargeActiveLayout.setVisibility(View.VISIBLE);
        chargeCompletedLayout.setVisibility(View.GONE);

        boolean gray = Prefs.getCardGrayscale(activity);
        boolean dcfc = ChargeSession.currentIsDcfc();
        boolean hasV = ChargeSession.currentHasChargeVoltage();
        int plugIcon = (hasV && dcfc) ? R.drawable.ic_ev_plug_ccs2 : R.drawable.ic_power_plug;
        int plugColor = (!gray && hasV) ? (dcfc ? Style.GOOD : Style.ACCENT) : Style.TEXT_DIM;
        chargeActiveIcon.setImageResource(plugIcon);
        chargeActiveIcon.setColorFilter(plugColor, PorterDuff.Mode.SRC_IN);

        long elapsedMs = Math.max(0, nowWallMs - startWallMs);
        SpannableStringBuilder hero = new SpannableStringBuilder(
            Style.durationWithUnits(elapsedMs, Style.UNIT_SCALE_ROW));
        Long remainingMs = ChargeSession.estimateRemainingMs(socNow, elapsedMs);
        String status;
        if (socNow >= 100) {
            status = activity.getString(R.string.charge_card_ready);
        } else if (remainingMs != null) {
            status = activity.getString(
                R.string.charge_card_remaining_short, SessionText.duration(remainingMs));
        } else if (elapsedMs < 35_000) {
            status = activity.getString(R.string.charge_card_calculating);
        } else {
            status = "";
        }
        if (!status.isEmpty()) {
            Style.appendUnit(hero, "   " + status, 0.6f);
        }
        chargeActiveHero.setText(hero);

        if (socStart >= 0 && socNow >= 0) {
            chargeActiveSoc.setText(Style.percentRange(socStart, socNow, Style.UNIT_SCALE_ROW));
        } else if (socNow >= 0) {
            chargeActiveSoc.setText(Style.valueWithUnit(
                String.valueOf(socNow), null, "%", Style.UNIT_SCALE_ROW));
        } else {
            chargeActiveSoc.setText(R.string.value_unavailable);
        }

        double kwh = Math.max(0.0, ChargeSession.currentKwh());
        chargeActiveEnergy.setText(Style.valueWithUnit(
            String.format(Locale.getDefault(), "+%.1f", kwh), null, "kWh", Style.UNIT_SCALE_ROW));

        chargePowerBadge.setGrayscale(gray);
        chargePowerBadge.setPower(
            ChargeSession.currentPowerKw(), dcfc, hasV, ChargeSession.currentPowerCurveKw());

        if (!wasVisible) onRepack.run();
    }

    private void showCompletedCharging(ChargeSession.Summary s) {
        if (chargeCard == null || s == null) return;
        retainedChargeSession = s;
        boolean wasVisible = lastChargeAvailable;
        lastChargeAvailable = true;
        chargeCard.setVisibility(View.VISIBLE);

        chargeActiveLayout.setVisibility(View.GONE);
        chargeCompletedLayout.setVisibility(View.VISIBLE);
        chargeCompletedLayout.bind(s, Prefs.getCardGrayscale(activity), false);

        if (!wasVisible) onRepack.run();
    }

    private void dismissFinishedCharge() {
        ChargeSession.Summary s = retainedChargeSession;
        if (s != null) ChargeSession.dismissSession(activity, s.id);
        retainedChargeSession = null;
        hideCharging();
        onJourneyChanged.run();
    }

    private void hideCharging() {
        if (chargeCard == null || !lastChargeAvailable) return;
        lastChargeAvailable = false;
        chargeCard.setVisibility(View.GONE);
        onRepack.run();
    }
}
