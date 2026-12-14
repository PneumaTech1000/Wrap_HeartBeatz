package com.giga.tech1000.heartbeatz.architecture.di;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.giga.tech1000.heartbeatz.architecture.freeshelf.FreeShelfRepository;
import com.giga.tech1000.heartbeatz.architecture.library.LibraryScanCoordinator;
import com.giga.tech1000.heartbeatz.architecture.party.live.LiveLockManager;
import com.giga.tech1000.heartbeatz.architecture.party.venue.VenueCoordinator;
import com.giga.tech1000.heartbeatz.architecture.party.venue.VenueMediaUrlResolver;
import com.giga.tech1000.heartbeatz.architecture.repositories.PlaybackStateRepository;
import com.giga.tech1000.heartbeatz.architecture.media.PartyMediaConfig;
import com.giga.tech1000.heartbeatz.architecture.media.PartyMediaStore;
import com.giga.tech1000.heartbeatz.architecture.media.PartyMediaStoreProvider;
import com.giga.tech1000.heartbeatz.architecture.media.PartyTrackUploader;
import com.giga.tech1000.heartbeatz.architecture.media.PartyMediaLifecycle;
import com.giga.tech1000.heartbeatz.architecture.party.PartyPlaybackSyncRepository;
import com.giga.tech1000.heartbeatz.architecture.party.PartyQueueRepository;
import com.giga.tech1000.heartbeatz.architecture.party.PartyLiveBridge;
import com.giga.tech1000.heartbeatz.architecture.session.FirebasePartySession;
import com.giga.tech1000.heartbeatz.architecture.session.PartySession;
import com.giga.tech1000.heartbeatz.observers.LibraryObservers;
import com.giga.tech1000.heartbeatz.ui.UIThread;
import com.giga.tech1000.heartbeatz.ui.chrome.PlayerChromeCoordinator;
import com.giga.tech1000.heartbeatz.view_models.LibrarySetViewModel;
import com.giga.tech1000.heartbeatz.view_models.SessionIdViewModel;
import com.giga.tech1000.media_player.repository.LibraryCatalog;
import com.giga.tech1000.media_player.repository.SongRepository;
import com.giga.tech1000.media_player.scanners.LocalMediaScannerManager;

/**
 * Application-scoped dependency graph. Created once in {@link com.giga.tech1000.heartbeatz.app_worker.HeartBeatzApp}.
 * Prefer constructor injection into ViewModels/fragments via this container — not static service lookups.
 *
 * <p>UIThread is attached later from MainActivity because it needs the Activity instance.
 * <p>{@link LibraryCatalog} is created and {@link SongRepository#install}ed here so media_player
 * and UI share one process catalog.
 */
public final class AppContainer {

    private final Context appContext;
    private final SongRepository songRepository;
    private final PartySession partySession;
    private final PartyMediaConfig partyMediaConfig;
    private final PartyMediaStore partyMediaStore;
    private final PartyTrackUploader partyTrackUploader;
    private final PartyMediaLifecycle partyMediaLifecycle;
    private final PartyPlaybackSyncRepository partyPlaybackSyncRepository;
    private final PartyQueueRepository partyQueueRepository;
    private final VenueCoordinator venueCoordinator;
    private final VenueMediaUrlResolver venueMediaUrlResolver;
    private final LiveLockManager liveLockManager;
    private final FreeShelfRepository freeShelfRepository;
    private final LibraryScanCoordinator libraryScanCoordinator;
    private final PartyLiveBridge partyLiveBridge;
    private final PlayerChromeCoordinator playerChromeCoordinator;

    @Nullable private UIThread uiThread;
    @Nullable private PlaybackStateRepository playbackStateRepository;
    @Nullable private LibraryObservers libraryObservers;
    @Nullable private LocalMediaScannerManager scannerManager;
    @Nullable private SessionIdViewModel sessionIdViewModel;
    @Nullable private LibrarySetViewModel librarySetViewModel;

    public AppContainer(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        // Single process song catalog — install before scanners / UI run
        this.songRepository = SongRepository.create();
        SongRepository.install(songRepository);
        this.partySession = new FirebasePartySession(appContext);
        this.partyMediaConfig = PartyMediaConfig.fromBuildConfig(
                com.giga.tech1000.heartbeatz.BuildConfig.PRESIGN_API_BASE_URL,
                /* allowNoopWhenEmpty */ com.giga.tech1000.heartbeatz.BuildConfig.DEBUG);
        if (!partyMediaConfig.isConfigured()
                || partyMediaConfig.backend == PartyMediaConfig.Backend.NOOP) {
            android.util.Log.w("AppContainer",
                    "Party media: set PRESIGN_API_BASE_URL in local.properties "
                            + "(Worker URL). backend=" + partyMediaConfig.backend);
        }
        this.partyMediaStore = PartyMediaStoreProvider.create(partyMediaConfig);
        this.partyTrackUploader = new PartyTrackUploader(partyMediaStore);
        this.partyMediaLifecycle = new PartyMediaLifecycle(partyMediaStore);
        this.partyPlaybackSyncRepository = new PartyPlaybackSyncRepository();
        this.partyQueueRepository = new PartyQueueRepository();
        this.venueCoordinator = new VenueCoordinator(appContext);
        this.venueMediaUrlResolver = new VenueMediaUrlResolver();
        this.liveLockManager = new LiveLockManager(appContext);
        this.freeShelfRepository = new FreeShelfRepository(appContext);
        this.libraryScanCoordinator = new LibraryScanCoordinator();
        this.playerChromeCoordinator =
                new com.giga.tech1000.heartbeatz.ui.chrome.PlayerChromeCoordinator();
        this.partyLiveBridge = new PartyLiveBridge(
                partyTrackUploader,
                partyPlaybackSyncRepository,
                partyMediaLifecycle,
                partyQueueRepository,
                venueCoordinator,
                venueMediaUrlResolver,
                liveLockManager);
    }

