package dev.friendai.agent.autonomy;

import com.google.gson.JsonObject;
import dev.friendai.agent.plan.PlannerScope;
import dev.friendai.agent.route.IntentVocabulary;
import dev.friendai.agent.tools.ToolGroup;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What free time may do when the owner's own words are the shift's goal and no planner drafted a plan for them.
 *
 * <p>The owner's wish becomes the shift, while its {@link NeedKind} is still whatever the general agenda calls most
 * urgent. A template chosen for that need would answer a different request: the owner said "build a tower" and the
 * companion went off to cook because food was low. A deterministic plan is therefore offered only when the wish itself
 * names work that has a fixed template, read from the same intent vocabulary the turn router uses; every step is then
 * checked against the map the plan is queued against, so a template can never reach a missing factory or a withheld
 * tool. Otherwise the shift ends with an honest line instead of guessed work.
 */
public final class WishPlans {
    /** Longest owner wish carried into the refusal line. */
    public static final int MAX_WISH = 120;
    /** Longest wish the vocabulary reads; the same cap the turn router applies to an owner line. */
    static final int MAX_TEXT = 2_000;

    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final IntentVocabulary VOCABULARY = IntentVocabulary.load();

    private WishPlans() {}

    /**
     * The tool groups the owner's own words name, read by the same vocabulary {@code TurnRouter} routes a turn with,
     * so a wish is understood exactly the way the same sentence would be as an order.
     */
    public static Set<ToolGroup> groupsWanted(String wish) {
        if (wish == null || wish.isBlank()) return Set.of();
        String lower = wish.length() > MAX_TEXT
                ? wish.substring(0, MAX_TEXT).toLowerCase(Locale.ROOT)
                : wish.toLowerCase(Locale.ROOT);
        List<String> tokens = tokens(lower);
        Set<ToolGroup> groups = EnumSet.noneOf(ToolGroup.class);
        VOCABULARY.verbGroupsPerWord(tokens).forEach(groups::addAll);
        groups.addAll(VOCABULARY.topicGroupsIn(tokens));
        return Set.copyOf(groups);
    }

    private static List<String> tokens(String lower) {
        List<String> tokens = new ArrayList<>();
        for (String token : WORD_SEPARATOR.split(lower)) {
            if (!token.isEmpty()) tokens.add(token);
        }
        return tokens;
    }

    /**
     * The deterministic plan for an owner wish, or empty when the wish names no work with a fixed template, its
     * template cannot run against {@code toolGroups}, or building is withheld while the plan would build.
     *
     * @param groups the tool groups the wish's own words name, from the intent vocabulary
     * @param toolGroups the catalog group of every tool this plan may be queued against
     */
    public static Optional<List<ReflexStep>> plan(
            Set<ToolGroup> groups,
            AutonomyFacts f,
            AutonomySettings s,
            LadderView ladder,
            Map<String, ToolGroup> toolGroups) {
        if (groups == null || groups.isEmpty() || f == null || toolGroups == null) return Optional.empty();
        Optional<List<ReflexStep>> plan;
        if (groups.contains(ToolGroup.FARMING)) {
            plan = farm(f, s);
        } else if (groups.contains(ToolGroup.GATHERING)) {
            plan = Optional.of(
                    List.of(step("fell_tree"), step("obtain_item", "item", "minecraft:oak_log", "count", 4)));
        } else if (groups.contains(ToolGroup.OBTAIN)) {
            plan = gear(f);
        } else if (groups.contains(ToolGroup.MOVEMENT)) {
            plan = f.homeHere().map(home -> List.of(step("go_to_place", "name", home.name()), step("stay")));
        } else if (groups.contains(ToolGroup.SURVIVAL)) {
            plan = Optional.of(List.of(f.foodPoints() > 0 ? step("eat") : step("get_food")));
        } else if (groups.contains(ToolGroup.BLUEPRINT) || groups.contains(ToolGroup.BUILDING)) {
            plan = shelter(f, s, ladder);
        } else {
            plan = Optional.empty();
        }
        if (plan.isEmpty()) return Optional.empty();
        for (ReflexStep step : plan.get()) {
            ToolGroup group = toolGroups.get(step.tool());
            if (group == null) return Optional.empty();
            if (!s.allowBuilding() && PlannerScope.builds(step.tool(), group)) return Optional.empty();
        }
        return matches(groups, toolGroups, plan.get()) ? plan : Optional.empty();
    }

