package com.geely.drivemem.art;

import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.ui.ComfortActivity;

import android.content.Context;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.View;

// Base of the panel arts (a skyline in Geely/Claro/Neon, the vaporwave scene
// in Noturno). Handles what they all need and none should reimplement:
//
// 1. The PEDAL (`accel`): positive = the motor pushing the car faster,
//    negative = regenerating. From the drive motor's real power when the CAN
//    reader gives it (setDrivePower, MotorPedal): that arrives the moment the
//    foot moves. Without it, derived from the speed — the car exposes no
//    accelerometer, so the change in the speed we read is the signal, half a
//    second to two seconds late.
//
// 2. FIXED TIME STEP. Integrating "once per frame" ties the animation to the
//    frame rate: on a head unit that throttles on temperature and drops to
//    30 fps the scene starts moving at half speed. Here the clock is in charge
//    — steps() says how many 1/60 s steps fit since the last frame.
public abstract class ArtView extends View {
    protected static final float STEP_S = 1f / 60f;   // fixed physics step
    private static final float STEP_MS  = 1000f / 60f;
    private static final float MAX_ACC_MS = 250f;     // coming back from a pause must not "teleport" the scene

    private static final float ACCEL_REF = MotorPedal.FULL_KMH_S;   // km/h per s = full deflection

    protected float speedKmh = 0f;
    protected float accel = 0f;      // -1..1 (negative = braking / regen)

    private long lastSpeedT = 0L;     // start of the acceleration window
    private float refKmh = 0f;        // speed at that start
    private long lastStepT = 0L;
    private float accMs = 0f;

    public ArtView(Context c) {
        super(c);
        dens = c.getResources().getDisplayMetrics().density;
    }

    protected final float dens;

    // Speed in km/h. From CAN on every change (~10 Hz while moving) when the
    // CAN reader is live, else ComfortActivity's 1 s VHAL poll. The speed is
    // used as it arrives; the ACCELERATION is taken over at least ACCEL_WIN_MS,
    // because at 10 Hz one step of the CAN speed (0.056 km/h) in 0.1 s already
    // reads as 0.56 km/h/s and the wheel glow would flicker on noise. At 1 Hz
    // every sample clears the window, which is the old behaviour.
    private static final long ACCEL_WIN_MS = 500L;

    public void setSpeed(float kmh) {
        if (kmh < 0) kmh = 0;
        long now = SystemClock.uptimeMillis();
        // The motor's power is known: the pedal is that, at this speed.
        if (driveKw != null) accel = MotorPedal.of(driveKw, kmh);
        else if (lastSpeedT == 0) { lastSpeedT = now; refKmh = kmh; }
        else if (now - lastSpeedT >= ACCEL_WIN_MS) {
            float dt = (now - lastSpeedT) / 1000f;
            float a = (kmh - refKmh) / dt;                        // km/h per second
            accel = Math.max(-1f, Math.min(1f, a / ACCEL_REF));
            lastSpeedT = now;
            refKmh = kmh;
        }
        speedKmh = kmh;
        // THE POLL MUST NOT WAKE THE SCENE. It arrives at 1 Hz, INCLUDING WITH
        // THE CAR STOPPED, and an unconditional invalidate here used to redraw
        // everything — sky, stars, sun, city plate, ground, ~240 grid lines,
        // scrim, window — once per second in the garage. That cancelled out the
        // rule from section 6 of ARTE.md from the outside: the scene would
        // freeze and the poll would unfreeze it right afterwards.
        //
        // Here we only KICK OFF the chain of frames; what keeps it alive is
        // onDraw itself, for as long as there is something to animate.
        // `wasMoving` delivers the DECELERATION: without it, the last poll
        // (already at zero) would wake nobody and the ground would stay frozen
        // still running.
        kick();
    }

    private void kick() {
        boolean moving = speedKmh > 0.5f || Math.abs(accel) > 0.04f;
        if (moving || wasMoving) requestFrame();
        wasMoving = moving;
    }

