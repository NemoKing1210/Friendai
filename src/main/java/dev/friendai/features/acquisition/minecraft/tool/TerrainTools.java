package dev.friendai.features.acquisition.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.minecraft.task.GuideToSightingTask;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.knowledge.TerrainReading;
import dev.friendai.features.knowledge.minecraft.SightingBook;
import dev.friendai.features.knowledge.minecraft.TerrainReadingBuilder;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.TaskContext;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;

/** Local terrain answers and remembered cave/ore sightings with escort orders. */
public final class TerrainTools implements FeatureToolContributor {
    private static final String READ_TERRAIN = "read_terrain";
    private static final String REMEMBER_SIGHTING = "remember_sighting";
    private static final String TERRAIN_SIGHTINGS = "terrain_sightings";
    private static final String GUIDE_TO_SIGHTING = "guide_to_sighting";
    private static final int SIGHTING_RADIUS = 16;
    private static final int MAX_LIST_CHARS = 1_600;

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return READ_TERRAIN;
                    }

                    @Override
                    public String description() {
                        return "Report a compact local terrain reading: biome, surface height, water, cave openings, "
                                + "underground state, slope direction and nearby visible blocks. It reads only facts "
                                + "already observed inside the sight budget: no hidden finds and no chunk loads.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object().build();
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return AccessLevel.TRUSTED;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return readTerrain(companion);
                    }
                },
                metadata(READ_TERRAIN));
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return REMEMBER_SIGHTING;
                    }

                    @Override
                    public String description() {
                        return "Remember a cave opening or ore block you actually saw, with your current vantage "
                                + "point, so you can guide the owner back later. Pass kind cave or an ore block id; "
                                + "target_x/y/z may name the exact seen block.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .string("kind", "cave or an ore block id such as minecraft:iron_ore")
                                .string("label", "Optional short label shown when listing or guiding")
                                .integer("target_x", "Seen target x; give all three target coordinates or none")
                                .integer("target_y", "Seen target y; give all three target coordinates or none")
                                .integer("target_z", "Seen target z; give all three target coordinates or none")
                                .required("kind")
                                .build();
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return AccessLevel.TRUSTED;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return rememberSighting(companion, args);
                    }
                },
                metadata(REMEMBER_SIGHTING));
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return TERRAIN_SIGHTINGS;
                    }

                    @Override
                    public String description() {
                        return "List remembered cave and ore sightings in the current dimension and whether each "
                                + "target is still present. A gone target is invalidated and cannot be guided to.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .string("kind", "Optional cave or ore block id filter")
                                .build();
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return AccessLevel.TRUSTED;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return listSightings(companion, args);
                    }
                },
                metadata(TERRAIN_SIGHTINGS));
        registry.registerTask(new TaskToolDefinition(
                GUIDE_TO_SIGHTING,
                "Walk the owner to the remembered vantage point of a cave or ore sighting, wait if they lag, "
                        + "re-observe the target on arrival and report found, disproved or unreachable.",
                SchemaBuilder.object()
                        .string("kind", "cave or an ore block id to choose the nearest valid sighting")
                        .string("id", "Sighting id from terrain_sightings")
                        .integer("max_distance", "Search distance for the nearest sighting in blocks", 1, 2_048)
                        .build(),
                TerrainTools::guideTask,
                null,
                true,
                AccessLevel.TRUSTED,
                TaskToolDefinition.QueueTraits.DEFAULT,
                false,
                false,
                metadata(GUIDE_TO_SIGHTING)));
    }

    private static ToolResult readTerrain(CompanionEntity companion) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return ToolResult.error("terrain reading is only available in a server world");
        }
        TaskContext context = new TaskContext(companion, level);
        TerrainReading.Sample sample = TerrainReadingBuilder.sample(companion, context.resources());
        return ToolResult.ok(TerrainReading.format(sample));
    }

    private static ToolResult rememberSighting(CompanionEntity companion, JsonObject args) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return ToolResult.error("sightings are only available in a server world");
        }
        String rawKind = args.get("kind").getAsString().strip();
        boolean cave = rawKind.equalsIgnoreCase("cave");
        String kind = cave ? "cave" : normalizeBlockId(rawKind);
        if (!cave) {
            Identifier id = Identifier.tryParse(kind);
            if (id == null
                    || !BuiltInRegistries.BLOCK.containsKey(id)
                    || !BuiltInRegistries.BLOCK.getValue(id).defaultBlockState().is(BlockTags.ORES)) {
                return ToolResult.error("unknown ore kind: " + rawKind);
            }
        }
        BlockPos target = explicitTarget(args);
        TaskContext context = new TaskContext(companion, level);
        if (target == null) {
            if (cave) {
                var entrances = context.resources().observedCaveEntrances(companion);
                if (entrances.isEmpty()) {
                    return ToolResult.error("no cave opening you have seen nearby; look around or survey first");
                }
                var opening = entrances.getFirst().opening();
                target = new BlockPos(opening.x(), opening.y(), opening.z());
            } else {
                ResourceObservation nearest = null;
                double best = Double.MAX_VALUE;
                for (ResourceObservation observation :
                        context.resources().confirmedDirectSight(companion, SIGHTING_RADIUS)) {
                    if (!observation.blockId().equals(kind)) continue;
                    var p = observation.location().pos();
                    double dx = p.x() - companion.getX();
                    double dy = p.y() - companion.getY();
                    double dz = p.z() - companion.getZ();
                    double distance = dx * dx + dy * dy + dz * dz;
                    if (distance < best) {
                        best = distance;
                        nearest = observation;
                    }
                }
                if (nearest == null) {
                    return ToolResult.error(
                            "no " + kind + " you have seen nearby; look around first or give its coordinates");
                }
                var p = nearest.location().pos();
                target = new BlockPos(p.x(), p.y(), p.z());
            }
        }
        if (!level.hasChunkAt(target)) {
            return ToolResult.error("the target is not in a loaded chunk; never remember an unseen or unloaded block");
        }
        if (cave) {
            var state = level.getBlockState(target);
            if (!state.isAir() && !state.canBeReplaced()) {
                return ToolResult.error("the target is not an open cave passage");
            }
        } else {
            Identifier actual =
                    BuiltInRegistries.BLOCK.getKey(level.getBlockState(target).getBlock());
            if (!actual.equals(Identifier.parse(kind))) {
                return ToolResult.error("the target block is not " + kind);
            }
        }
        BlockPos vantage = companion.blockPosition();
        String label = args.has("label") && !args.get("label").isJsonNull()
                ? OwnerText.clean(args.get("label").getAsString())
                : (cave ? "cave" : shortName(kind));
        String sightingId = kind + ":" + target.getX() + ":" + target.getY() + ":" + target.getZ();
        TerrainReading.Sighting sighting = new TerrainReading.Sighting(
                sightingId,
                kind,
                level.dimension().identifier().toString(),
                vantage.getX(),
                vantage.getY(),
                vantage.getZ(),
                target.getX(),
                target.getY(),
                target.getZ(),
                label,
                true);
        context.sightings().remember(companion, sighting);
        return ToolResult.ok("remembered " + label + " at " + target.getX() + " " + target.getY() + " " + target.getZ()
                + " from vantage " + vantage.getX() + " " + vantage.getY() + " " + vantage.getZ()
                + "; pass the kind to guide_to_sighting");
    }

    private static ToolResult listSightings(CompanionEntity companion, JsonObject args) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return ToolResult.error("sightings are only available in a server world");
        }
        String kind = args.has("kind")
                        && !args.get("kind").isJsonNull()
                        && !args.get("kind").getAsString().isBlank()
                ? normalizeKind(args.get("kind").getAsString())
                : "";
        SightingBook book = new TaskContext(companion, level).sightings();
        String dimension = level.dimension().identifier().toString();
        List<TerrainReading.Sighting> refreshed = book.refresh(companion);
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (TerrainReading.Sighting sighting : refreshed) {
            if (!sighting.dimension().equals(dimension)) continue;
            if (!kind.isEmpty() && !sighting.kind().equalsIgnoreCase(kind)) continue;
            if (shown++ >= TerrainReading.MAX_LINES) break;
            String line = sighting.id() + " | kind=" + sighting.kind() + " | target=" + sighting.targetX() + " "
                    + sighting.targetY() + " " + sighting.targetZ() + " | vantage=" + sighting.vantageX() + " "
                    + sighting.vantageY() + " " + sighting.vantageZ() + " | "
                    + (sighting.targetStillPresent() ? "present" : "gone");
            if (out.length() + line.length() + 1 > MAX_LIST_CHARS) break;
            if (!out.isEmpty()) out.append('\n');
            out.append(line);
        }
        if (out.isEmpty()) return ToolResult.ok("no remembered sightings here; use read_terrain or remember_sighting");
        return ToolResult.ok(out + "\npass kind or id to guide_to_sighting");
    }

    private static dev.friendai.task.Task guideTask(CompanionEntity companion, JsonObject args) {
        if (!(companion.level() instanceof ServerLevel level)) {
            throw new IllegalArgumentException("sightings are only available in a server world");
        }
        String id = string(args, "id");
        String rawKind = string(args, "kind");
        String kind = rawKind.isBlank() ? "" : normalizeKind(rawKind);
        int maxDistance = args.has("max_distance") && !args.get("max_distance").isJsonNull()
                ? Math.max(1, Math.min(2_048, args.get("max_distance").getAsInt()))
                : 2_048;
        SightingBook book = new TaskContext(companion, level).sightings();
        book.refresh(companion);
        TerrainReading.Sighting chosen;
        if (!id.isBlank()) {
            chosen = book.byId(companion, id)
                    .orElseThrow(() -> new IllegalArgumentException("no remembered sighting with id " + id));
        } else {
            chosen = book.nearest(companion, kind, maxDistance)
                    .orElseThrow(() -> new IllegalArgumentException("no remembered "
                            + (kind.isBlank() ? "" : kind + " ") + "sighting nearby; use terrain_sightings first"));
        }
        return new GuideToSightingTask(chosen.id(), kind, chosen);
    }

    private static BlockPos explicitTarget(JsonObject args) {
        int present = 0;
        for (String name : List.of("target_x", "target_y", "target_z")) {
            if (args.has(name) && !args.get(name).isJsonNull()) present++;
        }
        if (present == 0) return null;
        if (present != 3) throw new IllegalArgumentException("give all of target_x, target_y and target_z or none");
        return new BlockPos(
                args.get("target_x").getAsInt(),
                args.get("target_y").getAsInt(),
                args.get("target_z").getAsInt());
    }

    private static String normalizeKind(String raw) {
        String value = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        return value.equals("cave") || value.isEmpty() ? value : normalizeBlockId(value);
    }

    private static String normalizeBlockId(String raw) {
        String value = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        return value.contains(":") ? value : "minecraft:" + value;
    }

    private static String shortName(String blockId) {
        int colon = blockId.indexOf(':');
        return colon >= 0 ? blockId.substring(colon + 1) : blockId;
    }

    private static String string(JsonObject args, String name) {
        return args.has(name) && !args.get(name).isJsonNull()
                ? args.get(name).getAsString().strip()
                : "";
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case READ_TERRAIN ->
                new ToolMeta(
                        name,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use read_terrain for a compact view of the biome, surface height, water, cave openings, slope and nearby visible blocks. It only reports facts already observed within the sight budget and never scans hidden blocks or loads chunks.",
                        List.of(),
                        Cost.LOW);
            case REMEMBER_SIGHTING ->
                new ToolMeta(
                        name,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use remember_sighting when the owner wants to return to a cave opening or an ore block you actually saw. Pass kind cave or an ore block id; it remembers your current vantage point and refuses unseen or unloaded targets.",
                        List.of(),
                        Cost.LOW);
            case TERRAIN_SIGHTINGS ->
                new ToolMeta(
                        name,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use terrain_sightings to list remembered cave and ore sightings and whether their targets are still present; gone targets are invalidated.",
                        List.of(),
                        Cost.LOW);
            case GUIDE_TO_SIGHTING ->
                new ToolMeta(
                        name,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use guide_to_sighting to walk the owner to a remembered sighting's vantage point and wait if they lag; it re-observes on arrival and reports found, disproved or unreachable.",
                        List.of(),
                        Cost.MEDIUM);
            default -> throw new IllegalArgumentException("unknown terrain tool: " + name);
        };
    }

    /** Owns the small label sanitizer so the tool never depends on another feature's text helper. */
    private static final class OwnerText {
        private OwnerText() {}

        static String clean(String raw) {
            if (raw == null) return "";
            String text = raw.replaceAll("[\\p{Cntrl}]", " ").strip();
            if (text.length() > 48) text = text.substring(0, 48);
            return text;
        }
    }
}