    /**
     * Whether the plan answers the wish by planning something in a group the wish named. The three construction groups
     * count as one: an owner who says "build a tower" names construction in any of them, while the template carries it
     * out with {@code build_structure} in {@code STRUCTURE} or with a walk to the site in {@code PLACE}.
     */
    public static boolean matches(Set<ToolGroup> groups, Map<String, ToolGroup> toolGroups, List<ReflexStep> steps) {
        if (groups == null || groups.isEmpty() || steps == null || steps.isEmpty()) return false;
        Set<ToolGroup> wanted = families(groups);
        for (ReflexStep step : steps) {
            ToolGroup group = family(toolGroups.get(step.tool()));
            if (group != null && wanted.contains(group)) return true;
        }
        return false;
    }

    /** The family a group is judged under: the construction groups share one, every other group stands alone. */
    private static ToolGroup family(ToolGroup group) {
        return group == ToolGroup.BLUEPRINT || group == ToolGroup.STRUCTURE ? ToolGroup.BUILDING : group;
    }

    private static Set<ToolGroup> families(Set<ToolGroup> groups) {
        Set<ToolGroup> wanted = EnumSet.noneOf(ToolGroup.class);
        for (ToolGroup group : groups) {
            ToolGroup family = family(group);
            if (family != null) wanted.add(family);
        }
        return wanted;
    }

    /** The one English line the shift's summary carries when no plan could be drafted for the owner's wish. */
    public static String refusal(String wish) {
        String said = wish == null ? "" : wish.strip();
        return said.isEmpty()
                ? "I could not plan the work you asked for"
                : "I could not plan the work you asked for: " + FreeTime.cut(said, MAX_WISH);
    }

    private static Optional<List<ReflexStep>> farm(AutonomyFacts f, AutonomySettings s) {
        if (!s.allowBuilding()) return Optional.empty(); // a pass tills ground, which the switch withholds
        return f.homeHere()
                .or(() -> f.farms().stream()
                        .filter(FarmRef::sameDimension)
                        .findFirst()
                        .map(farm -> new PlaceRef(farm.id(), farm.name(), farm.distance(), true)))
                .map(place -> List.of(step("go_to_place", "name", place.name()), ReflexPlans.farmStep()));
    }

    private static Optional<List<ReflexStep>> gear(AutonomyFacts f) {
        List<String> missing = ProgressionLadder.missingGearItemIds(f);
        if (missing.isEmpty()) return Optional.empty();
        return Optional.of(missing.stream()
                .map(item -> step("obtain_item", "item", item, "count", 1))
                .toList());
    }

    private static Optional<List<ReflexStep>> shelter(AutonomyFacts f, AutonomySettings s, LadderView ladder) {
        if (!s.allowBuilding()) return Optional.empty();
        LadderView known = ladder == null ? ProgressionLadder.evaluate(f) : ladder;
        // A house is the last rung: while the ladder still asks for tools or stock, that is the more useful build.
        if (!known.missingStock().isEmpty() || !known.missingGear().isEmpty()) return Optional.empty();
        Optional<String> material = shelterMaterial(f);
        if (material.isEmpty()) return Optional.empty();
        return f.homeHere()
                .map(home ->
                        List.of(step("go_to_place", "name", home.name()), ReflexPlans.buildShelterStep(material.get())))
                .or(() -> Optional.of(List.of(ReflexPlans.buildShelterStep(material.get()))));
    }

    private static Optional<String> shelterMaterial(AutonomyFacts f) {
        if (f.self().cobblestone() >= ReflexPlans.SHELTER_BLOCKS) return Optional.of("minecraft:cobblestone");
        if (f.self().planks() >= ReflexPlans.SHELTER_BLOCKS)
            return Optional.of(f.self().plankBlock());
        return Optional.empty();
    }

    private static ReflexStep step(String tool) {
        return new ReflexStep(tool, new JsonObject());
    }

    private static ReflexStep step(String tool, String key, String value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return new ReflexStep(tool, args);
    }

    private static ReflexStep step(String tool, String key, String value, String numberKey, int number) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        args.addProperty(numberKey, number);
        return new ReflexStep(tool, args);
    }
}
