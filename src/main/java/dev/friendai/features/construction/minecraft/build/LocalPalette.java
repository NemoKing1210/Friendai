package dev.friendai.features.construction.minecraft.build;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.construction.base.BasePlan;
import dev.friendai.features.construction.blueprint.ConstructionPalette;
import dev.friendai.world.biome.BiomeLookup;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Reads the biome and the loaded surroundings around a building anchor and fills the generator's palette defaults
 * from them. The census is bounded to loaded chunks near the anchor and never loads a chunk.
 */
public final class LocalPalette {
    /** Horizontal radius of the local material census. */
    private static final int RADIUS = 8;
    /** Vertical window above and below the anchor scanned for logs and surface materials. */
    private static final int BELOW = 2;

    private static final int ABOVE = 10;

    private LocalPalette() {}

    /** The generator spec with palette defaults filled and the palette it resolved. */
    public record Prepared(JsonObject spec, ConstructionPalette.Choice choice, List<String> notes) {
        public Prepared {
            notes = List.copyOf(notes);
        }
    }

    /** The choice for a generator spec at an anchor, from the biome, local trees and carried stock. */
    public static ConstructionPalette.Choice choose(
            ServerLevel level, CompanionEntity companion, BlockPos anchor, JsonObject spec) {
        String biome = BiomeLookup.idAt(level, anchor);
        Map<String, Integer> local = localFamilies(level, anchor);
        Map<String, Integer> floors = localFloors(level, anchor);
        Map<String, Integer> stock = carriedItems(companion);
        String wood = text(spec, "wood");
        if (wood.equalsIgnoreCase("auto")) {
            wood = "";
        }
        if (wood.isBlank()) {
            wood = baseWood(companion, spec);
        }
        if (wood.isBlank()) {
            wood = agreedWood(companion, spec);
        }
        return ConstructionPalette.choose(
                new ConstructionPalette.Input(
                        biome,
                        local,
                        floors,
                        stock,
                        wood,
                        text(spec, "floor"),
                        text(spec, "roof"),
                        text(spec, "windows")),
                BlueprintResolver.knownState());
    }

    /** Fills a generator spec's omitted wood, floor, windows, fence and gate from the local palette. */
    public static Prepared prepare(JsonObject spec, ServerLevel level, CompanionEntity companion, BlockPos anchor) {
        ConstructionPalette.Choice choice = choose(level, companion, anchor, spec);
        JsonObject copy = spec.deepCopy();
        basePlan(companion, copy).ifPresent(base -> {
            if (text(copy, "roof").isBlank()) copy.addProperty("roof", base.roof());
            if (text(copy, "frame").isBlank()) copy.addProperty("frame", base.trim());
        });
        String type = text(copy, "type").toLowerCase(Locale.ROOT);
        boolean usesWood = type.equals("house") || type.equals("tower") || type.equals("fence");
        List<String> notes = new ArrayList<>();
        if (usesWood) {
            String wood = text(copy, "wood");
            if (wood.isBlank() || wood.equalsIgnoreCase("auto")) {
                copy.addProperty("wood", choice.wood().family());
                notes.add("palette: " + choice.wood().family() + " (" + describe(choice) + ")");
            }
            if (type.equals("house")) {
                if (text(copy, "floor").isBlank()) {
                    copy.addProperty("floor", choice.floor());
                }
                if (text(copy, "windows").isBlank()) {
                    copy.addProperty("windows", choice.windows());
                }
            }
            if (type.equals("fence")) {
                if (text(copy, "block").isBlank()) {
                    copy.addProperty("block", choice.wood().fence());
                }
                if (text(copy, "gate").isBlank()) {
                    copy.addProperty("gate", choice.wood().fenceGate());
                }
            }
        }
        return new Prepared(copy, choice, notes);
    }

    /** A preview note when the blueprint's wood family is absent locally while another family is available. */
    public static List<String> advice(
            ServerLevel level, CompanionEntity companion, BlockPos anchor, List<String> blockIds) {
        return advice(level, companion, anchor, blockIds, "");
    }

