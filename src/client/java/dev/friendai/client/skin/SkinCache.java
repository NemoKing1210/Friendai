package dev.friendai.client.skin;

import com.mojang.blaze3d.platform.NativeImage;
import dev.friendai.FriendaiMod;
import dev.friendai.client.FriendaiClient;
import dev.friendai.features.appearance.SkinHash;
import dev.friendai.features.appearance.SkinImage;
import dev.friendai.transport.payload.SkinRequestC2SPayload;
import dev.friendai.transport.payload.SkinS2CPayload;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * Companion skin textures by hash. A hash seen on a companion is requested from the server once; the image is
 * accepted only for a hash that was asked for and only when its bytes hash to it, then lives in the texture manager
 * until it falls out of the small least-recently-used set. Render thread only.
 *
 * <p>Request, negative and loaded state are all bounded. A visible roster larger than the texture capacity rotates
 * fairly through the honest demand order while a small request budget caps encode/decode work per interval. An
 * unanswered or rejected request backs off exponentially instead of polling every frame or every ten seconds, and a
 * just-evicted texture waits for a short cooldown before it is asked for again, so a large visible group cannot turn
 * into a retry and decoder storm.
 */
public final class SkinCache {
    static final int CAPACITY = 16;
    /** Upper bound on remembered request/backoff records; oldest demand is dropped first when full. */
    static final int MAX_PENDING = 64;
    /** Upper bound on remembered hashes whose bytes could not be decoded. */
    static final int MAX_BROKEN = 128;
    /** A request that got no answer is repeated after this long; each attempt doubles the wait to the cap. */
    private static final long RETRY_NANOS = 10_000_000_000L;

    private static final long MAX_BACKOFF_NANOS = 160_000_000_000L;
    /** A texture evicted by demand pressure is not immediately requested back. */
    private static final long EVICT_COOLDOWN_NANOS = 20_000_000_000L;
    /** At most one texture capacity worth of new requests per short window. */
    private static final int REQUESTS_PER_WINDOW = CAPACITY;

    private static final long REQUEST_WINDOW_NANOS = 250_000_000L;

    private static final Map<String, Identifier> LOADED = new LinkedHashMap<>(32, 0.75f, true);
    /** The canonical PNG bytes for each loaded texture, owned and released with it. */
    private static final Map<String, byte[]> PNG = new LinkedHashMap<>(32, 0.75f, true);
    /** In-flight, backoff and evicted-cooldown request state in honest demand order. */
    private static final Map<String, RequestState> REQUESTS = new LinkedHashMap<>(32, 0.75f, true);
    /** Hashes whose image could not be decoded; bounded least-recently-used negative set. */
    private static final Map<String, Boolean> BROKEN = new LinkedHashMap<>(32, 0.75f, true);

    private static long requestWindowStart;
    private static int requestTokens = REQUESTS_PER_WINDOW;

    private static final class RequestState {
        int attempts;
        long nextAttemptNanos;
    }

    private SkinCache() {}

    /** The texture for {@code hash}, or null while it is not here yet (the caller draws the default skin). */
    public static Identifier textureFor(String hash) {
        if (!SkinHash.isValid(hash) || BROKEN.containsKey(hash)) {
            return null;
        }
        Identifier id = LOADED.get(hash);
        if (id != null) {
            return id;
        }
        long now = System.nanoTime();
        RequestState state = REQUESTS.get(hash);
        if (state != null && now < state.nextAttemptNanos) {
            return null;
        }
        var session = FriendaiClient.runtime().sessionId();
        if (session != null
                && FriendaiClient.runtime().allowsAppearance(session)
                && ClientPlayNetworking.canSend(SkinRequestC2SPayload.TYPE)
                && allowRequest(now)) {
            if (REQUESTS.size() >= MAX_PENDING) {
                evictOldestRequest();
            }
            int attempts = state == null ? 0 : state.attempts;
            RequestState next = new RequestState();
            next.attempts = Math.min(attempts + 1, 30);
            next.nextAttemptNanos = now + backoff(next.attempts);
            REQUESTS.put(hash, next);
            ClientPlayNetworking.send(new SkinRequestC2SPayload(hash));
        }
        return null;
    }

    /**
     * The canonical PNG bytes for a currently loaded custom skin, or null while the texture is not in the bounded
     * working set. Used by the appearance editor to upload a model-shape change with identical bytes; callers never
     * retain the returned copy.
     */
    public static byte[] canonicalPng(String hash) {
        if (!SkinHash.isValid(hash) || !LOADED.containsKey(hash)) return null;
        byte[] png = PNG.get(hash);
        return png == null ? null : png.clone();
    }

