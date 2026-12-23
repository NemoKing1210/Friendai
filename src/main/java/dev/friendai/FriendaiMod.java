package dev.friendai;

import dev.friendai.command.FriendaiCommands;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.menu.FriendaiMenus;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.net.FriendaiNetworking;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.interact.CompanionHands;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class FriendaiMod implements ModInitializer {
    public static final String MOD_ID = "friendai";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        dev.friendai.debug.FriendaiLogAppender.install();
        FriendaiEntities.register();
        FriendaiMenus.register();
        FriendaiCommands.register();
        CompanionHands.registerMeleeHooks();
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            ServerRuntimeRegistry.getOrCreate(level.getServer()).onEntityLoaded(entity);
        });
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            ServerRuntimeRegistry.find(level.getServer()).ifPresent(runtime -> runtime.onEntityUnloaded(entity));
        });
        FriendaiNetworking.register();
        UseBlockCallback.EVENT.register(dev.friendai.server.construction.BuildSiteBoardService::interact);
        ChatRouter.register();
        dev.friendai.server.agent.social.HappeningFeed.register();
        net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(source.getEntity() instanceof dev.friendai.entity.CompanionEntity companion)) {
                return;
            }
            companion.owner().ifPresent(owner -> {
                // The killing blow landed on the mob that had just hurt the owner: a rescue, not a hunt.
                if (owner.level() == companion.level()
                        && owner.getLastHurtByMob() == entity
                        && owner.tickCount - owner.getLastHurtByMobTimestamp() <= 200) {
                    companion.noteRescue();
                }
            });
        });
        ServerLifecycleEvents.SERVER_STARTING.register(ServerRuntimeRegistry::getOrCreate);
        ServerLifecycleEvents.SERVER_STARTED.register(
                server -> ServerRuntimeRegistry.find(server).ifPresent(ServerRuntime::onServerStarted));
        ServerLifecycleEvents.SERVER_STOPPING.register(
                server -> ServerRuntimeRegistry.find(server).ifPresent(ServerRuntime::stopAcceptingWork));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            dev.friendai.task.EndPresence.releaseAll(server);
            ServerRuntimeRegistry.removeAndClose(server);
        });
        ServerTickEvents.END_SERVER_TICK.register(
                server -> ServerRuntimeRegistry.find(server).ifPresent(ServerRuntime::tick));
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerRuntimeRegistry.getOrCreate(server).onOwnerJoined(handler.getPlayer());
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerRuntimeRegistry.find(server).ifPresent(runtime -> runtime.onOwnerLeft(handler.getPlayer()));
        });
        // Vanilla replaces the ServerPlayer instance on respawn and on the End-portal return while the connection
        // stays; without rebinding, every request and view of that player is rejected for the rest of the session.
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            ServerRuntimeRegistry.find(newPlayer.level().getServer())
                    .ifPresent(runtime -> runtime.onOwnerRespawned(oldPlayer, newPlayer));
        });
        LOGGER.info("Friendai initialized");
    }
}
