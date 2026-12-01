package com.giga.tech1000.heartbeatz.architecture.party.venue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.giga.tech1000.heartbeatz.architecture.party.PartyLog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import fi.iki.elonen.NanoHTTPD;

/**
 * Host-side HTTP server for Venue mode (LAN track streaming with Range).
 * <p>
 * Paths:
 * <ul>
 *   <li>{@code GET /party/health} — unauthenticated liveness</li>
 *   <li>{@code GET /party/track/{trackId}?token=} or {@code Authorization: Bearer}
 *       — requires the session token published under {@code parties/{id}/venue}</li>
 * </ul>
 */
public final class VenueHttpServer extends NanoHTTPD {

    private final ConcurrentHashMap<String, File> tracks = new ConcurrentHashMap<>();
    @Nullable private volatile String sessionToken;
    private final AtomicLong unauthorizedCount = new AtomicLong();

    public VenueHttpServer(int port) {
        super(port);
    }

    public void setSessionToken(@Nullable String token) {
        this.sessionToken = token;
    }

    @Nullable
    public String getSessionToken() {
        return sessionToken;
    }

    public void putTrack(@NonNull String trackId, @NonNull File file) {
        if (file.exists() && file.canRead()) {
            tracks.put(trackId, file);
            PartyLog.d("VenueHttp", "mapped track=" + trackId + " file=" + file.getName()
                    + " bytes=" + file.length());
        }
    }

    public void removeTrack(@NonNull String trackId) {
        tracks.remove(trackId);
    }

    public void clearTracks() {
        tracks.clear();
    }

    public boolean hasTrack(@NonNull String trackId) {
        File f = tracks.get(trackId);
        return f != null && f.exists();
    }

    @Override
    public Response serve(IHTTPSession session) {
        try {
            String uri = session.getUri();
            if (uri == null) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found");
            }
            int q = uri.indexOf('?');
            if (q >= 0) uri = uri.substring(0, q);

            if ("/party/health".equals(uri) || "/party/health/".equals(uri)) {
                return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "ok");
            }

            if (uri.startsWith("/party/track/")) {
                if (!authorize(session)) {
                    unauthorizedCount.incrementAndGet();
                    PartyLog.w("VenueHttp", "unauthorized track request uri=" + uri
                            + " totalDenied=" + unauthorizedCount.get());
                    return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT,
                            "unauthorized");
                }
                String trackId = uri.substring("/party/track/".length());
                if (trackId.endsWith("/")) {
                    trackId = trackId.substring(0, trackId.length() - 1);
                }
                if (trackId.isEmpty() || trackId.contains("..") || trackId.contains("/")) {
                    return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT,
                            "bad track id");
                }
                File file = tracks.get(trackId);
                if (file == null || !file.exists()) {
                    return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT,
                            "track not found");
                }
                return serveFileWithRange(session, file, guessMime(file));
            }

            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "not found");
        } catch (Exception e) {
            PartyLog.e("VenueHttp", "serve failed", e);
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "error");
        }
    }

    private boolean authorize(@NonNull IHTTPSession session) {
        String expected = sessionToken;
        if (expected == null || expected.isEmpty()) {
            // Fail closed if host forgot to set a token
            return false;
        }
        String provided = null;
        Map<String, String> headers = session.getHeaders();
        if (headers != null) {
            String auth = headers.get("authorization");
            if (auth == null) auth = headers.get("Authorization");
            if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                provided = auth.substring(7).trim();
            }
        }
        if (provided == null || provided.isEmpty()) {
            Map<String, List<String>> params = session.getParameters();
            if (params != null && params.containsKey("token")) {
                List<String> vals = params.get("token");
                if (vals != null && !vals.isEmpty()) {
                    provided = vals.get(0);
                }
            }
        }
        return expected.equals(provided);
    }

    private Response serveFileWithRange(
            @NonNull IHTTPSession session, @NonNull File file, @NonNull String mime)
            throws IOException {
        long fileLen = file.length();
        String rangeHeader = null;
        Map<String, String> headers = session.getHeaders();
        if (headers != null) {
            rangeHeader = headers.get("range");
            if (rangeHeader == null) rangeHeader = headers.get("Range");
        }

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            String spec = rangeHeader.substring("bytes=".length()).trim();
            long start = 0;
            long end = fileLen - 1;
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String a = spec.substring(0, dash).trim();
                String b = spec.substring(dash + 1).trim();
                if (!a.isEmpty()) start = Long.parseLong(a);
                if (!b.isEmpty()) end = Long.parseLong(b);
            }
            if (start < 0) start = 0;
            if (end >= fileLen) end = fileLen - 1;
            if (start > end) {
                Response r = newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE,
                        MIME_PLAINTEXT, "");
                r.addHeader("Content-Range", "bytes */" + fileLen);
                return r;
            }
            long len = end - start + 1;
            FileInputStream fis = new FileInputStream(file);
            long skipped = fis.skip(start);
            if (skipped < start) {
                fis.close();
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT,
                        "seek failed");
            }
            Response r = newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, fis, len);
            r.addHeader("Content-Range", "bytes " + start + "-" + end + "/" + fileLen);
            r.addHeader("Accept-Ranges", "bytes");
            r.addHeader("Content-Length", String.valueOf(len));
            return r;
        }

        FileInputStream fis = new FileInputStream(file);
        Response r = newFixedLengthResponse(Response.Status.OK, mime, fis, fileLen);
        r.addHeader("Accept-Ranges", "bytes");
        r.addHeader("Content-Length", String.valueOf(fileLen));
        return r;
    }

    @NonNull
    private static String guessMime(@NonNull File file) {
        String n = file.getName().toLowerCase();
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".m4a") || n.endsWith(".aac")) return "audio/mp4";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".ogg")) return "audio/ogg";
        return "application/octet-stream";
    }
}