    public static void onSkin(SkinS2CPayload payload) {
        String hash = payload.hash();
        if (!SkinHash.isValid(hash)) return;
        RequestState state = REQUESTS.get(hash);
        if (state == null) return;
        long now = System.nanoTime();
        if (!SkinHash.of(payload.png()).equals(hash)) {
            // A mismatched response is retried with backoff rather than immediately asked for again.
            state.nextAttemptNanos = now + backoff(state.attempts);
            return;
        }
        if (LOADED.containsKey(hash)) {
            REQUESTS.remove(hash);
            return;
        }
        byte[] png = payload.png().clone();
        NativeImage image = null;
        DynamicTexture texture = null;
        try {
            image = NativeImage.read(png);
            if (image.getWidth() != SkinImage.SIZE || image.getHeight() != SkinImage.SIZE) {
                markBroken(hash, now);
                return;
            }
            Identifier id = FriendaiMod.id("skins/" + hash);
            // The texture owns the image from here on; it is released exactly once by the texture manager.
            texture = new DynamicTexture(() -> "friendai skin " + hash, image);
            image = null;
            Minecraft.getInstance().getTextureManager().register(id, texture);
            texture = null;
            LOADED.put(hash, id);
            PNG.put(hash, png);
            REQUESTS.remove(hash);
            evict(now);
        } catch (IOException | RuntimeException e) {
            FriendaiMod.LOGGER.warn("Dropping an unreadable companion skin: {}", e.getMessage());
            markBroken(hash, now);
        } finally {
            if (texture != null) texture.close();
            if (image != null) image.close();
        }
    }

    /** Forgets everything, e.g. on disconnect; textures are released and all bounded maps cleared. */
    public static void clear() {
        var textures = Minecraft.getInstance().getTextureManager();
        LOADED.values().forEach(textures::release);
        LOADED.clear();
        PNG.clear();
        REQUESTS.clear();
        BROKEN.clear();
        requestWindowStart = 0L;
        requestTokens = REQUESTS_PER_WINDOW;
    }

    /** Package-private bounds for a deterministic cache fixture. */
    static int loadedCount() {
        return LOADED.size();
    }

    static int pendingCount() {
        return REQUESTS.size();
    }

    static int brokenCount() {
        return BROKEN.size();
    }

    private static boolean allowRequest(long now) {
        if (now < requestWindowStart || now - requestWindowStart >= REQUEST_WINDOW_NANOS) {
            requestWindowStart = now;
            requestTokens = REQUESTS_PER_WINDOW;
        }
        if (requestTokens <= 0) return false;
        requestTokens--;
        return true;
    }

    private static void evictOldestRequest() {
        Iterator<Map.Entry<String, RequestState>> oldest = REQUESTS.entrySet().iterator();
        if (oldest.hasNext()) {
            oldest.next();
            oldest.remove();
        }
    }

    private static long backoff(int attempts) {
        int shift = Math.max(0, Math.min(attempts - 1, 4));
        long delay = RETRY_NANOS << shift;
        return Math.min(delay, MAX_BACKOFF_NANOS);
    }

    private static void markBroken(String hash, long now) {
        // Kept for symmetry with the request state removal below; the timestamp names the observation point.
        REQUESTS.remove(hash);
        BROKEN.put(hash, true);
        while (BROKEN.size() > MAX_BROKEN) {
            Iterator<Map.Entry<String, Boolean>> oldest = BROKEN.entrySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    private static void evict(long now) {
        var textures = Minecraft.getInstance().getTextureManager();
        Iterator<Map.Entry<String, Identifier>> oldest = LOADED.entrySet().iterator();
        while (LOADED.size() > CAPACITY && oldest.hasNext()) {
            Map.Entry<String, Identifier> entry = oldest.next();
            String hash = entry.getKey();
            textures.release(entry.getValue());
            oldest.remove();
            PNG.remove(hash);
            if (REQUESTS.size() >= MAX_PENDING) evictOldestRequest();
            RequestState cooldown = new RequestState();
            cooldown.attempts = 2;
            cooldown.nextAttemptNanos = now + EVICT_COOLDOWN_NANOS;
            REQUESTS.put(hash, cooldown);
        }
    }
}