    private boolean wasMoving = false;

    // Every "draw me again" of the animation goes through here, so an art can
    // limit its own frame rate in one place. Default: the next display frame.
    protected void requestFrame() { postInvalidateOnAnimation(); }

    // The drive motor's real power in kW (+ pushing, - regenerating), from
    // CAN on every change; null = not known (the CAN reader is off or not
    // live). While it is known the pedal comes from it, with no wait for the
    // speed to change; when it goes away the speed takes over again, with a
    // fresh window. Like the speed, it only kicks the frames off.
    private Float driveKw;

    public void setDrivePower(Float kw) {
        if (kw == null) {
            if (driveKw == null) return;
            driveKw = null;
            accel = 0f;
            lastSpeedT = 0L;
        } else {
            driveKw = kw;
            accel = MotorPedal.of(kw, speedKmh);
        }
        kick();
    }

    // cabin ambient light colour; each art decides whether to use it
    public abstract void setAmbient(int rgb);

    // Cabin light BRIGHTNESS, raw from the car: 0..CarAccess.AMBIENT_BRIGHT_MAX
    // (20). Same contract as setAmbient — the art gets the raw value and decides.
    // Noturno ignores it; the skyline themes turn it into transparency, so a
    // driver who keeps the cabin light low gets a city that sinks into the
    // background instead of a decoration they did not ask for.
    public void setAmbientBrightness(int level) {}

    // Brake pedal, from the hub's can.brake (only while the CAN reader is on;
    // unknown = released). Same contract as setAmbient — the art decides what
    // to do with it. Noturno lights the car's brake lamps.
    protected boolean braking = false;

    public void setBraking(boolean on) {
        if (on == braking) return;
        braking = on;
        requestFrame();
    }

    // Calibrated car-frame acceleration in g (+fwd, +right, +up), from the
    // head-unit accelerometer (ImuHub). Only drives motion while moving;
    // STOPPED, IT STOPS still holds.
    protected float imuFwdG = 0f, imuLatG = 0f, imuVertG = 0f;

    public void setImu(float axG, float ayG, float azG) {
        imuFwdG  = Float.isFinite(axG) ? Math.max(-2.0f, Math.min(2.0f, axG)) : 0f;
        imuLatG  = Float.isFinite(ayG) ? Math.max(-1.5f, Math.min(1.5f, ayG)) : 0f;
        imuVertG = Float.isFinite(azG) ? Math.max(-2.5f, Math.min(2.5f, azG)) : 0f;
        if (speedKmh > 0.5f) kick();
    }

    // Does the art occupy the WHOLE SCREEN (behind the controls) or only the
    // right-hand third? The art itself answers, not the Activity: a scene that
    // full-bleeds needs to know this in order to paint its own scrim on the
    // left side, and one that does not full-bleed would have no way to. Default:
    // confined.
    //
    // Confined (false) is a no-op today. The panel is now a flowing card, not
    // a fixed column, so only fullBleed=true art is displayed. The hook is left
    // in place for potential future use.
    public boolean fullBleed() { return false; }

    // The HA panel is now an ordinary card that can be overlaid. onHidden() still
    // serves as a generic "this view stopped being visible" hook for settling
    // animators (e.g., Skyline.settle()).
    @Override protected void onWindowVisibilityChanged(int vis) {
        super.onWindowVisibilityChanged(vis);
        if (vis == VISIBLE) return;
        onHidden();
    }

    protected void onHidden() {}

    // how many STEP_S steps have passed since the previous frame
    protected int steps() {
        long now = SystemClock.uptimeMillis();
        if (lastStepT == 0) { lastStepT = now; return 1; }
        accMs += now - lastStepT;
        lastStepT = now;
        if (accMs > MAX_ACC_MS) accMs = MAX_ACC_MS;
        int n = (int) (accMs / STEP_MS);
        accMs -= n * STEP_MS;
        return n;
    }
}
