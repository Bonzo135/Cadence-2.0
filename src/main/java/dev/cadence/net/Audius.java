package dev.cadence.net;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.cadence.library.Track;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Client for the free public Audius REST API (no API key needed for reads).
 * Docs: https://docs.audius.org/developers/guides/rest-api
 * Uses plain HttpURLConnection (always available in Minecraft's bundled Java runtime).
 */
public final class Audius {
    private static final String APP = "Cadence";
    private static final String[] HOSTS = {
            "https://api.audius.co/v1",
            "https://discoveryprovider.audius.co/v1"
    };
    private static final String PREFIX = "audius:";

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static HttpURLConnection open(String url, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "Cadence/0.1 (Minecraft Fabric mod)");
        c.setRequestProperty("Accept", accept);
        return c;
    }

    private JsonObject getJson(String path, String query) throws IOException {
        IOException last = null;
        for (String host : HOSTS) {
            try {
                HttpURLConnection c = open(host + path + "?" + query + "&app_name=" + APP, "application/json");
                int code = c.getResponseCode();
                if (code == 200) {
                    try (InputStream in = c.getInputStream()) {
                        return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    }
                }
                last = new IOException("HTTP " + code + " from " + host.replace("https://", ""));
            } catch (IOException | RuntimeException e) {
                last = new IOException(e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        throw last != null ? last : new IOException("No Audius host reachable");
    }

    // ------------------------------------------------------------ tracks

    public List<Track> trending(String genre, int limit) throws IOException {
        String q = "limit=" + limit + "&time=week" + (genre == null || genre.isBlank() ? "" : "&genre=" + enc(genre));
        return tracks(getJson("/tracks/trending", q).getAsJsonArray("data"), "");
    }

    public List<Track> search(String query, int limit) throws IOException {
        return tracks(getJson("/tracks/search", "query=" + enc(query) + "&limit=" + limit).getAsJsonArray("data"), "");
    }

    // ------------------------------------------------------------ albums / playlists

    public List<PlaylistInfo> trendingAlbums(int limit) throws IOException {
        List<PlaylistInfo> all = playlists(getJson("/playlists/trending", "limit=" + limit).getAsJsonArray("data"));
        List<PlaylistInfo> albums = all.stream().filter(PlaylistInfo::album).toList();
        return albums.size() >= 5 ? albums : all;
    }

    public List<PlaylistInfo> searchPlaylists(String query, int limit) throws IOException {
        return playlists(getJson("/playlists/search", "query=" + enc(query) + "&limit=" + limit).getAsJsonArray("data"));
    }

    public List<Track> playlistTracks(PlaylistInfo p) throws IOException {
        List<Track> l = tracks(getJson("/playlists/" + enc(p.id()) + "/tracks", "limit=100").getAsJsonArray("data"), p.name());
        // tracks inside an album often have no own artwork: reuse the album cover
        List<Track> out = new ArrayList<>();
        for (Track t : l) {
            out.add(t.cover() == null ? new Track(t.id(), t.title(), t.artist(), t.genre(), t.album(), t.durationMs(), p.cover()) : t);
        }
        return out;
    }

    // ------------------------------------------------------------ streaming / images

    /** Opens the MP3 stream for a track (HttpURLConnection follows Audius' redirect to a content node). */
    public InputStream openStream(Track t) throws IOException {
        String raw = t.id().startsWith(PREFIX) ? t.id().substring(PREFIX.length()) : t.id();
        IOException last = null;
        for (String host : HOSTS) {
            try {
                HttpURLConnection c = open(host + "/tracks/" + enc(raw) + "/stream?app_name=" + APP, "*/*");
                int code = c.getResponseCode();
                if (code == 200) return c.getInputStream();
                last = new IOException("Stream HTTP " + code);
            } catch (IOException e) {
                last = e;
            }
        }
        throw last != null ? last : new IOException("Stream unavailable");
    }

    public static InputStream openImage(String url) throws IOException {
        HttpURLConnection c = open(url, "image/*");
        if (c.getResponseCode() != 200) throw new IOException("Image HTTP " + c.getResponseCode());
        return c.getInputStream();
    }

    // ------------------------------------------------------------ parsing

    private static String str(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() ? def : e.getAsString();
    }

    private static String owner(JsonObject o) {
        JsonElement u = o.get("user");
        return u != null && u.isJsonObject() ? str(u.getAsJsonObject(), "name", "Unknown artist") : "Unknown artist";
    }

    private static String artwork(JsonObject o) {
        JsonElement a = o.get("artwork");
        if (a == null || !a.isJsonObject()) return null;
        JsonObject art = a.getAsJsonObject();
        for (String k : new String[]{"150x150", "480x480", "1000x1000"}) {
            String u = str(art, k, null);
            if (u != null && !u.isBlank()) return u;
        }
        return null;
    }

    private static List<Track> tracks(JsonArray arr, String album) {
        List<Track> out = new ArrayList<>();
        if (arr == null) return out;
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            JsonElement stream = o.get("is_streamable");
            if (stream != null && !stream.isJsonNull() && !stream.getAsBoolean()) continue;
            String id = str(o, "id", null);
            if (id == null) continue;
            long durMs = o.has("duration") && !o.get("duration").isJsonNull() ? o.get("duration").getAsLong() * 1000 : 0;
            out.add(new Track(PREFIX + id, str(o, "title", "Untitled"), owner(o), str(o, "genre", "Other"),
                    album, durMs, artwork(o)));
        }
        return out;
    }

    private static List<PlaylistInfo> playlists(JsonArray arr) {
        List<PlaylistInfo> out = new ArrayList<>();
        if (arr == null) return out;
        for (JsonElement e : arr) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            String id = str(o, "id", null);
            if (id == null) continue;
            int count = o.has("track_count") && !o.get("track_count").isJsonNull() ? o.get("track_count").getAsInt() : 0;
            boolean album = o.has("is_album") && !o.get("is_album").isJsonNull() && o.get("is_album").getAsBoolean();
            out.add(new PlaylistInfo(id, str(o, "playlist_name", "Untitled"), owner(o), count, album, artwork(o)));
        }
        return out;
    }
}