    @NonNull
    public Context getAppContext() {
        return appContext;
    }

    /**
     * Process-wide song index (MediaStore/Room → in-memory TreeMap).
     * Prefer this over {@code SongRepository.getInstance()} in app code.
     */
    @NonNull
    public LibraryCatalog libraryCatalog() {
        return songRepository;
    }

    @NonNull
    public SongRepository songRepository() {
        return songRepository;
    }

    @NonNull
    public PartySession partySession() {
        return partySession;
    }

    /** §7 — object storage (Supabase test / R2 prod). */
    @NonNull
    public PartyMediaStore partyMediaStore() {
        return partyMediaStore;
    }

    @NonNull
    public PartyMediaConfig partyMediaConfig() {
        return partyMediaConfig;
    }

    @NonNull
    public PartyTrackUploader partyTrackUploader() {
        return partyTrackUploader;
    }

    @NonNull
    public PartyMediaLifecycle partyMediaLifecycle() {
        return partyMediaLifecycle;
    }

    /** Host writes / guests observe parties/{id}/sync */
    @NonNull
    public PartyPlaybackSyncRepository partyPlaybackSync() {
        return partyPlaybackSyncRepository;
    }

    @NonNull
    public PartyLiveBridge partyLiveBridge() {
        return partyLiveBridge;
    }

    /** Host-as-DJ shared queue (suggest / approve / ready). */
    @NonNull
    public PartyQueueRepository partyQueue() {
        return partyQueueRepository;
    }

    /** P4 Venue / same-Wi‑Fi LAN media. */
    @NonNull
    public VenueCoordinator venueCoordinator() {
        return venueCoordinator;
    }

    @NonNull
    public VenueMediaUrlResolver venueMediaUrlResolver() {
        return venueMediaUrlResolver;
    }

    /** P5 Live Lock — star WebRTC audio overlay (cap 8). */
    @NonNull
    public LiveLockManager liveLockManager() {
        return liveLockManager;
    }

    /** P7 curated legal free music index. */
    @NonNull
    public FreeShelfRepository freeShelfRepository() {
        return freeShelfRepository;
    }

    @NonNull
    public LibraryScanCoordinator libraryScanCoordinator() {
        return libraryScanCoordinator;
    }

    /** B5 — mini player / nav bottom insets for secondary screens. */
    @NonNull
    public com.giga.tech1000.heartbeatz.ui.chrome.PlayerChromeCoordinator playerChrome() {
        return playerChromeCoordinator;
    }

    /**
     * Register UIThread. Safe before or after {@code uiThread.init()}.
     * Call again after init so playback repository and helpers are bound.
     */
    public void attachUiThread(@NonNull UIThread thread) {
        this.uiThread = thread;
        // Do not call getPlaybackStateRepository() here — it throws before init().
        this.playbackStateRepository = thread.peekPlaybackStateRepository();
        this.libraryObservers = thread.getLibraryObservers();
        this.scannerManager = thread.getScannerManager();
        this.sessionIdViewModel = thread.getSessionIdViewModel();
        this.librarySetViewModel = thread.getLibrarySetViewModel();
    }

    public void detachUiThread() {
        this.uiThread = null;
        this.playbackStateRepository = null;
        this.libraryObservers = null;
        this.scannerManager = null;
        this.sessionIdViewModel = null;
        this.librarySetViewModel = null;
    }

    @Nullable
    public UIThread uiThreadOrNull() {
        return uiThread;
    }

    /**
     * @throws IllegalStateException if MainActivity has not attached UIThread yet
     */
    @NonNull
    public UIThread requireUiThread() {
        if (uiThread == null) {
            throw new IllegalStateException("UIThread not attached — call only after MainActivity init");
        }
        return uiThread;
    }

    @Nullable
    public PlaybackStateRepository playbackRepositoryOrNull() {
        return playbackStateRepository;
    }

    @Nullable
    public LibraryObservers libraryObserversOrNull() {
        return libraryObservers;
    }

    @Nullable
    public LocalMediaScannerManager scannerManagerOrNull() {
        return scannerManager;
    }

    @Nullable
    public SessionIdViewModel sessionIdViewModelOrNull() {
        return sessionIdViewModel;
    }

    @Nullable
    public LibrarySetViewModel librarySetViewModelOrNull() {
        return librarySetViewModel;
    }

    public void release() {
        partySession.release();
        try {
            songRepository.shutdown();
        } catch (Exception ignored) {
        }
        detachUiThread();
    }
}
