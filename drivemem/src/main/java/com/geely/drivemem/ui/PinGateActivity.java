package com.geely.drivemem.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.geely.drivemem.R;
import com.geely.drivemem.util.SecurityLock;
import com.geely.drivemem.util.Style;

/** The PIN page: a full page of its own with the keypad, shown before a
 * locked page (Config). It is a page and not a dialog, so nothing of the
 * page it guards is on the screen while it asks.
 *
 * The locked page starts it for a result: RESULT_OK = unlocked (right PIN,
 * PIN reset, or a trusted signal that came while the keypad was up), anything
 * else = the user left. */
public final class PinGateActivity extends Activity {
    static final String EXTRA_TITLE = "title";
    /** How often the page looks for a trusted signal while it waits. */
    private static final long PRESENCE_POLL_MS = 2_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable presencePoll = new Runnable() {
        @Override public void run() {
            // Cached: the check itself runs on a worker thread.
            if (SecurityLock.trustedPresenceCached(PinGateActivity.this)) {
                unlocked();
                return;
            }
            handler.postDelayed(this, PRESENCE_POLL_MS);
        }
    };

    static Intent intent(Activity from, int titleRes) {
        return new Intent(from, PinGateActivity.class).putExtra(EXTRA_TITLE, titleRes);
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Style.load(this);                 // before any View
        Style.edgeToEdge(this);
        int titleRes = getIntent().getIntExtra(EXTRA_TITLE, R.string.sec_unlock_settings);

        FrameLayout page = new FrameLayout(this);
        page.setBackground(Style.screenBg());
        page.addView(PinDialog.unlockCard(this, titleRes, this::unlocked, this::finish),
            new FrameLayout.LayoutParams(Style.dp(this, 440),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        setContentView(page);
    }

    @Override protected void onStart() {
        super.onStart();
        handler.postDelayed(presencePoll, PRESENCE_POLL_MS);
    }

    @Override protected void onStop() {
        super.onStop();
        handler.removeCallbacks(presencePoll);
    }

    private void unlocked() {
        setResult(RESULT_OK);
        finish();
    }
}
