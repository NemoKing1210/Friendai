package dev.friendai.agent.tools;

import dev.friendai.agent.llm.model.ToolSpec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Which group each tool belongs to and what to tell the model about when to use it. Pure data: a tool the
 * catalog does not know is treated as always visible, so a missing entry can never hide a tool by accident.
 */
public final class ToolCatalog {
    private final Map<String, ToolMeta> byName = new LinkedHashMap<>();

    public ToolCatalog(List<ToolMeta> metas) {
        for (ToolMeta meta : metas) {
            byName.put(meta.name(), meta);
        }
    }

    public Optional<ToolMeta> meta(String tool) {
        return Optional.ofNullable(byName.get(tool));
    }

    public List<ToolMeta> all() {
        return List.copyOf(byName.values());
    }

    /** Returns a catalog with contribution metadata replacing defaults for matching names. */
    public ToolCatalog withOverrides(List<ToolMeta> overrides) {
        Map<String, ToolMeta> merged = new LinkedHashMap<>(byName);
        for (ToolMeta meta : overrides) {
            merged.put(meta.name(), meta);
        }
        return new ToolCatalog(new ArrayList<>(merged.values()));
    }

    public boolean visible(String tool, Set<ToolGroup> groups) {
        ToolMeta meta = byName.get(tool);
        return meta == null || meta.core() || groups.contains(meta.group());
    }

    /** Hides the only spending tool on a chat turn while leaving remembered market facts queryable. */
    public boolean visible(String tool, Set<ToolGroup> groups, boolean readOnlyTrading) {
        return !(readOnlyTrading && tool.equals("trade_item")) && visible(tool, groups);
    }

    /** Names of the cataloged tools shown when exactly these groups are unlocked, core tools included. */
    public Set<String> namesFor(Set<ToolGroup> groups) {
        Set<String> names = new LinkedHashSet<>();
        for (ToolMeta meta : byName.values()) {
            if (meta.core() || groups.contains(meta.group())) {
                names.add(meta.name());
            }
        }
        return names;
    }

    /** The specs a turn with these groups may send, in their original order. */
    public List<ToolSpec> filter(List<ToolSpec> specs, Set<ToolGroup> groups) {
        return filter(specs, groups, false);
    }

    public List<ToolSpec> filter(List<ToolSpec> specs, Set<ToolGroup> groups, boolean readOnlyTrading) {
        List<ToolSpec> kept = new ArrayList<>();
        for (ToolSpec spec : specs) {
            if (visible(spec.name(), groups, readOnlyTrading)) {
                kept.add(spec);
            }
        }
        return kept;
    }

    /** One {@code name: whenToUse} line per visible tool that has guidance. */
    public List<String> hints(Set<ToolGroup> groups) {
        return hints(groups, false);
    }

    public List<String> hints(Set<ToolGroup> groups, boolean readOnlyTrading) {
        List<String> lines = new ArrayList<>();
        for (ToolMeta meta : byName.values()) {
            if (!meta.whenToUse().isBlank() && visible(meta.name(), groups, readOnlyTrading)) {
                lines.add(meta.whenToUse());
            }
        }
        return lines;
    }

    public static ToolGroup[] allGroups() {
        return ToolGroup.values();
    }

    /**
     * The groups a turn may use when it must look but must not act: a plan presented for approval, where any queued
     * work, goal change or world change would break the owner's "show me first".
     */
    public static Set<ToolGroup> readOnlyGroups() {
        return EnumSet.of(ToolGroup.INFO, ToolGroup.MEMORY, ToolGroup.INVENTORY, ToolGroup.BODY);
    }

    /**
     * The bounded catalogue every player message starts with now that routing does not read the words: look, move,
     * remember, handle items, keep the crew and control the queue and goal. Every other group stays one
     * {@code request_tools} call away, and the model itself chooses whether to answer, clarify, call a tool, unlock
     * a family or ask the planner for a plan.
     */
    public static Set<ToolGroup> playerGroups() {
        Set<ToolGroup> groups = fallbackGroups();
        groups.add(ToolGroup.QUEUE);
        return groups;
    }

    /** The groups a player message starts with before any family is unlocked or requested. */
    public static Set<ToolGroup> fallbackGroups() {
        return EnumSet.of(ToolGroup.INFO, ToolGroup.MOVEMENT, ToolGroup.MEMORY, ToolGroup.INVENTORY, ToolGroup.TEAM);
    }

