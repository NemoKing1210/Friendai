package dev.friendai.agent.autonomy;

import dev.friendai.foundation.item.Tier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The wood, stone, iron, diamond ladder a survival player climbs; each stage is data, not code. */
public final class ProgressionLadder {
    /**
     * What a stage asks for. A tool is met by its tier or better; armor needs {@code armorPieces} pieces of
     * {@code armor} or better.
     *
     * @param tools tool kind ({@code pickaxe}, {@code axe}, {@code sword}) to the minimum tier
     */
    public record Stage(
            String name,
            Map<String, Tier> tools,
            Tier armor,
            int armorPieces,
            boolean shield,
            boolean bucket,
            boolean craftingTable,
            boolean furnace,
            Map<StockKind, Integer> stock) {}

    public static final List<Stage> STAGES = List.of(
            new Stage(
                    "WOOD",
                    tools("pickaxe", Tier.WOOD),
                    Tier.NONE,
                    0,
                    false,
                    false,
                    true,
                    false,
                    stock(StockKind.LOGS, 16)),
            new Stage(
                    "STONE",
                    tools("pickaxe", Tier.STONE, "axe", Tier.STONE, "sword", Tier.STONE),
                    Tier.NONE,
                    0,
                    false,
                    false,
                    true,
                    true,
                    stock(StockKind.COBBLE, 32, StockKind.COAL, 16, StockKind.TORCHES, 32)),
            new Stage(
                    "IRON",
                    tools("pickaxe", Tier.IRON, "sword", Tier.IRON),
                    Tier.IRON,
                    2,
                    true,
                    true,
                    true,
                    true,
                    stock(StockKind.IRON_INGOT, 16)),
            new Stage(
                    "DIAMOND",
                    tools("pickaxe", Tier.DIAMOND, "sword", Tier.DIAMOND),
                    Tier.IRON,
                    2,
                    true,
                    true,
                    true,
                    true,
                    stock(StockKind.DIAMOND, 5)));

    private ProgressionLadder() {}

    /**
     * The current ladder view. The stage is chosen by gear alone; stock is a replenishable reserve, not evidence of
     * regression, so an iron-equipped companion missing logs stays at IRON and its missing logs are reported as stock
     * for that stage rather than as a fall back to the WOOD stage.
     */
    public static LadderView evaluate(AutonomyFacts f) {
        return check(current(f), f);
    }

    /**
     * The stage the companion is working on: the first stage whose gear is not yet in place, or the last stage once
     * every gear requirement is met. Stock never changes this choice.
     */
    public static Stage current(AutonomyFacts f) {
        for (Stage stage : STAGES) {
            if (!gearMet(stage, f)) return stage;
        }
        return STAGES.getLast();
    }

    /**
     * The highest stage whose gear the companion has actually reached: its tools, armor, shield, bucket and stations,
     * independent of how much stock happens to be in the bag. An advanced companion missing logs keeps its level.
     */
    public static Stage attained(AutonomyFacts f) {
        Stage highest = STAGES.getFirst();
        for (Stage stage : STAGES) {
            if (gearMet(stage, f)) highest = stage;
        }
        return highest;
    }

    /** Whether the stage's gear, not its stock, is in place. */
    public static boolean gearMet(Stage stage, AutonomyFacts f) {
        for (var tool : stage.tools().entrySet()) {
            if (have(f, tool.getKey()).ordinal() < tool.getValue().ordinal()) return false;
        }
        if (stage.armorPieces() > 0
                && (f.armor().ordinal() < stage.armor().ordinal() || f.armorPieces() < stage.armorPieces())) {
            return false;
        }
        if (stage.shield() && !f.shield()) return false;
        if (stage.bucket() && !f.bucket()) return false;
        if (stage.craftingTable() && !f.craftingTable()) return false;
        if (stage.furnace() && !f.furnace()) return false;
        return true;
    }

    /**
     * The stock an advanced companion may top up given its current work: only what the mission or an allowed safety
     * target needs, never an incidental regression to an earlier stage's fixed stock list.
     *
     * @param missionStock the reserves the current mission or allowed safety target actually needs, as kind to count
     */
    public static Map<StockKind, Integer> actionableStock(AutonomyFacts f, Map<StockKind, Integer> missionStock) {
        Stage attained = attained(f);
        Map<StockKind, Integer> needed = new LinkedHashMap<>();
        if (missionStock != null) {
            missionStock.forEach((kind, want) -> {
                int have = f.count(kind);
                if (want > have) needed.merge(kind, want - have, Integer::sum);
            });
        }
        // A reached stage may still keep its own safety reserve topped up, but never re-lists an earlier stage's stock.
        attained.stock().forEach((kind, target) -> {
            int have = f.count(kind);
            if (have < target) needed.merge(kind, target - have, Integer::sum);
        });
        return java.util.Collections.unmodifiableMap(needed);
    }

