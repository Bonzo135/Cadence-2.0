package dev.cadence.gui;

import dev.cadence.CadenceClient;
import dev.cadence.audio.Playback;
import dev.cadence.library.Library;
import dev.cadence.library.Stats;
import dev.cadence.library.Track;
import dev.cadence.net.Audius;
import dev.cadence.net.PlaylistInfo;
import dev.cadence.recommend.Recommender;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/**
 * Windowed Spotify-style screen with cover art.
 * ALL Minecraft-version-specific GUI/input calls live in this file and CoverCache.
 */
public final class MusicScreen extends Screen {
    private static final int BG = 0xFF121212, SIDE = 0xFF000000, PANEL = 0xFF181818, HOVER = 0xFF2A2A2A,
            GREEN = 0xFF1DB954, WHITE = 0xFFFFFFFF, GRAY = 0xFFB3B3B3, DARK = 0xFF404040, BORDER = 0xFF333333,
            RED = 0xFFFF6B6B, PLACEHOLDER = 0xFF2E2E2E;
    private static final int SIDE_W = 100, BAR_H = 54, TOP_H = 30, CARD_W = 68, CARD_H = CARD_W + 24, GAP = 6,
            LEFT_ZONE = 150;

    private enum View { HOME, TRENDING, ALBUMS, LIKED, SEARCH, PLAYLIST, ALBUM }

    private record Card(String title, String sub, String cover, Track track, Runnable click) {}

    private interface Block {}
    private record Head(String text) implements Block {}
    private record Line(String text, Runnable action) implements Block {}
    private record TrackRow(Track t, Runnable play) implements Block {}
    private record Shelf(List<Card> cards, boolean wrap) implements Block {}

    private record Hit(int x1, int y1, int x2, int y2, Runnable click, Track track) {}
    private record SideItem(String label, boolean active, boolean heading, Runnable action) {}
    private record SearchRes(List<Track> tracks, List<PlaylistInfo> playlists) {}

    private final Library lib = CadenceClient.library;
    private final Stats stats = CadenceClient.stats;
    private final Recommender rec = CadenceClient.recommender;
    private final Audius api = CadenceClient.audius;
    private final Playback pb = CadenceClient.playback;
    private final CoverCache covers = CadenceClient.covers;

    private View view = View.HOME;
    private String arg = "";
    private PlaylistInfo selectedAlbum;
    private String query = "";
    private long searchAt;
    private int token;

    private List<Block> blocks = new ArrayList<>();
    private double scroll;
    private final List<Hit> hits = new ArrayList<>();
    private Track hoverTrack;
    private int contentH;

    private EditBox search;
    private int wx, wy, ww, wh;

    public MusicScreen() {
        super(Component.literal("Cadence"));
    }

    // ---------------------------------------------------------------- layout

