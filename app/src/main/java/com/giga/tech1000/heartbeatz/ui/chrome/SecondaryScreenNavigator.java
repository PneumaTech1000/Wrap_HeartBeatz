package com.giga.tech1000.heartbeatz.ui.chrome;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.giga.tech1000.heartbeatz.R;
import com.giga.tech1000.heartbeatz.ui.fragments.FragmentFreeShelf;
import com.giga.tech1000.heartbeatz.ui.fragments.FragmentSettings;

/**
 * Opens secondary full-bleed screens inside {@code root_container_view} so
 * MultiSlidingUpPanel (mini player + nav) stays elevated — single player owner.
 */
public final class SecondaryScreenNavigator {

    private static final String TAG = "SecondaryNav";

    private SecondaryScreenNavigator() {}

    public static void openSettings(@NonNull FragmentActivity activity) {
        open(activity, FragmentSettings.TAG, FragmentSettings.newInstance());
    }

    public static void openFreeShelf(@NonNull FragmentActivity activity) {
        open(activity, "free_shelf", new FragmentFreeShelf());
    }

    public static void open(
            @NonNull FragmentActivity activity,
            @NonNull String tag,
            @NonNull Fragment fragment) {
        FragmentManager fm = activity.getSupportFragmentManager();
        if (fm.findFragmentByTag(tag) != null) {
            Log.d(TAG, "already open tag=" + tag);
            return;
        }
        try {
            FragmentTransaction tx = fm.beginTransaction()
                    .setCustomAnimations(
                            android.R.anim.slide_in_left,
                            android.R.anim.fade_out,
                            android.R.anim.fade_in,
                            android.R.anim.slide_out_right)
                    .add(R.id.root_container_view, fragment, tag)
                    .addToBackStack(tag);
            tx.commitAllowingStateLoss();
            Log.i(TAG, "opened secondary tag=" + tag);
        } catch (Exception e) {
            Log.e(TAG, "open failed tag=" + tag, e);
        }
    }

    public static boolean isSecondaryOpen(@NonNull FragmentActivity activity) {
        FragmentManager fm = activity.getSupportFragmentManager();
        return fm.findFragmentByTag(FragmentSettings.TAG) != null
                || fm.findFragmentByTag("free_shelf") != null;
    }

    public static void closeTop(@Nullable FragmentActivity activity) {
        if (activity == null) return;
        FragmentManager fm = activity.getSupportFragmentManager();
        if (fm.getBackStackEntryCount() > 0) {
            fm.popBackStack();
        }
    }
}