    /**
     * What the current stage still lacks in the bag, as kind to missing count; empty when the stage is stocked. The
     * stage is the gear-attained one, so an advanced companion missing logs does not report an earlier stage's stock.
     */
    public static Map<StockKind, Integer> missingStock(AutonomyFacts f) {
        return missingStock(current(f), f);
    }

    /** Item ids an {@code obtain_item} plan can ask for to fill the current stage's gear gaps. */
    public static List<String> missingGearItemIds(AutonomyFacts f) {
        return missingGearItems(current(f), f);
    }

    private static List<String> missingGearItems(Stage stage, AutonomyFacts f) {
        List<String> items = new ArrayList<>();
        stage.tools().forEach((kind, tier) -> {
            if (have(f, kind).ordinal() < tier.ordinal()) {
                items.add("minecraft:" + material(tier).toLowerCase(java.util.Locale.ROOT) + "_" + kind);
            }
        });
        if (stage.armorPieces() > 0) {
            int havePieces = f.armor().ordinal() >= stage.armor().ordinal() ? f.armorPieces() : 0;
            if (havePieces < stage.armorPieces()) {
                String material = material(stage.armor()).toLowerCase(java.util.Locale.ROOT);
                items.add("minecraft:" + material + "_chestplate");
                if (havePieces == 0) {
                    items.add("minecraft:" + material + "_leggings");
                }
            }
        }
        if (stage.shield() && !f.shield()) {
            items.add("minecraft:shield");
        }
        if (stage.bucket() && !f.bucket()) {
            items.add("minecraft:bucket");
        }
        if (stage.craftingTable() && !f.craftingTable()) {
            items.add("minecraft:crafting_table");
        }
        if (stage.furnace() && !f.furnace()) {
            items.add("minecraft:furnace");
        }
        return items;
    }

    private static Map<StockKind, Integer> missingStock(Stage stage, AutonomyFacts f) {
        Map<StockKind, Integer> missing = new LinkedHashMap<>();
        stage.stock().forEach((kind, target) -> {
            int have = f.count(kind);
            if (have < target) {
                missing.put(kind, target - have);
            }
        });
        return java.util.Collections.unmodifiableMap(missing);
    }

    private static LadderView check(Stage stage, AutonomyFacts f) {
        List<String> gear = new ArrayList<>();
        stage.tools().forEach((kind, tier) -> {
            if (have(f, kind).ordinal() < tier.ordinal()) {
                gear.add(material(tier) + " " + kind);
            }
        });
        if (stage.armorPieces() > 0
                && (f.armor().ordinal() < stage.armor().ordinal() || f.armorPieces() < stage.armorPieces())) {
            int pieces = f.armor().ordinal() >= stage.armor().ordinal() ? f.armorPieces() : 0;
            gear.add(material(stage.armor()) + " armor " + pieces + "/" + stage.armorPieces() + " pieces");
        }
        if (stage.shield() && !f.shield()) {
            gear.add("shield");
        }
        if (stage.bucket() && !f.bucket()) {
            gear.add("bucket");
        }
        if (stage.craftingTable() && !f.craftingTable()) {
            gear.add("crafting table");
        }
        if (stage.furnace() && !f.furnace()) {
            gear.add("furnace");
        }
        List<String> stock = new ArrayList<>();
        missingStock(stage, f)
                .forEach((kind, unused) -> stock.add(
                        kind.words() + " " + f.count(kind) + "/" + stage.stock().get(kind)));
        return new LadderView(stage.name(), gear, stock);
    }

    private static Tier have(AutonomyFacts f, String kind) {
        return switch (kind) {
            case "pickaxe" -> f.pickaxe();
            case "axe" -> f.axe();
            case "sword" -> f.sword();
            default -> Tier.NONE;
        };
    }

    private static String material(Tier tier) {
        return switch (tier) {
            case WOOD -> "wooden";
            case STONE -> "stone";
            case IRON -> "iron";
            case DIAMOND -> "diamond";
            case NETHERITE -> "netherite";
            case NONE -> "any";
        };
    }

    private static Map<String, Tier> tools(Object... pairs) {
        Map<String, Tier> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (Tier) pairs[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(map);
    }

    private static Map<StockKind, Integer> stock(Object... pairs) {
        Map<StockKind, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((StockKind) pairs[i], (Integer) pairs[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(map);
    }
}
