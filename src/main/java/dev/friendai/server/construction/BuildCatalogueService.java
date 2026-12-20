package dev.friendai.server.construction;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.Generators;
import dev.friendai.features.construction.blueprint.ParseResult;
import dev.friendai.features.construction.catalogue.BuildCatalogue;
import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.features.construction.catalogue.GhostPlacement;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.features.construction.minecraft.build.BlueprintResolver;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.features.construction.minecraft.build.Materials;
import dev.friendai.features.construction.minecraft.build.Placement;
import dev.friendai.features.construction.minecraft.build.PreviewIntent;
import dev.friendai.features.construction.minecraft.build.TemplateConverter;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.protocol.build.BuildGhostView;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Rotation;

/**
 * Server-side build catalogue and ghost-placement sessions. Catalogue rows come from the generator presets, saved
 * blueprints and structure templates; ghost updates and confirms are revalidated against the owner, dimension,
 * distance, world bounds and expiry before the ordinary build task is started with the matching preview intent.
 */
public final class BuildCatalogueService {
    public static final int MAX_CONFIRM_DISTANCE = 64;
    private static final int MAX_TEMPLATES = 16;
    /** Bounded rows and materials per row; a large template never turns one catalogue reply into an unbounded frame. */
    public static final int MAX_MATERIALS = 32;

    /** Bounded total ghost sessions per server; an owner keeps at most one active ghost. */
    public static final int MAX_SESSIONS = 128;

    private static final Map<MinecraftServer, Map<UUID, GhostPreview>> SESSIONS = new WeakHashMap<>();

    /** Outcome of starting or moving a ghost; refusals carry the same typed reasons a confirm uses. */
    public sealed interface PreviewOutcome permits PreviewOutcome.Active, PreviewOutcome.Refused {
        record Active(GhostPreview preview) implements PreviewOutcome {}

        record Refused(GhostPreview.ConfirmResult.Reason reason) implements PreviewOutcome {}
    }

    private static final Map<String, String> GENERATORS = new LinkedHashMap<>();

    static {
        GENERATORS.put(
                "generator:house",
                "{\"type\":\"house\",\"width\":7,\"depth\":7,\"walls\":\"minecraft:oak_planks\","
                        + "\"floor\":\"minecraft:cobblestone\",\"roof\":\"minecraft:oak_planks\",\"roof_style\":\"flat\"}");
        GENERATORS.put(
                "generator:tower", "{\"type\":\"tower\",\"size\":5,\"height\":8,\"walls\":\"minecraft:stone_bricks\"}");
        GENERATORS.put(
                "generator:wall", "{\"type\":\"wall\",\"length\":8,\"height\":3,\"block\":\"minecraft:cobblestone\"}");
        GENERATORS.put(
                "generator:fence",
                "{\"type\":\"fence\",\"width\":5,\"depth\":5,\"block\":\"minecraft:oak_fence\","
                        + "\"gate\":\"minecraft:oak_fence_gate\"}");
        GENERATORS.put(
                "generator:platform",
                "{\"type\":\"platform\",\"width\":5,\"depth\":5,\"block\":\"minecraft:cobblestone\"}");
        GENERATORS.put(
                "generator:bridge",
                "{\"type\":\"bridge\",\"length\":8,\"width\":3,\"block\":\"minecraft:oak_planks\"}");
    }

    private BuildCatalogueService() {}

