package com.giga.tech1000.heartbeatz.architecture.party.firebase;

/**
 * Firebase RTDB model for parties/{id}/members/{uid}.
 * Kept package-visible for repository mapping; public fields via accessors for Firebase.
 */
public final class PartyFirebaseSessionModel {

    private String userId;
    private String partyToken;
    private long joinedAt;
    private String userAgent;
    private String deviceModel;
    private String osVersion;
    private String displayName;
    /** Used only for join-rule validation; written on member create. */
    private String joinPin;

    public PartyFirebaseSessionModel() {}

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getPartyToken() {
        return partyToken;
    }

    public void setPartyToken(String partyToken) {
        this.partyToken = partyToken;
    }

    public long getJoinedAt() {
        return joinedAt;
    }

    public void setJoinedAt(long joinedAt) {
        this.joinedAt = joinedAt;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    public String getDeviceModel() {
        return deviceModel;
    }

    public void setDeviceModel(String deviceModel) {
        this.deviceModel = deviceModel;
    }

    public String getOsVersion() {
        return osVersion;
    }

    public void setOsVersion(String osVersion) {
        this.osVersion = osVersion;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getJoinPin() {
        return joinPin;
    }

    public void setJoinPin(String joinPin) {
        this.joinPin = joinPin;
    }
}