    @Override
    protected void init() {
        ww = Math.min(Math.min(this.width - 16, 620), Math.max(420, (int) (this.width * 0.72)));
        wh = Math.min(Math.min(this.height - 16, 340), Math.max(250, (int) (this.height * 0.78)));
        wx = (this.width - ww) / 2;
        wy = (this.height - wh) / 2;

        String old = search == null ? "" : search.getValue();
        search = new EditBox(this.font, wx + SIDE_W + 8, wy + 7, ww - SIDE_W - 16 - 44, 16, Component.literal("Search"));
        search.setHint(Component.literal("Search songs, artists, albums"));
        search.setValue(old);
        search.setResponder(s -> {
            query = s;
            searchAt = s.isBlank() ? 0 : System.currentTimeMillis() + 800; // auto-search after you stop typing
        });
        addWidget(search); // input only; drawn manually so it sits above the window
        rebuild();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private int cx1() { return wx + SIDE_W + 8; }
    private int cx2() { return wx + ww - 8; }
    private int cy1() { return wy + TOP_H + 2; }
    private int cy2() { return wy + wh - BAR_H - 2; }
    private int barTop() { return wy + wh - BAR_H; }

    // ---------------------------------------------------------------- data

    private void setView(View v, String a) {
        view = v;
        arg = a;
        scroll = 0;
        rebuild();
    }

    private void startSearch() {
        query = search.getValue().trim();
        if (!query.isEmpty()) setView(View.SEARCH, "");
    }

    private <T> void async(Callable<T> work, Function<T, List<Block>> build) {
        int mine = token;
        blocks = new ArrayList<>(List.of(new Head("Loading…")));
        CompletableFuture.supplyAsync(() -> {
            try {
                return work.call();
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }).whenComplete((res, err) -> Minecraft.getInstance().execute(() -> {
            if (mine != token) return; // user navigated away
            if (err != null) {
                Throwable t = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                String msg = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
                blocks = new ArrayList<>(List.of(new Head("Couldn't load from Audius"), new Line(msg, null),
                        new Line("Check your internet connection. Click the tab again to retry.", null)));
            } else {
                blocks = build.apply(res);
            }
        }));
    }

    private void rebuild() {
        token++;
        List<Block> r = new ArrayList<>();
        switch (view) {
            case HOME -> async(() -> rec.home(12), home -> {
                List<Block> out = new ArrayList<>();
                out.add(new Head("Made for you"));
                out.add(trackShelf(home.madeForYou(), false));
                out.add(new Head("Discover"));
                out.add(trackShelf(home.discover(), false));
                List<Track> recent = rec.recent(12);
                if (!recent.isEmpty()) {
                    out.add(new Head("Recently played"));
                    out.add(trackShelf(recent, false));
                }
                return out;
            });
            case TRENDING -> async(() -> api.trending(null, 50), l -> {
                List<Block> out = new ArrayList<>();
                out.add(new Head("Trending this week"));
                addTracks(out, l);
                return out;
            });
            case ALBUMS -> async(() -> api.trendingAlbums(40), l -> {
                List<Block> out = new ArrayList<>();
                out.add(new Head("Trending albums & playlists"));
                out.add(playlistShelf(l));
                return out;
            });
            case ALBUM -> {
                PlaylistInfo info = selectedAlbum;
                async(() -> api.playlistTracks(info), l -> {
                    List<Block> out = new ArrayList<>();
                    out.add(new Head(info.name() + "  -  " + info.owner()));
                    out.add(new Line("▶  Play", () -> pb.playList(l, 0)));
                    addTracks(out, l);
                    return out;
                });
            }
            case SEARCH -> {
                String q = query.trim();
                if (q.isEmpty()) {
                    r.add(new Head("Type in the search bar (it searches automatically, or press Enter / Go)"));
                    blocks = r;
                } else {
                    async(() -> new SearchRes(api.search(q, 30), api.searchPlaylists(q, 12)), res -> {
                        List<Block> out = new ArrayList<>();
                        out.add(new Head("Songs for \"" + q + "\""));
                        if (res.tracks().isEmpty()) out.add(new Line("No songs found.", null));
                        addTracks(out, res.tracks());
                        if (!res.playlists().isEmpty()) {
                            out.add(new Head("Albums & playlists"));
                            out.add(playlistShelf(res.playlists()));
                        }
                        return out;
                    });
                }
            }
            case LIKED -> {
                List<Track> l = rec.liked();
                r.add(new Head("Liked songs (" + l.size() + ")"));
                if (!l.isEmpty()) r.add(new Line("▶  Play liked songs", () -> pb.playList(l, 0)));
                else r.add(new Line("Right-click any song (or hover + L) to like it.", null));
                addTracks(r, l);
                blocks = r;
            }
            case PLAYLIST -> {
                List<Track> l = lib.playlistTracks(arg);
                r.add(new Head(arg + "   (hover a song: [Del] remove)"));
                if (!l.isEmpty()) {
                    r.add(new Line("▶  Play", () -> pb.playList(l, 0)));
                    r.add(new Line("⤮  Shuffle play", () -> {
                        List<Track> sh = new ArrayList<>(l);
                        Collections.shuffle(sh);
                        pb.playList(sh, 0);
                    }));
                } else {
                    r.add(new Line("Empty. Hover a song and press this playlist's number key to add it.", null));
                }
                addTracks(r, l);
                blocks = r;
            }
        }
    }

    private void addTracks(List<Block> out, List<Track> list) {
        for (int i = 0; i < list.size(); i++) {
            int idx = i;
            out.add(new TrackRow(list.get(i), () -> pb.playList(list, idx)));
        }
    }

    private Shelf trackShelf(List<Track> list, boolean wrap) {
        List<Card> cards = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Track t = list.get(i);
            int idx = i;
            cards.add(new Card(t.title(), t.artist(), t.cover(), t, () -> pb.playList(list, idx)));
        }
        return new Shelf(cards, wrap);
    }

    private Shelf playlistShelf(List<PlaylistInfo> l) {
        List<Card> cards = new ArrayList<>();
        for (PlaylistInfo p : l) {
            cards.add(new Card(p.name(), p.owner(), p.cover(), null, () -> {
                selectedAlbum = p;
                setView(View.ALBUM, p.id());
            }));
        }
        return new Shelf(cards, true);
    }

    // ---------------------------------------------------------------- render

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float delta) {
        super.extractRenderState(g, mx, my, delta); // vanilla background only (no renderable widgets)
        if (searchAt > 0 && System.currentTimeMillis() >= searchAt) {
            searchAt = 0;
            startSearch();
        }
        g.fill(wx - 1, wy - 1, wx + ww + 1, wy + wh + 1, BORDER);
        g.fill(wx, wy, wx + ww, wy + wh, BG);
        renderSidebar(g, mx, my);
        renderTop(g, mx, my);
        renderContent(g, mx, my);
        renderBar(g, mx, my);
        search.extractRenderState(g, mx, my, delta);
    }

