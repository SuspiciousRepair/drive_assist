package com.geely.drivemem.ui;

import com.geely.drivemem.R;
import com.geely.drivemem.car.CarAccess;
import com.geely.drivemem.state.MusicState;
import com.geely.drivemem.state.ValetSession;
import com.geely.drivemem.util.AppExecutors;
import com.geely.drivemem.util.BigToast;
import com.geely.drivemem.util.CarMediaSessions;
import com.geely.drivemem.util.CoverCache;
import com.geely.drivemem.util.Lrc;
import com.geely.drivemem.util.LyricSync;
import com.geely.drivemem.util.LyricsClient;
import com.geely.drivemem.util.OemSound;
import com.geely.drivemem.util.Prefs;
import com.geely.drivemem.util.Style;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Owns the Home screen Music card (compact &amp; large artwork variants),
 * two-column Lyrics Jumbo view, lyric sync editor, and background cover art loading.
 */
final class ComfortMusicController {
    interface PanelCheck {
        boolean isPanelVisible();
    }

    private static final long COVER_KEEP_MS = 5000;
    private static final int LYRIC_NOW_SLOT = 1;
    private static final long LYRICS_LEAD_MS = 400;
    private static final long LYRICS_TICK_MS = 250;
    private static final long LYRICS_SLIDE_MS = 350;

    private final Activity activity;
    private final Handler ui;
    private final Runnable onRepack;
    private final PanelCheck panelCheck;
    private final boolean musicLargeCardAtBuild;
    private final boolean eqAvailable;

    private LinearLayout musicCard;
    private ImageView musicArtView;
    private ImageView musicArtBgView;
    private TextView musicTitleView, musicArtistView;
    private boolean lastMusicAvailable;
    private String lastMusicArtUrl;
    private String lastMusicCover;

    private LinearLayout musicJumbo;
    private LinearLayout jumboHeader;
    private ImageView jumboArtView;
    private TextView jumboTitleView, jumboArtistView, jumboAlbumView;
    private final List<View> lyricsOpenButtons = new ArrayList<>();
    private final List<ImageView> playPauseIcons = new ArrayList<>();
    private TextView playPauseLabel;

    private boolean lyricsOpen;
    private boolean lyricsEnabled;
    private int lyricsAskedCols;
    private boolean lyricsWantedAtPack;
    private final TextView[] lyricSlots = new TextView[4];
    private Lrc lyricsTickLines;
    private int lyricIndex = Integer.MIN_VALUE;
    private int plainIndex;
    private ImageView untimedIcon;
    private ImageView lyricsLockIcon, lyricsResetIcon;
    private View lyricSlotsBox;
    private ScrollView syncScroll;
    private LinearLayout syncList;
    private boolean lyricsSyncing;
    private String syncTrack;
    private LyricSync syncNow = LyricSync.NONE;
    private Lrc syncRaw, syncLines;
    private Lrc syncListRaw;

    private final MusicState.Listener musicListener;

    private final Runnable lyricsTick = new Runnable() {
        @Override public void run() {
            if (!lyricsShown()) return;
            Lrc lines = shownLyrics();
            if (untimedIcon != null) {
                untimedIcon.setVisibility(lines != null && !lines.timed() ? View.VISIBLE : View.GONE);
            }
            boolean timed = lines != null && lines.timed();
            if (!timed && lyricsSyncing) applyLyricsSyncing(false);
            if (lyricsLockIcon != null) lyricsLockIcon.setVisibility(timed ? View.VISIBLE : View.GONE);
            if (lyricsResetIcon != null) {
                lyricsResetIcon.setVisibility(lyricsSyncing && !syncNow.isEmpty() ? View.VISIBLE : View.GONE);
            }
            if (lines == null && lyricsTickLines != null) {
                lyricsTickLines = null;
                showLyricLines(null, 0, 0);
            }
            if (lines != null) {
                if (lines != lyricsTickLines) plainIndex = 0;
                int i;
                if (lines.timed()) {
                    long pos = MusicState.positionNowMs(SystemClock.elapsedRealtime())
                        + (lyricsSyncing ? 0 : LYRICS_LEAD_MS);
                    i = lines.indexAt(pos);
                } else {
                    i = plainIndex;
                }
                if (lines != lyricsTickLines || i != lyricIndex) {
                    int step = lines == lyricsTickLines && lyricIndex != Integer.MIN_VALUE ? i - lyricIndex : 0;
                    lyricsTickLines = lines;
                    lyricIndex = i;
                    if (lyricsSyncing) showSyncList(i); else showLyricLines(lines, i, step);
                }
            }
            ui.postDelayed(this, LYRICS_TICK_MS);
        }
    };

