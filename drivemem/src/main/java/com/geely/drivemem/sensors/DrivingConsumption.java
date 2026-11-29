package com.geely.drivemem.sensors;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/** Driving energy and speed buckets from chronological telemetry, including traffic stops. */
public final class DrivingConsumption {
    final double[] spent = new double[4];
    final double[] regen = new double[4];
    final double[] distance = new double[4];
    double totalSpent;
    double totalRegen;
    private double previousOdo = Double.NaN;
    private long previousLegacyTs = -1;
    long measuredSamples;
    long estimatedSamples;

    /** Whether the energy tallied so far came from OBD2, the VHAL SoC-delta
     * estimate, a mix, or no samples with a known source at all (e.g. rows
     * from before the energy_measured column existed). */
    public EnergySource energySource() { return EnergySource.resolve(measuredSamples, estimatedSamples); }

    /** Gross driving energy so far, kWh. */
    public double spentKwh() { return totalSpent; }
    /** Regen recovered while driving so far, kWh. */
    public double regenKwh() { return totalRegen; }

    /** Missing gear only qualifies when speed proves movement; zero speed alone is ambiguous.
     * Gear wins over the charging flag whenever gear is actually known: is_charging is
     * derived from a car property (charge_a) that has been observed to latch at its last
     * reading for hours, including straight through an entire drive (2026-09-14) — trusting
     * it over gear=8 zeroed out real trips' consumption entirely. charging is only the
     * decider when gear itself is missing, the one case a stuck charging read is still the
     * best available signal for "probably parked." */
    static boolean isDriving(Integer gear, double speed, boolean charging) {
        if (gear != null) {
            if (gear == 4) return false;
            return gear == 1 || gear == 2 || gear == 8 || speed > 0;
        }
        if (charging) return false;
        return speed > 0;
    }

    /** Pure row-level driving predicate matching {@link com.geely.drivemem.car.CarDb#DRIVING_ROW_SQL}.
     * Gear wins over is_charging whenever gear is known (gear != 4 is driving,
     * gear == 4 is parked). When gear is missing, not charging indicates driving. */
    public static boolean isDriving(Integer gear, Boolean charging) {
        if (gear != null) return gear != 4;
        return charging == null || !charging;
    }

    public static boolean isDriving(Integer gear, boolean charging) {
        return isDriving(gear, Boolean.valueOf(charging));
    }

    void add(long ts, double odo, double speed, Integer gear, boolean charging,
             double spentKwh, double regenKwh, double powerKw) {
        add(ts, odo, speed, gear, charging, spentKwh, regenKwh, powerKw, null);
    }

    /** Same as the 8-arg add(), plus a per-row measured/estimated tally.
     * energyMeasured mirrors telemetry_sample.energy_measured: 1 = OBD2,
     * 0 = VHAL SoC-delta estimate, null = unknown (e.g. a pre-migration row).
     * Public (not package-private) so CarDb's v22 migration can reuse the
     * exact same driving/hasEnergy accumulation TelemetryRollup uses,
     * instead of a second, drifting copy of that logic in raw SQL, when
     * repairing an already-frozen daily_stat.energy_source after fixing
     * mislabeled telemetry_sample rows. */
    public void add(long ts, double odo, double speed, Integer gear, boolean charging,
             double spentKwh, double regenKwh, double powerKw, Integer energyMeasured) {
        boolean driving = isDriving(gear, speed, charging);
        boolean direct = Double.isFinite(spentKwh) && Double.isFinite(regenKwh);
        boolean legacy = !direct && Double.isFinite(powerKw);
        boolean hasEnergy = direct;
        if (driving && legacy && previousLegacyTs >= 0) {
            long elapsed = ts - previousLegacyTs;
            if (elapsed > 0 && elapsed <= 60_000) {
                double energy = powerKw * elapsed / 3_600_000.0;
                spentKwh = Math.max(0, energy);
                regenKwh = Math.max(0, -energy);
                hasEnergy = true;
            }
        }
        // Never integrate across a parked/charging row or a direct-energy interval.
        previousLegacyTs = driving && legacy ? ts : -1;
        if (driving && hasEnergy) {
            totalSpent += spentKwh;
            totalRegen += regenKwh;
            // A row that fell back to the VHAL SoC-delta estimate but came
            // back at exactly zero (stopped in a driving gear, nothing
            // moved) isn't estimating anything -- resolve() has no
            // tolerance, so even one such row flips an otherwise fully
            // OBD2-measured day/trip to MIXED. Caught 2026-09-24: a day
            // that was 617/619 driving samples cleanly measured still read
            // MIXED because of 2 samples like this.
            boolean nonZeroEnergy = spentKwh != 0 || regenKwh != 0;
            if (energyMeasured != null && (energyMeasured != 0 || nonZeroEnergy)) {
                if (energyMeasured != 0) measuredSamples++;
                else estimatedSamples++;
            }
            if (Double.isFinite(speed) && speed >= 0) {
                int bucket = SpeedBuckets.of(speed);
                double delta = odo - previousOdo;
                if (Double.isFinite(odo) && odo > 0 && delta >= 0 && delta < 50) {
                    distance[bucket] += delta;
                }
                spent[bucket] += spentKwh;
                regen[bucket] += regenKwh;
            }
        }
        // Keep parked baselines so distance is not bridged over excluded samples.
        if (Double.isFinite(odo) && odo > 0) previousOdo = odo;
    }


