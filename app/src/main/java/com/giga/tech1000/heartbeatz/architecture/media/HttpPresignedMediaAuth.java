package com.giga.tech1000.heartbeatz.architecture.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * HTTP client for a backend that mints R2 (or other) presigned URLs.
 * <p>
 * Expected API (JSON):
 * <pre>
 * POST {base}/v1/party-media/upload-grant
 * Authorization: Bearer &lt;firebase-id-token&gt;
 * { "partyId","trackId","objectKeyHint","mimeType","contentLength" }
 * → { "objectKey","uploadUrl","playableUrl?","deleteUrl?","expiresAtEpochMs?" }
 *
 * POST {base}/v1/party-media/playable-url
 * → { "playableUrl" }
 *
 * POST {base}/v1/party-media/delete-url
 * → { "deleteUrl" }  // optional; empty means backend already deleted
 *
 * POST {base}/v1/party-media/delete-party
 * → { "deletedCount" }
 * </pre>
 * Wire these routes on Cloudflare Workers / Cloud Run / your API; keep R2 secrets there only.
 */
public final class HttpPresignedMediaAuth implements PresignedMediaAuth {

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    @NonNull private final String baseUrl;
    @NonNull private final OkHttpClient http;

    public HttpPresignedMediaAuth(@NonNull String apiBaseUrl) {
        this.baseUrl = trimSlash(apiBaseUrl);
        this.http = new OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build();
    }

    @NonNull
    @Override
    public PresignedUploadGrant requestUpload(
            @NonNull String partyId,
            @NonNull String trackId,
            @NonNull String objectKeyHint,
            @NonNull String mimeType,
            long contentLength,
            @NonNull String idToken) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("partyId", partyId);
            body.put("trackId", trackId);
            body.put("objectKeyHint", objectKeyHint);
            body.put("mimeType", mimeType);
            body.put("contentLength", contentLength);
        } catch (Exception e) {
            throw new IOException("upload-grant body", e);
        }
        JSONObject res = postJson("/v1/party-media/upload-grant", body, idToken);
        String objectKey = res.optString("objectKey", objectKeyHint);
        String uploadUrl = res.optString("uploadUrl", "");
        if (uploadUrl.isEmpty()) {
            throw new IOException("upload-grant missing uploadUrl");
        }
        String playable = emptyToNull(res.optString("playableUrl", ""));
        String deleteUrl = emptyToNull(res.optString("deleteUrl", ""));
        long exp = res.optLong("expiresAtEpochMs", 0L);
        return new PresignedUploadGrant(objectKey, uploadUrl, playable, deleteUrl, exp);
    }

    @NonNull
    @Override
    public String requestPlayableUrl(
            @NonNull String objectKey,
            @NonNull String idToken) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("objectKey", objectKey);
        } catch (Exception e) {
            throw new IOException("playable-url body", e);
        }
        JSONObject res = postJson("/v1/party-media/playable-url", body, idToken);
        String url = res.optString("playableUrl", "");
        if (url.isEmpty()) {
            throw new IOException("playable-url missing playableUrl");
        }
        return url;
    }

    @Nullable
    @Override
    public String requestDeleteUrl(
            @NonNull String objectKey,
            @NonNull String idToken) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("objectKey", objectKey);
        } catch (Exception e) {
            throw new IOException("delete-url body", e);
        }
        JSONObject res = postJson("/v1/party-media/delete-url", body, idToken);
        return emptyToNull(res.optString("deleteUrl", ""));
    }

    @Override
    public int requestDeletePartyPrefix(
            @NonNull String partyId,
            @NonNull String idToken) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("partyId", partyId);
        } catch (Exception e) {
            throw new IOException("delete-party body", e);
        }
        JSONObject res = postJson("/v1/party-media/delete-party", body, idToken);
        return res.optInt("deletedCount", -1);
    }

    @NonNull
    private JSONObject postJson(
            @NonNull String path,
            @NonNull JSONObject body,
            @NonNull String idToken) throws IOException {
        Request request = new Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer " + idToken)
                .header("Accept", "application/json")
                .post(RequestBody.create(body.toString(), JSON))
                .build();
        try (Response response = http.newCall(request).execute()) {
            String raw = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("presign API HTTP " + response.code() + ": " + raw);
            }
            try {
                return new JSONObject(raw.isEmpty() ? "{}" : raw);
            } catch (Exception e) {
                throw new IOException("presign API invalid JSON", e);
            }
        }
    }

    @Nullable
    private static String emptyToNull(@Nullable String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    @NonNull
    private static String trimSlash(@NonNull String s) {
        if (s.endsWith("/")) return s.substring(0, s.length() - 1);
        return s;
    }
}