    ComfortMusicController(Activity activity, Handler ui, Runnable onRepack, PanelCheck panelCheck) {
        this.activity = activity;
        this.ui = ui;
        this.onRepack = onRepack;
        this.panelCheck = panelCheck;
        this.musicLargeCardAtBuild = Prefs.getMusicLargeCard(activity);
        this.lyricsEnabled = Prefs.getLyricsSearch(activity);
        this.lyricsOpen = Prefs.getLyricsOpen(activity);
        this.eqAvailable = OemSound.intent(activity) != null;
        this.musicListener = (playing, title, artist, artUrl) ->
            ui.post(() -> {
                boolean available = ComfortCardVisibility.showMusicCard(title, ValetSession.isActive(activity));
                if (musicCard != null) musicCard.setVisibility(available ? View.VISIBLE : View.GONE);
                refreshPlayPause();
                if (available) {
                    showMusicText(title, artist);
                    showMusicArt();
                    requestLyrics();
                }
                if (available != lastMusicAvailable) {
                    lastMusicAvailable = available;
                    onRepack.run();
                    refreshLyricsButtons();
                } else {
                    refreshLyrics();
                }
            });
    }

    LinearLayout buildCard() {
        musicCard = musicLargeCardAtBuild ? musicCardLarge() : musicCardSmall();
        musicJumbo = buildJumbo();
        return musicCard;
    }

    LinearLayout cardView() {
        return musicCard;
    }

    boolean needsRecreateOnResume() {
        return Prefs.getMusicLargeCard(activity) != musicLargeCardAtBuild;
    }

    void clearLyricsAsk() {
        lyricsAskedCols = 0;
    }

    boolean preparePack() {
        boolean jumbo = lyricsWanted();
        lyricsWantedAtPack = jumbo;
        return jumbo;
    }