    private void drawCover(GuiGraphicsExtractor g, String url, int x, int y, int size) {
        Identifier id = covers.get(url);
        if (id == null) {
            g.fill(x, y, x + size, y + size, PLACEHOLDER);
            if (size >= 16) g.text(this.font, "♪", x + size / 2 - 2, y + size / 2 - 4, 0xFF666666);
        } else {
            g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0f, 0f, size, size,
                    CoverCache.SIZE, CoverCache.SIZE, CoverCache.SIZE, CoverCache.SIZE);
        }
    }

    private String clip(String s, int w) {
        return this.font.plainSubstrByWidth(s == null ? "" : s, Math.max(0, w));
    }

    private List<SideItem> sideItems() {
        List<SideItem> l = new ArrayList<>();
        l.add(new SideItem("Home", view == View.HOME, false, () -> setView(View.HOME, "")));
        l.add(new SideItem("Trending", view == View.TRENDING, false, () -> setView(View.TRENDING, "")));
        l.add(new SideItem("Albums", view == View.ALBUMS || view == View.ALBUM, false, () -> setView(View.ALBUMS, "")));
        l.add(new SideItem("♥ Liked Songs", view == View.LIKED, false, () -> setView(View.LIKED, "")));
        l.add(new SideItem("PLAYLISTS", false, true, null));
        for (String n : lib.playlistNames()) {
            l.add(new SideItem(n, view == View.PLAYLIST && arg.equals(n), false, () -> setView(View.PLAYLIST, n)));
        }
        l.add(new SideItem("+ New playlist", false, false, () -> setView(View.PLAYLIST, lib.createPlaylist())));
        return l;
    }

    private void renderSidebar(GuiGraphicsExtractor g, int mx, int my) {
        g.fill(wx, wy, wx + SIDE_W, wy + wh - BAR_H, SIDE);
        g.text(this.font, "♫ Cadence", wx + 10, wy + 10, GREEN);
        int y = wy + 30;
        for (SideItem it : sideItems()) {
            boolean hov = it.action() != null && mx >= wx && mx < wx + SIDE_W && my >= y && my < y + 14;
            if (hov) g.fill(wx + 4, y - 1, wx + SIDE_W - 4, y + 13, HOVER);
            int c = it.heading() ? 0xFF777777 : it.active() ? GREEN : hov ? WHITE : GRAY;
            g.text(this.font, clip(it.label(), SIDE_W - 20), wx + 10, y + 2, c);
            y += 14 + (it.heading() ? 2 : 0);
        }
    }

    private void renderTop(GuiGraphicsExtractor g, int mx, int my) {
        int bx = wx + ww - 8 - 38, by = wy + 7;
        boolean hov = mx >= bx && mx < bx + 38 && my >= by && my < by + 16;
        g.fill(bx, by, bx + 38, by + 16, hov ? GREEN : 0xFF1A7A3A);
        g.text(this.font, "Go", bx + 19 - this.font.width("Go") / 2, by + 4, WHITE);
    }

    private void renderContent(GuiGraphicsExtractor g, int mx, int my) {
        int x1 = cx1(), x2 = cx2(), top = cy1(), bottom = cy2(), cw = x2 - x1;
        scroll = Math.max(0, Math.min(scroll, Math.max(0, contentH - (bottom - top))));
        hits.clear();
        hoverTrack = null;
        Track cur = pb.current();
        boolean mouseIn = mx >= x1 - 2 && mx < x2 + 2 && my >= top && my < bottom;

        g.enableScissor(x1 - 2, top, x2 + 2, bottom);
        int y = top - (int) scroll;
        int start = y;
        for (Block b : blocks) {
            if (b instanceof Head h) {
                if (y + 20 > top && y < bottom) g.text(this.font, clip(h.text(), cw), x1, y + 7, WHITE);
                y += 20;
            } else if (b instanceof Line l) {
                if (y + 18 > top && y < bottom) {
                    boolean hov = mouseIn && l.action() != null && my >= y && my < y + 18;
                    if (hov) g.fill(x1 - 4, y, x2, y + 17, HOVER);
                    g.text(this.font, clip(l.text(), cw), x1, y + 5, l.action() == null ? GRAY : hov ? GREEN : WHITE);
                    if (l.action() != null) hits.add(new Hit(x1 - 4, y, x2, y + 17, l.action(), null));
                }
                y += 18;
            } else if (b instanceof TrackRow tr) {
                if (y + 24 > top && y < bottom) {
                    Track t = tr.t();
                    boolean hov = mouseIn && my >= y && my < y + 24;
                    if (hov) {
                        g.fill(x1 - 4, y, x2, y + 23, HOVER);
                        hoverTrack = t;
                    }
                    drawCover(g, t.cover(), x1, y + 2, 20);
                    boolean playing = cur != null && cur.id().equals(t.id());
                    String title = (stats.isLiked(t) ? "♥ " : "") + t.title();
                    int right = x2 - 4;
                    String dur = t.durationMs() > 0 ? fmt(t.durationMs()) : "";
                    int textW = (cw > 300 ? cw - 130 : cw - 60) - 26;
                    g.text(this.font, clip(title, textW), x1 + 26, y + 3, playing ? GREEN : WHITE);
                    g.text(this.font, clip(t.artist(), textW), x1 + 26, y + 13, GRAY);
                    if (!dur.isEmpty()) g.text(this.font, dur, right - this.font.width(dur), y + 8, GRAY);
                    if (cw > 300) g.text(this.font, clip(t.genre(), 70), right - 120, y + 8, 0xFF808080);
                    hits.add(new Hit(x1 - 4, y, x2, y + 23, tr.play(), t));
                }
                y += 24;
            } else if (b instanceof Shelf s) {
                int cols = Math.max(1, (cw + GAP) / (CARD_W + GAP));
                int n = s.wrap() ? s.cards().size() : Math.min(cols, s.cards().size());
                int rows = (n + cols - 1) / cols;
                for (int i = 0; i < n; i++) {
                    int cxp = x1 + (i % cols) * (CARD_W + GAP);
                    int cyp = y + (i / cols) * (CARD_H + GAP);
                    if (cyp + CARD_H <= top || cyp >= bottom) continue;
                    Card c = s.cards().get(i);
                    boolean hov = mouseIn && mx >= cxp && mx < cxp + CARD_W && my >= cyp && my < cyp + CARD_H;
                    if (hov) {
                        g.fill(cxp - 2, cyp - 2, cxp + CARD_W + 2, cyp + CARD_H, HOVER);
                        if (c.track() != null) hoverTrack = c.track();
                    }
                    drawCover(g, c.cover(), cxp, cyp, CARD_W);
                    boolean playing = cur != null && c.track() != null && cur.id().equals(c.track().id());
                    g.text(this.font, clip(c.title(), CARD_W), cxp, cyp + CARD_W + 3, playing ? GREEN : WHITE);
                    g.text(this.font, clip(c.sub(), CARD_W), cxp, cyp + CARD_W + 13, GRAY);
                    hits.add(new Hit(cxp - 2, cyp - 2, cxp + CARD_W + 2, cyp + CARD_H, c.click(), c.track()));
                }
                y += rows * (CARD_H + GAP) + 4;
            }
        }
        contentH = y - start;
        g.disableScissor();
    }

    // bar geometry
    private int ax1() { return wx + LEFT_ZONE + 6; }
    private int ax2() { return wx + ww - 8; }
    private int ctrlCenter() { return ax1() + (ax2() - 64 - ax1()) / 2; }
    private int progL() { return ax1() + 30; }
    private int progR() { return ax2() - 30; }
    private int progY() { return barTop() + 36; }
    private int volL() { return ax2() - 56; }
    private int volY() { return barTop() + 14; }

    private void renderBar(GuiGraphicsExtractor g, int mx, int my) {
        int top = barTop();
        g.fill(wx, top, wx + ww, wy + wh, PANEL);
        g.fill(wx, top, wx + ww, top + 1, BORDER);
        Track t = pb.current();
        if (t != null) {
            drawCover(g, t.cover(), wx + 8, top + 7, 40);
            g.text(this.font, clip(t.title(), LEFT_ZONE - 62), wx + 54, top + 16, WHITE);
            g.text(this.font, clip(t.artist(), LEFT_ZONE - 62), wx + 54, top + 28, GRAY);
        } else {
            g.fill(wx + 8, top + 7, wx + 48, top + 47, PLACEHOLDER);
            g.text(this.font, "Nothing playing", wx + 54, top + 22, GRAY);
        }

        int by = top + 8, c = ctrlCenter();
        button(g, c - 62, by, "S", pb.shuffle, mx, my);
        button(g, c - 32, by, "<<", false, mx, my);
        button(g, c - 2, by, pb.audio.isActive() && !pb.audio.isPaused() ? "||" : ">", true, mx, my);
        button(g, c + 28, by, ">>", false, mx, my);
        button(g, c + 58, by, "R", pb.repeat, mx, my);

        String err = pb.audio.error();
        if (!err.isEmpty()) {
            g.text(this.font, clip("Can't play: " + err, ax2() - ax1()), ax1(), progY() - 2, RED);
        } else {
            long pos = pb.audio.positionMs(), dur = pb.audio.durationMs();
            g.text(this.font, fmt(pos), progL() - 28, progY() - 2, GRAY);
            g.text(this.font, dur > 0 ? fmt(dur) : "--:--", progR() + 4, progY() - 2, GRAY);
            g.fill(progL(), progY(), progR(), progY() + 4, DARK);
            if (dur > 0)
                g.fill(progL(), progY(), progL() + (int) ((progR() - progL()) * Math.min(1.0, pos / (double) dur)), progY() + 4, GREEN);
        }

        g.text(this.font, "Vol", volL() - 20, volY() - 2, GRAY);
        g.fill(volL(), volY(), ax2(), volY() + 4, DARK);
        g.fill(volL(), volY(), volL() + (int) ((ax2() - volL()) * pb.audio.volume()), volY() + 4, GREEN);
    }

    private void button(GuiGraphicsExtractor g, int x, int y, String label, boolean on, int mx, int my) {
        boolean hov = inBtn(mx, my, x, y);
        g.fill(x, y, x + 24, y + 18, hov ? HOVER : 0xFF222222);
        g.text(this.font, label, x + 12 - this.font.width(label) / 2, y + 5, on ? GREEN : WHITE);
    }

    private boolean inBtn(double mx, double my, int x, int y) {
        return mx >= x && mx < x + 24 && my >= y && my < y + 18;
    }

    private static String fmt(long ms) {
        long s = ms / 1000;
        return String.format("%d:%02d", s / 60, s % 60);
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x(), my = event.y();
        int button = event.button();
        if (super.mouseClicked(event, doubleClick)) return true; // search box focus

        // Go button
        int gx = wx + ww - 8 - 38, gy = wy + 7;
        if (mx >= gx && mx < gx + 38 && my >= gy && my < gy + 16) {
            startSearch();
            return true;
        }

        // sidebar
        if (mx >= wx && mx < wx + SIDE_W && my >= wy && my < wy + wh - BAR_H) {
            int y = wy + 30;
            for (SideItem it : sideItems()) {
                if (it.action() != null && my >= y && my < y + 14) {
                    it.action().run();
                    return true;
                }
                y += 14 + (it.heading() ? 2 : 0);
            }
            return true;
        }

        // bar
        if (my >= barTop() && my < wy + wh) {
            int by = barTop() + 8, c = ctrlCenter();
            if (inBtn(mx, my, c - 62, by)) pb.shuffle = !pb.shuffle;
            else if (inBtn(mx, my, c - 32, by)) pb.previous();
            else if (inBtn(mx, my, c - 2, by)) pb.togglePause();
            else if (inBtn(mx, my, c + 28, by)) pb.next(true);
            else if (inBtn(mx, my, c + 58, by)) pb.repeat = !pb.repeat;
            else if (mx >= progL() && mx <= progR() && my >= progY() - 4 && my <= progY() + 8) {
                long dur = pb.audio.durationMs();
                if (dur > 0) pb.seek((long) (dur * (mx - progL()) / (progR() - progL())));
            } else if (mx >= volL() && mx <= ax2() && my >= volY() - 4 && my <= volY() + 8) {
                pb.audio.setVolume((float) ((mx - volL()) / (ax2() - volL())));
            }
            return true;
        }

        // content
        if (my >= cy1() && my < cy2()) {
            for (Hit h : hits) {
                if (mx >= h.x1() && mx < h.x2() && my >= h.y1() && my < h.y2()) {
                    if (button == 1 && h.track() != null) {
                        lib.remember(h.track());
                        stats.toggleLike(h.track());
                        if (view == View.LIKED) rebuild();
                        return true;
                    }
                    if (button == 0 && h.click() != null) {
                        h.click().run();
                        return true;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        scroll -= sy * 24;
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (search != null && search.isFocused()) {
            if (key == 257 || key == 335) { // Enter
                startSearch();
                return true;
            }
            return super.keyPressed(event);
        }
        Track t = hoverTrack;
        if (key == 32) { // space
            pb.togglePause();
            return true;
        }
        if (t != null) {
            if (key == 76) { // L = like
                lib.remember(t);
                stats.toggleLike(t);
                if (view == View.LIKED) rebuild();
                return true;
            }
            if (key == 82) { // R = song radio
                pb.playRadio(t);
                return true;
            }
            if (key >= 49 && key <= 57) { // 1-9 = add to playlist n
                List<String> names = lib.playlistNames();
                int n = key - 49;
                if (n < names.size()) lib.addToPlaylist(names.get(n), t);
                return true;
            }
            if (key == 261 && view == View.PLAYLIST) { // Delete = remove from playlist
                lib.removeFromPlaylist(arg, t);
                rebuild();
                return true;
            }
        }
        return super.keyPressed(event);
    }
}
