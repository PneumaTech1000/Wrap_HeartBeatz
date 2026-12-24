package com.giga.tech1000.heartbeatz.architecture.party.backend;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Task;
import com.google.firebase.functions.FirebaseFunctions;
import com.google.firebase.functions.HttpsCallableResult;

import java.util.HashMap;
import java.util.Map;

/**
 * Thin callable client for Phase 2 party lifecycle Functions.
 * Wire {@link com.giga.tech1000.heartbeatz.architecture.repositories.EnhancedFirebasePartyHostRepository}
 * to these methods in Phase 3 (Android migration).
 */
public final class PartyCloudFunctions {

    public static final String CREATE = "createPartyFn";
    public static final String JOIN = "joinPartyFn";
    public static final String LEAVE = "leavePartyFn";
    public static final String REMOVE_MEMBER = "removeMemberFn";
    public static final String CLOSE = "closePartyFn";

    private final FirebaseFunctions functions;

    public PartyCloudFunctions() {
        this(FirebaseFunctions.getInstance());
    }

    public PartyCloudFunctions(@NonNull FirebaseFunctions functions) {
        this.functions = functions;
    }

    @NonNull
    public Task<HttpsCallableResult> createParty(
            @NonNull String partyName,
            boolean passwordProtected,
            @Nullable String pin) {
        Map<String, Object> data = new HashMap<>();
        data.put("partyName", partyName);
        data.put("passwordProtected", passwordProtected);
        if (passwordProtected && pin != null) {
            data.put("pin", pin);
        }
        return functions.getHttpsCallable(CREATE).call(data);
    }

    @NonNull
    public Task<HttpsCallableResult> joinParty(
            @NonNull String partyId,
            @Nullable String pin) {
        Map<String, Object> data = new HashMap<>();
        data.put("partyId", partyId);
        if (pin != null && !pin.isEmpty()) {
            data.put("pin", pin);
        }
        return functions.getHttpsCallable(JOIN).call(data);
    }

    @NonNull
    public Task<HttpsCallableResult> leaveParty(@NonNull String partyId) {
        Map<String, Object> data = new HashMap<>();
        data.put("partyId", partyId);
        return functions.getHttpsCallable(LEAVE).call(data);
    }

    @NonNull
    public Task<HttpsCallableResult> removeMember(
            @NonNull String partyId,
            @NonNull String memberUid) {
        Map<String, Object> data = new HashMap<>();
        data.put("partyId", partyId);
        data.put("memberUid", memberUid);
        return functions.getHttpsCallable(REMOVE_MEMBER).call(data);
    }

    @NonNull
    public Task<HttpsCallableResult> closeParty(@NonNull String partyId) {
        Map<String, Object> data = new HashMap<>();
        data.put("partyId", partyId);
        return functions.getHttpsCallable(CLOSE).call(data);
    }
}
