package com.geely.drivemem.state;

/** "Home Assistant 1..4": actions the car only announces. A gesture or a
 * Climate card button set to one of them sends one MQTT message, and a Home
 * Assistant automation decides what it means (lights, a door, a scene).
 *
 * The same shape as GateState's sender: callers only post, and MqttReporter
 * publishes on its own thread. */
public final class HaAction {
    /** How many there are. */
    public static final int SLOTS = 4;

    public interface Sender { void send(String payload); }

    private static volatile Sender sender;

    public static void setSender(Sender s) { sender = s; }

    public static void clearSender(Sender s) { if (sender == s) sender = null; }

    private static volatile Runnable onNotSent;

    /** The screen that wants to say "not sent" (null to stop). */
    public static void setOnNotSent(Runnable r) { onNotSent = r; }

    /** MqttReporter: the broker did not take a message of {@link #fire}. */
    public static void notSent() {
        Runnable r = onNotSent;
        if (r != null) r.run();
    }

    /** What goes on the wire: "2" for a tap, a pinch or a button; "2_up" for
     * a swipe up or right, "2_down" for a swipe down or left. */
    public static String payload(int slot, int step) {
        return step > 0 ? slot + "_up" : step < 0 ? slot + "_down" : String.valueOf(slot);
    }

    /** step 0 is a press; +1 / -1 is a swipe (more / less).
     * The message is sent on MqttReporter's thread; when there is no
     * broker to take it, {@link #notSent} says so. */
    public static void fire(int slot, int step) {
        if (slot < 1 || slot > SLOTS) return;
        Sender s = sender;
        if (s == null) { notSent(); return; }
        s.send(payload(slot, step));
    }

    private HaAction() {}
}