    /** Bounded catalogue rows matching the query, ordered generators, saved blueprints, then templates. */
    public static List<CatalogueEntry> catalogue(ServerLevel level, String query) {
        List<CatalogueEntry> entries = new ArrayList<>();
        for (Map.Entry<String, String> generator : GENERATORS.entrySet()) {
            JsonObject spec = JsonParser.parseString(generator.getValue()).getAsJsonObject();
            ParseResult parsed = Generators.generate(spec, BlueprintResolver.knownState());
            parsed.blueprint()
                    .ifPresent(blueprint ->
                            entries.add(entry(generator.getKey(), blueprint, CatalogueEntry.Source.GENERATOR)));
        }
        BlueprintStore store = BlueprintStore.forLevel(level);
        int savedCount = 0;
        for (BlueprintStore.Entry saved : store.list()) {
            if (savedCount >= BuildCatalogue.MAX_ROWS) break;
            var blueprint = store.load(saved.name());
            if (blueprint.isEmpty()) continue;
            entries.add(entry("saved:" + saved.name(), blueprint.get(), CatalogueEntry.Source.SAVED));
            savedCount++;
        }
        int templates = 0;
        for (Identifier id : level.getServer()
                .getStructureTemplateManager()
                .listTemplates()
                .sorted()
                .limit(MAX_TEMPLATES)
                .toList()) {
            if (templates >= MAX_TEMPLATES) break;
            ParseResult parsed = TemplateConverter.convert(id.toString(), level);
            if (parsed.blueprint().isEmpty()) continue;
            entries.add(entry("template:" + id, parsed.blueprint().get(), CatalogueEntry.Source.TEMPLATE));
            templates++;
        }
        return BuildCatalogue.rows(entries, query);
    }

