package com.giga.tech1000.heartbeatz.ui.fragments;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.fragment.app.Fragment;

import com.giga.tech1000.heartbeatz.R;
import com.giga.tech1000.heartbeatz.app_worker.HeartBeatzApp;
import com.giga.tech1000.media_player.database.setting.SettingRepository;
import com.giga.tech1000.media_player.models.extended_models.SettingEntity;
import com.giga.tech1000.media_player.utils.enums.ThemeMode;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.slider.Slider;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.realgear.multislidinguppanel.MultiSlidingUpPanelLayout;

/**
 * In-app Settings screen hosted in {@code root_container_view}.
 * <p>
 * Lives under the MultiSlidingUpPanel media + nav panels, so the mini player
 * stays elevated and can still expand to full player.
 */
public class FragmentSettings extends Fragment {

    public static final String TAG = "FragmentSettings";

    public static FragmentSettings newInstance() {
        return new FragmentSettings();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        MaterialToolbar toolbar = view.findViewById(R.id.settings_toolbar);
        toolbar.setNavigationOnClickListener(v -> close());

        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(),
                new OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        close(); // restoreBottomNav + pop/remove
                    }
                });

        // B5: dynamic bottom pad so mini player + nav never cover settings rows
        View scroll = view.findViewById(R.id.settings_scroll);
        try {
            var chrome = HeartBeatzApp.container(requireContext()).playerChrome();
            chrome.updateSystemInsets(view);
            chrome.getInsets().observe(getViewLifecycleOwner(), insets -> {
                if (insets != null) {
                    com.giga.tech1000.heartbeatz.ui.chrome.PlayerChromeCoordinator
                            .applyBottomPadding(scroll, insets.contentBottomPaddingPx);
                }
            });
            // Seed once in case LiveData already has a value
            com.giga.tech1000.heartbeatz.ui.chrome.PlayerChromeCoordinator
                    .applyBottomPadding(scroll, chrome.current().contentBottomPaddingPx);
        } catch (Exception ignored) {
        }

        bindProfile(view);
        bindAudio(view);
        bindPlayback(view);
        bindLibrary(view);
        bindTheme(view);
        bindAbout(view);
    }

    private void bindProfile(View view) {
        TextView name = view.findViewById(R.id.txt_profile_name);
        TextView sub = view.findViewById(R.id.txt_profile_sub);
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user != null) {
            String display = user.getDisplayName();
            if (display == null || display.isEmpty()) {
                display = user.getEmail() != null ? user.getEmail() : "Signed in";
            }
            name.setText(display);
            sub.setText("Party mode unlocked");
        } else {
            name.setText("Guest");
            sub.setText("Local playback • Sign in for Party");
        }
        view.findViewById(R.id.btn_manage_account).setOnClickListener(v -> {
            if (FirebaseAuth.getInstance().getCurrentUser() == null) {
                Toast.makeText(requireContext(), "Sign in from the side menu", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(requireContext(), "Account management coming soon", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void bindAudio(View view) {
        view.findViewById(R.id.row_open_equalizer).setOnClickListener(v -> {
            close();
            // Open EQ from Home after closing settings
            try {
                var ui = HeartBeatzApp.container(requireContext()).requireUiThread();
                if (ui.getNavigationPanel() != null) {
                    ui.getNavigationPanel().selectTab(R.id.nav_home);
                }
                // Equalizer is opened via FragmentHome chrome when available
                Toast.makeText(requireContext(), "Open Equalizer from library toolbar", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(requireContext(), "Equalizer unavailable", Toast.LENGTH_SHORT).show();
            }
        });

        MaterialSwitch gapless = view.findViewById(R.id.switch_gapless);
        MaterialSwitch replay = view.findViewById(R.id.switch_replay_gain);
        Slider crossfade = view.findViewById(R.id.slider_crossfade);
        TextView crossfadeVal = view.findViewById(R.id.txt_crossfade_val);

        SettingRepository settings = HeartBeatzApp.get(requireContext()).settings();
        try {
            com.giga.tech1000.media_player.engine.PlaybackTransitionSettings ts =
                    new com.giga.tech1000.media_player.engine.PlaybackTransitionSettings(requireContext());
            boolean gap = settings.getBoolean(SettingRepository.K_GAPLESS, ts.isGaplessEnabled());
            int xfMs = settings.getInt(SettingRepository.K_CROSSFADE_MS, ts.getCrossfadeMs());
            gapless.setChecked(gap);
            if (replay != null) {
                replay.setChecked(settings.getBoolean(SettingRepository.K_REPLAY_GAIN, false));
            }
            float sec = xfMs / 1000f;
            crossfade.setValue(Math.min(crossfade.getValueTo(), Math.max(crossfade.getValueFrom(), sec)));
            crossfadeVal.setText(String.format(java.util.Locale.US, "%.1fs", sec));
        } catch (Exception ignored) { }

        gapless.setOnCheckedChangeListener((b, checked) -> {
            settings.putBoolean(SettingRepository.K_GAPLESS, checked);
            applyTransitions(checked, crossfade.getValue());
        });
        if (replay != null) {
            replay.setOnCheckedChangeListener((b, checked) ->
                    settings.putBoolean(SettingRepository.K_REPLAY_GAIN, checked));
        }

        crossfade.addOnChangeListener((slider, value, fromUser) -> {
            if (fromUser) {
                crossfadeVal.setText(String.format(java.util.Locale.US, "%.1fs", value));
                settings.putInt(SettingRepository.K_CROSSFADE_MS, Math.round(value * 1000f));
                applyTransitions(gapless.isChecked(), value);
            }
        });
    }

    private void applyTransitions(boolean gaplessOn, float crossfadeSeconds) {
        try {
            int ms = Math.round(crossfadeSeconds * 1000f);
            HeartBeatzApp.container(requireContext())
                    .requireUiThread()
                    .getPlaybackStateRepository()
                    .setPlaybackTransitions(gaplessOn, ms);
        } catch (Exception e) {
            Toast.makeText(requireContext(), "Could not save transitions", Toast.LENGTH_SHORT).show();
        }
    }

    private void bindPlayback(View view) {
        MaterialSwitch autoPause = view.findViewById(R.id.switch_auto_pause);
        MaterialSwitch resume = view.findViewById(R.id.switch_resume_reconnect);
        MaterialSwitch lock = view.findViewById(R.id.switch_lock_screen);
        MaterialSwitch keepOn = view.findViewById(R.id.switch_keep_screen_on);

        SettingRepository settings = HeartBeatzApp.get(requireContext()).settings();
        try {
            SettingEntity s = settings.requireCached();
            if (keepOn != null) keepOn.setChecked(s.keepScreenOn);
            if (autoPause != null) {
                autoPause.setChecked(settings.getBoolean(SettingRepository.K_AUTO_PAUSE, false));
            }
            if (resume != null) {
                resume.setChecked(settings.getBoolean(SettingRepository.K_RESUME_RECONNECT, true));
            }
            if (lock != null) {
                lock.setChecked(settings.getBoolean(SettingRepository.K_LOCK_SCREEN, true));
            }
        } catch (Exception ignored) {
        }

        if (keepOn != null) {
            keepOn.setOnCheckedChangeListener((b, checked) -> {
                try {
                    settings.update(s -> s.keepScreenOn = checked);
                } catch (Exception e) {
                    Toast.makeText(requireContext(), "Could not save", Toast.LENGTH_SHORT).show();
                }
            });
        }
        if (autoPause != null) {
            autoPause.setOnCheckedChangeListener((b, c) ->
                    settings.putBoolean(SettingRepository.K_AUTO_PAUSE, c));
        }
        if (resume != null) {
            resume.setOnCheckedChangeListener((b, c) ->
                    settings.putBoolean(SettingRepository.K_RESUME_RECONNECT, c));
        }
        if (lock != null) {
            lock.setOnCheckedChangeListener((b, c) ->
                    settings.putBoolean(SettingRepository.K_LOCK_SCREEN, c));
        }
    }

    private void bindLibrary(View view) {
        TextView stats = view.findViewById(R.id.txt_library_stats);
        MaterialButton rescan = view.findViewById(R.id.btn_rescan);
        try {
            // Best-effort track count if library is ready
            stats.setText("Monitored local library");
        } catch (Exception ignored) {
        }
        // B4: real full MediaStore rescan with progress
        try {
            var coord = HeartBeatzApp.container(requireContext()).libraryScanCoordinator();
            coord.getState().observe(getViewLifecycleOwner(), st -> {
                if (!isAdded()) return;
                if (st == com.giga.tech1000.heartbeatz.architecture.library.LibraryScanCoordinator.State.RUNNING) {
                    rescan.setEnabled(false);
                    rescan.setText("Scanning…");
                } else {
                    rescan.setEnabled(true);
                    rescan.setText("Rescan Library");
                }
            });
            coord.getMessage().observe(getViewLifecycleOwner(), msg -> {
                if (msg != null && !msg.isEmpty() && isAdded()) {
                    stats.setText(msg);
                }
            });
            Integer cached = null;
            try {
                var map = HeartBeatzApp.container(requireContext()).libraryCatalog().getCachedSongs();
                if (map != null) stats.setText(map.size() + " local tracks indexed");
            } catch (Exception ignored) {}
        } catch (Exception e) {
            stats.setText("Local library");
        }

        rescan.setOnClickListener(v -> {
            try {
                var container = HeartBeatzApp.container(requireContext());
                var scanner = container.requireUiThread().getScannerManager();
                boolean started = container.libraryScanCoordinator().requestFullRescan(scanner);
                if (!started) {
                    Toast.makeText(requireContext(), "Scan already running or scanner busy", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(requireContext(), "Could not start rescan: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        });

        View openShelf = view.findViewById(R.id.btn_open_free_shelf);
        if (openShelf != null) {
            openShelf.setOnClickListener(v -> {
                close();
                com.giga.tech1000.heartbeatz.ui.chrome.SecondaryScreenNavigator
                        .openFreeShelf(requireActivity());
            });
        }

        // P1: ignore short clips — applied in MediaStore SQL on next scan
        MaterialSwitch ignoreShort = view.findViewById(R.id.switch_ignore_short);
        if (ignoreShort != null) {
            com.giga.tech1000.media_player.scanners.LibraryScanPrefs scanPrefs =
                    new com.giga.tech1000.media_player.scanners.LibraryScanPrefs(requireContext());
            ignoreShort.setChecked(scanPrefs.isIgnoreShortEnabled());
            ignoreShort.setOnCheckedChangeListener((button, checked) -> {
                scanPrefs.setIgnoreShortEnabled(checked);
                Toast.makeText(
                        requireContext(),
                        checked
                                ? "Short audio (<30s) will be skipped on next rescan"
                                : "Short audio included on next rescan",
                        Toast.LENGTH_SHORT).show();
            });
        }
    }

    private void bindTheme(View view) {
        MaterialButtonToggleGroup group = view.findViewById(R.id.theme_toggle_group);
        if (group == null) return;
        ThemeMode current = ThemeMode.SYSTEM;
        try {
            current = HeartBeatzApp.get(requireContext()).settings().getThemeMode();
        } catch (Exception ignored) {
        }

        int checkedId = switch (current) {
            case LIGHT -> R.id.btn_theme_light;
            case DARK -> R.id.btn_theme_dark;
            default -> R.id.btn_theme_system;
        };
        group.check(checkedId);

        group.addOnButtonCheckedListener((g, checkedId1, isChecked) -> {
            if (!isChecked) return;
            ThemeMode mode;
            int appCompatMode;
            int uiModeManagerMode;
            if (checkedId1 == R.id.btn_theme_light) {
                mode = ThemeMode.LIGHT;
                appCompatMode = AppCompatDelegate.MODE_NIGHT_NO;
                uiModeManagerMode = UiModeManager.MODE_NIGHT_NO;
            } else if (checkedId1 == R.id.btn_theme_dark) {
                mode = ThemeMode.DARK;
                appCompatMode = AppCompatDelegate.MODE_NIGHT_YES;
                uiModeManagerMode = UiModeManager.MODE_NIGHT_YES;
            } else {
                mode = ThemeMode.SYSTEM;
                appCompatMode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
                uiModeManagerMode = -1; // follow system via AppCompat only
            }
            // Persist theme synchronously to prefs + Room, then apply night mode
            try {
                HeartBeatzApp.get(requireContext()).settings().setThemeMode(mode);
            } catch (Exception e) {
                android.util.Log.w(TAG, "theme save failed", e);
            }
            applyNightMode(appCompatMode, uiModeManagerMode);
            android.util.Log.i("UIChrome", "theme selected mode=" + mode);
        });
    }

    private void bindAbout(View view) {
        TextView version = view.findViewById(R.id.txt_version);
        try {
            String v = requireContext().getPackageManager()
                    .getPackageInfo(requireContext().getPackageName(), 0).versionName;
            version.setText("Version " + (v != null ? v : "—"));
        } catch (PackageManager.NameNotFoundException e) {
            version.setText("HeartBeatz");
        }
    }

    private void persistHint(String key, boolean value) {
        try {
            HeartBeatzApp.get(requireContext()).settings().putBoolean(key, value);
        } catch (Exception e) {
            android.util.Log.w(TAG, "persist " + key + " failed", e);
        }
    }


    /**
     * Professional DayNight switch (Android docs):
     * API 31+ also notify {@link UiModeManager}; always set AppCompat default.
     * Activity recreates because {@code uiMode} is not in configChanges.
     * Do not call {@code recreate()} manually — AppCompat issues the configuration change.
     */
    private void applyNightMode(int appCompatMode, int uiModeManagerMode) {
        // API 31+: also tell the system (splash + other processes). Skip for SYSTEM (-1).
        if (uiModeManagerMode >= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                UiModeManager um = (UiModeManager) requireContext()
                        .getSystemService(Context.UI_MODE_SERVICE);
                if (um != null) {
                    um.setApplicationNightMode(uiModeManagerMode);
                }
            } catch (Exception e) {
                android.util.Log.w("UIChrome", "UiModeManager setApplicationNightMode failed", e);
            }
        }
        // AppCompat recreates activities when uiMode is not listed in configChanges
        AppCompatDelegate.setDefaultNightMode(appCompatMode);
    }

    private void close() {
        restoreBottomNav();
        if (getParentFragmentManager().getBackStackEntryCount() > 0) {
            getParentFragmentManager().popBackStack();
        } else {
            getParentFragmentManager()
                    .beginTransaction()
                    .remove(this)
                    .commitAllowingStateLoss();
        }
    }

    private void restoreBottomNav() {
        try {
            var ui = HeartBeatzApp.container(requireContext()).requireUiThread();
            var nav = ui.getNavigationPanel();
            if (nav != null) {
                nav.isHidden = false;
                nav.setPanelState(MultiSlidingUpPanelLayout.COLLAPSED);
                if (nav.getMultiSlidingUpPanel() != null) {
                    nav.getMultiSlidingUpPanel().requestLayout();
                }
            }
            ui.publishPlayerChrome();
        } catch (Exception ignored) {
        }
    }

    /** Open settings above Home/Party content (player panels stay elevated). */
    public static void open(@NonNull androidx.fragment.app.FragmentActivity activity) {
        com.giga.tech1000.heartbeatz.ui.chrome.SecondaryScreenNavigator.openSettings(activity);
    }

    /** @deprecated use {@link #open(androidx.fragment.app.FragmentActivity)} */
    @Deprecated
    private static void openLegacy(@NonNull androidx.fragment.app.FragmentActivity activity) {
        androidx.fragment.app.FragmentManager fm = activity.getSupportFragmentManager();
        if (fm.findFragmentByTag(TAG) != null) {
            return;
        }
        fm.beginTransaction()
                .setCustomAnimations(
                        android.R.anim.slide_in_left,
                        android.R.anim.fade_out,
                        android.R.anim.fade_in,
                        android.R.anim.slide_out_right)
                .add(R.id.root_container_view, newInstance(), TAG)
                .addToBackStack(TAG)
                .commit();
    }
}
