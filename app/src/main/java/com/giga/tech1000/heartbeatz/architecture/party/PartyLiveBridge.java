package com.giga.tech1000.heartbeatz.architecture.party;

import com.giga.tech1000.heartbeatz.architecture.DomainThreads;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.concurrent.atomic.AtomicInteger;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import com.giga.tech1000.heartbeatz.architecture.media.PartyMediaObject;
import com.giga.tech1000.heartbeatz.architecture.media.PartyMediaLifecycle;
import com.giga.tech1000.heartbeatz.architecture.media.PartyTrackUploader;
import com.giga.tech1000.heartbeatz.architecture.repositories.PlaybackStateRepository;
import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeAnchor;
import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeEngine;
import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeEnginePhase;
import com.giga.tech1000.heartbeatz.architecture.timeengine.TimeEnginePlayerBridge;
import com.giga.tech1000.media_player.models.Song;

import java.io.File;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;
import com.giga.tech1000.heartbeatz.architecture.party.venue.VenueCoordinator;
import com.giga.tech1000.heartbeatz.architecture.party.venue.VenueMediaUrlResolver;
import com.giga.tech1000.heartbeatz.architecture.party.live.LiveLockManager;
/**
 * Host: upload track → hand off to same cloud URL → publish SET anchors.
 * Guest: {@link TimeEngine} + {@link TimeEnginePlayerBridge}
 * (LOADING → BUFFERING → ARMED → LOCKED free-run; bias learn; rare hard seek).
 * <p>
 * P0 harden: host plays uploaded URL, periodic epoch re-anchor, seek detect,
 * sticky media, concrete epochServerMs, sync-quality LiveData.
 */
public final class PartyLiveBridge {
    /** Host position heartbeat — light load, not a tight loop. */
    private static final long HEARTBEAT_MS = 2_000L;
    /** Floor between non-forced Firebase writes (CPU / radio / heat). */
    private static final long MIN_PUBLISH_GAP_MS = 1_800L;
    /**
     * While playing, force a fresh epoch (same scheduleId) so long tracks stay
     * anchored without full guest re-arm. ~25s balances radio vs accuracy.
     */
    private static final long REANCHOR_INTERVAL_MS = 25_000L;
    /** Media vs wall skew larger than this ⇒ treat as host seek/scrub. */
    private static final long SEEK_DETECT_JUMP_MS = 2_500L;
    /** After cloud handoff, wait for Media3 settle before force-epoch publish. */
    private static final long CLOUD_HANDOFF_SETTLE_MS = 400L;

    private final PartyTrackUploader uploader;
    private final PartyPlaybackSyncRepository syncRepo;
    private final PartyMediaLifecycle mediaLifecycle;
    @Nullable private final PartyQueueRepository queueRepo;
    @Nullable private final VenueCoordinator venueCoordinator;
    @Nullable private final VenueMediaUrlResolver venueResolver;
    @Nullable private final LiveLockManager liveLockManager;
    @Nullable private String lastLanMediaUrl;
    @Nullable private java.io.File lastLocalFile;
    private final TimeEngine timeEngine = new TimeEngine();
    private final TimeEnginePlayerBridge playerBridge = new TimeEnginePlayerBridge(timeEngine);
    private final HostSetPublisher hostPublisher;
    private final GuestSyncMetrics guestMetrics = new GuestSyncMetrics();

    @Nullable private PlaybackStateRepository playback;
    @Nullable private String activePartyId;
    private boolean hosting;
    /** Dedup play/pause LiveData emissions. */
    private boolean lastPublishedPlaying;
    private long lastPublishMonoMs;

    @Nullable private String lastUploadedTrackId;
    @Nullable private String lastMediaUrl;
    @Nullable private String lastObjectKey;
    @Nullable private String lastTitle;
    @Nullable private String lastArtist;
    @Nullable private String lastAlbum;

    /**
     * While true, ignore song LiveData (cloud handoff posts a synthetic Song
     * and must not trigger another upload).
     */
    private boolean suppressHostSongUpload;
    /** Track id for which cloud handoff already ran this party session. */
    @Nullable private String cloudHandoffTrackId;

    /** Guest: last known good stream URL (host packets may omit URL; never wipe this). */
    @Nullable private String guestStickyMediaUrl;
    @Nullable private String guestStickyObjectKey;

