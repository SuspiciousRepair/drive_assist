package com.geely.drivemem.gesture;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.view.ActionMode;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/**
 * Multi-finger gestures on every Drive Assist screen, with no root.
 *
 * Each of our Activities gets its window's callback wrapped once it is
 * created, so the touch reaches {@link FingerGestures} before the Activity
 * (and before ComfortActivity's Extra dark). From the third finger on the
 * touch is ours: the Activity gets an ACTION_CANCEL, so a finger that landed
 * on a button or on the ruler bar does nothing there, and the rest of the
 * touch never reaches it. One finger passes untouched; two fingers too,
 * unless the owner put an action on a two-finger gesture.
 *
 * On other apps' screens the root reader ({@link TouchDaemon}) does the same
 * job; {@link GestureLink} ignores it while one of our screens is up, so a
 * gesture never runs twice.
 */
public final class GestureWindow implements Window.Callback {
    private static volatile boolean installed = false;

    /** From Application.onCreate. Idempotent. */
    public static synchronized void install(Context ctx) {
        if (installed) return;
        installed = true;
        ((Application) ctx.getApplicationContext()).registerActivityLifecycleCallbacks(
            new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) {
                    Window w = a.getWindow();
                    Window.Callback cb = w == null ? null : w.getCallback();
                    if (cb != null && !(cb instanceof GestureWindow)) w.setCallback(new GestureWindow(a, cb));
                }
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            });
    }

    private final Context ctx;
    private final Window.Callback inner;
    private final FingerGestures gestures = new FingerGestures();
    private boolean on;   // read at each first finger, not on every move

    private GestureWindow(Activity a, Window.Callback inner) {
        this.ctx = a.getApplicationContext();
        this.inner = inner;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        // Off (Config switch, or Valet Mode): every finger goes to the screen as usual.
        if (action == MotionEvent.ACTION_DOWN) {
            on = GestureActions.active(ctx);
            if (on) gestures.setTwoFingers(GestureActions.wantsTwoFingers(ctx));
        }
        if (!on) return inner.dispatchTouchEvent(e);

        int n = e.getPointerCount();
        float x = 0, y = 0;
        for (int i = 0; i < n; i++) { x += e.getX(i); y += e.getY(i); }
        int h = ctx.getResources().getDisplayMetrics().heightPixels;
        float spread = n == 2 ? (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) : 0;
        int r = gestures.feed(action, n, x / n, y / n, spread, h, e.getEventTime());
        if (r == FingerGestures.PASS) return inner.dispatchTouchEvent(e);
        if (r == FingerGestures.CLAIM) {
            MotionEvent c = MotionEvent.obtain(e);
            c.setAction(MotionEvent.ACTION_CANCEL);
            inner.dispatchTouchEvent(c);
            c.recycle();
        } else if (FingerGestures.isGesture(r)) {
            GestureActions.run(ctx, r);
        }
        return true;
    }

    // ---- everything else goes straight through ----
    @Override public boolean dispatchKeyEvent(KeyEvent e) { return inner.dispatchKeyEvent(e); }
    @Override public boolean dispatchKeyShortcutEvent(KeyEvent e) { return inner.dispatchKeyShortcutEvent(e); }
    @Override public boolean dispatchTrackballEvent(MotionEvent e) { return inner.dispatchTrackballEvent(e); }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) { return inner.dispatchGenericMotionEvent(e); }
    @Override public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent e) { return inner.dispatchPopulateAccessibilityEvent(e); }
    @Override public View onCreatePanelView(int f) { return inner.onCreatePanelView(f); }
    @Override public boolean onCreatePanelMenu(int f, Menu m) { return inner.onCreatePanelMenu(f, m); }
    @Override public boolean onPreparePanel(int f, View v, Menu m) { return inner.onPreparePanel(f, v, m); }
    @Override public boolean onMenuOpened(int f, Menu m) { return inner.onMenuOpened(f, m); }
    @Override public boolean onMenuItemSelected(int f, MenuItem i) { return inner.onMenuItemSelected(f, i); }
    @Override public void onWindowAttributesChanged(WindowManager.LayoutParams p) { inner.onWindowAttributesChanged(p); }
    @Override public void onContentChanged() { inner.onContentChanged(); }
    @Override public void onWindowFocusChanged(boolean f) { inner.onWindowFocusChanged(f); }
    @Override public void onAttachedToWindow() { inner.onAttachedToWindow(); }
    @Override public void onDetachedFromWindow() { inner.onDetachedFromWindow(); }
    @Override public void onPanelClosed(int f, Menu m) { inner.onPanelClosed(f, m); }
    @Override public boolean onSearchRequested() { return inner.onSearchRequested(); }
    @Override public boolean onSearchRequested(SearchEvent e) { return inner.onSearchRequested(e); }
    @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback c) { return inner.onWindowStartingActionMode(c); }
    @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback c, int t) { return inner.onWindowStartingActionMode(c, t); }
    @Override public void onActionModeStarted(ActionMode m) { inner.onActionModeStarted(m); }
    @Override public void onActionModeFinished(ActionMode m) { inner.onActionModeFinished(m); }
    @Override public void onPointerCaptureChanged(boolean c) { inner.onPointerCaptureChanged(c); }
    @Override public void onProvideKeyboardShortcuts(java.util.List<android.view.KeyboardShortcutGroup> d, Menu m, int id) {
        inner.onProvideKeyboardShortcuts(d, m, id);
    }
}
