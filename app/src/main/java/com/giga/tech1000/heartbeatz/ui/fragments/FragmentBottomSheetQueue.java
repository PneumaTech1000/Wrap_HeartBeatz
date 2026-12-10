package com.giga.tech1000.heartbeatz.ui.fragments;

import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.giga.tech1000.heartbeatz.R;
import com.giga.tech1000.heartbeatz.app_worker.HeartBeatzApp;
import com.giga.tech1000.heartbeatz.ui.adapters.BaseRecyclerViewAdapter;
import com.giga.tech1000.heartbeatz.ui.adapters.BottomSheetQueueViewAdapter;
import com.giga.tech1000.heartbeatz.ui.adapters.models.BaseRecyclerViewItem;
import com.giga.tech1000.heartbeatz.ui.adapters.models.BottomSheetQueueViewItem;
import com.giga.tech1000.heartbeatz.view_models.extended_models.PlaybackCacheViewModel;
import com.giga.tech1000.heartbeatz.views.BottomSheetView;
import com.giga.tech1000.media_player.models.Song;
import com.giga.tech1000.media_player.repository.SongRepository;
import com.giga.tech1000.utils.interfaces.BottomSheetQueueAndIndexUpdate;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Unified track queue in the media-player bottom sheet.
 * <p>
 * <b>Local playback:</b> {@link #onUpdateQueue} from Media3 / UIThread queue ids.<br>
 * <b>Party live:</b> call {@link #submitPartySongs} (or later Firebase queue) so this same
 * list is the party track queue — one UI surface for both modes.
 */
@UnstableApi
public class FragmentBottomSheetQueue extends Fragment implements BottomSheetQueueAndIndexUpdate {

    private static final String TAG = "BottomSheetQueue";

    private RecyclerView recyclerView;
    private BottomSheetQueueViewAdapter adapter;
    /** Never null — empty until first queue update. */
    @NonNull
    private List<Integer> prevQueue = new ArrayList<>();
    private int prevIndex = -1;
    @Nullable
    private TreeMap<Integer, Song> songTreeMap;
    @Nullable
    private BottomSheetView parentSheetView;
    private PlaybackCacheViewModel playbackViewModel;

    /** When true, list is driven by party queue; local Media3 updates are ignored. */
    private boolean partyMode;
    @Nullable private List<Integer> pendingQueue;
    private int pendingQueueIndex = -1;
    private boolean viewReady;

    /** Required for FragmentStateAdapter recreation. */
    public FragmentBottomSheetQueue() {}

    public FragmentBottomSheetQueue(@NonNull BottomSheetView parentSheetView) {
        this.parentSheetView = parentSheetView;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.fragment_bottom_sheet_queue, container, false);
        // Attach adapter before first layout pass (avoids "No adapter attached; skipping layout")
        recyclerView = view.findViewById(R.id.bottom_sheet_queue_list);
        if (recyclerView != null) {
            recyclerView.setHasFixedSize(true);
            recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
            if (adapter == null) {
                // playbackViewModel may be null until onViewCreated — use activity if available
                try {
                    if (playbackViewModel == null && getActivity() != null) {
                        playbackViewModel = new ViewModelProvider(requireActivity())
                                .get(PlaybackCacheViewModel.class);
                    }
                } catch (Exception ignored) { }
                adapter = new BottomSheetQueueViewAdapter(new ArrayList<>(), playbackViewModel);
                adapter.setViewType(BaseRecyclerViewAdapter.ViewType.LIST);
            }
            recyclerView.setAdapter(adapter);
        }
        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (playbackViewModel == null) {
            playbackViewModel = new ViewModelProvider(requireActivity()).get(PlaybackCacheViewModel.class);
        }
        if (recyclerView == null) {
            recyclerView = view.findViewById(R.id.bottom_sheet_queue_list);
        }
        if (recyclerView != null) {
            if (adapter == null) {
                adapter = new BottomSheetQueueViewAdapter(new ArrayList<>(), playbackViewModel);
                adapter.setViewType(BaseRecyclerViewAdapter.ViewType.LIST);
            }
            if (recyclerView.getAdapter() == null) {
                recyclerView.setLayoutManager(new LinearLayoutManager(requireContext()));
                recyclerView.setAdapter(adapter);
            }
        }

        try {
            songTreeMap = HeartBeatzApp.container(requireContext()).libraryCatalog().getCachedSongs();
        } catch (Exception e) {
            Log.w(TAG, "cached songs unavailable", e);
            songTreeMap = new TreeMap<>();
        }
        if (songTreeMap == null) {
            songTreeMap = new TreeMap<>();
        }

        try {
            HeartBeatzApp.container(requireContext())
                    .requireUiThread()
                    .getPlayingCache()
                    .getPlayerCacheInfo()
                    .observe(getViewLifecycleOwner(), playingCache -> {
                        if (adapter != null && playingCache != null) {
                            adapter.setPlayingCacheInfo(playingCache);
                        }
                    });
        } catch (Exception e) {
            Log.w(TAG, "playing cache observe skipped", e);
        }

        bindPartyQueueObservers();
        observeLibraryAndPlaybackQueue();
        viewReady = true;

        // Flush any updates that arrived before the view was ready
        if (pendingQueue != null) {
            onUpdateQueue(pendingQueue, pendingQueueIndex);
            pendingQueue = null;
        } else {
            sortItem();
        }
    }

    private void observeLibraryAndPlaybackQueue() {
        try {
            var container = HeartBeatzApp.container(requireContext());
            Log.i(TAG, "observeLibraryAndPlaybackQueue start partyMode=" + partyMode
                    + " prevQueue=" + prevQueue.size());
            // Keep song map fresh as library finishes scanning
            container.libraryCatalog().getSongs().observe(getViewLifecycleOwner(), map -> {
                if (map != null) {
                    songTreeMap = map;
                    Log.d(TAG, "library songs updated mapSize=" + map.size()
                            + " prevQueue=" + prevQueue.size() + " partyMode=" + partyMode);
                    if (!partyMode && !prevQueue.isEmpty()) {
                        sortItem();
                    }
                } else {
                    Log.w(TAG, "library songs updated map=null");
                }
            });
            // Primary source: PlaybackStateRepository queue LiveData
            var playback = container.playbackRepositoryOrNull();
            Log.i(TAG, "playbackRepository=" + (playback != null));
            if (playback != null) {
                playback.getQueue().observe(getViewLifecycleOwner(), queue -> {
                    if (partyMode) {
                        Log.d(TAG, "playback queue ignored (partyMode) size="
                                + (queue != null ? queue.size() : -1));
                        return;
                    }
                    Integer idx = playback.getCurrentQueueIndex().getValue();
                    Log.i(TAG, "playback queue LiveData size="
                            + (queue != null ? queue.size() : -1) + " idx=" + idx);
                    onUpdateQueue(queue, idx != null ? idx : -1);
                });
                playback.getCurrentQueueIndex().observe(getViewLifecycleOwner(), idx -> {
                    if (partyMode) return;
                    if (idx != null && idx != prevIndex) {
                        prevIndex = idx;
                        if (adapter != null && prevIndex >= 0 && prevIndex < adapter.getItemCount()) {
                            final int scrollTo = prevIndex;
                            if (recyclerView != null) {
                                recyclerView.post(() -> {
                                    if (recyclerView != null && scrollTo < adapter.getItemCount()) {
                                        recyclerView.smoothScrollToPosition(scrollTo);
                                    }
                                });
                            }
                        }
                    }
                });
            }
        } catch (Exception e) {
            Log.w(TAG, "observeLibraryAndPlaybackQueue skipped", e);
        }
    }

    /**
     * P2 Host-as-DJ: shared Firebase queue drives this list while a party is live.
     */
    private void bindPartyQueueObservers() {
        try {
            var container = HeartBeatzApp.container(requireContext());
            var queueRepo = container.partyQueue();
            var partyVm = new ViewModelProvider(requireActivity())
                    .get(com.giga.tech1000.heartbeatz.view_models.extended_models.PartyViewModel.class);

            if (adapter != null) {
                adapter.setPartyActions(new BottomSheetQueueViewAdapter.PartyQueueActions() {
                    @Override
                    public void onApprove(@NonNull com.giga.tech1000.heartbeatz.architecture.party.PartyQueueItem item) {
                        String partyId = partyVm.getPartyId();
                        if (partyId == null || item.itemId == null) return;
                        queueRepo.approve(partyId, item.itemId);
                        // Host may already have this track local — try upload via current picker path later
                        android.widget.Toast.makeText(requireContext(),
                                R.string.party_queue_approved, android.widget.Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onReject(@NonNull com.giga.tech1000.heartbeatz.architecture.party.PartyQueueItem item) {
                        String partyId = partyVm.getPartyId();
                        if (partyId == null || item.itemId == null) return;
                        queueRepo.reject(partyId, item.itemId);
                    }

                    @Override
                    public void onRemove(@NonNull com.giga.tech1000.heartbeatz.architecture.party.PartyQueueItem item) {
                        String partyId = partyVm.getPartyId();
                        if (partyId == null || item.itemId == null) return;
                        queueRepo.remove(partyId, item.itemId);
                    }

                    @Override
                    public void onPlayReady(@NonNull com.giga.tech1000.heartbeatz.architecture.party.PartyQueueItem item) {
                        // Host: play this ready URL through party stream path
                        if (item.mediaUrl == null || item.mediaUrl.isEmpty()) {
                            android.widget.Toast.makeText(requireContext(),
                                    R.string.party_queue_not_ready, android.widget.Toast.LENGTH_SHORT).show();
                            return;
                        }
                        try {
                            var playback = container.requireUiThread().getPlaybackStateRepository();
                            playback.playPartyStream(
                                    item.mediaUrl,
                                    item.trackId,
                                    item.title,
                                    item.artist,
                                    item.album,
                                    0L,
                                    true);
                            if (item.itemId != null && partyVm.getPartyId() != null) {
                                queueRepo.markPlaying(partyVm.getPartyId(), item.itemId);
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "playReady failed", e);
                        }
                    }
                });
            }

            queueRepo.getQueue().observe(getViewLifecycleOwner(), items -> {
                if (items == null) return;
                boolean hosting = false;
                try {
                    hosting = partyVm.isHosting();
                } catch (Exception ignored) { }
                boolean inParty = queueRepo.getActivePartyId() != null;
                if (!inParty && items.isEmpty()) {
                    if (partyMode) {
                        clearPartyMode();
                    }
                    return;
                }
                if (!inParty) return;

                partyMode = true;
                if (adapter != null) {
                    adapter.setPartyMode(true, hosting);
                }
                List<BaseRecyclerViewItem> rows = new ArrayList<>();
                for (var qi : items) {
                    if (qi == null || !qi.isVisibleInQueue()) continue;
                    rows.add(new BottomSheetQueueViewItem(qi.toDisplaySong(), qi));
                }
                if (adapter == null) {
                    adapter = new BottomSheetQueueViewAdapter(rows, playbackViewModel);
                    adapter.setViewType(BaseRecyclerViewAdapter.ViewType.LIST);
                    adapter.setPartyMode(true, hosting);
                    if (recyclerView != null) recyclerView.setAdapter(adapter);
                } else {
                    adapter.setItems(rows);
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "party queue observe skipped", e);
        }
    }

    public BottomSheetQueueAndIndexUpdate getCallback() {
        return this;
    }

    /**
     * Switch to party queue display. While active, {@link #onUpdateQueue} does not overwrite.
     */
    public void setPartyMode(boolean enabled) {
        this.partyMode = enabled;
    }

    public boolean isPartyMode() {
        return partyMode;
    }

    /**
     * Party live queue: ordered songs already resolved (from cloud/local after approve).
     */
    public void submitPartySongs(@NonNull List<Song> songs, int currentIndex) {
        partyMode = true;
        prevIndex = currentIndex;
        prevQueue = new ArrayList<>();
        for (Song s : songs) {
            if (s != null) prevQueue.add((int) s.getId());
        }
        displayItem(new ArrayList<>(songs));
    }

    /**
     * Exit party mode and show local Media3 queue again (if any).
     */
    public void clearPartyMode() {
        partyMode = false;
        sortItem();
    }

    private void displayItem(@Nullable List<Song> songs) {
        if (recyclerView == null) return;
        List<BaseRecyclerViewItem> newItems = new ArrayList<>();
        if (songs != null) {
            for (Song song : songs) {
                if (song != null) {
                    newItems.add(new BottomSheetQueueViewItem(song));
                }
            }
        }

        Log.i(TAG, "displayItem rows=" + newItems.size()
                + " adapterWasNull=" + (adapter == null)
                + " rvAttached=" + (recyclerView.getAdapter() != null));
        if (adapter == null) {
            adapter = new BottomSheetQueueViewAdapter(newItems, playbackViewModel);
            adapter.setViewType(BaseRecyclerViewAdapter.ViewType.LIST);
            recyclerView.setAdapter(adapter);
        } else {
            adapter.setItems(newItems);
        }
        Log.d(TAG, "displayItem done itemCount=" + adapter.getItemCount());

        if (prevIndex >= 0 && prevIndex < newItems.size()) {
            final int scrollTo = prevIndex;
            recyclerView.post(() -> {
                if (recyclerView != null && scrollTo < adapter.getItemCount()) {
                    recyclerView.smoothScrollToPosition(scrollTo);
                }
            });
        }
    }

    private void sortItem() {
        List<Song> songs = new ArrayList<>();
        List<Integer> queue = prevQueue;
        if (queue == null) {
            queue = new ArrayList<>();
            prevQueue = queue;
        }

        // Always refresh cache snapshot
        try {
            TreeMap<Integer, Song> latest =
                    HeartBeatzApp.container(requireContext()).libraryCatalog().getCachedSongs();
            if (latest != null && !latest.isEmpty()) {
                songTreeMap = latest;
            }
        } catch (Exception ignored) { }

        TreeMap<Integer, Song> map = songTreeMap != null ? songTreeMap : new TreeMap<>();

        for (Integer id : queue) {
            if (id == null) continue;
            Song song = map.get(id);
            if (song == null) {
                // Fallback: linear scan (ids may not match map keys in edge cases)
                for (Song s : map.values()) {
                    if (s != null && (int) s.getId() == id) {
                        song = s;
                        break;
                    }
                }
            }
            if (song != null) {
                songs.add(song);
            } else {
                // Placeholder so the queue row is never silently dropped
                Song placeholder = new Song();
                try {
                    placeholder.setId(id);
                    placeholder.setTitle("Track " + id);
                    placeholder.setArtist("");
                } catch (Exception ignored) { }
                songs.add(placeholder);
            }
        }

        int placeholders = 0;
        for (Song s : songs) {
            if (s != null && s.getTitle() != null && s.getTitle().startsWith("Track ")) {
                placeholders++;
            }
        }
        Log.i(TAG, "sortItem size=" + queue.size()
                + " resolved=" + songs.size()
                + " placeholders=" + placeholders
                + " partyMode=" + partyMode
                + " mapSize=" + map.size()
                + " prevIndex=" + prevIndex
                + " adapter=" + (adapter != null)
                + " rv=" + (recyclerView != null));
        if (!queue.isEmpty() && songs.isEmpty()) {
            Log.e(TAG, "queue non-empty but zero songs resolved — ids=" + queue);
        }
        displayItem(songs);
    }

    @Override
    public void onUpdateQueue(@Nullable List<Integer> queue, int queueIndex) {
        // Party owns the list while live
        if (partyMode) {
            Log.d(TAG, "onUpdateQueue ignored (partyMode)");
            return;
        }

        if (!viewReady || recyclerView == null) {
            pendingQueue = queue != null ? new ArrayList<>(queue) : new ArrayList<>();
            pendingQueueIndex = queueIndex;
            Log.w(TAG, "onUpdateQueue deferred viewReady=" + viewReady
                    + " rvNull=" + (recyclerView == null)
                    + " size=" + (queue != null ? queue.size() : 0)
                    + " idx=" + queueIndex);
            return;
        }
        Log.i(TAG, "onUpdateQueue size=" + (queue != null ? queue.size() : -1)
                + " idx=" + queueIndex
                + " partyMode=" + partyMode
                + " mapSize=" + (songTreeMap != null ? songTreeMap.size() : -1));

        if (queueIndex != prevIndex) {
            prevIndex = queueIndex;
        }
        if (queue != null) {
            prevQueue = new ArrayList<>(queue);
        } else {
            prevQueue = new ArrayList<>();
        }

        if (songTreeMap == null || songTreeMap.isEmpty()) {
            try {
                songTreeMap = HeartBeatzApp.container(requireContext()).libraryCatalog().getCachedSongs();
            } catch (Exception ignored) {
                songTreeMap = new TreeMap<>();
            }
        }
        sortItem();
    }
}
