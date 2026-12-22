package dev.friendai.agent.recover;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a task's failure text into a cause and untried remedies. The rules are an ordered list; the first match
 * wins and anything unmatched is {@link FailureKind#UNKNOWN} with no advice, so the model is never misled.
 *
 * <p>A refusal that names its cause (a place, the server, the block under the feet) is not an owner decision: it
 * comes with a remedy the companion can act on. Only the generic "is protected" still asks the player.
 */
public final class RecoveryAdvisor {
    private record Rule(
            Pattern pattern,
            FailureKind kind,
            int detailGroup,
            String detailPrefix,
            List<String> remedies,
            boolean ownerOnly) {}

    private static final String TIMES = "×";

    /**
     * A pickaxe refusal carries the durability carried against what the stage needs and how many stone pickaxes to
     * bring; a refusal written before those amounts falls back to the bare advice.
     */
    private static final Pattern PICKAXE_REFUSAL = Pattern.compile(
            "not ready for resource search: need [^()]*pickaxe(?: \\(carried (\\d+) of (\\d+) durability[^)]*,"
                    + " (\\d+) short, bring (\\d+) more pickaxe(?:s)?, (\\d+) in total\\))?.*");

    private static final List<Rule> RULES = List.of(
            new Rule(
                    Pattern.compile("i need (\\d+) blocks? of dirt or cobblestone to climb the ([a-z0-9_:./-]+) tree"),
                    FailureKind.MISSING_ITEM,
                    1,
                    "missing scaffold blocks: ",
                    List.of("obtain_item minecraft:dirt", "obtain_item minecraft:cobblestone"),
                    false),
            new Rule(
                    Pattern.compile("it is night and there is no shelter"),
                    FailureKind.DANGER,
                    0,
                    "night without shelter",
                    List.of("build or find a shelter before continuing", "wait in a sheltered place until daylight"),
                    false),
            new Rule(
                    Pattern.compile("left on the ground where i could not reach them in time"),
                    FailureKind.UNREACHABLE,
                    0,
                    "pickup left drops on the ground",
                    List.of("pickup_items for the drops left behind", "try another source for the remaining items"),
                    false),
            new Rule(
                    Pattern.compile("something is standing at ([0-9 -]+)"),
                    FailureKind.UNREACHABLE,
                    1,
                    "something stands at ",
                    List.of("wait for it to move, then retry the build", "choose another cell or build site"),
                    false),
            new Rule(
                    Pattern.compile("waited \\d+s, past the \\d+s it allowed"),
                    FailureKind.UNREACHABLE,
                    0,
                    "the step ran past its time limit",
                    List.of("go_to a nearer area first", "split the request into smaller steps"),
                    false),
            new Rule(
                    Pattern.compile("no local food source"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    0,
                    "no local food source",
                    List.of("search_resource for food", "obtain_item for a safe food item"),
                    false),
            new Rule(
                    Pattern.compile("can't find any food here: no food in chests, no crops, no animals "
                            + "and no way to fish"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    0,
                    "no food source in the local search area",
                    List.of(),
                    false),
            new Rule(
                    Pattern.compile("i have raw ([a-z0-9_:./,-]+(?:, [a-z0-9_:./,-]+)*) but no fuel to cook it"),
                    FailureKind.PREREQUISITE,
                    1,
                    "raw food needs fuel: ",
                    List.of("obtain_item minecraft:coal", "obtain_item for fuel to cook with"),
                    false),
            new Rule(
                    Pattern.compile("missing materials: (?:(\\d+) " + TIMES + " )?([a-z0-9_:./-]+)"),
                    FailureKind.MISSING_ITEM,
                    0,
                    "missing ",
                    List.of("obtain_item {item}"),
                    false),
            new Rule(
                    Pattern.compile("missing (hoe|axe|pickaxe|shovel|sword|shears|bucket|rod|fishing rod)"),
                    FailureKind.NO_TOOL,
                    1,
                    "no ",
                    List.of("obtain_item for a {1}", "craft_item for a {1}"),
                    false),
            new Rule(
                    Pattern.compile("the site isn't clear: ([a-z0-9_:./-]+)"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    1,
                    "site blocked by ",
                    List.of(
                            "clear {1}",
                            "build somewhere else or call build_structure without coordinates for a nearby clear site"),
                    false),
            new Rule(
                    Pattern.compile("another companion is building here"),
                    FailureKind.UNREACHABLE,
                    0,
                    "claimed by another companion",
                    List.of("wait for the other companion, then resume the build", "choose another build site"),
                    false),
            new Rule(
                    Pattern.compile("is already being built by ([^\n]+)"),
                    FailureKind.UNREACHABLE,
                    1,
                    "already being built by ",
                    List.of("wait for {1}, then resume the build", "choose another unfinished build to finish"),
                    false),
            new Rule(
                    Pattern.compile("holds my own ([a-z0-9_:./-]+)"),
                    FailureKind.UNREACHABLE,
                    1,
                    "my own block ",
                    List.of("take {1} back", "resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile("is where i am standing|is blocked by me"),
                    FailureKind.UNREACHABLE,
                    0,
                    "the companion's own body",
                    List.of("step aside, then resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile("is in the way: ([a-z0-9_:./-]+) stands there"),
                    FailureKind.UNREACHABLE,
                    1,
                    "",
                    List.of("wait for {1} to move, then retry the build", "resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile(
                            "site changed while preparing the build|the site changed while gathering materials"),
                    FailureKind.UNREACHABLE,
                    0,
                    "the build site changed",
                    List.of("choose another build site", "resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile("needs a block at ([0-9 -]+)"),
                    FailureKind.UNREACHABLE,
                    1,
                    "missing support at ",
                    List.of(
                            "fill the support from the side, or build at a different origin",
                            "resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile("has nothing to place .+ against"),
                    FailureKind.UNREACHABLE,
                    0,
                    "nothing to click",
                    List.of("place a neighbouring block first", "resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile("refused .+; the cell holds ([a-z0-9_:./-]+)"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    1,
                    "vanilla refused; the cell holds ",
                    List.of("clear that cell", "resume the build at its origin"),
                    false),
            new Rule(
                    Pattern.compile("is inside the [a-z]+ place \"([^\"]+)\""),
                    FailureKind.RESOURCE_NOT_FOUND,
                    1,
                    "protected by the place ",
                    List.of("mine outside {1}"),
                    false),
            new Rule(
                    Pattern.compile("is protected by the server"),
                    FailureKind.FORBIDDEN,
                    0,
                    "spawn protection or a server rule",
                    List.of("mine outside the server's protected area"),
                    false),
            new Rule(
                    Pattern.compile("is the block i am standing on"),
                    FailureKind.UNREACHABLE,
                    0,
                    "the block under the companion",
                    List.of("mine a neighbouring block instead"),
                    false),
            new Rule(
                    Pattern.compile("is on the break list"),
                    FailureKind.FORBIDDEN,
                    0,
                    "the break list",
                    List.of("mine a block that is not on the break list"),
                    false),
            new Rule(
                    Pattern.compile("(?:(?:cannot)|(?:can't)) be broken"),
                    FailureKind.FORBIDDEN,
                    0,
                    "an unbreakable block",
                    List.of("choose another block"),
                    false),
            new Rule(
                    Pattern.compile("is protected|not allowed|forbidden"),
                    FailureKind.FORBIDDEN,
                    0,
                    "protected area",
                    List.of(),
                    true),
            new Rule(
                    Pattern.compile("no clear side to climb|blocks the climb|can't climb through"
                            + "|ran out of dirt or cobblestone while climbing"),
                    FailureKind.UNREACHABLE,
                    0,
                    "no way up the tree",
                    List.of("find_trees for another tree", "obtain_item minecraft:dirt"),
                    false),
            new Rule(
                    Pattern.compile(
                            "creeper|zombie|skeleton|spider|lava|drown|burning|too dangerous|health too low|low health"),
                    FailureKind.DANGER,
                    0,
                    "danger nearby",
                    List.of("retreat and eat or rest, then retry"),
                    false),
            new Rule(
                    Pattern.compile("can't craft ([a-z0-9_:./ -]+)"),
                    FailureKind.MISSING_ITEM,
                    1,
                    "cannot craft ",
                    List.of("get_recipe for it, then obtain_item for the missing ingredients"),
                    false),
            new Rule(
                    Pattern.compile("can't reach|couldn't reach|couldn't get back|no path|unreachable|can't scaffold"),
                    FailureKind.UNREACHABLE,
                    0,
                    "target not reachable",
                    List.of("go_to a closer open spot first", "try a different target"),
                    false),
            new Rule(
                    Pattern.compile("repeat limit reached at (\\d+)/(\\d+)"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    0,
                    "the repeat used all its attempts: ",
                    List.of("plan_obtain for the remaining amount", "obtain_item for the remaining amount"),
                    false),
            new Rule(
                    Pattern.compile("repeat of [a-z0-9_:./ -]+ changed nothing"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    0,
                    "the search made no progress",
                    List.of("search_resource for the material", "try another source or a new area"),
                    false),
            new Rule(
                    Pattern.compile("fallback descents capped at \\d+"),
                    FailureKind.UNREACHABLE,
                    0,
                    "the dig ran out of safe descents",
                    List.of("search_resource for the material", "move to open ground and dig a new stair"),
                    false),
            new Rule(
                    Pattern.compile("a cell cannot be reached safely"),
                    FailureKind.UNREACHABLE,
                    0,
                    "a cell cannot be reached safely",
                    List.of("mine_block_at a neighbouring cell", "go_to a closer open spot"),
                    false),
            new Rule(
                    Pattern.compile(
                            "exploring is off|explore is disabled|expedition search(?:ing)? is (?:off|disabled)"),
                    FailureKind.EXPLORE_DISABLED,
                    0,
                    "explore disabled",
                    List.of("queue the step with explore enabled", "search_resource for the material"),
                    false),
            new Rule(
                    Pattern.compile("needs a furnace"),
                    FailureKind.PREREQUISITE,
                    0,
                    "needs a furnace",
                    List.of("obtain_item minecraft:furnace", "place a furnace and retry"),
                    false),
            new Rule(
                    Pattern.compile("needs a hunt.*?no ([a-z0-9_:./-]+) nearby"),
                    FailureKind.PREREQUISITE,
                    1,
                    "needs a hunt ",
                    List.of("search_resource for the animal", "go_to another area and look_around"),
                    false),
            new Rule(
                    Pattern.compile("needs a hunt"),
                    FailureKind.PREREQUISITE,
                    0,
                    "needs a hunt",
                    List.of("search_resource for the animal", "go_to another area and look_around"),
                    false),
            new Rule(
                    Pattern.compile("no source for ([a-z0-9_:./-]+)"),
                    FailureKind.NO_SOURCE,
                    1,
                    "no source for ",
                    List.of("search_resource for {1}", "go_to another area and look_around"),
                    false),
            new Rule(
                    Pattern.compile("stuck at explore [^:]+"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    0,
                    "the search kept failing",
                    List.of("search_resource for the material", "go_to a different area"),
                    false),
            new Rule(
                    Pattern.compile(
                            "no (?:growing crops|furnace|beehive|cows or goats|open water|dark spots|storage container|"
                                    + "known storage container|directly visible|unvisited local frontier|observed entrance|block source)"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    0,
                    "nothing suitable nearby",
                    List.of("search_resource for the material", "move to another area and look_around"),
                    false),
            new Rule(
                    Pattern.compile("can't get ([a-z0-9_:./ -]+)"),
                    FailureKind.RESOURCE_NOT_FOUND,
                    1,
                    "cannot get ",
                    List.of("search_resource for it", "plan_obtain to see what it needs"),
                    false));

    /**
     * @param tool the tool that failed (kept for future rules; no rule depends on it yet)
     * @param failureText the task's own failure summary
     * @param alreadyTried remedy strings already attempted for this goal; they are never suggested again
     */
    public Diagnosis diagnose(String tool, String failureText, Set<String> alreadyTried) {
        return diagnose(tool, failureText, alreadyTried, remedy -> false);
    }

    /**
     * The same diagnosis, where a remedy that was tried before may still be offered because the situation changed.
     * The caller passes a predicate that answers true for a remedy whose earlier failure no longer describes the
     * world; such a remedy is neither counted as repeated nor withheld.
     */
    public Diagnosis diagnose(String tool, String failureText, Set<String> alreadyTried, Predicate<String> reoffer) {
        Predicate<String> allow = reoffer == null ? remedy -> false : reoffer;
        String text = failureText == null ? "" : failureText.toLowerCase(Locale.ROOT);
        Matcher pickaxe = PICKAXE_REFUSAL.matcher(text);
        if (pickaxe.find()) {
            return pickaxeDiagnosis(pickaxe, alreadyTried, allow);
        }
        for (Rule rule : RULES) {
            Matcher m = rule.pattern().matcher(text);
            if (!m.find()) {
                continue;
            }
            String detail = rule.detailPrefix()
                    + (rule.detailGroup() > 0 && m.group(rule.detailGroup()) != null
                            ? m.group(rule.detailGroup()).strip()
                            : "");
            if (rule.kind() == FailureKind.MISSING_ITEM && rule.detailGroup() == 0) {
                String count = m.group(1) == null ? "1" : m.group(1);
                detail = "missing " + count + " " + m.group(2);
            }
            List<String> remedies = new ArrayList<>();
            int repeated = 0;
            for (String template : rule.remedies()) {
                String remedy = template;
                if (m.groupCount() >= 2 && rule.kind() == FailureKind.MISSING_ITEM && rule.detailGroup() == 0) {
                    remedy = remedy.replace("{item}", m.group(2));
                }
                for (int group = m.groupCount(); group >= 1; group--) {
                    if (m.group(group) != null) {
                        remedy =
                                remedy.replace("{" + group + "}", m.group(group).strip());
                    }
                }
                // Word it the way the goal's lessons store it before comparing, or a build would be told to do
                // exactly what it already tried.
                if (buildTool(tool) && remedy.startsWith("mine outside ")) {
                    remedy = "build" + remedy.substring("mine".length());
                }
                if (alreadyTried.contains(remedy) && !allow.test(remedy)) {
                    repeated++;
                } else {
                    remedies.add(remedy);
                }
            }
            boolean exhausted = !rule.remedies().isEmpty() && remedies.isEmpty();
            boolean needsPlayer = rule.ownerOnly() || exhausted;
            return new Diagnosis(rule.kind(), detail, remedies, repeated, needsPlayer);
        }
        return new Diagnosis(FailureKind.UNKNOWN, "unclear cause", List.of(), 0, false);
    }

    private static Diagnosis pickaxeDiagnosis(Matcher m, Set<String> alreadyTried, Predicate<String> allow) {
        boolean hasAmounts = m.group(1) != null;
        String detail =
                hasAmounts ? "no suitable pickaxe (short " + m.group(3) + " durability)" : "no suitable pickaxe";
        List<String> candidates = hasAmounts
                ? List.of(
                        "obtain_item minecraft:stone_pickaxe count " + m.group(5),
                        "craft_item minecraft:stone_pickaxe count " + m.group(4))
                : List.of("obtain_item minecraft:stone_pickaxe", "craft_item minecraft:stone_pickaxe");
        List<String> remedies = new ArrayList<>();
        int repeated = 0;
        for (String remedy : candidates) {
            if (alreadyTried.contains(remedy) && !allow.test(remedy)) {
                repeated++;
            } else {
                remedies.add(remedy);
            }
        }
        boolean exhausted = remedies.isEmpty();
        return new Diagnosis(FailureKind.NO_TOOL, detail, remedies, repeated, exhausted);
    }

    private static boolean buildTool(String tool) {
        return "build_structure".equals(tool) || (tool != null && tool.startsWith("special:"));
    }
}
