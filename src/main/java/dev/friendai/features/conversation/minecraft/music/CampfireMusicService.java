package dev.friendai.features.conversation.minecraft.music;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.conversation.music.MusicLibrary;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.control.CampfireMusicProtocolCodec;
import dev.friendai.protocol.control.CampfireMusicView;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side campfire music selection and positional playback. It scans the bounded user folder
 * {@code config/friendai/music} plus a small list of vanilla music-disc tracks, picks tracks with
 * {@link MusicLibrary}, and sends a compact control view to nearby negotiated clients so the normal client audio
 * pipeline plays or stops the sound at the companion's position.
 */
public final class CampfireMusicService {
    public static final int HEARING_RADIUS = 64;
    private static final int MAX_SCANNED_FILES = 512;
    private static final int MAX_SCAN_DEPTH = 4;
    /** Shipped vanilla music discs stand in for bundled tracks without adding any audio files to the jar. */
    private static final List<MusicLibrary.Track> BUNDLED = List.of(
            new MusicLibrary.Track("minecraft:music_disc.cat", "Cat", 100),
            new MusicLibrary.Track("minecraft:music_disc.chirp", "Chirp", 200),
            new MusicLibrary.Track("minecraft:music_disc.mall", "Mall", 300),
            new MusicLibrary.Track("minecraft:music_disc.stal", "Stal", 400),
            new MusicLibrary.Track("minecraft:music_disc.strad", "Strad", 500),
            new MusicLibrary.Track("minecraft:music_disc.wait", "Wait", 600),
            new MusicLibrary.Track("minecraft:music_disc.ward", "Ward", 700),
            new MusicLibrary.Track("minecraft:music_disc.blocks", "Blocks", 800),
            new MusicLibrary.Track("minecraft:music_disc.mellohi", "Mellohi", 900),
            new MusicLibrary.Track("minecraft:music_disc.otherside", "Otherside", 950));

    public record Result(boolean vanilla, MusicLibrary.Track track, boolean ended) {}

    private record Playback(int entityId, MusicLibrary.Track track, int index, Set<UUID> listeners) {}

    private final MinecraftServer server;
    private final Path musicDir;
    private final Map<CompanionId, Playback> playing = new HashMap<>();
    private final Map<CompanionId, Integer> lastIndex = new HashMap<>();

    public CampfireMusicService(MinecraftServer server, Path musicDir) {
        this.server = server;
        this.musicDir = musicDir;
    }

    public Path folder() {
        return musicDir;
    }

    /** All bounded tracks: user files first by scan order, then bundled vanilla discs, sorted by mood and title. */
    public List<MusicLibrary.Track> tracks() {
        List<MusicLibrary.Track> all = new ArrayList<>(MusicLibrary.scan(scanCustomPaths()));
        all.addAll(BUNDLED);
        all.removeIf(track -> track == null || track.path().isBlank());
        List<MusicLibrary.Track> unique = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (MusicLibrary.Track track : all) {
            if (unique.size() >= MusicLibrary.MAX_TRACKS) break;
            if (seen.add(track.path().toLowerCase(Locale.ROOT))) unique.add(track);
        }
        unique.sort(Comparator.comparingInt(MusicLibrary.Track::mood)
                .thenComparing(MusicLibrary.Track::title)
                .thenComparing(MusicLibrary.Track::path));
        return List.copyOf(unique);
    }