    private final MutableLiveData<PartyPlaybackSync> latestSync = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> guestLockedUi = new MutableLiveData<>(false);
    // ideal + sync quality owned by GuestSyncMetrics

    @Nullable private Observer<Song> songObserver;
    @Nullable private Observer<Boolean> playingObserver;
    @Nullable private Observer<PartyTrackUploader.Status> uploadObserver;
    /** Stable observer instance — method refs cannot be removed from LiveData. */
    @Nullable private Observer<PartyPlaybackSync> guestSyncObserver;

    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (hosting && activePartyId != null && playback != null) {
                hostHeartbeatTick();
                DomainThreads.postOnMainDelayed(this, HEARTBEAT_MS);
            }
        }
    };

    public PartyLiveBridge(
            @NonNull PartyTrackUploader uploader,
            @NonNull PartyPlaybackSyncRepository syncRepo,
            @NonNull PartyMediaLifecycle mediaLifecycle,
            @Nullable PartyQueueRepository queueRepo,
            @Nullable VenueCoordinator venueCoordinator,
            @Nullable VenueMediaUrlResolver venueResolver,
            @Nullable LiveLockManager liveLockManager) {
        this.uploader = uploader;
        this.syncRepo = syncRepo;
        this.mediaLifecycle = mediaLifecycle;
        this.queueRepo = queueRepo;
        this.venueCoordinator = venueCoordinator;
        this.venueResolver = venueResolver;
        this.liveLockManager = liveLockManager;
        this.hostPublisher = new HostSetPublisher((partyId, sync) -> {
            latestSync.postValue(sync);
            syncRepo.publishHostSync(partyId, sync);
        });
    }

    @NonNull
    public androidx.lifecycle.LiveData<PartyFailure> observeFailures() {
        return PartyFailureReporter.get().latestFailure();
    }

    @NonNull
    public androidx.lifecycle.LiveData<PartyFailure> observeHardFailures() {
        return PartyFailureReporter.get().latestHardFailure();
    }

    public TimeEngine timeEngine() {
        return timeEngine;
    }

    @NonNull
    public TimeEnginePlayerBridge playerBridge() {
        return playerBridge;
    }

    @NonNull
    public LiveData<PartyPlaybackSync> getLatestSync() {
        return latestSync;
    }

    @NonNull
    public LiveData<Boolean> getGuestLockedUi() {
        return guestLockedUi;
    }

    /** Alias used by RootMediaPlayerPanel. */
    @NonNull
    public LiveData<Boolean> isGuestPlayerLocked() {
        return guestLockedUi;
    }

    @NonNull
    public LiveData<Long> getIdealPosition() {
        return guestMetrics.getIdealPosition();
    }

    @NonNull
    public LiveData<Boolean> getGuestReadyForUi() {
        return playerBridge.getReadyForUi();
    }

    /** Guest sync quality for UI chip (tight / soft / drifting). */
    @NonNull
    public LiveData<PartySyncQuality> getSyncQuality() {
        return guestMetrics.getSyncQuality();
    }

    /**
     * Call when host party is live. Idempotent for the same partyId — LiveData
     * re-emits of HOSTING must not tear down session / clear mediaUrl.
     */
    public void startHost(@NonNull String partyId, @NonNull PlaybackStateRepository playbackRepo) {
        if (hosting && partyId.equals(activePartyId)) {
            this.playback = playbackRepo;
            return; // silent — avoid LiveData re-emit log spam
        }

        stopAll();
        this.activePartyId = partyId;
        this.hosting = true;
        this.playback = playbackRepo;
        guestLockedUi.postValue(false);
        PartyServerClock.get().start();
        timeEngine.startSession();
        // Host does not drive local player through TimeEngine
        playerBridge.attachPlayback(null);
        bindHostObservers();
        Song song = playback.getCurrentSongSync();
        if (song != null) {
            onHostSong(song);
        }
        DomainThreads.removeCallbacks(heartbeat);
        DomainThreads.postOnMainDelayed(heartbeat, HEARTBEAT_MS);
        if (queueRepo != null) {
            queueRepo.observeParty(partyId);
        }
        if (venueCoordinator != null) {
            venueCoordinator.startHost(partyId);
        }
        com.giga.tech1000.heartbeatz.architecture.party.playhead.PartyPlayheadAuthority
                .get().enterStandardParty(partyId, true);
        PartyLog.i("PartyLiveBridge", "Host bridge started party=" + partyId);
    }

    /**
     * Call when guest JOINED. Idempotent for the same partyId so auth LiveData
     * re-emits do not tear down an already-running session.
     */
    private final AtomicInteger guestSessionGeneration = new AtomicInteger(0);
    private volatile int activeGuestSession = 0;

    public void startGuest(@NonNull String partyId) {
        if (!hosting
                && partyId.equals(activePartyId)
                && guestSyncObserver != null) {
            // Already wired for this party — only refresh playback binding
            if (playback != null) {
                playerBridge.attachPlayback(playback);
            }
            PartyLog.d("PartyLiveBridge", "Guest bridge already active party=" + partyId
                    + " phase=" + timeEngine.phase());
            return;
        }

        stopAll();
        this.activePartyId = partyId;
        this.hosting = false;
        this.activeGuestSession = guestSessionGeneration.incrementAndGet();
        guestLockedUi.postValue(true);
        PartyServerClock.get().start();

        if (playback == null) {
            PartyLog.e("PartyLiveBridge", "startGuest: PlaybackStateRepository is null — "
                    + "call attachPlaybackForGuest() first");
        }
        playerBridge.attachPlayback(playback);
        playerBridge.onSessionStart();

        guestSyncObserver = this::onGuestSync;
        syncRepo.observeParty(partyId);
        syncRepo.getSync().observeForever(guestSyncObserver);

        // Only apply cache for THIS party (observeParty clears foreign packets)
        PartyPlaybackSync existing = syncRepo.getSyncForParty(partyId);
        if (existing != null) {
            DomainThreads.runOnMain(() -> onGuestSync(existing));
        }

        if (queueRepo != null) {
            queueRepo.observeParty(partyId);
        }
        if (venueCoordinator != null) {
            venueCoordinator.observeGuest(partyId);
        }
        com.giga.tech1000.heartbeatz.architecture.party.playhead.PartyPlayheadAuthority
                .get().enterStandardParty(partyId, false);
        PartyLog.i("PartyLiveBridge", "Guest bridge started party=" + partyId
                + " playback=" + (playback != null)
                + " hasCachedSync=" + (existing != null));
    }

    public void stopAll() {
        DomainThreads.removeCallbacks(heartbeat);
        unbindHostObservers();
        syncRepo.stopObserving();
        if (guestSyncObserver != null) {
            try {
                syncRepo.getSync().removeObserver(guestSyncObserver);
            } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                    "PartyLiveBridge", "SET/publish path failed", e);
        }
            guestSyncObserver = null;
        }
        if (queueRepo != null) {
            queueRepo.stopObserving();
        }
        if (venueCoordinator != null) {
            venueCoordinator.shutdown();
        }
        if (liveLockManager != null) {
            liveLockManager.stop();
        }
        lastLanMediaUrl = null;
        lastLocalFile = null;
        playerBridge.reset();
        hosting = false;
        lastPublishedPlaying = false;
        lastPublishMonoMs = 0L;
        activePartyId = null;
        lastUploadedTrackId = null;
        lastMediaUrl = null;
        lastObjectKey = null;
        lastTitle = null;
        lastArtist = null;
        lastAlbum = null;
        hostPublisher.reset();
        suppressHostSongUpload = false;
        cloudHandoffTrackId = null;
        guestStickyMediaUrl = null;
        guestStickyObjectKey = null;
        guestLockedUi.postValue(false);
        latestSync.postValue(null);
        guestMetrics.reset();
        com.giga.tech1000.heartbeatz.architecture.party.playhead.PartyPlayheadAuthority
                .get().clearParty();
        PartyFailureReporter.get().clear();
    }

    public void attachPlaybackForGuest(@Nullable PlaybackStateRepository repo) {
        this.playback = repo;
        playerBridge.attachPlayback(repo);
        PartyLog.d("PartyLiveBridge", "attachPlaybackForGuest repo=" + (repo != null));
    }

    private void bindHostObservers() {
        if (playback == null) return;
        songObserver = this::onHostSong;
        playingObserver = playing -> {
            // Pause / play only — new schedule id; guests must pause immediately
            boolean now = Boolean.TRUE.equals(playing);
            if (now == lastPublishedPlaying && lastPublishMonoMs > 0) {
                return; // ignore duplicate LiveData emissions
            }
            lastPublishedPlaying = now;
            lastPublishMonoMs = SystemClock.elapsedRealtime();
            publishPositionOnly(true);
            if (now) {
                DomainThreads.removeCallbacks(heartbeat);
                DomainThreads.postOnMainDelayed(heartbeat, HEARTBEAT_MS);
            }
        };
        playback.getCurrentSong().observeForever(songObserver);
        playback.isPlaying().observeForever(playingObserver);

        uploadObserver = status -> {
            if (status == null) return;
            if (status.state == PartyTrackUploader.State.SUCCESS && status.result != null) {
                onHostUploadSuccess(status.result);
            } else if (status.state == PartyTrackUploader.State.ERROR) {
                PartyLog.e("PartyLiveBridge", "Upload error: " + status.errorMessage);
            }
        };
        uploader.getStatus().observeForever(uploadObserver);
    }

    /**
     * Register object, hand host playback to the same public URL guests will use,
     * then force a new epoch so the timeline matches the cloud decoder path.
     */
    private void onHostUploadSuccess(@NonNull PartyMediaObject obj) {
        if (obj.mediaUrl != null && !obj.mediaUrl.isEmpty()) {
            lastMediaUrl = obj.mediaUrl;
        }
        if (obj.objectKey != null && !obj.objectKey.isEmpty()) {
            lastObjectKey = obj.objectKey;
        }
        if (activePartyId != null && lastObjectKey != null) {
            mediaLifecycle.registerUploaded(activePartyId, lastObjectKey, lastUploadedTrackId);
        }
        // P2: keep shared DJ queue in sync with host cloud media
        if (queueRepo != null && activePartyId != null && lastMediaUrl != null) {
            try {
                long dur = 0L;
                if (playback != null) {
                    try {
                        dur = playback.getCurrentDurationSync();
                    } catch (Exception e) {
                        PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                                "PartyLiveBridge", "read duration for SET publish", e);
                    }
                }
                queueRepo.hostMarkTrackReady(
                        activePartyId,
                        lastUploadedTrackId,
                        lastMediaUrl,
                        lastObjectKey,
                        lastTitle,
                        lastArtist,
                        lastAlbum,
                        dur);
            } catch (Exception e) {
                PartyLog.w("PartyLiveBridge", "queue mark ready skipped: " + e.getMessage());
            }
        }
        PartyLog.i("PartyLiveBridge", "Upload ready url sticky=" + (lastMediaUrl != null)
                + " key=" + lastObjectKey);

        if (lastMediaUrl == null || lastMediaUrl.isEmpty() || playback == null) {
            publishFullSync(playback != null && playback.isPlayingSync(), true, true);
            return;
        }

        final String url = lastMediaUrl;
        final String trackId = lastUploadedTrackId;
        final long pos = Math.max(0L, playback.getCurrentPositionSync());
        final boolean playing = playback.isPlayingSync();

        // Avoid re-entrant upload when synthetic Song is posted
        suppressHostSongUpload = true;
        cloudHandoffTrackId = trackId;
        try {
            playback.playPartyStream(
                    url,
                    trackId,
                    lastTitle,
                    lastArtist,
                    lastAlbum,
                    pos,
                    playing);
            PartyLog.i("SET", "hostCloudHandoff url=… trackId=" + trackId
                    + " pos=" + pos + " play=" + playing);
        } catch (Exception e) {
            PartyLog.e("PartyLiveBridge", "host cloud handoff failed", e);
            suppressHostSongUpload = false;
            publishFullSync(playing, true, true);
            return;
        }

        // Settle Media3 prepare/seek, then publish authoritative epoch from stream position
        DomainThreads.postOnMainDelayed(() -> {
            suppressHostSongUpload = false;
            if (!hosting || activePartyId == null || playback == null) return;
            if (lastMediaUrl == null || !lastMediaUrl.equals(url)) return;
            boolean stillPlaying = playback.isPlayingSync();
            publishFullSync(stillPlaying, true, true);
            hostPublisher.markForceEpochNow();
        }, CLOUD_HANDOFF_SETTLE_MS);
    }

    private void unbindHostObservers() {
        if (playback != null) {
            if (songObserver != null) {
                try {
                    playback.getCurrentSong().removeObserver(songObserver);
                } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                    "PartyLiveBridge", "SET/publish path failed", e);
        }
            }
            if (playingObserver != null) {
                try {
                    playback.isPlaying().removeObserver(playingObserver);
                } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                    "PartyLiveBridge", "SET/publish path failed", e);
        }
            }
        }
        if (uploadObserver != null) {
            try {
                uploader.getStatus().removeObserver(uploadObserver);
            } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                    "PartyLiveBridge", "SET/publish path failed", e);
        }
        }
        songObserver = null;
        playingObserver = null;
        uploadObserver = null;
    }

    private void onHostSong(@Nullable Song song) {
        if (!hosting || activePartyId == null || song == null) return;
        if (suppressHostSongUpload) {
            PartyLog.d("PartyLiveBridge", "onHostSong suppressed (cloud handoff)");
            return;
        }

        String trackId = String.valueOf(song.getId());
        String dataPath = null;
        try {
            dataPath = song.getData();
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                    "PartyLiveBridge", "SET/publish path failed", e);
        }

        // Already playing the party cloud URL for this track — do not re-upload
        if (lastMediaUrl != null
                && dataPath != null
                && dataPath.equals(lastMediaUrl)) {
            return;
        }
        if (trackId.equals(cloudHandoffTrackId)
                && lastMediaUrl != null
                && !lastMediaUrl.isEmpty()) {
            return;
        }

        boolean trackChanged = lastUploadedTrackId == null || !lastUploadedTrackId.equals(trackId);
        lastUploadedTrackId = trackId;
        lastTitle = song.getTitle();
        lastArtist = song.getArtist();
        try {
            lastAlbum = song.getAlbum();
        } catch (Exception e) {
            lastAlbum = null;
        }

        // New track → clear previous URL until upload finishes (do not publish null URL)
        if (trackChanged) {
            lastMediaUrl = null;
            lastObjectKey = null;
            hostPublisher.reset();
            cloudHandoffTrackId = null;
            lastLocalFile = null;
            lastLanMediaUrl = null;
        } else if (lastMediaUrl != null && !lastMediaUrl.isEmpty()) {
            // Same track already uploaded this session
            return;
        }

        File file = null;
        try {
            if (dataPath != null && !dataPath.isEmpty() && !dataPath.startsWith("http")) {
                file = new File(dataPath);
            }
        } catch (Exception e) {
            PartyLog.w("PartyLiveBridge", "No local path for song", e);
        }
        if (file == null || !file.exists()) {
            PartyLog.w("PartyLiveBridge", "No file to upload for track " + trackId
                    + " data=" + dataPath);
            return;
        }
        String mime = resolveAudioMime(file);
        lastLocalFile = file;
        if (venueCoordinator != null) {
            venueCoordinator.registerLocalTrack(trackId, file);
            lastLanMediaUrl = venueCoordinator.lanTrackUrl(trackId);
        }
        PartyLog.d("PartyLiveBridge", "Uploading party track " + trackId
                + " " + file.getName() + " mime=" + mime
                + " lan=" + lastLanMediaUrl);
        uploader.uploadAsync(activePartyId, trackId, file, mime, null);
    }

    /**
     * Supabase rejects wildcard {@code audio/*}. Map extension → concrete type.
     */
    @NonNull
    private static String resolveAudioMime(@NonNull File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase() : "";
        switch (ext) {
            case "mp3":
            case "mpga":
            case "mp2":
                return "audio/mpeg";
            case "m4a":
            case "m4b":
                return "audio/mp4";
            case "aac":
                return "audio/aac";
            case "ogg":
            case "oga":
            case "opus":
                return "audio/ogg";
            case "wav":
                return "audio/wav";
            case "flac":
                return "audio/flac";
            case "wma":
                return "audio/x-ms-wma";
            case "webm":
                return "audio/webm";
            default:
                // Unknown extension — still send a concrete type Supabase accepts
                return "audio/mpeg";
        }
    }

    /**
     * Heartbeat: quiet position publish, seek detection, or periodic epoch re-anchor.
     */
    private HostSetPublisher.Snapshot hostSnapshot() {
        final PlaybackStateRepository pb = playback;
        final String mediaUrl = lastMediaUrl;
        final String objectKey = lastObjectKey;
        final String trackId = lastUploadedTrackId;
        final String title = lastTitle;
        final String artist = lastArtist;
        final String album = lastAlbum;
        String lan = lastLanMediaUrl;
        if ((lan == null || lan.isEmpty()) && venueCoordinator != null && trackId != null) {
            lan = venueCoordinator.lanTrackUrl(trackId);
            if (lan != null) lastLanMediaUrl = lan;
        }
        final String lanFinal = lan;
        return new HostSetPublisher.Snapshot() {
            @Override public String mediaUrl() { return mediaUrl; }
            @Override public String objectKey() { return objectKey; }
            @Override public String trackId() { return trackId; }
            @Override public String title() { return title; }
            @Override public String artist() { return artist; }
            @Override public String album() { return album; }
            @Override public String lanMediaUrl() { return lanFinal; }
            @Override public long positionMs() {
                try { return pb != null ? pb.getCurrentPositionSync() : 0L; }
                catch (Exception e) {
                    PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                            "PartyLiveBridge", "position sample", e);
                    return 0L;
                }
            }
            @Override public long durationMs() {
                try { return pb != null ? pb.getCurrentDurationSync() : 0L; }
                catch (Exception e) {
                    PartyFailureReporter.get().soft(PartyFailureCode.SET_PUBLISH,
                            "PartyLiveBridge", "duration sample", e);
                    return 0L;
                }
            }
            @Override public boolean isPlaying() {
                try { return pb != null && pb.isPlayingSync(); }
                catch (Exception e) { return false; }
            }
        };
    }

    private void hostHeartbeatTick() {
        if (!hosting || activePartyId == null || playback == null) return;
        hostPublisher.onHeartbeat(activePartyId, hostSnapshot());
    }

    private void publishPositionOnly(boolean forceTransport) {
        if (!hosting || activePartyId == null || playback == null) return;
        hostPublisher.publishPositionOnly(activePartyId, hostSnapshot(), forceTransport);
    }

    private void publishFullSync(boolean isPlaying, boolean forceEpoch, boolean bumpSchedule) {
        if (!hosting || activePartyId == null || playback == null) return;
        // isPlaying from caller is authoritative for transport events (pause/play)
        HostSetPublisher.Snapshot base = hostSnapshot();
        HostSetPublisher.Snapshot snap = new HostSetPublisher.Snapshot() {
            @Override public String mediaUrl() { return base.mediaUrl(); }
            @Override public String objectKey() { return base.objectKey(); }
            @Override public String trackId() { return base.trackId(); }
            @Override public String title() { return base.title(); }
            @Override public String artist() { return base.artist(); }
            @Override public String album() { return base.album(); }
            @Override public String lanMediaUrl() { return base.lanMediaUrl(); }
            @Override public long positionMs() { return base.positionMs(); }
            @Override public long durationMs() { return base.durationMs(); }
            @Override public boolean isPlaying() { return isPlaying; }
        };
        hostPublisher.publishFull(activePartyId, snap, forceEpoch, bumpSchedule);
    }

    private void onGuestSync(@Nullable PartyPlaybackSync sync) {

        if (hosting) return;
        if (activePartyId == null) return;
        if (sync == null) {
            latestSync.postValue(null);
            return;
        }
        if (sync.receivedAtDeviceMs <= 0) {
            sync.receivedAtDeviceMs = System.currentTimeMillis();
        }

        // Sticky URL: pure rules in SetStickyMedia (host heartbeats may omit mediaUrl)
        SetStickyMedia.Result sticky = SetStickyMedia.apply(
                sync.mediaUrl, sync.objectKey, sync.lanMediaUrl,
                guestStickyMediaUrl, guestStickyObjectKey);
        guestStickyMediaUrl = sticky.stickyUrl;
        guestStickyObjectKey = sticky.stickyObjectKey;
        sync.mediaUrl = sticky.mediaUrl;
        sync.objectKey = sticky.objectKey;
        boolean hasUrl = sticky.hasPlayableUrl;

        if (!hasUrl) {
            PartyLog.d("SET", "guestRx scheduleId=" + sync.scheduleId
                    + " hasUrl=false playing=" + sync.isPlaying
                    + " pos=" + sync.positionMs);
            latestSync.postValue(sync);
            return;
        }

        if (playback == null) {
            PartyLog.e("PartyLiveBridge", "guest sync: playback still null");
            latestSync.postValue(sync);
            return;
        }

        // P5 Live Lock: when WebRTC audio is authoritative, do not SET-seek Media3
        if (liveLockManager != null && liveLockManager.isLiveNow()) {
            PartyLog.d("LiveLock", "SET chase suppressed (WebRTC live) scheduleId="
                    + sync.scheduleId + " title=" + sync.title);
            latestSync.postValue(sync);
            return;
        }

        // P4 Venue: probe LAN off main thread, then apply anchor with preferred URL
        final PartyPlaybackSync packet = sync;
        Runnable apply = () -> {
            long monoRecv = SystemClock.elapsedRealtime();
            TimeAnchor anchor = TimeAnchor.fromSync(packet, monoRecv);
            playerBridge.onAnchor(anchor);
            latestSync.postValue(packet);
            // ideal/quality logging continues below only when applied inline
        };

        if (venueResolver != null && venueCoordinator != null) {
            var meta = venueCoordinator.getVenueMeta().getValue();
            boolean venueOn = meta != null && meta.enabled;
            String lan = packet.lanMediaUrl;
            if ((lan == null || lan.isEmpty()) && venueOn && packet.trackId != null) {
                lan = venueCoordinator.lanTrackUrl(packet.trackId);
            }
            final String lanUrl = lan;
            if (venueOn && lanUrl != null && !lanUrl.isEmpty()) {
                final String cloud = packet.mediaUrl;
                final int sessionAtStart = activeGuestSession;
                final String partyAtStart = activePartyId;
                venueResolver.resolveAsync(cloud, lanUrl, true, preferred -> DomainThreads.runOnMain(() -> {
                    if (sessionAtStart != activeGuestSession
                            || partyAtStart == null
                            || !partyAtStart.equals(activePartyId)) {
                        PartyLog.d("PartyLiveBridge", "drop stale venue resolve session="
                                + sessionAtStart + " active=" + activeGuestSession);
                        return;
                    }
                    if (preferred != null && !preferred.isEmpty()) {
                        packet.mediaUrl = preferred;
                    }
                    long monoRecv = SystemClock.elapsedRealtime();
                    TimeAnchor anchor = TimeAnchor.fromSync(packet, monoRecv);
                    playerBridge.onAnchor(anchor);
                    finishGuestSyncMetrics(packet, monoRecv);
                }));
                return;
            }
        }

        long monoRecv = SystemClock.elapsedRealtime();
        TimeAnchor anchor = TimeAnchor.fromSync(packet, monoRecv);
        playerBridge.onAnchor(anchor);
        finishGuestSyncMetrics(packet, monoRecv);
    }

    private void finishGuestSyncMetrics(@NonNull PartyPlaybackSync sync, long monoRecv) {
        long local = -1L;
        try {
            if (playback != null) {
                local = playback.getCurrentPositionSync();
            }
        } catch (Exception e) {
            PartyFailureReporter.get().soft(PartyFailureCode.PLAYBACK_TRANSPORT,
                    "PartyLiveBridge", "read position for SET metrics", e);
        }
        guestMetrics.onGuestPacket(sync, timeEngine, local, monoRecv);
    }


    public void onHostRemovedTrack(@Nullable String objectKey) {
        if (objectKey == null || objectKey.isEmpty()) return;
        if (activePartyId != null) {
            mediaLifecycle.deleteTrackObject(activePartyId, objectKey);
        } else {
            mediaLifecycle.deleteTrackObject(objectKey);
        }
        if (objectKey.equals(lastObjectKey)) {
            lastObjectKey = null;
            lastMediaUrl = null;
        }
    }

    public void onPartyClosed(@Nullable String partyId) {
        if (partyId == null || partyId.isEmpty()) return;
        mediaLifecycle.purgeParty(partyId);
        if (partyId.equals(activePartyId)) {
            lastObjectKey = null;
            lastMediaUrl = null;
            lastUploadedTrackId = null;
        }
        PartyLog.i("PartyLiveBridge", "Party media purge scheduled for " + partyId);
    }

}