    /** Driving energy of the telemetry_sample rows matching {@code where},
     * oldest first. The one row loop behind the stats pages and TripSession's
     * replay after a process restart mid-trip. */
    public static DrivingConsumption fromSamples(SQLiteDatabase db, String where, String[] args) {
        DrivingConsumption totals = new DrivingConsumption();
        Cursor c = db.rawQuery(
            "SELECT ts_ms, odo_km, speed_kmh, gear, is_charging, "
          + "       energy_spent_kwh, energy_regen_kwh, instant_power_kw_est, energy_measured, "
          + "       battery_temp_c "
          + "FROM telemetry_sample WHERE " + where + " ORDER BY ts_ms ASC, id ASC", args);
        try {
            while (c.moveToNext()) {
                long ts = c.getLong(0);
                double odo = c.isNull(1) ? Double.NaN : c.getDouble(1);
                double speed = c.isNull(2) ? Double.NaN : c.getDouble(2);
                Integer gear = c.isNull(3) ? null : c.getInt(3);
                boolean charging = !c.isNull(4) && c.getInt(4) != 0;
                double spent = c.isNull(5) ? Double.NaN : c.getDouble(5);
                double regen = c.isNull(6) ? Double.NaN : c.getDouble(6);
                double power = c.isNull(7) ? Double.NaN : c.getDouble(7);
                Integer measured = c.isNull(8) ? null : c.getInt(8);
                // battery_temp_c is OBD2-exclusive (see CarDb's v22 migration
                // comment) -- trust it over a stale/wrongly-set energy_measured
                // flag so a live-path bug self-heals on every read, not just
                // for rows a one-time migration happened to already reach.
                if (!c.isNull(9) && (measured == null || measured == 0)) measured = 1;
                totals.add(ts, odo, speed, gear, charging, spent, regen, power, measured);
            }
        } finally { c.close(); }
        return totals;
    }

    static double per100km(double spent, double regen, double km) {
        return km > 0.2 ? Math.max(0, spent - regen) / km * 100 : 0;
    }

    /** Headline efficiency (kWh/100km) for a drive: net energy (spent minus
     * regen) over the distance. Below zero when regen gave back more than
     * the drive spent (a downhill trip): the battery ended fuller, and the
     * number says so, the same as the trip's net energy and its split.
     * It used to fall back to the gross energy spent there, so a trip with
     * -0.0 kWh net read 121 Wh/km beside a split that added up to -6.
     * 0 means "no value": below the 200m qualifying-distance floor, or no
     * energy at all. Displays test != 0, not > 0.
     *
     * The one formula behind the day overview, every completed trip row, the
     * still-driving trip on the daily stats page, and the live journey card
     * on the home screen -- consolidated 2026-09-13 after it had drifted
     * into four separate copies, one of them (the journey card) missing the
     * regen netting entirely and overstating consumption on any trip with
     * real regen braking. Deliberately NOT the same formula as per100km()
     * above: that one backs the speed-bucket chart, which clamps a
     * net-negative bucket to a plain 0 rather than falling back to gross --
     * a different, equally deliberate choice for a different display.
     */
    public static double efficiencyKwh100km(double distanceKm, double spentKwh, double regenKwh) {
        if (distanceKm <= 0.2) return 0;
        if (!(spentKwh > 0) && !(regenKwh > 0)) return 0;
        return (spentKwh - regenKwh) / distanceKm * 100.0;
    }

    /** Nameplate pack energy, same value ChargeSession uses for time-to-full. */
    public static final double PACK_KWH = 39.6;
    /** Below this, one SoC percent (~0.4 kWh) swamps the result. */
    public static final double CHARGE_BASED_MIN_KM = 50;

    /** Consumption over a period from charging alone, for when there is no
     * driving energy (no OBD2 and no SoC estimate): energy that went in
     * (charge kWh, measured by the car's own charge current x voltage, no
     * dongle needed) plus the net battery drop across the period, over the
     * distance driven. The SoC term is what makes the period's edges line up:
     * without it a charge on Monday for last week's driving would be counted
     * against this week. It also counts energy used while parked (A/C, idle
     * drain), so it reads a bit higher than driving-only figures -- the card
     * labels it as charge-based. Returns 0 when it can't be trusted. */
    public static double chargeBasedKwh100km(double distanceKm, double chargeKwh,
                                             int firstBatteryPct, int lastBatteryPct) {
        if (distanceKm < CHARGE_BASED_MIN_KM) return 0;
        if (firstBatteryPct < 0 || lastBatteryPct < 0) return 0;
        double usedKwh = chargeKwh + (firstBatteryPct - lastBatteryPct) / 100.0 * PACK_KWH;
        if (usedKwh <= 0) return 0;
        double v = usedKwh / distanceKm * 100.0;
        // An EX2 can't sustain these; outside them the inputs are broken
        // (missed charge, odometer jump), not the driving.
        return (v >= 5 && v <= 40) ? v : 0;
    }
}