    /** The same preview note for a named project, so a scoped wood agreement can suggest its family. */
    public static List<String> advice(
            ServerLevel level, CompanionEntity companion, BlockPos anchor, List<String> blockIds, String projectName) {
        String biome = BiomeLookup.idAt(level, anchor);
        Map<String, Integer> local = localFamilies(level, anchor);
        Map<String, Integer> stock = carriedItems(companion);
        List<String> sources = new ArrayList<>();
        for (String id : blockIds) {
            String family = familyOf(id);
            if (!family.isBlank() && !sources.contains(family)) {
                sources.add(family);
            }
        }
        if (sources.isEmpty()) {
            return List.of();
        }
        boolean allSupported = true;
        for (String family : sources) {
            if (local.containsKey(family) || stockFamily(stock, family)) {
                continue;
            }
            allSupported = false;
        }
        if (allSupported) {
            return List.of();
        }
        String agreed = agreedWood(companion, specForAdvice(projectName));
        ConstructionPalette.Choice suggested = ConstructionPalette.choose(
                new ConstructionPalette.Input(biome, local, Map.of(), stock, agreed, null, null, null),
                BlueprintResolver.knownState());
        String suggestedFamily = suggested.wood().family();
        if (sources.contains(suggestedFamily)) {
            return List.of();
        }
        return List.of("palette: " + suggestedFamily + " (" + describe(suggested) + ") is available here; planned "
                + String.join("/", sources) + " may be missing locally");
    }

    private static JsonObject specForAdvice(String projectName) {
        JsonObject spec = new JsonObject();
        spec.addProperty("name", projectName == null ? "" : projectName);
        return spec;
    }

    private static String baseWood(CompanionEntity companion, JsonObject spec) {
        return basePlan(companion, spec).map(BasePlan::wood).orElse("");
    }

    private static java.util.Optional<BasePlan> basePlan(CompanionEntity companion, JsonObject spec) {
        if (companion == null || companion.ownerUuid() == null || companion.level() == null)
            return java.util.Optional.empty();
        var server = companion.level().getServer();
        if (server == null) return java.util.Optional.empty();
        var runtime =
                dev.friendai.server.runtime.ServerRuntimeRegistry.find(server).orElse(null);
        if (runtime == null) return java.util.Optional.empty();
        var book = runtime.placeService().book(companion);
        String dimension = companion.level().dimension().identifier().toString();
        String project = text(spec, "name");
        if (project.isBlank()) project = text(spec, "type");
        var direct = book.base(project, dimension);
        if (direct.isPresent()) return direct;
        String key = project.toLowerCase(Locale.ROOT);
        var inDimension = book.bases().stream()
                .filter(b -> b.dimension().equals(dimension))
                .toList();
        var matched = inDimension.stream()
                .filter(b -> !key.isBlank()
                        && (key.contains(b.name().toLowerCase(Locale.ROOT))
                                || b.name().toLowerCase(Locale.ROOT).contains(key)))
                .max(java.util.Comparator.comparingInt(b -> b.name().length()));
        if (matched.isPresent()) return matched;
        return inDimension.size() == 1 ? java.util.Optional.of(inDimension.getFirst()) : java.util.Optional.empty();
    }

    /** A standing owner material agreement for this building name, or a scoped exception, when one exists. */
    private static String agreedWood(CompanionEntity companion, JsonObject spec) {
        if (companion == null || companion.ownerUuid() == null || companion.level() == null) return "";
        var server = companion.level().getServer();
        if (server == null) return "";
        var runtime =
                dev.friendai.server.runtime.ServerRuntimeRegistry.find(server).orElse(null);
        if (runtime == null) return "";
        String project = text(spec, "name");
        if (project.isBlank()) project = text(spec, "type");
        return dev.friendai.features.memory.OwnerAgreements.woodFor(
                        runtime.memory().book(companion.ownerUuid()), project)
                .orElse("");
    }

    private static String describe(ConstructionPalette.Choice choice) {
        return switch (choice.source()) {
            case REQUESTED -> "requested";
            case LOCAL -> "local trees" + (choice.biome().isBlank() ? "" : ", biome " + trimmed(choice.biome()));
            case STOCK -> "carried stock" + (choice.biome().isBlank() ? "" : ", biome " + trimmed(choice.biome()));
            case BIOME -> "biome " + trimmed(choice.biome());
            case DEFAULT -> "default";
        };
    }

    private static String trimmed(String biome) {
        int colon = biome.indexOf(':');
        return colon < 0 ? biome : biome.substring(colon + 1);
    }

    private static String text(JsonObject spec, String name) {
        return spec.has(name) && spec.get(name).isJsonPrimitive()
                ? spec.get(name).getAsString()
                : "";
    }

