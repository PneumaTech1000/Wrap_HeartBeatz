package com.giga.tech1000.heartbeatz.ui.chrome;

import androidx.annotation.NonNull;

/**
 * Snapshot of bottom chrome used by secondary screens (Settings, Free Shelf, etc.).
 * Content under MultiSlidingUpPanel must pad by {@link #contentBottomPaddingPx}
 * so lists are not covered by mini player + navigation bar.
 */
public final class PlayerChromeInsets {

    public final int miniBarHeightPx;
    public final int navBarHeightPx;
    public final int systemNavInsetPx;
    /** True when mini player (or full player) is part of the chrome stack. */
    public final boolean miniVisible;
    public final boolean navVisible;
    /** True when full player is expanded (nav typically hidden). */
    public final boolean playerExpanded;
    /**
     * Recommended bottom padding for scrollable secondary content.
     * = (miniVisible ? miniBarHeightPx : 0) + (navVisible ? navBarHeightPx : 0)
     *   + systemNavInsetPx + small gap.
     */
    public final int contentBottomPaddingPx;

    public PlayerChromeInsets(
            int miniBarHeightPx,
            int navBarHeightPx,
            int systemNavInsetPx,
            boolean miniVisible,
            boolean navVisible,
            boolean playerExpanded,
            int contentBottomPaddingPx) {
        this.miniBarHeightPx = Math.max(0, miniBarHeightPx);
        this.navBarHeightPx = Math.max(0, navBarHeightPx);
        this.systemNavInsetPx = Math.max(0, systemNavInsetPx);
        this.miniVisible = miniVisible;
        this.navVisible = navVisible;
        this.playerExpanded = playerExpanded;
        this.contentBottomPaddingPx = Math.max(0, contentBottomPaddingPx);
    }

    @NonNull
    public static PlayerChromeInsets empty() {
        return new PlayerChromeInsets(0, 0, 0, false, false, false, 0);
    }

    @NonNull
    @Override
    public String toString() {
        return "PlayerChromeInsets{mini=" + miniVisible
                + " nav=" + navVisible
                + " expanded=" + playerExpanded
                + " pad=" + contentBottomPaddingPx + "}";
    }
}