    /**
     * The floor plus the families a clear order names, for the first request of an action turn. The shortlist never
     * grows the request beyond the plain floor's tool count or estimated size, so an optional unlock can never inflate
     * the payload above what a plain action turn already sends.
     *
     * <p>To make room it trades the families a work order does not need yet — the crew controls and the memory viewer —
     * for the families the order names; those words name {@code TEAM} or {@code MEMORY} themselves when they are meant.
     * If a named family still does not fit, it stays one {@code request_tools} call away.
     *
     * @param named the extra families the order names, in the order the vocabulary found them
     */
    public Set<ToolGroup> shortlisted(Collection<ToolGroup> named) {
        Set<ToolGroup> groups = playerGroups();
        if (named == null || named.isEmpty()) return groups;
        // Ceilings are the whole floor's own size, measured before any trade.
        int toolCeiling = toolsIn(groups);
        int weightCeiling = weightOf(groups);
        // A clear work order does not need the crew controls in its first request; the order's own words bring them
        // back. MEMORY is never traded: the log and diagnosis tools live there and a failure turn may need them.
        Set<ToolGroup> tradeable = EnumSet.of(ToolGroup.TEAM);
        for (ToolGroup group : tradeable) {
            if (!named.contains(group)) groups.remove(group);
        }
        int tools = toolsIn(groups);
        int weight = weightOf(groups);
        for (ToolGroup group : named) {
            if (group == null || groups.contains(group) || group == ToolGroup.CORE) continue;
            int addedTools = familyTools(group);
            int addedWeight = familyWeight(group);
            if (tools + addedTools > toolCeiling || weight + addedWeight > weightCeiling) continue;
            if (groups.add(group)) {
                tools += addedTools;
                weight += addedWeight;
            }
        }
        return groups;
    }

    /**
     * A stable proxy for one family's model-facing size: its tools' names, guidance and requirements. The real schemas
     * live in the registry, so this is a comparison weight, not a byte count.
     */
    private int familyWeight(ToolGroup group) {
        int total = 0;
        for (ToolMeta meta : byName.values()) {
            if (!meta.core() && meta.group() == group) total += weight(meta);
        }
        return total;
    }

    /** The same weight for a whole group set, core tools included. */
    private int weightOf(Set<ToolGroup> groups) {
        int total = 0;
        for (ToolMeta meta : byName.values()) {
            if (meta.core() || groups.contains(meta.group())) total += weight(meta);
        }
        return total;
    }

    private static int weight(ToolMeta meta) {
        int total = meta.name().length() + meta.whenToUse().length();
        for (String required : meta.requires()) total += required.length();
        return total + 24;
    }

    /** How many cataloged tools one set of groups sends, core tools included. */
    private int toolsIn(Set<ToolGroup> groups) {
        int total = 0;
        for (ToolMeta meta : byName.values()) {
            if (meta.core() || groups.contains(meta.group())) total++;
        }
        return total;
    }

    /** How many non-core tools one family contributes; the ceiling math must not count the core set twice. */
    private int familyTools(ToolGroup group) {
        int total = 0;
        for (ToolMeta meta : byName.values()) {
            if (!meta.core() && meta.group() == group) total++;
        }
        return total;
    }

    /**
     * The groups an event turn starts with: read the world, keep the records, stay in control of where the companion
     * stands, and change the queue, because news is often a plan that needs repairing. The brain widens this from the
     * event's own task through {@link #recoveryGroups()} and from any tool the event text names, so a message that
     * only reports news does not carry the action catalogue.
     */
    public static Set<ToolGroup> eventGroups() {
        return EnumSet.of(ToolGroup.INFO, ToolGroup.MEMORY, ToolGroup.MOVEMENT, ToolGroup.QUEUE);
    }

    /** Shared prerequisites for a repair: travel, inspect, clear space, obtain missing materials and change the queue. */
    public static Set<ToolGroup> recoveryGroups() {
        return EnumSet.of(
                ToolGroup.MOVEMENT,
                ToolGroup.PLACE,
                ToolGroup.INFO,
                ToolGroup.INVENTORY,
                ToolGroup.GATHERING,
                ToolGroup.BUILDING,
                ToolGroup.STORAGE,
                ToolGroup.CRAFTING,
                ToolGroup.OBTAIN,
                ToolGroup.RESOURCE,
                ToolGroup.QUEUE);
    }

