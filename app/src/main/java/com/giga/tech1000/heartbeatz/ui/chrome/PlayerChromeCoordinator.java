package com.giga.tech1000.heartbeatz.ui.chrome;

import android.content.Context;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.media3.common.util.UnstableApi;

import com.giga.tech1000.heartbeatz.R;
import com.giga.tech1000.heartbeatz.views.panels.RootMediaPlayerPanel;
import com.giga.tech1000.heartbeatz.views.panels.RootNavigationBarPanel;
import com.realgear.multislidinguppanel.MultiSlidingUpPanelLayout;

/**
 * Single source of truth for mini-player / bottom-nav chrome insets (B5).
 * <p>
 * Secondary screens host under {@code root_container_view}; MultiSlidingUpPanel
 * keeps mini + nav elevated. This coordinator only publishes padding so content
 * is not obscured, and never creates a second player.
 */
@OptIn(markerClass = UnstableApi.class)
public final class PlayerChromeCoordinator {

    private static final String TAG = "PlayerChrome";
    private static final int GAP_DP = 8;

    private final MutableLiveData<PlayerChromeInsets> insets =
            new MutableLiveData<>(PlayerChromeInsets.empty());

    /** One-shot request from Settings (or other screens) to open EQ on Home. */
    private final MutableLiveData<Boolean> openEqualizerRequest =
            new MutableLiveData<>(Boolean.FALSE);

    private int cachedSystemNavPx;
    private int cachedMiniPx;
    private int cachedNavPx;

    @NonNull
    public LiveData<PlayerChromeInsets> getInsets() {
        return insets;
    }

    @NonNull
    public LiveData<Boolean> getOpenEqualizerRequest() {
        return openEqualizerRequest;
    }

    /** Settings / deep-link: Home observes and opens the equalizer panel. */
    @MainThread
    public void requestOpenEqualizer() {
        openEqualizerRequest.setValue(Boolean.TRUE);
    }

    @MainThread
    public void consumeOpenEqualizerRequest() {
        openEqualizerRequest.setValue(Boolean.FALSE);
    }

    @NonNull
    public PlayerChromeInsets current() {
        PlayerChromeInsets v = insets.getValue();
        return v != null ? v : PlayerChromeInsets.empty();
    }

    /**
     * Recompute from live panel state. Safe to call often (state changes / slide).
     */
    @MainThread
    public void publish(
            @Nullable Context context,
            @Nullable RootMediaPlayerPanel mediaPanel,
            @Nullable RootNavigationBarPanel navPanel) {
        if (context == null) return;

        int miniH = dimen(context, R.dimen.media_player_bar_height, 64);
        int navH = dimen(context, R.dimen.navigation_bar_height, 56);
        try {
            if (mediaPanel != null && mediaPanel.getPeakHeight() > 0) {
                miniH = mediaPanel.getPeakHeight();
            }
        } catch (Exception ignored) { }
        try {
            if (navPanel != null && navPanel.getPeakHeight() > 0) {
                navH = navPanel.getPeakHeight();
            }
        } catch (Exception ignored) { }

        cachedMiniPx = miniH;
        cachedNavPx = navH;

        boolean playerExpanded = false;
        boolean miniVisible = false;
        if (mediaPanel != null) {
            try {
                int st = mediaPanel.getPanelState();
                // HIDDEN = no track; COLLAPSED = mini; EXPANDED = full
                if (st == MultiSlidingUpPanelLayout.EXPANDED) {
                    playerExpanded = true;
                    miniVisible = true;
                } else if (st == MultiSlidingUpPanelLayout.COLLAPSED) {
                    miniVisible = true;
                } else if (st != MultiSlidingUpPanelLayout.HIDDEN) {
                    // sliding / anchored intermediate
                    miniVisible = true;
                }
            } catch (Exception e) {
                Log.w(TAG, "media panel state read failed", e);
            }
        }

        boolean navVisible = false;
        if (navPanel != null && !playerExpanded) {
            try {
                int st = navPanel.getPanelState();
                navVisible = st == MultiSlidingUpPanelLayout.COLLAPSED
                        || st == MultiSlidingUpPanelLayout.EXPANDED;
            } catch (Exception e) {
                navVisible = miniVisible; // sensible fallback
            }
        }

        int gap = (int) (GAP_DP * context.getResources().getDisplayMetrics().density + 0.5f);
        int pad = 0;
        if (miniVisible && !playerExpanded) {
            pad += miniH;
        }
        if (navVisible) {
            pad += navH;
        }
        // Full player covers chrome — still leave a small system inset for gestures
        if (playerExpanded) {
            pad = cachedSystemNavPx + gap;
        } else {
            pad += cachedSystemNavPx + gap;
        }

        PlayerChromeInsets next = new PlayerChromeInsets(
                miniH, navH, cachedSystemNavPx,
                miniVisible, navVisible, playerExpanded, pad);
        PlayerChromeInsets prev = insets.getValue();
        if (prev != null
                && prev.contentBottomPaddingPx == next.contentBottomPaddingPx
                && prev.miniVisible == next.miniVisible
                && prev.navVisible == next.navVisible
                && prev.playerExpanded == next.playerExpanded) {
            return;
        }
        insets.setValue(next);
        Log.d(TAG, "publish " + next);
    }

    /** Capture system navigation bar inset from any window-decor view. */
    @MainThread
    public void updateSystemInsets(@Nullable View host) {
        if (host == null) return;
        WindowInsetsCompat wi = ViewCompat.getRootWindowInsets(host);
        if (wi == null) return;
        int bottom = wi.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
        if (bottom == cachedSystemNavPx) return;
        cachedSystemNavPx = bottom;
        // Re-emit with last panel snapshot if available
        PlayerChromeInsets cur = current();
        int gap = host.getResources() != null
                ? (int) (GAP_DP * host.getResources().getDisplayMetrics().density + 0.5f) : 16;
        int pad = 0;
        if (cur.miniVisible && !cur.playerExpanded) pad += cachedMiniPx > 0 ? cachedMiniPx : cur.miniBarHeightPx;
        if (cur.navVisible) pad += cachedNavPx > 0 ? cachedNavPx : cur.navBarHeightPx;
        if (cur.playerExpanded) {
            pad = cachedSystemNavPx + gap;
        } else {
            pad += cachedSystemNavPx + gap;
        }
        insets.setValue(new PlayerChromeInsets(
                cur.miniBarHeightPx, cur.navBarHeightPx, cachedSystemNavPx,
                cur.miniVisible, cur.navVisible, cur.playerExpanded, pad));
    }

    /**
     * Apply bottom padding to a scrollable content view without clobbering
     * other padding sides.
     */
    public static void applyBottomPadding(@Nullable View content, int bottomPx) {
        if (content == null) return;
        int l = content.getPaddingLeft();
        int t = content.getPaddingTop();
        int r = content.getPaddingRight();
        if (content.getPaddingBottom() == bottomPx) return;
        content.setPadding(l, t, r, Math.max(0, bottomPx));
        if (content instanceof ViewGroup) {
            content.requestLayout();
        }
    }

    private static int dimen(@NonNull Context c, int id, int fallbackDp) {
        try {
            return c.getResources().getDimensionPixelSize(id);
        } catch (Exception e) {
            return (int) (fallbackDp * c.getResources().getDisplayMetrics().density + 0.5f);
        }
    }
}
