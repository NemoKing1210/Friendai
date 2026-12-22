package dev.friendai.client.audio;

import dev.friendai.FriendaiMod;
import dev.friendai.protocol.control.CampfireMusicView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.EntityBoundSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.world.entity.Entity;

/**
 * Client-side positional campfire music. Vanilla music discs resolve through the normal sound manager; a user-supplied
 * {@code .ogg} in {@code config/friendai/music} streams through a small custom {@link SoundInstance} at the companion's
 * position. The server decides what plays, and a stop view or disconnect cuts it off cleanly.
 */
public final class CampfireMusicPlayer {
    private static final Identifier CUSTOM_LOCATION =
            Identifier.fromNamespaceAndPath("friendai", "custom_campfire_music");
    private static final int CUSTOM_ATTENUATION = 48;
    private static SoundInstance current;

    private CampfireMusicPlayer() {}

    public static void onView(CampfireMusicView view) {
        stop();
        if (view == null || !view.playing()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) return;
        Entity companion = minecraft.level.getEntity(view.companionEntityId());
        if (companion == null || companion.isRemoved()) return;
        SoundManager sounds = minecraft.getSoundManager();
        if (view.path().startsWith("minecraft:")) {
            Identifier id = Identifier.tryParse(view.path());
            SoundEvent event = id == null ? null : BuiltInRegistries.SOUND_EVENT.getValue(id);
            if (event == null) return;
            SoundInstance instance =
                    new EntityBoundSoundInstance(event, SoundSource.RECORDS, 0.9F, 1.0F, companion, companion.getId());
            current = instance;
            sounds.play(instance);
            return;
        }
        Path file = localTrack(view.path());
        if (file == null) {
            FriendaiMod.LOGGER.debug("Campfire music file is not present locally: {}", view.path());
            return;
        }
        CustomTrackSoundInstance instance = new CustomTrackSoundInstance(file, view.companionEntityId(), companion);
        current = instance;
        sounds.play(instance);
    }

    public static void stop() {
        SoundInstance instance = current;
        current = null;
        if (instance == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.getSoundManager() != null) {
            minecraft.getSoundManager().stop(instance);
        }
    }

    public static boolean playing() {
        return current != null;
    }

    private static Path localTrack(String path) {
        if (path == null || path.isBlank() || path.contains("..") || path.startsWith("/")) return null;
        try {
            Path folder = FabricLoader.getInstance()
                    .getConfigDir()
                    .resolve("friendai")
                    .resolve("music")
                    .normalize();
            Path candidate = folder.resolve(path.replace('\\', '/')).normalize();
            if (!candidate.startsWith(folder) || !Files.isRegularFile(candidate)) return null;
            return candidate;
        } catch (java.nio.file.InvalidPathException invalid) {
            return null;
        }
    }

    private static final class CustomTrackSoundInstance extends AbstractTickableSoundInstance {
        private final Path file;
        private final int entityId;

        CustomTrackSoundInstance(Path file, int entityId, Entity companion) {
            super(SoundEvent.createVariableRangeEvent(CUSTOM_LOCATION), SoundSource.RECORDS, RandomSource.create());
            this.file = file;
            this.entityId = entityId;
            this.volume = 0.9F;
            this.pitch = 1.0F;
            this.x = companion.getX();
            this.y = companion.getY();
            this.z = companion.getZ();
            this.attenuation = SoundInstance.Attenuation.LINEAR;
        }

        @Override
        public WeighedSoundEvents getOrResolve(SoundManager soundManager) {
            if (this.soundEvent == null) {
                this.soundEvent = new WeighedSoundEvents(CUSTOM_LOCATION, null);
                this.sound = new Sound(
                        CUSTOM_LOCATION,
                        ConstantFloat.of(1.0F),
                        ConstantFloat.of(1.0F),
                        1,
                        Sound.Type.FILE,
                        true,
                        false,
                        CUSTOM_ATTENUATION);
                this.soundEvent.addSound(this.sound);
            }
            return this.soundEvent;
        }

        @Override
        public CompletableFuture<AudioStream> getAudioStream(
                SoundBufferLibrary library, Identifier identifier, boolean looping) {
            return CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            return new JOrbisAudioStream(Files.newInputStream(file));
                        } catch (IOException unavailable) {
                            throw new CompletionException(unavailable);
                        }
                    },
                    Util.nonCriticalIoPool());
        }

        @Override
        public void tick() {
            Minecraft minecraft = Minecraft.getInstance();
            Entity entity = minecraft == null || minecraft.level == null ? null : minecraft.level.getEntity(entityId);
            if (entity == null || entity.isRemoved()) {
                this.stop();
                return;
            }
            this.x = entity.getX();
            this.y = entity.getY();
            this.z = entity.getZ();
        }
    }
}
