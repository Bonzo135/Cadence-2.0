package dev.cadence.library;

/** A streamable song. {@code id} looks like "audius:XYZ12". {@code cover} is an image URL (may be null). */
public record Track(String id, String title, String artist, String genre, String album, long durationMs, String cover) {
    public String albumKey() {
        return album == null || album.isBlank() ? artist + " — " + genre : artist + " — " + album;
    }
}
