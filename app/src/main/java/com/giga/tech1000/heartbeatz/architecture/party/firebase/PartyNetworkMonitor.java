package com.giga.tech1000.heartbeatz.architecture.party.firebase;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Process connectivity for party flows. Owns NetworkCallback lifecycle only.
 */
public final class PartyNetworkMonitor {

    public interface Listener {
        void onNetworkChange(boolean isConnected);
    }

    private final Context appContext;
    private final ConnectivityManager connectivityManager;
    private final MutableLiveData<Boolean> connectedLiveData = new MutableLiveData<>(true);
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean connected = new AtomicBoolean(true);
    @Nullable private ConnectivityManager.NetworkCallback networkCallback;

    public PartyNetworkMonitor(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.connectivityManager =
                (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        bootstrapInitialState();
        start();
    }

    private void bootstrapInitialState() {
        boolean online = true;
        try {
            if (connectivityManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Network active = connectivityManager.getActiveNetwork();
                    NetworkCapabilities caps = active != null
                            ? connectivityManager.getNetworkCapabilities(active) : null;
                    online = caps != null && (
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
                } else {
                    android.net.NetworkInfo ni = connectivityManager.getActiveNetworkInfo();
                    online = ni != null && ni.isConnected();
                }
            }
        } catch (Exception e) {
            PartyLog.w("PartyNetworkMonitor", "initial network probe failed", e);
        }
        connected.set(online);
        connectedLiveData.postValue(online);
    }

    public void start() {
        if (connectivityManager == null || networkCallback != null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                setConnected(true);
            }

            @Override
            public void onLost(@NonNull Network network) {
                setConnected(false);
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network,
                                              @NonNull NetworkCapabilities networkCapabilities) {
                boolean has = networkCapabilities.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_INTERNET);
                setConnected(has);
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                connectivityManager.registerDefaultNetworkCallback(networkCallback);
            } else {
                NetworkRequest req = new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build();
                connectivityManager.registerNetworkCallback(req, networkCallback);
            }
        } catch (Exception e) {
            PartyLog.w("PartyNetworkMonitor", "register callback failed", e);
        }
    }

    public void stop() {
        if (connectivityManager == null || networkCallback == null) return;
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback);
        } catch (Exception e) {
            PartyLog.w("PartyNetworkMonitor", "unregister failed", e);
        }
        networkCallback = null;
    }

    public boolean isConnected() {
        return connected.get();
    }

    @NonNull
    public LiveData<Boolean> getConnectedLiveData() {
        return connectedLiveData;
    }

    public void addListener(@NonNull Listener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    private void setConnected(boolean online) {
        boolean prev = connected.getAndSet(online);
        if (prev == online) return;
        connectedLiveData.postValue(online);
        PartyLog.d("PartyNetworkMonitor", "network connected=" + online);
        for (Listener l : listeners) {
            try {
                l.onNetworkChange(online);
            } catch (Exception e) {
                PartyLog.w("PartyNetworkMonitor", "listener failed", e);
            }
        }
    }
}