    /**
     * The narrower schema floor for a recovery turn: queue repair, read, inventory and movement plus the
     * common repair families. Place-book editing and resource surveys stay one {@code request_tools} call away,
     * while {@link #recoveryGroups()} still gives the repair planner its full prerequisite scope.
     */
    public static Set<ToolGroup> recoveryTurnGroups() {
        return EnumSet.of(
                ToolGroup.MOVEMENT,
                ToolGroup.INFO,
                ToolGroup.INVENTORY,
                ToolGroup.GATHERING,
                ToolGroup.BUILDING,
                ToolGroup.CRAFTING,
                ToolGroup.OBTAIN,
                ToolGroup.QUEUE,
                ToolGroup.MEMORY);
    }

    public static ToolCatalog defaults() {
        List<ToolMeta> metas = new ArrayList<>();
        // Looking, remembering where things are, and the two controls every turn may need: asking for another
        // family, and stopping. Everything that changes the queue or the goal is QUEUE, so a greeting or a world
        // notice does not carry the plan vocabulary.
        core(
                metas,
                ToolGroup.CORE,
                "stop",
                "queue_show",
                "plan_help",
                "look_around",
                "get_inventory",
                "request_tools",
                "request_plan",
                "find_place");
        group(
                metas,
                ToolGroup.QUEUE,
                Cost.LOW,
                "queue_add",
                "queue_edit",
                "plan_patch",
                "set_goal",
                "update_goal",
                "finish_goal");
        // A plan about to be queued is validated by queue_add itself, so the dry run is not advertised on an
        // ordinary action turn; request_tools unlocks it for an explicit validation request.
        group(metas, ToolGroup.PLANNING, Cost.LOW, "plan_validate");
        hint(
                metas,
                "plan_validate",
                "- Use plan_validate for validation-only requests or inspection of complex conditional/repeated plans; queue_add validates plans that are about to be queued.");
        group(
                metas,
                ToolGroup.MEMORY,
                Cost.LOW,
                "remember",
                "recall",
                "forget",
                "use_skill",
                "list_skills",
                "skill_help",
                "manage_skill",
                "read_log",
                "logs_search",
                "recent_chat",
                "memory_overview",
                "compress_memory",
                "reset_manner",
                "set_companion_chatter");
        group(
                metas,
                ToolGroup.MOVEMENT,
                Cost.MEDIUM,
                "follow_player",
                "stay",
                "go_to",
                "travel_through_portal",
                "ride_to",
                "jump",
                "set_pace",
                "set_follow_mode",
                "step",
                "back_away",
                "approach",
                "circle",
                "read_navigation_item");
        hint(
                metas,
                "follow_player",
                "- Use follow_player when the owner asks you to come along and keep up; use go_to for one named destination.");
        hint(
                metas,
                "stay",
                "- Use stay to wait where you are; it ends early when queued work is ready, and it is not a way to refuse following.");
        hint(
                metas,
                "go_to",
                "- Use go_to for one destination the owner named; it may dig and bridge, stays in your dimension, and reports a failure when no route exists.");
        hint(
                metas,
                "travel_through_portal",
                "- Use travel_through_portal to go to the nether, the end or back to the overworld. It walks into a lit"
                        + " portal within 16 blocks or a remembered one, builds and lights a nether portal from 10 obsidian"
                        + " and flint and steel when none is near (never for the End), and records the portal before leaving.");
        hint(
                metas,
                "ride_to",
                "- Use ride_to to row a real boat (from carried stock or an empty boat nearby) or ride a minecart to the destination and dismount safely; it launches from the bank, docks and retrieves your own boat, and refuses an occupied seat or a landlocked goal. Use role=passenger to take a free seat in the boat the owner is rowing.");
        hint(
                metas,
                "read_navigation_item",
                "- Use read_navigation_item when the owner asks about the compass or clock, or which way home is, instead of guessing.");
        hint(metas, "jump", "- Use jump for a single hop; put several jump steps in one plan for repeats.");
        group(
                metas,
                ToolGroup.GATHERING,
                Cost.HIGH,
                "fell_tree",
                "fell_trees",
                "mine_blocks",
                "mine_block_at",
                "excavate",
                "pickup_items");
        group(metas, ToolGroup.INVENTORY, Cost.LOW, "give_items", "drop_items", "show_inventory", "equip_item");
        hint(
                metas,
                "give_items",
                "- Give items only to the authenticated owner. For an order set, use one exact item per step"
                        + " with count=<owner share>, retain=<companion share>, and strict=true. When you finish"
                        + " a job that was for the owner, give them the items it produced: their request is the"
                        + " permission, so never ask whether to hand them over. A hand-over is not storage: use"
                        + " store_items for a container and drop_items to drop at your feet.");
        group(
                metas,
                ToolGroup.BUILDING,
                Cost.MEDIUM,
                "place_block",
                "use_block",
                "light_area",
                "clear_area",
                "prepare_foundation",
                "fill_blocks",
                "build_cobblestone_generator");
        group(
                metas,
                ToolGroup.STORAGE,
                Cost.MEDIUM,
                "store_items",
                "take_items",
                "check_container",
                "check_containers",
                "sweep_structure_containers",
                "loot_containers",
                "deposit_items",
                "transfer_items");
        hint(
                metas,
                "check_containers",
                "- When an item may be in the chests here but you have not looked in them for a while, use"
                        + " check_containers before deciding to craft, mine or hunt it.");
        metas.add(new ToolMeta("move_items", ToolGroup.STORAGE, false, "", List.of(), Cost.MEDIUM));
        metas.add(new ToolMeta(
                "bring_like_held",
                ToolGroup.INVENTORY,
                false,
                "- Use bring_like_held when the owner says to bring more of the item in their hand. It samples the live main hand and never brings more than that stack; a shortfall requires confirmed:true after the owner agrees to craft or obtain it.",
                List.of(),
                Cost.MEDIUM));
        metas.add(new ToolMeta(
                "request_owner_item",
                ToolGroup.INVENTORY,
                false,
                "- Use request_owner_item when a task needs an item the owner can hand over; it waits for the owner's real drop or inventory transfer and clears on timeout or stop.",
                List.of(),
                Cost.LOW));
        metas.add(new ToolMeta(
                "sort_chests",
                ToolGroup.STORAGE,
                false,
                "- Use sort_chests when the owner asks to tidy nearby chests by kind; it only touches accessible ordinary containers within the radius and never opens protected or locked ones.",
                List.of(),
                Cost.HIGH));
        metas.add(new ToolMeta("find_stored_item", ToolGroup.STORAGE, false, "", List.of(), Cost.LOW));
        group(metas, ToolGroup.CRAFTING, Cost.MEDIUM, "craft_item", "get_recipe");
        group(metas, ToolGroup.COOKING, Cost.MEDIUM, "smelt_items", "cook_food", "collect_smelted");
        group(metas, ToolGroup.ENCHANT, Cost.MEDIUM, "enchant_item", "anvil_item", "grindstone_item");
        group(
                metas,
                ToolGroup.COMBAT,
                Cost.MEDIUM,
                "attack",
                "attack_player",
                "defend_village",
                "trigger_raid",
                "get_combat_settings",
                "set_combat_settings");
        group(
                metas,
                ToolGroup.SURVIVAL,
                Cost.MEDIUM,
                "eat",
                "get_food",
                "allow_food",
                "forbid_food",
                "reset_food_rule",
                "get_food_rules",
                "sleep");
        group(
                metas,
                ToolGroup.SURVIVAL,
                Cost.LOW,
                "owner_deaths",
                "forget_death_place",
                "read_terrain",
                "remember_sighting",
                "terrain_sightings");
        group(metas, ToolGroup.SURVIVAL, Cost.MEDIUM, "guide_to_death_place", "find_cave_exit", "guide_to_sighting");
        group(metas, ToolGroup.FARMING, Cost.HIGH, "farm", "establish_farm", "plan_farm", "tend_farm", "use_bonemeal");
        group(
                metas,
                ToolGroup.ANIMALS,
                Cost.MEDIUM,
                "breed_animals",
                "shear",
                "milk",
                "tame_animal",
                "ride_mount",
                "lead_animals",
                "harvest_honey",
                "fish");
        group(metas, ToolGroup.OBTAIN, Cost.HIGH, "obtain_item", "obtain_items", "plan_obtain");
        group(
                metas,
                ToolGroup.TRADING,
                Cost.HIGH,
                "find_traders",
                "inspect_trader",
                "refresh_trades",
                "wait_for_restock",
                "known_trades",
                "plan_trade",
                "trade_item",
                "level_trader",
                "barter");
        group(
                metas,
                ToolGroup.RESOURCE,
                Cost.HIGH,
                "search_resource",
                "known_resources",
                "explore_ocean_monument",
                "explore_end_city");
        group(
                metas,
                ToolGroup.BLUEPRINT,
                Cost.HIGH,
                "blueprint_help",
                "preview_structure",
                "build_structure",
                "plan_base",
                "preview_base",
                "inspect_base",
                "build_base",
                "preview_renovation",
                "renovate_base",
                "manage_base",
                "save_blueprint",
                "list_blueprints");
        group(metas, ToolGroup.STRUCTURE, Cost.HIGH, "build_special", "plan_special");
        group(
                metas,
                ToolGroup.INFO,
                Cost.LOW,
                "find_trees",
                "find_blocks",
                "find_placed",
                "player_view",
                "describe_block",
                "survey_area",
                "survey_underground",
                "find_target",
                "find_structure",
                "search_structure",
                "search_hint");
        group(metas, ToolGroup.PLACE, Cost.LOW, "remember_place", "go_to_place", "rename_place", "forget_place");
        group(
                metas,
                ToolGroup.TRUST,
                Cost.LOW,
                "trust_player",
                "untrust_player",
                "request_help",
                "accept_help",
                "decline_help",
                "offer_handoff",
                "accept_handoff",
                "replan_plan");
        group(metas, ToolGroup.CONTROL, Cost.LOW, "set_name", "create_item", "fly_to", "execute_command");
        group(metas, ToolGroup.TEAM, Cost.LOW, "set_leader", "tell_teammate", "assign_task", "team_status");
        group(metas, ToolGroup.TEAM, Cost.MEDIUM, "share_items", "request_team_item");
        group(
                metas,
                ToolGroup.BODY,
                Cost.LOW,
                "look_at",
                "point_at",
                "turn",
                "sneak",
                "emote",
                "sit",
                "stand",
                "wait",
                "swap_hands",
                "set_idle_behavior",
                "set_follow_distance");
        group(
                metas,
                ToolGroup.INTERACTION,
                Cost.MEDIUM,
                "interact_entity",
                "mount",
                "dismount",
                "throw_item",
                "use_bucket",
                "enter_room",
                "replant_sapling",
                "feed_composter",
                "collect_eggs",
                "strip_log",
                "brush_block",
                "empty_decorated_pot",
                "fill_bottle",
                "handle_spawner",
                "place_end_crystal",
                "charge_respawn_anchor",
                "cure_villager",
                "use_cauldron",
                "redstone_mechanism",
                "activate_end_portal",
                "open_vault",
                "configure_beacon");
        hint(
                metas,
                "fell_tree",
                "- To chop a tree, call find_trees when the kind or the exact tree is unclear, then fell_tree. It climbs the trunk once and cuts the whole tree from the crown down, so no upper trunk with leaves is left standing and the logs fall to the foot; a limit from an older plan is ignored. Pass collect:false only when speed matters more than the drops.\n"
                        + "- A named block id may also match a log building; pass structures:false to refuse one. A tag or no type never touches a building.\n"
                        + "- Chopping, mining and a tree search start around you: near is not needed when nobody is named. near \"me\" is only the player's own position. When the player points at a tree or a block, pass the coordinates they mean, not a moved search origin.");
        hint(
                metas,
                "fell_trees",
                "- Use fell_trees to clear several trees inside a named box or radius in one queued job; protected blocks and out-of-area trees stay intact.");
        hint(metas, "fill_blocks", "- Use fill_blocks to lay a floor, wall or shell in one job from carried blocks.");
        hint(
                metas,
                "transfer_items",
                "- Use transfer_items to move tags or several item kinds between two containers with an optional keep floor or preview.");
        hint(
                metas,
                "mine_blocks",
                "- Use mine_blocks for a kind of block (ore, stone, a named log type); use fell_tree when the player asks for a tree.\n"
                        + "- When the player names no number (\"pick the flowers\", \"clear this sand away\", \"take the bushes\"), they mean all of them here: call mine_blocks with all_nearby:true and count 64, never count 1.\n"
                        + "- After placing blocks, mine_blocks with placed:true takes back only those blocks; it never touches an unplaced neighbour.\n"
                        + "- radius widens or narrows this call. exclude skips ids or tags. until_item/until_count stop once that many items were actually taken, e.g. until_item \"minecraft:raw_iron\" with until_count 16. require_tool:true refuses a block that needs a tool the companion does not carry.");
        hint(
                metas,
                "mine_block_at",
                "- Use mine_block_at when the owner points at one block: it mines that block and continues into its connected vein, then says how many it mined and what it took. Use mine_blocks to collect a number of blocks of a kind found around you; use fell_tree for a whole tree.\n"
                        + "- vein:false mines only the pointed block; vein_limit caps the vein. collect:false skips the drop sweep when speed matters.");
        hint(
                metas,
                "known_resources",
                "- Use known_resources to list what you already remember about a material and where it was seen:"
                        + " read-only, no travel. Use find_blocks for the nearest visible or remembered blocks and"
                        + " search_resource to go looking when nothing is known.");
        hint(
                metas,
                "find_blocks",
                "- Use find_blocks for a read-only question about what is already visible or remembered: it lists the"
                        + " nearest blocks of a kind with the freshness of the evidence and whether a stance can start"
                        + " them, and it never travels. Use search_resource when the material is not in sight and a"
                        + " trip is needed; use mine_blocks, excavate or obtain_item to take it.");
        hint(
                metas,
                "search_resource",
                "- Use search_resource when the material is not visible or remembered nearby: it runs a bounded trip"
                        + " that explores, inspects and returns, then reports what it found and where. Use find_blocks"
                        + " for the question alone and known_resources for remembered sites. Taking the material is a"
                        + " separate mine_blocks, excavate or obtain_item call.");
        hint(
                metas,
                "explore_end_city",
                "- Use explore_end_city after find_structure found an End city or ship: it uses an End gateway when present, reaches the verified structure, collects the named item from real containers and returns to safe outer-island ground.");
        hint(
                metas,
                "explore_ocean_monument",
                "- Use explore_ocean_monument after find_structure found an ocean monument: it reaches the remembered place, dives with water breathing, brings back the named item from its containers and returns to a safe exit, retreating when air or health runs out.");
        hint(
                metas,
                "excavate",
                "- Use excavate for a shape: box (two corners in box), tunnel (run direction/length), stair (descends one block per step, always at least three blocks high), shaft (down/up) or strip (branches). One call covers the region; count stops early, until_item/until_count stop on taken items.\n"
                        + "- Protected places, containers and lava are never broken by default; containers:true is the only opt-in. Use clear_area to clear a plot for building, not to mine its solids.");
        hint(
                metas,
                "pickup_items",
                "- To pick up what fell around a block you placed, pass placed:true; the round is centred on that block, not on you.");
        hint(
                metas,
                "store_items",
                "- When the player says to store it again in the container you placed, pass placed:true; it uses the nearest container from your placement record.");
        hint(
                metas,
                "find_placed",
                "- Use find_placed when the player asks what you just placed or tells you to take those blocks back. "
                        + "mine_blocks, pickup_items and store_items take placed:true to act on your own placements.");
        hint(
                metas,
                "find_target",
                "- Use find_target when the player asks to find something that is not a material: a village or other structure, a biome, a villager or animal, or a place you know.\n"
                        + "- A structure is found by seeing its marker blocks, never by assuming where one is; the result names the budget spent and why it stopped.");
        hint(
                metas,
                "plan_patch",
                "- Use plan_patch only on an unstarted structured plan: name its route/index/remove and flat replacement steps, with the fingerprint from queue_show. A started plan is refused.");
        hint(
                metas,
                "replan_plan",
                "- Use replan_plan only for a stalled queued plan whose remaining cause the plan cannot obtain; it keeps completed work and patches the pending step.");
        hint(
                metas,
                "offer_handoff",
                "- Use offer_handoff only when the owner asks to give an exact item quantity to another owner at a named meeting point. Both owners must accept.");
        hint(
                metas,
                "accept_handoff",
                "- Use accept_handoff only when both companions are at the meeting point and both owners accepted. The giving companion places the exact quantity on the ground and the other picks it up; report a receipt only after the pickup.");
        hint(
                metas,
                "request_help",
                "- Use request_help only when the owner asks another owner's companion for one bounded piece of help. A request expires and acceptance authorizes only that help.");
        hint(
                metas,
                "accept_help",
                "- Use accept_help when the owner accepts the named request. It authorizes only the help that request names.");
        hint(
                metas,
                "decline_help",
                "- Use decline_help when the owner declines a request. No work or transfer happens.");
        hint(
                metas,
                "find_structure",
                "- Use find_structure when the player asks for a village, fortress, stronghold, bastion, ancient city or trial chamber. A structure is found by seeing its marker blocks, never by assuming where one is.");
        hint(
                metas,
                "search_structure",
                "- Use search_structure when the player asks for a village, fortress, stronghold, bastion, ancient city or trial chamber. A structure is found by seeing its marker blocks, never by assuming where one is.");
        hint(
                metas,
                "search_hint",
                "- Use search_hint only after look_around or survey_area gave you evidence: a direction, landmark, biome or rough area with one line of reason. It steers the next search; it never issues a waypoint, and a bad hint costs one leg.");
        hint(
                metas,
                "owner_deaths",
                "- Use owner_deaths (owner only) to answer where the owner last died or list recent death places; coordinates are revealed only for this explicit query. Use guide_to_death_place to walk them back and wait if they lag.");
        hint(
                metas,
                "guide_to_death_place",
                "- Use guide_to_death_place after the owner asks to be taken back to where they died; pass index (1 = newest) from owner_deaths. It walks on the normal navigator, waits for the owner and crosses only through a supported portal route.");
        hint(
                metas,
                "find_cave_exit",
                "- Use find_cave_exit when you and the owner are underground and need to get back out: follow the recorded descent trail, check nearby openings, and only cut a dry natural-block staircase when the route is blocked. Refuses player-built blocks, fluids, unsafe drops and missing tools.");
        hint(
                metas,
                "read_terrain",
                "- Use read_terrain for a compact view of the biome, surface height, water, cave openings, slope and nearby visible blocks. It only reports facts already observed within the sight budget and never scans hidden blocks or loads chunks.");
        hint(
                metas,
                "remember_sighting",
                "- Use remember_sighting when the owner wants to return to a cave opening or an ore block you actually saw. Pass kind cave or an ore block id; it remembers your current vantage point and refuses unseen or unloaded targets.");
        hint(
                metas,
                "terrain_sightings",
                "- Use terrain_sightings to list remembered cave and ore sightings and whether their targets are still present; gone targets are invalidated.");
        hint(
                metas,
                "guide_to_sighting",
                "- Use guide_to_sighting to walk the owner to a remembered sighting's vantage point and wait if they lag; it re-observes on arrival and reports found, disproved or unreachable.");
        hint(
                metas,
                "survey_underground",
                "- Use survey_underground underground, before choosing where to dig or when the way out is unclear: it lists the nearest visible ores, lava and water by relative direction with depth, light and health. It never shows a hidden block; use look_around for the full surroundings and survey_area for a top-down map.");
        hint(
                metas,
                "obtain_item",
                "- To get an item you don't have, prefer obtain_item over long hand-written plans; use plan_obtain to explain what it will take.\n"
                        + "- In creative mode, obtain_item can supply a registered item directly for an authorized owner.\n"
                        + "- For several items that share materials, use obtain_items so the raw materials are gathered once.");
        hint(
                metas,
                "obtain_items",
                "- For a set of items that share materials, use one obtain_items batch with the owner share plus"
                        + " retained share in each count; then add one strict give_items step per owner item.");
        hint(
                metas,
                "create_item",
                "- In creative mode, use create_item for resources instead of mining unnecessarily. It reports how many fit and keeps work bounded; choose owner only when the owner is nearby in the same dimension.");
        hint(
                metas,
                "fly_to",
                "- In creative mode, use fly_to for an inaccessible target or a gap the ground route cannot cross. It reports failure when no collision-safe route through loaded chunks exists.");
        hint(
                metas,
                "execute_command",
                "- In creative mode, execute_command accepts only allowlisted teleport/time/weather/item/effect/enchant forms and uses the owner's live command permissions. Use @s for yourself, give/enchant only for the owner, and describe the returned feedback without claiming a denied or failed command succeeded.");
        hint(
                metas,
                "build_structure",
                "- For buildings, prefer a generator for standard shapes, call blueprint_help for the format, and preview_structure before build_structure. Pass \"wood\":\"auto\" (or omit walls/floor) so the walls, door and stairs use the wood that grows in the current biome and nearby (spruce in snowy/taiga, birch in birch forest, and so on), not oak by habit. preview_structure reports the palette, materials, site problems and the parts (floor, walls, roof, entrance, window, interior); pass parts to build only some of them. A failed build stays half built at its origin: call build_structure again without coordinates to resume it there instead of choosing a new place; pass abandon=true to drop an unfinished record you no longer want. For a crew build, teammates can be given the same generator and origin with different parts (floor, walls, roof, entrance, window); a companion already building that site joins it with its own cells.");
        hint(
                metas,
                "clear_area",
                "- Use clear_area to empty a plot before building: it clears vegetation and snow by default, takes water sources when it carries an empty bucket, and breaks solid blocks only with blocks=true. Chests, lava and protected places are never touched.");
        hint(
                metas,
                "prepare_foundation",
                "- Use prepare_foundation for an uneven building site: request a bounded dirt or cobblestone rectangle and the companion clears cover, grades shallow dips and places the top layer; steep drops, water above, foreign blocks and protected places are refused with a typed reason.");
        hint(
                metas,
                "build_cobblestone_generator",
                "- Use build_cobblestone_generator when the owner asks for a cobblestone generator: it needs a carried lava bucket, a water bucket or ice, four solid blocks and a pickaxe, builds on flat natural ground, returns empty buckets and collects real cobblestone; the Nether, slopes, water, protected or foreign blocks and missing materials are refused.");
        hint(
                metas,
                "set_follow_mode",
                "- \"Don't follow me\" means set_follow_mode with mode=off: it stops your idle walk and your work keeps running. Use stay only to wait in one place for a few minutes, and end_free_time only when the owner stops your free time.");
        hint(
                metas,
                "set_pace",
                "- To change how fast you travel, call set_pace: run when asked to hurry or run, walk when asked to slow down, auto to go back to the default.");
        hint(
                metas,
                "get_food",
                "- When you are hungry with no food: if the owner is near, ask them; otherwise call get_food.");
        hint(
                metas,
                "remember_place",
                "- When the owner teaches a place (\"remember this as home\"), call remember_place with the words they used; here:true stores their position, so do not guess coordinates.");
        group(metas, ToolGroup.AUTONOMY, Cost.LOW, "start_free_time", "end_free_time", "choose_activity");
        group(metas, ToolGroup.FIRE, Cost.MEDIUM, "extinguish_fire");
        hint(
                metas,
                "extinguish_fire",
                "- A fire is an emergency: call extinguish_fire at once for your own fire (target self), the owner's (owner), a burning mob (entity) or the fires around you (near). A water bucket is poured and taken back; without water a fire block is broken by hand. Never break a lit campfire — it is a cooking station — and never pour water in the nether.");
        hint(
                metas,
                "start_free_time",
                "- When the owner releases you (\"do your own thing\", \"do whatever you want\") or tells you to develop the base, call start_free_time with their hint as wish and priority base_and_workshop for base development; call end_free_time when they call you back. As the leader, free time automatically enlists idle crew on complementary development milestones.");
        hint(
                metas,
                "choose_activity",
                "- In a free-time event, pick the single most useful activity from the agenda and call choose_activity once; the planner writes the steps.");
        hint(
                metas,
                "deposit_items",
                "- To unload loot at the base, use deposit_items with the storage place name; it keeps your tools and food. Use store_items only for one container or one item.");
        hint(
                metas,
                "find_place",
                "- When a place name is uncertain, call find_place first, then go_to_place with the exact name from the result; never guess a name.");
        hint(
                metas,
                "find_traders",
                "- Trading knowledge belongs to the owner. Find only loaded nearby traders; remembered locations and offers can be stale.");
        hint(
                metas,
                "refresh_trades",
                "- Refresh at most 20 explicitly selected traders; only complete live inspection replaces remembered offers.");
        hint(
                metas,
                "wait_for_restock",
                "- Wait between checks with merchant sessions closed; only real vanilla restocks count, and no stock or workstation is forced.");
        hint(
                metas,
                "known_trades",
                "- Known prices are historical quotes. Check freshness and inspect a trader before any purchase; never promise a piglin barter reward.");
        hint(
                metas,
                "plan_trade",
                "- plan_trade is read-only: check exact stock, output batches and every required currency before placing an order.");
        hint(
                metas,
                "trade_item",
                "- Spend only for an explicit owner order with a cap and reserve for every input. Respect missing currency and explicit offer refs; never buy filler to level a villager.");
        hint(
                metas,
                "level_trader",
                "- Level only the exact selected villager, using only the owner's allowed offer refs under one shared cumulative cap. Stop at the requested level; never buy filler.");
        hint(
                metas,
                "barter",
                "- Piglin barter is random. Pay only one plain gold ingot at a time under the owner's explicit cap, attribute only drops owned by the selected piglin, and never retry accepted gold with no output.");
        return new ToolCatalog(metas);
    }

    private static void hint(List<ToolMeta> metas, String name, String text) {
        for (int i = 0; i < metas.size(); i++) {
            ToolMeta meta = metas.get(i);
            if (meta.name().equals(name)) {
                metas.set(i, new ToolMeta(name, meta.group(), meta.core(), text, meta.requires(), meta.cost()));
                return;
            }
        }
        throw new IllegalStateException("no catalog entry for the hint on " + name);
    }

    private static void core(List<ToolMeta> metas, ToolGroup group, String... names) {
        for (String name : names) {
            metas.add(new ToolMeta(name, group, true, "", List.of(), Cost.LOW));
        }
    }

    private static void group(List<ToolMeta> metas, ToolGroup group, Cost cost, String... names) {
        for (String name : names) {
            metas.add(new ToolMeta(name, group, false, "", List.of(), cost));
        }
    }
}
