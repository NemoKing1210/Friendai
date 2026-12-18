package dev.friendai.client.debug;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugDetail;
import java.util.Locale;

/** Translation-key maps shared by the movement and action debug overlays and the companion menu. */
public final class DebugLabelKeys {
    @FunctionalInterface
    public interface Translator {
        String translate(String key, Object... args);
    }

    private DebugLabelKeys() {}

    public static String stepKey(String tool) {
        return switch (tool == null ? "" : tool) {
            case "mine_blocks" -> "friendai.debug.step.mine_blocks";
            case "mine_block_at" -> "friendai.debug.step.mine_block_at";
            case "place_block" -> "friendai.debug.step.place_block";
            case "use_block" -> "friendai.debug.step.use_block";
            case "use_bucket" -> "friendai.debug.step.use_bucket";
            case "build_structure" -> "friendai.debug.step.build_structure";
            case "build_special" -> "friendai.debug.step.build_special";
            case "craft_item" -> "friendai.debug.step.craft_item";
            case "smelt_items" -> "friendai.debug.step.smelt_items";
            case "cook_food" -> "friendai.debug.step.cook_food";
            case "collect_smelted" -> "friendai.debug.step.collect_smelted";
            case "collect_station" -> "friendai.debug.step.collect_station";
            case "farm" -> "friendai.debug.step.farm";
            case "tend_farm" -> "friendai.debug.step.tend_farm";
            case "use_bonemeal" -> "friendai.debug.step.use_bonemeal";
            case "obtain_item" -> "friendai.debug.step.obtain_item";
            default -> "friendai.debug.step.generic";
        };
    }

    public static String actionKey(String action) {
        return switch (action == null ? "" : action) {
            case "attack" -> "friendai.menu.action.attack";
            case "melee_approach" -> "friendai.menu.action.melee_approach";
            case "keep_range" -> "friendai.menu.action.keep_range";
            case "shield" -> "friendai.menu.action.shield";
            case "dodge" -> "friendai.menu.action.dodge";
            case "seek_cover" -> "friendai.menu.action.seek_cover";
            case "retreat" -> "friendai.menu.action.retreat";
            case "eat" -> "friendai.menu.action.eat";
            case "fire_bow" -> "friendai.menu.action.fire_bow";
            case "throw_potion" -> "friendai.menu.action.throw_potion";
            case "disengage" -> "friendai.menu.action.disengage";
            case "avoid" -> "friendai.menu.action.avoid";
            default -> "friendai.menu.action.none";
        };
    }

    public static String reasonKey(String reason) {
        return switch (reason == null ? "" : reason) {
            case "imminent_danger" -> "friendai.menu.reason.imminent_danger";
            case "block_projectile" -> "friendai.menu.reason.block_projectile";
            case "block_melee" -> "friendai.menu.reason.block_melee";
            case "evade_projectile" -> "friendai.menu.reason.evade_projectile";
            case "evade_melee" -> "friendai.menu.reason.evade_melee";
            case "survive" -> "friendai.menu.reason.survive";
            case "recover" -> "friendai.menu.reason.recover";
            case "defend_self" -> "friendai.menu.reason.defend_self";
            case "defend_owner" -> "friendai.menu.reason.defend_owner";
            case "guard" -> "friendai.menu.reason.guard";
            case "attack" -> "friendai.menu.reason.attack";
            case "position" -> "friendai.menu.reason.position";
            case "out_of_pursuit" -> "friendai.menu.reason.out_of_pursuit";
            case "style_range" -> "friendai.menu.reason.style_range";
            case "avoid_combat" -> "friendai.menu.reason.avoid_combat";
            case "no_weapon" -> "friendai.menu.reason.no_weapon";
            case "no_ammunition" -> "friendai.menu.reason.no_ammunition";
            case "unsafe_lane" -> "friendai.menu.reason.unsafe_lane";
            default -> "friendai.menu.reason.none";
        };
    }

    public static String holdKey(String reason) {
        return switch (reason == null ? "" : reason) {
            case "manual_pause" -> "friendai.menu.hold.manual_pause";
            case "owner_away" -> "friendai.menu.hold.owner_away";
            case "stopped" -> "friendai.menu.hold.stopped";
            case "paused" -> "friendai.menu.hold.paused";
            case "combat" -> "friendai.menu.hold.combat";
            case "self_care" -> "friendai.menu.hold.self_care";
            case "inventory" -> "friendai.menu.hold.inventory";
            default -> "friendai.menu.hold.other";
        };
    }

    public static String navKey(String state) {
        return switch (state == null ? "" : state) {
            case "searching" -> "friendai.debug.navigation.searching";
            case "moving" -> "friendai.debug.navigation.moving";
            case "gathering" -> "friendai.debug.navigation.gathering";
            case "arrived" -> "friendai.debug.navigation.arrived";
            case "unreachable" -> "friendai.debug.navigation.unreachable";
            default -> "friendai.debug.navigation.idle";
        };
    }

    public static String debugActionKey(DebugAction action) {
        return switch (action) {
            case BREAK -> "friendai.debug.action.break";
            case PLACE -> "friendai.debug.action.place";
            case HARVEST -> "friendai.debug.action.harvest";
            case USE -> "friendai.debug.action.use";
            case CRAFT -> "friendai.debug.action.craft";
            case SMELT -> "friendai.debug.action.smelt";
            case COLLECT -> "friendai.debug.action.collect";
        };
    }

    /** The translation key for a lower-case target action token, or null when the token is unknown. */
    public static String debugActionKey(String action) {
        if (action == null) {
            return null;
        }
        return switch (action.toLowerCase(Locale.ROOT)) {
            case "break" -> "friendai.debug.action.break";
            case "place" -> "friendai.debug.action.place";
            case "harvest" -> "friendai.debug.action.harvest";
            case "use" -> "friendai.debug.action.use";
            case "craft" -> "friendai.debug.action.craft";
            case "smelt" -> "friendai.debug.action.smelt";
            case "collect" -> "friendai.debug.action.collect";
            default -> null;
        };
    }

    /** Resolves a task's built-in English target detail into the current language. */
    public static String detailLabel(String detail, Translator tr) {
        DebugDetail resolved = DebugDetail.from(detail);
        if (resolved.translationKey().isBlank()) {
            return detail;
        }
        String argument = resolved.argument();
        if (argument.contains(":")) {
            int separator = argument.indexOf(':');
            String namespace = argument.substring(0, separator);
            String path = argument.substring(separator + 1).replace('/', '.');
            argument = tr.translate("item." + namespace + "." + path);
        } else if (!argument.isBlank()) {
            String block = switch (argument) {
                case "furnace",
                        "crafting table",
                        "stonecutter",
                        "smithing table",
                        "blast furnace",
                        "smoker",
                        "campfire" -> "block.minecraft." + argument.replace(' ', '_');
                default -> null;
            };
            if (block != null) {
                argument = tr.translate(block);
            }
        }
        return resolved.argument().isBlank()
                ? tr.translate(resolved.translationKey())
                : tr.translate(resolved.translationKey(), argument);
    }
}