    private List<String> scanCustomPaths() {
        if (musicDir == null || !Files.isDirectory(musicDir)) return List.of();
        List<String> paths = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(musicDir, MAX_SCAN_DEPTH)) {
            walk.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName()
                            .toString()
                            .toLowerCase(Locale.ROOT)
                            .endsWith(".ogg"))
                    .limit(MAX_SCANNED_FILES)
                    .forEach(path -> {
                        String relative = musicDir.relativize(path).toString().replace('\\', '/');
                        if (!relative.contains("..") && !relative.startsWith("/")) paths.add(relative);
                    });
        } catch (IOException unavailable) {
            FriendaiMod.LOGGER.warn("Campfire music folder could not be scanned: {}", unavailable.getMessage());
        }
        return paths;
    }

    /** Selects and broadcasts the next track for the requested mood; vanilla stops the custom track. */
    public Optional<Result> play(CompanionEntity companion, String request) {
        if (companion == null) return Optional.empty();
        CompanionId id = companion.companionId().orElse(null);
        if (id == null) return Optional.empty();
        String normalized = normalize(request);
        if (MusicLibrary.VANILLA.equals(normalized)) {
            stop(companion);
            return Optional.of(new Result(true, null, false));
        }
        List<MusicLibrary.Track> tracks = tracks();
        if (tracks.isEmpty()) {
            stop(companion);
            return Optional.empty();
        }
        int current = currentIndex(id, tracks);
        Optional<MusicLibrary.Selection> selected = MusicLibrary.select(tracks, current, normalized);
        if (selected.isEmpty()) return Optional.empty();
        MusicLibrary.Selection selection = selected.get();
        MusicLibrary.Track track = selection.track();
        lastIndex.put(id, selection.nextIndex());
        stop(companion);
        Set<UUID> listeners = nearbyPlayers(companion);
        Playback playback = new Playback(companion.getId(), track, selection.nextIndex(), Set.copyOf(listeners));
        playing.put(id, playback);
        CampfireMusicView view =
                new CampfireMusicView(true, companion.getId(), track.path(), track.title(), track.mood());
        broadcast(listeners, view);
        FriendaiMod.LOGGER.debug(
                "Campfire music for {}: playing {} (mood {}) to {} listener(s)",
                id,
                track.path(),
                track.mood(),
                listeners.size());
        return Optional.of(new Result(false, track, selection.ended()));
    }

    private int currentIndex(CompanionId id, List<MusicLibrary.Track> tracks) {
        Playback active = playing.get(id);
        if (active != null) {
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i).path().equals(active.track().path())) return i;
            }
        }
        Integer last = lastIndex.get(id);
        return last == null ? -1 : last;
    }

    private static String normalize(String request) {
        if (request == null) return "another";
        String value = request.strip().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.equals("next")) return "another";
        return value;
    }

    public void stop(CompanionEntity companion) {
        if (companion == null) return;
        CompanionId id = companion.companionId().orElse(null);
        if (id != null) stop(id, companion.getId());
    }

    public void stop(CompanionId id, int entityId) {
        if (id == null) return;
        Playback playback = playing.remove(id);
        int fallbackEntity = playback == null ? entityId : playback.entityId();
        Set<UUID> listeners = playback == null ? Set.of() : playback.listeners();
        broadcast(listeners, CampfireMusicView.stop(fallbackEntity));
    }

    public void stopAll() {
        for (CompanionId id : List.copyOf(playing.keySet())) {
            Playback playback = playing.remove(id);
            if (playback != null) broadcast(playback.listeners(), CampfireMusicView.stop(playback.entityId()));
        }
        lastIndex.clear();
    }

    public Optional<MusicLibrary.Track> current(CompanionId companion) {
        Playback playback = companion == null ? null : playing.get(companion);
        return playback == null ? Optional.empty() : Optional.of(playback.track());
    }

    private Set<UUID> nearbyPlayers(CompanionEntity companion) {
        LinkedHashSet<UUID> listeners = new LinkedHashSet<>();
        if (server == null) return listeners;
        var connections = ServerRuntimeRegistry.find(server)
                .map(runtime -> runtime.protocolConnections())
                .orElse(null);
        if (connections == null) return listeners;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.level() != companion.level()) continue;
            if (companion.distanceToSqr(player) > (double) HEARING_RADIUS * HEARING_RADIUS) continue;
            if (!connections.supports(player, CampfireMusicView.CAPABILITY)) continue;
            listeners.add(player.getUUID());
        }
        return listeners;
    }

    private void broadcast(Set<UUID> listeners, CampfireMusicView view) {
        if (server == null || listeners == null || listeners.isEmpty()) return;
        var connections = ServerRuntimeRegistry.find(server)
                .map(runtime -> runtime.protocolConnections())
                .orElse(null);
        if (connections == null) return;
        byte[] frame = CampfireMusicProtocolCodec.encode(view);
        for (UUID listener : listeners) {
            ServerPlayer player = server.getPlayerList().getPlayer(listener);
            if (player == null) continue;
            if (!connections.supports(player, CampfireMusicView.CAPABILITY)) continue;
            connections.sendView(player, ProtocolFamily.CONTROL, frame);
        }
    }
}