    private static CatalogueEntry entry(String id, Blueprint blueprint, CatalogueEntry.Source source) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BlockSpec spec : blueprint.blocks()) {
            try {
                var state = Placement.parseState(spec.state());
                if (state.isAir()) continue;
                String item =
                        BuiltInRegistries.ITEM.getKey(Materials.itemFor(state)).toString();
                counts.merge(item, 1, Integer::sum);
            } catch (RuntimeException ignored) {
                // A template state with no item is simply omitted from the material summary.
            }
        }
        List<String> materials = counts.entrySet().stream()
                .limit(MAX_MATERIALS)
                .map(entry -> entry.getKey() + " x" + entry.getValue())
                .toList();
        return new CatalogueEntry(
                id,
                blueprint.name(),
                source,
                blueprint.width(),
                blueprint.height(),
                blueprint.depth(),
                blueprint.blocks().size(),
                materials);
    }

    /** Starts one unconfirmed ghost placement for an owner and companion, validated and bounded. */
    public static PreviewOutcome start(
            ServerLevel level,
            ServerPlayer owner,
            CompanionEntity companion,
            String entryId,
            Pos origin,
            int turns,
            long nowMillis) {
        if (owner == null) return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        if (companion == null) return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.NO_COMPANION);
        if (!owner.getUUID().equals(companion.ownerUuid())) {
            return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        }
        Blueprint blueprint = blueprint(level, entryId).orElse(null);
        if (blueprint == null) return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.NOT_FOUND);
        GhostPlacement placement;
        try {
            placement = new GhostPlacement(origin, Math.floorMod(turns, 4), 0);
        } catch (IllegalArgumentException invalid) {
            return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.INVALID);
        }
        String dimension = level.dimension().identifier().toString();
        GhostPreview preview = new GhostPreview(
                UUID.randomUUID(),
                owner.getUUID(),
                companion.getUUID(),
                entryId,
                blueprint,
                placement,
                dimension,
                nowMillis + GhostPreview.TTL_MILLIS);
        GhostPreview.ConfirmResult check = preview.validate(
                owner.getUUID(),
                dimension,
                ownerPos(owner),
                MAX_CONFIRM_DISTANCE,
                level.getMinY(),
                level.getMaxY(),
                nowMillis);
        if (check instanceof GhostPreview.ConfirmResult.Refused refused) {
            return new PreviewOutcome.Refused(refused.reason());
        }
        Map<UUID, GhostPreview> sessions =
                SESSIONS.computeIfAbsent(level.getServer(), ignored -> new LinkedHashMap<>());
        sessions.values().removeIf(existing -> existing.expired(nowMillis));
        sessions.values().removeIf(existing -> existing.owner().equals(owner.getUUID()));
        if (sessions.size() >= MAX_SESSIONS) {
            UUID oldest = sessions.entrySet().stream()
                    .min(java.util.Comparator.comparingLong(
                            entry -> entry.getValue().expiresAtMillis()))
                    .map(Map.Entry::getKey)
                    .orElse(null);
            if (oldest != null) sessions.remove(oldest);
        }
        sessions.put(preview.sessionId(), preview);
        return new PreviewOutcome.Active(preview);
    }

    /** Moves, rotates or lifts an owned unconfirmed ghost, revalidating range, bounds, dimension and ownership. */
    public static PreviewOutcome update(
            ServerLevel level,
            ServerPlayer owner,
            UUID sessionId,
            int dx,
            int dz,
            int dy,
            int turnDelta,
            long nowMillis) {
        Map<UUID, GhostPreview> sessions = SESSIONS.get(level.getServer());
        if (sessions == null || sessionId == null) {
            return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.STALE);
        }
        GhostPreview current = sessions.get(sessionId);
        if (current == null) return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.STALE);
        if (!current.owner().equals(owner.getUUID())) {
            return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        }
        if (current.expired(nowMillis)) {
            sessions.remove(sessionId);
            return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.EXPIRED);
        }
        GhostPreview moved;
        try {
            moved = current.move(dx, dz, dy, turnDelta);
        } catch (IllegalArgumentException invalid) {
            return new PreviewOutcome.Refused(GhostPreview.ConfirmResult.Reason.INVALID);
        }
        GhostPreview.ConfirmResult check = moved.validate(
                owner.getUUID(),
                level.dimension().identifier().toString(),
                ownerPos(owner),
                MAX_CONFIRM_DISTANCE,
                level.getMinY(),
                level.getMaxY(),
                nowMillis);
        if (check instanceof GhostPreview.ConfirmResult.Refused refused) {
            return new PreviewOutcome.Refused(refused.reason());
        }
        sessions.put(sessionId, moved);
        return new PreviewOutcome.Active(moved);
    }

    /** Cancels an unconfirmed ghost; only its owner can remove it. */
    public static boolean cancel(ServerLevel level, ServerPlayer owner, UUID sessionId) {
        Map<UUID, GhostPreview> sessions = SESSIONS.get(level.getServer());
        if (sessions == null) return false;
        GhostPreview current = sessions.get(sessionId);
        if (current == null || !current.owner().equals(owner.getUUID())) return false;
        sessions.remove(sessionId);
        return true;
    }

    /**
     * Confirms an owned unexpired ghost after rechecking owner, dimension, world bounds and range. A confirmed
     * selection becomes the companion's persisted preview intent and starts the ordinary build task.
     */
    public static GhostPreview.ConfirmResult confirm(
            ServerLevel level, ServerPlayer owner, UUID sessionId, long nowMillis) {
        Map<UUID, GhostPreview> sessions = SESSIONS.get(level.getServer());
        GhostPreview current = sessions == null ? null : sessions.get(sessionId);
        GhostPreview.ConfirmResult result = GhostPreview.confirmSession(
                current,
                owner.getUUID(),
                level.dimension().identifier().toString(),
                new Pos(
                        owner.blockPosition().getX(),
                        owner.blockPosition().getY(),
                        owner.blockPosition().getZ()),
                MAX_CONFIRM_DISTANCE,
                level.getMinY(),
                level.getMaxY(),
                nowMillis);
        if (!(result instanceof GhostPreview.ConfirmResult.Confirmed confirmed)) {
            if (result instanceof GhostPreview.ConfirmResult.Refused refused
                    && refused.reason() == GhostPreview.ConfirmResult.Reason.EXPIRED
                    && sessions != null) {
                sessions.remove(sessionId);
            }
            return result;
        }
        PreviewIntent intent = intentFor(confirmed.selection());
        CompanionEntity companion = companion(level, owner.getUUID(), current.companion());
        if (companion == null || !owner.getUUID().equals(companion.ownerUuid())) {
            return new GhostPreview.ConfirmResult.Refused(GhostPreview.ConfirmResult.Reason.NO_COMPANION);
        }
        sessions.remove(sessionId);
        companion.rememberPreview(intent);
        try {
            BlueprintStore.forLevel(level).savePreviewIntent(companion.getUUID(), intent);
        } catch (RuntimeException ignored) {
            // The in-memory intent still authorizes this session; a failed write leaves no stale file.
        }
        BuildTask task = new BuildTask(
                intent.blueprint(),
                new BlockPos(
                        intent.origin().getX(),
                        intent.origin().getY(),
                        intent.origin().getZ()),
                intent.rotation(),
                intent.clearSite(),
                intent.gather(),
                new MinecraftObtainSubtaskFactory()::createForBuild,
                intent.parts());
        companion.executionCoordinator().start(task, "build_structure");
        return result;
    }

    /** Converts a confirmed pure selection into the persisted Minecraft preview intent. */
    public static PreviewIntent intentFor(GhostPreview.PreviewSelection selection) {
        return new PreviewIntent(
                selection.blueprint(),
                new BlockPos(
                        selection.origin().x(),
                        selection.origin().y(),
                        selection.origin().z()),
                rotation(selection.turns()),
                true,
                false,
                Set.of(),
                selection.dimension());
    }

    public static Rotation rotation(int turns) {
        return switch (Math.floorMod(turns, 4)) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    /** The world cells and rotated block states of one preview, in the same layout the confirmed build uses. */
    public static List<BuildGhostView.Block> blocks(GhostPreview preview) {
        if (preview == null) return List.of();
        Pos base = preview.placement().base();
        BlockPos origin = new BlockPos(base.x(), base.y(), base.z());
        List<BuildGhostView.Block> blocks =
                new ArrayList<>(preview.blueprint().blocks().size());
        for (Placement.PlacedSpec spec : Placement.at(
                        preview.blueprint(),
                        origin,
                        rotation(preview.placement().turns()),
                        new Placement.StateCache())
                .specs()) {
            if (spec.wanted().isAir()) continue;
            blocks.add(new BuildGhostView.Block(
                    spec.pos().getX(),
                    spec.pos().getY(),
                    spec.pos().getZ(),
                    BlockStateParser.serialize(spec.wanted())));
        }
        return List.copyOf(blocks);
    }

    private static Pos ownerPos(ServerPlayer owner) {
        return new Pos(
                owner.blockPosition().getX(),
                owner.blockPosition().getY(),
                owner.blockPosition().getZ());
    }

    /** Drops expired ghost sessions and consumed sessions whose server is gone. */
    public static void tick(ServerRuntime runtime) {
        MinecraftServer server = runtime.server();
        if (server == null) return;
        Map<UUID, GhostPreview> sessions = SESSIONS.get(server);
        if (sessions == null || sessions.isEmpty()) return;
        long now = System.currentTimeMillis();
        sessions.values().removeIf(preview -> preview.expired(now));
    }

    private static Optional<Blueprint> blueprint(ServerLevel level, String entryId) {
        if (entryId == null) return Optional.empty();
        String generator = GENERATORS.get(entryId);
        if (generator != null) {
            ParseResult parsed = Generators.generate(
                    JsonParser.parseString(generator).getAsJsonObject(), BlueprintResolver.knownState());
            return parsed.blueprint();
        }
        if (entryId.startsWith("saved:")) {
            return BlueprintStore.forLevel(level).load(entryId.substring("saved:".length()));
        }
        if (entryId.startsWith("template:")) {
            return TemplateConverter.convert(entryId.substring("template:".length()), level)
                    .blueprint();
        }
        return Optional.empty();
    }

    private static CompanionEntity companion(ServerLevel level, UUID owner, UUID companionEntityId) {
        CompanionManager manager = CompanionManager.get(level.getServer());
        for (CompanionEntity candidate : level.getEntitiesOfClass(
                CompanionEntity.class,
                new net.minecraft.world.phys.AABB(-3.0E7, -4096, -3.0E7, 3.0E7, 4096, 3.0E7),
                entity -> owner.equals(entity.ownerUuid()))) {
            if (companionEntityId == null || candidate.getUUID().equals(companionEntityId)) return candidate;
        }
        return companionEntityId == null ? manager.find(owner).orElse(null) : null;
    }
}
