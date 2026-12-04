package com.giga.tech1000.heartbeatz.architecture.media;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.GetTokenResult;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;
import okio.Okio;
import okio.Source;

/**
 * Cloudflare R2 via backend-issued presigned URLs only.
 * The Android client never embeds R2 secret access keys.
 */
public final class R2PartyMediaStore implements PartyMediaStore {

    @NonNull private final PartyMediaConfig config;
    @NonNull private final PresignedMediaAuth auth;
    @NonNull private final OkHttpClient http;

    public R2PartyMediaStore(
            @NonNull PartyMediaConfig config,
            @NonNull PresignedMediaAuth auth) {
        this.config = config;
        this.auth = auth;
        this.http = new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.MINUTES)
                .readTimeout(60, TimeUnit.SECONDS)
                .build();
    }

    @NonNull
    @Override
    public PartyMediaObject upload(
            @NonNull String partyId,
            @NonNull String trackId,
            @NonNull File file,
            @NonNull String mimeType,
            @Nullable String contentHash,
            @Nullable ProgressListener progress) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return upload(partyId, trackId, in, mimeType, file.length(), contentHash, progress);
        }
    }

    @NonNull
    @Override
    public PartyMediaObject upload(
            @NonNull String partyId,
            @NonNull String trackId,
            @NonNull InputStream data,
            @NonNull String mimeType,
            long contentLength,
            @Nullable String contentHash,
            @Nullable ProgressListener progress) throws IOException {

        if (!config.isConfigured()) {
            throw new IOException(
                    "R2 not configured — set PartyMediaConfig.presignApiBaseUrl "
                            + "(backend mints presigned URLs; no client secrets)");
        }

        String objectKeyHint = PartyMediaKeys.trackKey(partyId, trackId, contentHash, "track.mp3");
        String idToken = requireIdToken();
        PresignedUploadGrant grant = auth.requestUpload(
                partyId, trackId, objectKeyHint, mimeType, contentLength, idToken);
        if (grant.isExpired(System.currentTimeMillis())) {
            throw new IOException("presigned upload URL already expired");
        }

        MediaType mediaType = MediaType.parse(mimeType);
        if (mediaType == null) {
            mediaType = MediaType.parse("application/octet-stream");
        }
        final MediaType resolvedType = mediaType;
        RequestBody body = new RequestBody() {
            @Override
            public MediaType contentType() {
                return resolvedType;
            }

            @Override
            public long contentLength() {
                return contentLength >= 0 ? contentLength : -1;
            }

            @Override
            public void writeTo(@NonNull BufferedSink sink) throws IOException {
                try (Source source = Okio.source(data)) {
                    long total = contentLength > 0 ? contentLength : -1;
                    long written = 0;
                    long read;
                    okio.Buffer buf = new okio.Buffer();
                    while ((read = source.read(buf, 8192)) != -1) {
                        sink.write(buf, read);
                        written += read;
                        if (progress != null && total > 0) {
                            progress.onProgress(Math.min(1f, written / (float) total));
                        }
                    }
                    if (progress != null) {
                        progress.onProgress(1f);
                    }
                }
            }
        };

        Request put = new Request.Builder()
                .url(grant.uploadUrl)
                .put(body)
                .build();
        try (Response response = http.newCall(put).execute()) {
            if (!response.isSuccessful()) {
                String err = response.body() != null ? response.body().string() : "";
                throw new IOException("R2 presigned PUT HTTP " + response.code() + ": " + err);
            }
        }

        String mediaUrl = grant.playableUrl;
        if (mediaUrl == null || mediaUrl.isEmpty()) {
            if (config.r2PublicBaseUrl != null && !config.r2PublicBaseUrl.isEmpty()) {
                mediaUrl = trimSlash(config.r2PublicBaseUrl) + "/" + grant.objectKey;
            } else {
                mediaUrl = auth.requestPlayableUrl(grant.objectKey, idToken);
            }
        }
        return new PartyMediaObject(grant.objectKey, mediaUrl, contentHash, contentLength);
    }

    @Override
    public void delete(@NonNull String objectKey) throws IOException {
        String idToken = requireIdToken();
        String deleteUrl = auth.requestDeleteUrl(objectKey, idToken);
        if (deleteUrl == null || deleteUrl.isEmpty()) {
            return;
        }
        Request request = new Request.Builder().url(deleteUrl).delete().build();
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful() && response.code() != 404) {
                throw new IOException("R2 presigned DELETE HTTP " + response.code());
            }
        }
    }

    @Override
    public void deletePartyPrefix(@NonNull String partyId) throws IOException {
        String idToken = requireIdToken();
        int deleted = auth.requestDeletePartyPrefix(partyId, idToken);
        android.util.Log.i("R2PartyMediaStore",
                "deletePartyPrefix party=" + partyId + " deleted=" + deleted);
    }

    @NonNull
    @Override
    public String resolvePlayableUrl(@NonNull PartyMediaObject object) throws IOException {
        if (object.mediaUrl != null && !object.mediaUrl.isEmpty()
                && config.r2PublicBaseUrl != null && !config.r2PublicBaseUrl.isEmpty()
                && object.mediaUrl.startsWith(trimSlash(config.r2PublicBaseUrl))) {
            return object.mediaUrl;
        }
        return auth.requestPlayableUrl(object.objectKey, requireIdToken());
    }

    @NonNull
    private static String requireIdToken() throws IOException {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            throw new IOException("Signed-in Firebase user required for party media");
        }
        try {
            GetTokenResult result = Tasks.await(user.getIdToken(false));
            String token = result != null ? result.getToken() : null;
            if (token == null || token.isEmpty()) {
                throw new IOException("Empty Firebase ID token");
            }
            return token;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to obtain Firebase ID token", e);
        }
    }

    @NonNull
    private static String trimSlash(@NonNull String s) {
        if (s.endsWith("/")) {
            return s.substring(0, s.length() - 1);
        }
        return s;
    }
}