    boolean placeJumbo(LinearLayout columns, int usedColumns, int colW, int availH) {
        boolean placed = ComfortCardVisibility.jumboPlaced(usedColumns, lyricsAskedCols);
        lyricsAskedCols = ComfortCardVisibility.jumboAskAfterPack(usedColumns, lyricsAskedCols);
        if (!placed) return false;
        detachJumbo();
        int gapH = Style.dp(activity, Style.COLUMN_GAP_DP);
        int span = ComfortCardVisibility.JUMBO_COLUMNS;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            span * colW + (span - 1) * gapH, availH);
        while (columns.getChildCount() > 1) columns.removeViewAt(Style.RHD ? 0 : 1);
        if (Style.RHD) {
            if (columns.getChildCount() > 0) lp.rightMargin = gapH;
            columns.addView(musicJumbo, 0, lp);
        } else {
            if (columns.getChildCount() > 0) lp.leftMargin = gapH;
            columns.addView(musicJumbo, lp);
        }
        setLyricsVisible(true);
        return true;
    }

    void detachJumbo() {
        if (musicJumbo == null) return;
        ViewGroup old = (ViewGroup) musicJumbo.getParent();
        if (old != null) old.removeView(musicJumbo);
        setLyricsVisible(false);
    }

    void applyValetState(boolean valet) {
        boolean musicNow = ComfortCardVisibility.showMusicCard(MusicState.title(), valet);
        if (musicCard != null) musicCard.setVisibility(musicNow ? View.VISIBLE : View.GONE);
        if (musicNow) {
            showMusicText(MusicState.title(), MusicState.artist());
            showMusicArt();
        }
        lastMusicAvailable = musicNow;
    }

    void onResume() {
        MusicState.setListener(musicListener);
        refreshPlayPause();
        boolean nowMusicAvailable = ComfortCardVisibility.showMusicCard(
            MusicState.title(), ValetSession.isActive(activity));
        if (musicCard != null) musicCard.setVisibility(nowMusicAvailable ? View.VISIBLE : View.GONE);
        lyricsEnabled = Prefs.getLyricsSearch(activity);
        lyricsOpen = Prefs.getLyricsOpen(activity);
        refreshLyricsButtons();
        if (nowMusicAvailable) {
            showMusicText(MusicState.title(), MusicState.artist());
            showMusicArt();
            requestLyrics();
        }
        if (nowMusicAvailable != lastMusicAvailable) {
            lastMusicAvailable = nowMusicAvailable;
            onRepack.run();
        } else {
            refreshLyrics();
        }
        if (lyricsShown()) setLyricsVisible(true);
    }

    void onPause() {
        ui.removeCallbacks(lyricsTick);
        MusicState.setListener(null);
    }

    private LinearLayout musicCardSmall() {
        LinearLayout m = new LinearLayout(activity);
        m.setOrientation(LinearLayout.VERTICAL);
        int pad = Style.dp(activity, 26);
        m.setPadding(pad, pad, pad, pad);
        m.setBackground(Style.card(Style.cardFillColor(), activity));
        m.setVisibility(View.GONE);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        musicArtView = new ImageView(activity);
        musicArtView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int artSize = Style.dp(activity, 80);
        musicArtView.setLayoutParams(new LinearLayout.LayoutParams(artSize, artSize));
        musicArtView.setBackground(Style.tile(activity));
        musicArtView.setOnLongClickListener(this::reloadMusicArt);
        musicArtView.setClipToOutline(true);
        final int artRadius = Style.dp(activity, Style.RADIUS_DP - 8);
        musicArtView.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), artRadius);
            }
        });
        row.addView(musicArtView);

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setGravity(Gravity.CENTER_VERTICAL);
        musicTitleView = new TextView(activity);
        musicTitleView.setTextColor(Style.TEXT);
        musicTitleView.setTextSize(25);
        musicTitleView.setTypeface(null, Typeface.BOLD);
        musicTitleView.setMaxLines(1);
        musicTitleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(musicTitleView);
        musicArtistView = new TextView(activity);
        musicArtistView.setTextColor(Style.TEXT_DIM);
        musicArtistView.setTextSize(20);
        musicArtistView.setMaxLines(1);
        musicArtistView.setEllipsize(TextUtils.TruncateAt.END);
        musicArtistView.setPadding(0, Style.dp(activity, 4), 0, 0);
        textCol.addView(musicArtistView);
        LinearLayout.LayoutParams textLp =
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textLp.leftMargin = Style.dp(activity, 18);
        row.addView(textCol, textLp);
        ImageView gear = soundGear(false);
        if (gear != null) {
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                Style.dp(activity, 48), Style.dp(activity, 48));
            gLp.gravity = Gravity.TOP;
            gLp.leftMargin = Style.dp(activity, 8);
            row.addView(gear, gLp);
        }
        m.addView(row);
        Style.gap(m, activity, 18);

        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.addView(iconTile(R.drawable.ic_media_prev, MusicState::previous), tileLp(76, 0));
        btnRow.addView(playPauseTile(), tileLp(76, 14));
        btnRow.addView(iconTile(R.drawable.ic_media_next, MusicState::next), tileLp(76, 14));
        ImageView lyr = new ImageView(activity);
        lyr.setImageResource(R.drawable.ic_lyrics);
        lyr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int lp = Style.dp(activity, 20);
        lyr.setPadding(lp, lp, lp, lp);
        lyr.setBackground(Style.tile(activity));
        lyr.setColorFilter(Style.TEXT, PorterDuff.Mode.SRC_IN);
        lyr.setOnClickListener(v -> openLyrics());
        lyricsOpenButtons.add(lyr);
        btnRow.addView(lyr, tileLp(76, 14));
        m.addView(btnRow);
        return m;
    }

    private LinearLayout musicCardLarge() {
        LinearLayout m = new LinearLayout(activity);
        m.setOrientation(LinearLayout.VERTICAL);
        m.setBackground(Style.card(Style.cardFillColor(), activity));
        m.setVisibility(View.GONE);
        m.setClipToOutline(true);
        final int outerRadius = Style.dp(activity, Style.RADIUS_DP);
        m.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), outerRadius);
            }
        });

        FrameLayout artFrame = new FrameLayout(activity);
        artFrame.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        musicArtBgView = new ImageView(activity);
        musicArtBgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artFrame.addView(musicArtBgView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(activity, 200)));

        View bgDim = new View(activity);
        bgDim.setBackgroundColor(0x66000000);
        artFrame.addView(bgDim, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(activity, 200)));

        musicArtView = new ImageView(activity);
        musicArtView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        musicArtView.setAdjustViewBounds(true);
        musicArtView.setMinimumHeight(Style.dp(activity, 200));
        musicArtView.setMaxHeight(Style.dp(activity, 280));
        musicArtView.setBackground(Style.tile(activity));
        musicArtView.setOnLongClickListener(this::reloadMusicArt);
        artFrame.addView(musicArtView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final View bgDimRef = bgDim;
        musicArtView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> {
            int h = b - t;
            if (h <= 0) return;
            ViewGroup.LayoutParams bgLp = musicArtBgView.getLayoutParams();
            if (bgLp.height != h) { bgLp.height = h; musicArtBgView.setLayoutParams(bgLp); }
            ViewGroup.LayoutParams dimLp = bgDimRef.getLayoutParams();
            if (dimLp.height != h) { dimLp.height = h; bgDimRef.setLayoutParams(dimLp); }
        });

        View scrim = new View(activity);
        GradientDrawable scrimBg = new GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0x00000000, 0x80000000, 0xD0000000, 0xF0000000, 0xF7000000});
        scrim.setBackground(scrimBg);
        FrameLayout.LayoutParams scrimLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Style.dp(activity, 170));
        scrimLp.gravity = Gravity.BOTTOM;
        artFrame.addView(scrim, scrimLp);

        LinearLayout caption = new LinearLayout(activity);
        caption.setOrientation(LinearLayout.VERTICAL);
        caption.setBackgroundColor(0xE6000000);
        int capPad = Style.dp(activity, 22);
        caption.setPadding(capPad, Style.dp(activity, 10), capPad, Style.dp(activity, 18));
        FrameLayout.LayoutParams capLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        capLp.gravity = Gravity.BOTTOM;
        musicTitleView = new TextView(activity);
        musicTitleView.setTextColor(0xFFFFFFFF);
        musicTitleView.setTextSize(25);
        musicTitleView.setTypeface(null, Typeface.BOLD);
        musicTitleView.setMaxLines(1);
        musicTitleView.setEllipsize(TextUtils.TruncateAt.END);
        caption.addView(musicTitleView);
        musicArtistView = new TextView(activity);
        musicArtistView.setTextColor(0xFFC7CCD1);
        musicArtistView.setTextSize(18);
        musicArtistView.setMaxLines(1);
        musicArtistView.setEllipsize(TextUtils.TruncateAt.END);
        musicArtistView.setPadding(0, Style.dp(activity, 4), 0, 0);
        caption.addView(musicArtistView);
        artFrame.addView(caption, capLp);

        ImageView gear = soundGear(true);
        if (gear != null) {
            FrameLayout.LayoutParams gLp = new FrameLayout.LayoutParams(
                Style.dp(activity, 52), Style.dp(activity, 52), Gravity.TOP | Gravity.END);
            gLp.topMargin = Style.dp(activity, 12);
            gLp.rightMargin = Style.dp(activity, 12);
            artFrame.addView(gear, gLp);
        }
        m.addView(artFrame);

        LinearLayout btnBand = new LinearLayout(activity);
        btnBand.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
            Style.dp(activity, 1), ViewGroup.LayoutParams.MATCH_PARENT);
        divLp.topMargin = Style.dp(activity, 14);
        divLp.bottomMargin = Style.dp(activity, 14);
        btnBand.addView(iconHalf(activity.getString(R.string.music_prev_label),
                R.drawable.ic_media_prev, MusicState::previous),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnBand.addView(bandDivider(), new LinearLayout.LayoutParams(divLp));
        LinearLayout playHalf = iconHalf(activity.getString(R.string.music_play_label),
            R.drawable.ic_media_play, MusicState::playPause);
        playPauseIcons.add((ImageView) playHalf.getChildAt(0));
        playPauseLabel = (TextView) playHalf.getChildAt(1);
        btnBand.addView(playHalf, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnBand.addView(bandDivider(), new LinearLayout.LayoutParams(divLp));
        btnBand.addView(iconHalf(activity.getString(R.string.music_skip_label),
                R.drawable.ic_media_next, MusicState::next),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View divider2 = bandDivider();
        btnBand.addView(divider2, new LinearLayout.LayoutParams(divLp));
        LinearLayout lyrHalf = iconHalf(activity.getString(R.string.music_lyrics_label),
            R.drawable.ic_lyrics, this::openLyrics);
        lyricsOpenButtons.add(lyrHalf);
        lyricsOpenButtons.add(divider2);
        btnBand.addView(lyrHalf, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        m.addView(btnBand);
        return m;
    }

    private LinearLayout buildJumbo() {
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(Style.card(Style.cardFillColor(), activity));
        outer.setClipToOutline(true);
        final int radius = Style.dp(activity, Style.RADIUS_DP);
        outer.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });

        jumboHeader = new LinearLayout(activity);
        jumboHeader.setOrientation(LinearLayout.HORIZONTAL);
        jumboHeader.setGravity(Gravity.CENTER_VERTICAL);
        int hp = Style.dp(activity, 22);
        jumboHeader.setPadding(hp, hp, hp, hp);
        jumboArtView = new ImageView(activity);
        jumboArtView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        jumboArtView.setBackground(Style.tile(activity));
        jumboArtView.setOnLongClickListener(this::reloadMusicArt);
        jumboArtView.setClipToOutline(true);
        final int artRadius = Style.dp(activity, Style.RADIUS_DP - 8);
        jumboArtView.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), artRadius);
            }
        });
        int art = Style.dp(activity, 140);
        jumboHeader.addView(jumboArtView, new LinearLayout.LayoutParams(art, art));

        LinearLayout info = new LinearLayout(activity);
        info.setOrientation(LinearLayout.VERTICAL);
        jumboTitleView = headerText(32, true);
        jumboArtistView = headerText(24, false);
        jumboAlbumView = headerText(20, false);
        jumboArtistView.setPadding(0, Style.dp(activity, 6), 0, 0);
        jumboAlbumView.setPadding(0, Style.dp(activity, 4), 0, 0);
        info.addView(jumboTitleView);
        info.addView(jumboArtistView);
        info.addView(jumboAlbumView);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.leftMargin = Style.dp(activity, 26);
        jumboHeader.addView(info, infoLp);

        untimedIcon = new ImageView(activity);
        untimedIcon.setImageResource(R.drawable.ic_lyrics_untimed);
        untimedIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        untimedIcon.setColorFilter(Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
        int up = Style.dp(activity, 10);
        untimedIcon.setPadding(up, up, up, up);
        untimedIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
            Style.dp(activity, 52), Style.dp(activity, 52));
        uLp.gravity = Gravity.TOP;
        jumboHeader.addView(untimedIcon, uLp);

        lyricsResetIcon = headerIcon(R.drawable.ic_sync_reset);
        lyricsResetIcon.setOnClickListener(v -> resetLyricSync());
        jumboHeader.addView(lyricsResetIcon, headerIconLp());
        lyricsLockIcon = headerIcon(R.drawable.ic_lock);
        lyricsLockIcon.setOnClickListener(v -> setLyricsSyncing(!lyricsSyncing));
        jumboHeader.addView(lyricsLockIcon, headerIconLp());
        ImageView jGear = soundGear(false);
        if (jGear != null) {
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                Style.dp(activity, 52), Style.dp(activity, 52));
            gLp.gravity = Gravity.TOP;
            jumboHeader.addView(jGear, gLp);
        }

        int stroke = Style.dp(activity, Style.STROKE_DP);
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headLp.setMargins(stroke, stroke, stroke, 0);
        outer.addView(jumboHeader, headLp);

        LinearLayout slots = new LinearLayout(activity);
        slots.setOrientation(LinearLayout.VERTICAL);
        slots.setGravity(Gravity.CENTER_VERTICAL);
        int padH = Style.dp(activity, 48);
        slots.setPadding(padH, 0, padH, 0);
        for (int i = 0; i < lyricSlots.length; i++) {
            TextView t = new TextView(activity);
            t.setTextSize(lyricSlotSp(i));
            t.setTextColor(Style.TEXT);
            t.setTypeface(null, Typeface.BOLD);
            t.setLines(2);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setAlpha(lyricSlotAlpha(i));
            t.setPadding(0, Style.dp(activity, 8), 0, Style.dp(activity, 8));
            lyricSlots[i] = t;
            slots.addView(t);
        }
        slots.setOnTouchListener((v, e) -> {
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            Lrc lines = LyricsClient.linesFor(MusicState.trackId());
            if (lines == null || lines.timed()) return true;
            plainIndex = lines.step(plainIndex, e.getY() >= v.getHeight() / 2f);
            ui.removeCallbacks(lyricsTick);
            ui.post(lyricsTick);
            return true;
        });
        outer.addView(slots, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        lyricSlotsBox = slots;

        syncScroll = new ScrollView(activity);
        syncScroll.setVisibility(View.GONE);
        syncList = new LinearLayout(activity);
        syncList.setOrientation(LinearLayout.VERTICAL);
        syncList.setPadding(padH, Style.dp(activity, 8), padH, Style.dp(activity, 8));
        syncScroll.addView(syncList);
        outer.addView(syncScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout jumboBar = new LinearLayout(activity);
        jumboBar.setOrientation(LinearLayout.HORIZONTAL);
        int pad = Style.dp(activity, 26);
        jumboBar.setPadding(pad, Style.dp(activity, 8), pad, pad);
        jumboBar.addView(iconTile(R.drawable.ic_media_prev, MusicState::previous), tileLp(88, 0));
        jumboBar.addView(playPauseTile(), tileLp(88, 14));
        jumboBar.addView(iconTile(R.drawable.ic_media_next, MusicState::next), tileLp(88, 14));
        jumboBar.addView(iconTile(R.drawable.ic_lyrics_collapse, () -> setLyricsOpen(false)), tileLp(88, 14));
        outer.addView(jumboBar);
        paintJumbo();
        return outer;
    }

    private TextView headerText(int sp, boolean bold) {
        TextView t = new TextView(activity);
        t.setTextSize(sp);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private void paintJumbo() {
        if (jumboHeader == null) return;
        jumboTitleView.setTextColor(Style.TEXT);
        jumboArtistView.setTextColor(Style.TEXT);
        jumboAlbumView.setTextColor(Style.TEXT);
        jumboArtistView.setAlpha(0.85f);
        jumboAlbumView.setAlpha(0.7f);
    }

    private void showMusicText(String title, String artist) {
        String a = artist == null ? "" : artist;
        musicTitleView.setText(title);
        musicArtistView.setText(a);
        if (jumboTitleView != null) {
            String album = MusicState.album();
            jumboTitleView.setText(title);
            jumboArtistView.setText(a);
            jumboAlbumView.setText(album == null ? "" : album);
        }
    }

    private ImageView soundGear(boolean onArt) {
        if (!eqAvailable) return null;
        ImageView g = new ImageView(activity);
        g.setImageResource(R.drawable.ic_equalizer);
        g.setColorFilter(Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
        g.setOnClickListener(v -> OemSound.open(activity));
        int pad = Style.dp(activity, 10);
        g.setPadding(pad, pad, pad, pad);
        g.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (onArt) {
            GradientDrawable disc = new GradientDrawable();
            disc.setShape(GradientDrawable.OVAL);
            disc.setColor(0x66000000);
            g.setBackground(disc);
            g.setColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN);
        }
        return g;
    }

    private ImageView playPauseTile() {
        ImageView v = iconTile(
            MusicState.playing() ? R.drawable.ic_media_pause : R.drawable.ic_media_play,
            MusicState::playPause);
        playPauseIcons.add(v);
        return v;
    }

    private void refreshPlayPause() {
        boolean playing = MusicState.playing();
        for (ImageView v : playPauseIcons) {
            v.setImageResource(playing ? R.drawable.ic_media_pause : R.drawable.ic_media_play);
        }
        if (playPauseLabel != null) {
            playPauseLabel.setText(playing ? R.string.music_pause_label : R.string.music_play_label);
        }
    }

    private LinearLayout iconHalf(String label, int drawableRes, Runnable onClick) {
        LinearLayout half = turboStyleHalf(label, onClick);
        ImageView icon = new ImageView(activity);
        icon.setImageResource(drawableRes);
        icon.setColorFilter(Style.TEXT, PorterDuff.Mode.SRC_IN);
        half.addView(icon, 0, new LinearLayout.LayoutParams(
            Style.dp(activity, 40), Style.dp(activity, 40)));
        return half;
    }

    private LinearLayout turboStyleHalf(String label, Runnable onClick) {
        LinearLayout half = new LinearLayout(activity);
        half.setOrientation(LinearLayout.VERTICAL);
        half.setGravity(Gravity.CENTER);
        int vPad = Style.dp(activity, 22);
        half.setPadding(0, vPad, 0, vPad);
        half.setOnClickListener(v -> onClick.run());

        TextView labelView = new TextView(activity);
        labelView.setText(label);
        labelView.setTextColor(Style.TEXT_DIM);
        labelView.setTextSize(12);
        labelView.setTypeface(null, Typeface.BOLD);
        labelView.setGravity(Gravity.CENTER);
        labelView.setPadding(0, Style.dp(activity, 4), 0, 0);
        half.addView(labelView);
        return half;
    }

    private View bandDivider() {
        View d = new View(activity);
        d.setBackgroundColor(Style.TEXT_DIM);
        d.getBackground().setAlpha(60);
        return d;
    }

    private ImageView iconTile(int drawableRes, Runnable onClick) {
        ImageView v = new ImageView(activity);
        v.setImageResource(drawableRes);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Style.dp(activity, 20);
        v.setPadding(pad, pad, pad, pad);
        v.setBackground(Style.tile(activity));
        v.setColorFilter(Style.TEXT, PorterDuff.Mode.SRC_IN);
        v.setOnClickListener(x -> onClick.run());
        return v;
    }

    private LinearLayout.LayoutParams tileLp(int h, int leftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Style.dp(activity, h), 1f);
        if (leftGap > 0) lp.leftMargin = Style.dp(activity, leftGap);
        return lp;
    }

    private void openLyrics() {
        setLyricsOpen(true);
        String id = MusicState.trackId();
        if (LyricsClient.linesFor(id) == null) {
            if (!LyricsClient.pending(id)) {
                BigToast.makeText(activity, R.string.music_lyrics_not_found, Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (!lyricsShown()) {
            lyricsAskedCols = Integer.MAX_VALUE;
            onRepack.run();
        }
    }

    private void setLyricsOpen(boolean open) {
        if (!open) lyricsAskedCols = 0;
        if (open == lyricsOpen) return;
        lyricsOpen = open;
        Prefs.setLyricsOpen(activity, open);
        onRepack.run();
    }

    private void refreshLyricsButtons() {
        boolean have = LyricsClient.linesFor(MusicState.trackId()) != null;
        for (View v : lyricsOpenButtons) {
            v.setVisibility(lyricsEnabled ? View.VISIBLE : View.GONE);
            if (v.isClickable()) v.setAlpha(have ? 1f : 0.35f);
        }
    }

    private ImageView headerIcon(int res) {
        ImageView v = new ImageView(activity);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.FIT_CENTER);
        v.setColorFilter(Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
        int p = Style.dp(activity, 10);
        v.setPadding(p, p, p, p);
        v.setVisibility(View.GONE);
        return v;
    }

    private LinearLayout.LayoutParams headerIconLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            Style.dp(activity, 52), Style.dp(activity, 52));
        lp.gravity = Gravity.TOP;
        return lp;
    }

    private Lrc shownLyrics() {
        String id = MusicState.trackId();
        Lrc raw = LyricsClient.linesFor(id);
        if (!Objects.equals(id, syncTrack)) {
            syncTrack = id;
            syncNow = LyricsClient.sync(activity, id);
            syncRaw = null;
            if (lyricsSyncing) applyLyricsSyncing(false);
        }
        if (raw == null || !raw.timed()) return raw;
        if (raw != syncRaw) { syncRaw = raw; syncLines = raw.synced(syncNow); }
        return syncLines;
    }

    private void setLyricsSyncing(boolean on) {
        applyLyricsSyncing(on);
        ui.removeCallbacks(lyricsTick);
        if (lyricsShown()) ui.post(lyricsTick);
    }

    private void applyLyricsSyncing(boolean on) {
        lyricsSyncing = on;
        if (lyricsLockIcon != null) {
            lyricsLockIcon.setImageResource(on ? R.drawable.ic_lock_open : R.drawable.ic_lock);
            lyricsLockIcon.setColorFilter(on ? Style.ACCENT : Style.TEXT_DIM, PorterDuff.Mode.SRC_IN);
        }
        if (lyricSlotsBox != null) lyricSlotsBox.setVisibility(on ? View.GONE : View.VISIBLE);
        if (syncScroll != null) syncScroll.setVisibility(on ? View.VISIBLE : View.GONE);
        syncListRaw = null;
        lyricsTickLines = null;
        lyricIndex = Integer.MIN_VALUE;
    }

    private void markLyricLine(int i) {
        if (syncRaw == null || i < 0 || i >= syncRaw.size() || !MusicState.playing()) return;
        long pos = MusicState.positionNowMs(SystemClock.elapsedRealtime());
        syncNow = syncNow.with(syncRaw.timeAt(i), pos);
        LyricsClient.saveSync(activity, syncTrack, syncNow);
        syncLines = syncRaw.synced(syncNow);
        lyricIndex = Integer.MIN_VALUE;
        ui.removeCallbacks(lyricsTick);
        ui.post(lyricsTick);
    }

    private void resetLyricSync() {
        syncNow = LyricSync.NONE;
        LyricsClient.saveSync(activity, syncTrack, syncNow);
        if (syncRaw != null) syncLines = syncRaw;
        lyricIndex = Integer.MIN_VALUE;
        ui.removeCallbacks(lyricsTick);
        ui.post(lyricsTick);
    }

    private void showSyncList(int now) {
        if (syncRaw != syncListRaw) {
            syncListRaw = syncRaw;
            syncList.removeAllViews();
            for (int i = 0; syncRaw != null && i < syncRaw.size(); i++) {
                TextView t = new TextView(activity);
                t.setText(syncRaw.display(i));
                t.setTextSize(30);
                t.setTypeface(null, Typeface.BOLD);
                t.setPadding(0, Style.dp(activity, 10), 0, Style.dp(activity, 10));
                final int idx = i;
                t.setOnClickListener(v -> markLyricLine(idx));
                syncList.addView(t);
            }
            syncScroll.scrollTo(0, 0);
        }
        for (int i = 0; i < syncList.getChildCount(); i++) {
            TextView t = (TextView) syncList.getChildAt(i);
            boolean marked = syncRaw != null && syncNow.has(syncRaw.timeAt(i));
            t.setTextColor(marked ? Style.ACCENT : Style.TEXT);
            t.setAlpha(i == now ? 1f : 0.45f);
        }
        if (now < 0 || now >= syncList.getChildCount()) return;
        final View row = syncList.getChildAt(now);
        syncScroll.post(() -> {
            int h = syncScroll.getHeight(), y = syncScroll.getScrollY();
            if (h <= 0) return;
            if (row.getTop() < y || row.getBottom() > y + h * 3 / 4) {
                syncScroll.smoothScrollTo(0, Math.max(0, row.getTop() - h / 4));
            }
        });
    }

    private void showLyricLines(Lrc lines, int now, int step) {
        for (int s = 0; s < lyricSlots.length; s++) {
            int i = now - LYRIC_NOW_SLOT + s;
            String text = (s == LYRIC_NOW_SLOT && now < 0)
                ? "\u266A" : lines == null ? "" : lines.display(i);
            lyricSlots[s].setText(text);
        }
        boolean slide = (step == 1 || step == -1) && lyricSlots[0].getHeight() > 0;
        for (int s = 0; s < lyricSlots.length; s++) {
            TextView t = lyricSlots[s];
            t.animate().cancel();
            int from = s + step;
            boolean inside = slide && from >= 0 && from < lyricSlots.length;
            float dy = 0, scale = 1, alpha = lyricSlotAlpha(s);
            if (inside) {
                TextView f = lyricSlots[from];
                dy = (f.getTop() + f.getHeight() / 2f) - (t.getTop() + t.getHeight() / 2f);
                scale = lyricSlotSp(from) / lyricSlotSp(s);
                alpha = lyricSlotAlpha(from);
            } else if (slide) {
                dy = step * t.getHeight();
                alpha = 0;
            }
            t.setPivotX(0);
            t.setPivotY(t.getHeight() / 2f);
            t.setTranslationY(dy);
            t.setScaleX(scale);
            t.setScaleY(scale);
            t.setAlpha(alpha);
            if (slide) {
                t.animate().translationY(0).scaleX(1).scaleY(1).alpha(lyricSlotAlpha(s))
                    .setDuration(LYRICS_SLIDE_MS)
                    .setInterpolator(new DecelerateInterpolator()).start();
            }
        }
    }

    private static float lyricSlotAlpha(int slot) {
        return slot < LYRIC_NOW_SLOT ? 0.35f : slot == LYRIC_NOW_SLOT ? 1f : 0.6f;
    }

    private static float lyricSlotSp(int slot) {
        return slot == LYRIC_NOW_SLOT ? 44 : 32;
    }

    private boolean lyricsWanted() {
        return musicJumbo != null && ComfortCardVisibility.showLyrics(lyricsEnabled, lyricsOpen,
            musicCard != null && musicCard.getVisibility() == View.VISIBLE,
            LyricsClient.linesFor(MusicState.trackId()) != null
                || (lyricsShown() && LyricsClient.pending(MusicState.trackId())),
            lyricsAskedCols == 0 && panelCheck.isPanelVisible());
    }

    private void setLyricsVisible(boolean on) {
        ui.removeCallbacks(lyricsTick);
        if (!on && lyricsSyncing) applyLyricsSyncing(false);
        if (on) {
            lyricIndex = Integer.MIN_VALUE;
            ui.post(lyricsTick);
        }
    }

    private boolean lyricsShown() {
        return musicJumbo != null && musicJumbo.getParent() != null;
    }

    private void refreshLyrics() {
        refreshLyricsButtons();
        if (lyricsWanted() != lyricsWantedAtPack) onRepack.run();
    }

    private void requestLyrics() {
        if (!lyricsEnabled) return;
        LyricsClient.request(activity, MusicState.trackId(), MusicState.title(), MusicState.artist(),
            MusicState.album(), MusicState.durationMs(), () -> ui.post(this::refreshLyrics));
    }

    private void showMusicArt() {
        Object img = MusicState.artImage();
        final String track = CoverCache.key(MusicState.artist(), MusicState.album(), MusicState.trackId());
        final Context app = activity.getApplicationContext();
        if (!Objects.equals(track, lastMusicCover)) {
            lastMusicCover = track;
            lastMusicArtUrl = null;
            setMusicArt(null, null);
        }
        if (img instanceof Bitmap) {
            Bitmap b = (Bitmap) img;
            String key = "bitmap:" + System.identityHashCode(b);
            if (key.equals(lastMusicArtUrl)) return;
            lastMusicArtUrl = key;
            AppExecutors.runIo(() -> applyMusicArt(key, b));
            keepCoverIfStillUp(key, track, b);
            return;
        }
        String url = MusicState.artUrl();
        if (url != null) { loadMusicArt(url, track); return; }
        if (track == null) return;
        String key = "cache:" + track;
        if (key.equals(lastMusicArtUrl)) return;
        lastMusicArtUrl = key;
        AppExecutors.runIo(() -> {
            Bitmap b = CoverCache.get(app, track);
            if (b != null) applyMusicArt(key, b);
        });
    }

    private boolean reloadMusicArt(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        String track = CoverCache.key(MusicState.artist(), MusicState.album(), MusicState.trackId());
        CoverCache.remove(activity.getApplicationContext(), track);
        lastMusicCover = null;
        lastMusicArtUrl = null;
        CarMediaSessions.refreshArt();
        showMusicArt();
        if (Objects.equals(syncTrack, MusicState.trackId())) resetLyricSync();
        else LyricsClient.saveSync(activity, MusicState.trackId(), LyricSync.NONE);
        return true;
    }

    private void loadMusicArt(String url, String track) {
        if (url == null) return;
        final String key = url + "|" + track;
        if (key.equals(lastMusicArtUrl)) return;
        lastMusicArtUrl = key;
        final Context app = activity.getApplicationContext();
        AppExecutors.runNet(() -> {
            Bitmap bmp = CoverCache.get(app, track);
            if (bmp != null) { applyMusicArt(key, bmp); return; }
            try {
                if (url.startsWith("content:") || url.startsWith("file:") || url.startsWith("android.resource:")) {
                    try (InputStream in = activity.getContentResolver().openInputStream(Uri.parse(url))) {
                        bmp = BitmapFactory.decodeStream(in);
                    }
                } else {
                    HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                    try {
                        conn.setConnectTimeout(6000);
                        conn.setReadTimeout(6000);
                        try (InputStream in = conn.getInputStream()) {
                            bmp = BitmapFactory.decodeStream(in);
                        }
                    } finally { conn.disconnect(); }
                }
            } catch (Throwable t) { Log.w(CarAccess.TAG, "music art: " + t); }
            if (bmp != null) {
                applyMusicArt(key, bmp);
                keepCoverIfStillUp(key, track, bmp);
            }
        });
    }

    private void applyMusicArt(String url, Bitmap bmp) {
        final Bitmap fbmp = bmp;
        final Bitmap fblur = fbmp != null ? blurredCopy(fbmp) : null;
        if (fbmp != null) ui.post(() -> {
            if (!url.equals(lastMusicArtUrl)) return;
            setMusicArt(fbmp, fblur);
        });
    }

    private void keepCoverIfStillUp(String key, String track, Bitmap b) {
        final Context app = activity.getApplicationContext();
        ui.postDelayed(() -> {
            if (key.equals(lastMusicArtUrl)) {
                AppExecutors.runIo(() -> CoverCache.put(app, track, b));
            }
        }, COVER_KEEP_MS);
    }

    private void setMusicArt(Bitmap art, Bitmap blur) {
        if (musicArtView != null) musicArtView.setImageBitmap(art);
        if (musicArtBgView != null) musicArtBgView.setImageBitmap(blur);
        if (jumboArtView != null) jumboArtView.setImageBitmap(art);
    }

    private static Bitmap blurredCopy(Bitmap src) {
        try {
            int w = Math.max(1, src.getWidth() / 16);
            int h = Math.max(1, src.getHeight() / 16);
            Bitmap small = Bitmap.createScaledBitmap(src, w, h, true);
            return Bitmap.createScaledBitmap(small, src.getWidth(), src.getHeight(), true);
        } catch (Throwable t) {
            return src;
        }
    }
}