    /** Log species and bamboo blocks within the bounded census box in loaded chunks only. */
    private static Map<String, Integer> localFamilies(ServerLevel level, BlockPos anchor) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int minX = anchor.getX() - RADIUS;
        int maxX = anchor.getX() + RADIUS;
        int minZ = anchor.getZ() - RADIUS;
        int maxZ = anchor.getZ() + RADIUS;
        int minY = Math.max(level.getMinY(), anchor.getY() - BELOW);
        int maxY = Math.min(level.getMaxY(), anchor.getY() + ABOVE);
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (level.getChunkSource().getChunkNow(cx, cz) == null) {
                    continue;
                }
                for (int x = Math.max(minX, cx << 4); x <= Math.min(maxX, (cx << 4) + 15); x++) {
                    for (int z = Math.max(minZ, cz << 4); z <= Math.min(maxZ, (cz << 4) + 15); z++) {
                        for (int y = minY; y <= maxY; y++) {
                            BlockPos pos = new BlockPos(x, y, z);
                            BlockState state = level.getBlockState(pos);
                            if (state.isAir()) {
                                continue;
                            }
                            if (state.is(BlockTags.LOGS)
                                    || state.is(Blocks.BAMBOO_BLOCK)
                                    || state.is(Blocks.BAMBOO_MOSAIC)) {
                                String family = familyOf(BuiltInRegistries.BLOCK
                                        .getKey(state.getBlock())
                                        .toString());
                                if (!family.isBlank()) {
                                    counts.merge(family, 1, Integer::sum);
                                }
                            }
                        }
                    }
                }
            }
        }
        return counts;
    }

    /** Stone, cobblestone and sandstone blocks visible around the anchor, so a foundation need not stay wood. */
    private static Map<String, Integer> localFloors(ServerLevel level, BlockPos anchor) {
        Map<String, Integer> floors = new LinkedHashMap<>();
        int radius = 4;
        for (int x = anchor.getX() - radius; x <= anchor.getX() + radius; x++) {
            for (int z = anchor.getZ() - radius; z <= anchor.getZ() + radius; z++) {
                if (!level.hasChunkAt(new BlockPos(x, anchor.getY(), z))) {
                    continue;
                }
                for (int y = Math.max(level.getMinY(), anchor.getY() - 6); y <= anchor.getY(); y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = level.getBlockState(pos);
                    if (state.is(Blocks.COBBLESTONE) || state.is(Blocks.STONE)) {
                        floors.merge("minecraft:cobblestone", 1, Integer::sum);
                    } else if (state.is(Blocks.SANDSTONE)) {
                        floors.merge("minecraft:sandstone", 1, Integer::sum);
                    }
                }
            }
        }
        return floors;
    }

    private static Map<String, Integer> carriedItems(CompanionEntity companion) {
        Map<String, Integer> items = new LinkedHashMap<>();
        for (Map.Entry<Item, Integer> entry : Materials.carried(companion).entrySet()) {
            items.merge(BuiltInRegistries.ITEM.getKey(entry.getKey()).toString(), entry.getValue(), Integer::sum);
        }
        return items;
    }

    private static boolean stockFamily(Map<String, Integer> stock, String family) {
        for (String stocked : ConstructionPalette.stockedFamilies(stock)) {
            if (stocked.equals(family)) {
                return true;
            }
        }
        return false;
    }

    private static String familyOf(String blockId) {
        String id = blockId == null ? "" : blockId.toLowerCase(Locale.ROOT);
        int bracket = id.indexOf('[');
        if (bracket >= 0) {
            id = id.substring(0, bracket);
        }
        int colon = id.indexOf(':');
        if (colon >= 0) {
            id = id.substring(colon + 1);
        }
        if (id.equals("bamboo_block") || id.equals("bamboo_mosaic")) {
            return "bamboo";
        }
        for (String prefix : List.of("stripped_")) {
            if (id.startsWith(prefix)) {
                id = id.substring(prefix.length());
            }
        }
        for (String suffix :
                List.of("_planks", "_log", "_wood", "_stem", "_stairs", "_slab", "_door", "_fence_gate", "_fence")) {
            if (id.endsWith(suffix)) {
                id = id.substring(0, id.length() - suffix.length());
                break;
            }
        }
        return ConstructionPalette.FAMILIES.contains(id) ? id : "";
    }
}
