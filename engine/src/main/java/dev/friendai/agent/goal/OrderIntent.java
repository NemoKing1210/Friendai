package dev.friendai.agent.goal;

import dev.friendai.execution.queue.Guard;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The measurable part of an owner's order: what must reach the owner, what the companion keeps, and which parts a
 * named structure must contain. Only shapes with a deterministic reading are recognised; everything else is left to
 * free-form criteria and reported as unresolved rather than guessed.
 */
public final class OrderIntent {
    public static final int MAX_ITEMS = 16;
    public static final int MAX_TEXT = 400;

    private static final Map<String, String> PLAIN_ITEMS = Map.ofEntries(
            Map.entry("cobblestone", "minecraft:cobblestone"),
            Map.entry("stone", "minecraft:stone"),
            Map.entry("dirt", "minecraft:dirt"),
            Map.entry("sand", "minecraft:sand"),
            Map.entry("gravel", "minecraft:gravel"),
            Map.entry("coal", "minecraft:coal"),
            Map.entry("charcoal", "minecraft:charcoal"),
            Map.entry("diamond", "minecraft:diamond"),
            Map.entry("emerald", "minecraft:emerald"),
            Map.entry("stick", "minecraft:stick"),
            Map.entry("bread", "minecraft:bread"),
            Map.entry("wheat", "minecraft:wheat"),
            Map.entry("carrot", "minecraft:carrot"),
            Map.entry("potato", "minecraft:potato"),
            Map.entry("apple", "minecraft:apple"),
            Map.entry("string", "minecraft:string"),
            Map.entry("wool", "minecraft:white_wool"),
            Map.entry("torch", "minecraft:torch"),
            Map.entry("bucket", "minecraft:bucket"),
            Map.entry("iron_ingot", "minecraft:iron_ingot"),
            Map.entry("gold_ingot", "minecraft:gold_ingot"),
            Map.entry("copper_ingot", "minecraft:copper_ingot"));

    private static final Map<String, String> WOOD_LOGS = Map.ofEntries(
            Map.entry("oak", "minecraft:oak_log"),
            Map.entry("birch", "minecraft:birch_log"),
            Map.entry("spruce", "minecraft:spruce_log"),
            Map.entry("jungle", "minecraft:jungle_log"),
            Map.entry("acacia", "minecraft:acacia_log"),
            Map.entry("dark_oak", "minecraft:dark_oak_log"),
            Map.entry("mangrove", "minecraft:mangrove_log"),
            Map.entry("cherry", "minecraft:cherry_log"));

    private static final Map<String, List<String>> TOOL_SETS = Map.of(
            "stone",
            List.of(
                    "minecraft:stone_pickaxe",
                    "minecraft:stone_axe",
                    "minecraft:stone_shovel",
                    "minecraft:stone_sword"),
            "wooden",
            List.of(
                    "minecraft:wooden_pickaxe",
                    "minecraft:wooden_axe",
                    "minecraft:wooden_shovel",
                    "minecraft:wooden_sword"),
            "iron",
            List.of("minecraft:iron_pickaxe", "minecraft:iron_axe", "minecraft:iron_shovel", "minecraft:iron_sword"),
            "diamond",
            List.of(
                    "minecraft:diamond_pickaxe",
                    "minecraft:diamond_axe",
                    "minecraft:diamond_shovel",
                    "minecraft:diamond_sword"),
            "golden",
            List.of(
                    "minecraft:golden_pickaxe",
                    "minecraft:golden_axe",
                    "minecraft:golden_shovel",
                    "minecraft:golden_sword"),
            "netherite",
            List.of(
                    "minecraft:netherite_pickaxe",
                    "minecraft:netherite_axe",
                    "minecraft:netherite_shovel",
                    "minecraft:netherite_sword"));

    private static final Set<String> STRUCTURES =
            Set.of("house", "hut", "cabin", "shelter", "barn", "wall", "tower", "bridge", "platform", "fence");

    private static final Map<String, String> PARTS = Map.of(
            "roof", "roof",
            "walls", "walls",
            "wall", "walls",
            "floor", "floor",
            "door", "entrance",
            "doorway", "entrance",
            "entrance", "entrance",
            "window", "window",
            "windows", "window");

    /** One item and how many of it the owner must receive and the companion must keep. */
    public record ItemNeed(String item, int ownerCount, int companionCount) {
        public ItemNeed {
            if (item == null || item.isBlank()) throw new IllegalArgumentException("item");
            if (ownerCount < 0 || companionCount < 0 || ownerCount + companionCount < 1) {
                throw new IllegalArgumentException("counts");
            }
        }
    }

    /**
     * A structure the order names, with the parts it explicitly asked for and, once a plan carries it, the site the
     * build step will place it at. The site is the plan's own fact, not the owner's wording: the order says what to
     * build, the plan decides where, and completion is proved at that place.
     */
    public record BuildNeed(
            String structure, Set<String> parts, int x, int y, int z, String dimension, boolean placed) {
        public BuildNeed {
            parts = Set.copyOf(parts == null ? Set.of() : parts);
            dimension = dimension == null ? "" : dimension.strip();
        }

        /** A site in the world the plan was measured in; the dimension is filled when one is known. */
        public BuildNeed(String structure, Set<String> parts, int x, int y, int z, String dimension) {
            this(structure, parts, x, y, z, dimension, true);
        }

        /** A site in the world the plan was measured in; the dimension is filled when one is known. */
        public BuildNeed(String structure, Set<String> parts, int x, int y, int z) {
            this(structure, parts, x, y, z, "", true);
        }

        /** A structure with no site yet, from the order text alone. */
        public BuildNeed(String structure, Set<String> parts) {
            this(structure, parts, 0, 0, 0, "", false);
        }

        /**
         * Whether a plan step named the place this build is going to happen. The flag is explicit so a real build at
         * the world origin ({@code 0 0 0}) is a site like any other rather than looking site-less.
         */
        public boolean hasSite() {
            return placed;
        }

        /** The world the site is in; empty when the plan named none, as every document written before it did. */
        public boolean bindsDimension() {
            return !dimension.isBlank();
        }
    }

    /**
     * This order with the site its plan will build at, learned from the plan's own build step. A structure the order
     * names more than once takes the first matching site. Returns this order unchanged when the plan names none.
     */
    public OrderIntent withBuildSites(List<BuildNeed> sites) {
        if (sites == null || sites.isEmpty() || builds.isEmpty()) return this;
        List<BuildNeed> placed = new ArrayList<>(builds.size());
        for (BuildNeed build : builds) {
            if (build.hasSite()) {
                // A site grounded by the order or its criteria is not the proposal's to move; fill only a missing one.
                placed.add(build);
                continue;
            }
            BuildNeed site = null;
            // A step that names the structure matches it; a generator or template step names none, so an order with
            // one build takes the one site the plan has. Two unnamed builds are never paired, because nothing says
            // which is which.
            List<BuildNeed> unnamed = new ArrayList<>();
            for (BuildNeed candidate : sites) {
                if (sameStructure(candidate.structure(), build.structure())) {
                    site = candidate;
                    break;
                }
                if (candidate.structure().isEmpty() || candidate.structure().isBlank()) unnamed.add(candidate);
            }
            if (site == null && builds.size() == 1 && unnamed.size() == 1) site = unnamed.getFirst();
            placed.add(
                    site == null || !site.hasSite()
                            ? build
                            : new BuildNeed(
                                    build.structure(), build.parts(), site.x(), site.y(), site.z(), site.dimension()));
        }
        return new OrderIntent(text, items, placed, unresolved, possession);
    }

    /**
     * This order's items replaced by the given list, keeping its text, builds and possession question. A recovery
     * order is the same request with less still owed, not a different request.
     */
    public OrderIntent withItems(List<ItemNeed> remaining) {
        return new OrderIntent(text, remaining == null ? List.of() : remaining, builds, unresolved, possession);
    }

    /** Whether two order words name the same structure: the parser keeps them in lower case, a plan may not. */
    public static boolean sameStructure(String a, String b) {
        return a != null && b != null && a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT));
    }

    /** The site a build step's coordinates describe, read in the build tool's own argument shape. */
    public static BuildNeed siteOf(String structure, com.google.gson.JsonObject args) {
        // The build tool accepts either all of x, y, z or none, so a partly named site is not a fact.
        int present = 0;
        for (String name : List.of("x", "y", "z")) {
            if (args.has(name) && !args.get(name).isJsonNull()) present++;
        }
        if (present != 3) return new BuildNeed(structure, Set.of());
        return new BuildNeed(
                structure,
                Set.of(),
                coordinate(args, "x"),
                coordinate(args, "y"),
                coordinate(args, "z"),
                dimensionOf(args));
    }

    private static int coordinate(com.google.gson.JsonObject args, String name) {
        return args.get(name).getAsInt();
    }

    /** The world a build step names, when its arguments carry one; empty means the plan left it to the builder. */
    private static String dimensionOf(com.google.gson.JsonObject args) {
        return args.has("dimension") && args.get("dimension").isJsonPrimitive()
                ? args.get("dimension").getAsString()
                : "";
    }

    private final String text;
    private final List<ItemNeed> items;
    private final List<BuildNeed> builds;
    private final List<String> unresolved;
    private final boolean possession;

    private OrderIntent(
            String text, List<ItemNeed> items, List<BuildNeed> builds, List<String> unresolved, boolean possession) {
        this.text = text;
        this.items = List.copyOf(items);
        this.builds = List.copyOf(builds);
        this.unresolved = List.copyOf(unresolved);
        this.possession = possession;
    }

    /** Verbs that ask for an item to be obtained or handed over; a noun without one is not an order for it. */
    private static final Set<String> ORDER_VERBS = Set.of(
            "give", "bring", "hand", "deliver", "get", "fetch", "gather", "collect", "mine", "craft", "make", "obtain");

    /**
     * The typed order the model interpreted into goal criteria: delivered and retained item counts and the exact
     * block criteria that prove a build site. Used when the original line is not in the English word lists, so a
     * translated or paraphrased order reaches the same admission checks as an English one.
     */
    public static OrderIntent fromCriteria(String orderText, List<Criterion> criteria) {
        String normalized = orderText == null ? "" : orderText.strip();
        if (normalized.length() > MAX_TEXT) normalized = normalized.substring(0, MAX_TEXT);
        java.util.Map<String, int[]> counts = new java.util.LinkedHashMap<>();
        List<BuildNeed> builds = new ArrayList<>();
        boolean possession = false;
        boolean delivered = false;
        if (criteria != null) {
            for (Criterion criterion : criteria) {
                if (criterion == null) continue;
                Guard guard = criterion.check().orElse(null);
                if (guard == null) continue;
                if (guard instanceof Guard.HandedOver handover) {
                    counts.computeIfAbsent(handover.item(), ignored -> new int[2])[0] =
                            Math.max(counts.get(handover.item())[0], handover.count());
                    delivered = true;
                } else if (guard instanceof Guard.PickedUp pickup) {
                    counts.computeIfAbsent(pickup.item(), ignored -> new int[2])[0] =
                            Math.max(counts.get(pickup.item())[0], pickup.count());
                    delivered = true;
                } else if (guard instanceof Guard.Possesses possesses) {
                    counts.computeIfAbsent(possesses.item(), ignored -> new int[2])[0] =
                            Math.max(counts.get(possesses.item())[0], possesses.count());
                    possession = true;
                } else if (guard instanceof Guard.HasItem held) {
                    counts.computeIfAbsent(held.item(), ignored -> new int[2])[1] =
                            Math.max(counts.get(held.item())[1], held.count());
                } else if (guard instanceof Guard.BlockAt block) {
                    builds.add(new BuildNeed("", Set.of(), block.x(), block.y(), block.z(), block.dimension()));
                }
            }
        }
        if (possession && delivered) possession = false;
        List<ItemNeed> items = new ArrayList<>();
        for (var entry : counts.entrySet()) {
            int[] value = entry.getValue();
            if (value[0] < 0 || value[1] < 0 || value[0] + value[1] < 1) continue;
            items.add(new ItemNeed(entry.getKey(), value[0], value[1]));
        }
        if (items.isEmpty() && builds.isEmpty()) return parse(normalized);
        return new OrderIntent(normalized, items, builds, List.of(), possession);
    }

    public static OrderIntent parse(String order) {
        String normalized = order == null ? "" : order.strip();
        if (normalized.length() > MAX_TEXT) normalized = normalized.substring(0, MAX_TEXT);
        List<String> tokens = tokens(normalized);
        String joined = String.join(" ", tokens);
        boolean possession = joined.contains("do i have")
                || joined.contains("check that")
                || joined.contains("how many")
                || joined.contains("do i own");

        List<Clause> clauses = clauses(tokens);
        Clause[] byToken = clarify(clauses, tokens);

        List<ItemNeed> items = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        List<String> unresolved = new ArrayList<>();
        boolean[] consumed = new boolean[tokens.size()];
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (TOOL_SETS.containsKey(token) && setWordNearby(tokens, i)) {
                int scale = countBefore(tokens, i);
                Clause clause = clauseAt(clauses, byToken, i);
                for (String item : TOOL_SETS.get(token)) {
                    addNeed(items, seen, item, scale, clause, possession);
                }
                consumed[i] = true;
                for (int j = i + 1; j < Math.min(tokens.size(), i + 4); j++) consumed[j] = true;
            }
        }
        for (int i = 0; i < tokens.size(); i++) {
            if (consumed[i]) continue;
            String token = tokens.get(i);
            String item = itemId(tokens, i);
            if (item == null) continue;
            // A bare noun names a thing, not an order for it: only a clause that asks for the item (an order verb, a
            // retained share, or a possession question) raises a requirement. An earlier clause's verb stops here.
            Clause clause = clauseAt(clauses, byToken, i);
            boolean asks = possession || clause.keep() >= 0 || clause.requesting();
            if (!asks) continue;
            int count = countBefore(tokens, i);
            addNeed(items, seen, item, count, clause, possession);
            consumed[i] = true;
        }
        List<BuildNeed> builds = new ArrayList<>();
        List<String> structures = new ArrayList<>();
        if (joined.contains("build")) {
            for (String token : tokens) {
                if (STRUCTURES.contains(token) && !structures.contains(token)) structures.add(token);
            }
        }
        if (!structures.isEmpty()) {
            Set<String> parts = new LinkedHashSet<>();
            for (String token : tokens) {
                String part = PARTS.get(token);
                if (part != null) parts.add(part);
            }
            for (String structure : structures) builds.add(new BuildNeed(structure, parts));
        }
        if (items.isEmpty() && builds.isEmpty() && hasOrderVerb(tokens)) {
            unresolved.add(
                    "the order has no measurable item, quantity or structure; state the criteria the world can check");
        }
        return new OrderIntent(normalized, items, builds, unresolved, possession);
    }

    /**
     * One action of the line, with the recipient and retained share that belong to it. A connector (`and`, `then`,
     * `also`) starts a new action, except inside a phrase that joins the speakers ("you and me").
     */
    private record Clause(int first, int last, boolean requesting, boolean toOwner, boolean eachOfUs, int keep) {}

    /** The words that open a new action rather than continue the current one. */
    private static final Set<String> CONNECTORS = Set.of("and", "then", "also", "plus", "afterwards");

    /** Whether the connector at this position separates two actions rather than joining two nouns or speakers. */
    private static boolean startsClause(List<String> tokens, int index) {
        if (index == 0) return false;
        String cls = tokens.get(index);
        String next = index + 1 < tokens.size() ? tokens.get(index + 1) : "";
        String prev = tokens.get(index - 1);
        // "you and me", "both of us": a connector between pronouns names one recipient, not a new action.
        if (cls.equals("and") && (prev.equals("you") || prev.equals("both")) && next.equals("me")) return false;
        if (cls.equals("and") && prev.equals("you") && next.equals("i")) return false;
        // A connector between a number and an item ("2 and 4 oak logs") still separates actions, so only a pronoun
        // or a determiner join is special: every other connector closes the clause.
        return true;
    }

    private static List<Clause> clauses(List<String> tokens) {
        List<List<Integer>> ranges = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            if (CONNECTORS.contains(token) && startsClause(tokens, i)) {
                if (!current.isEmpty()) ranges.add(current);
                current = new ArrayList<>();
                continue;
            }
            current.add(i);
        }
        if (!current.isEmpty()) ranges.add(current);
        List<Clause> clauses = new ArrayList<>(ranges.size());
        for (List<Integer> range : ranges) {
            int first = range.getFirst();
            int last = range.getLast();
            List<String> words = tokens.subList(first, last + 1);
            String text = String.join(" ", words);
            boolean eachOfUs = text.contains("each of us")
                    || text.contains("both of us")
                    || text.contains("you and me")
                    || text.contains("for us");
            boolean toOwner = text.contains("give me")
                    || text.contains("bring me")
                    || text.contains("to me")
                    || text.contains("for me")
                    || text.contains("hand me")
                    || words.contains("deliver");
            int keep = -1;
            for (int i = 0; i < words.size() - 1; i++) {
                if (!words.get(i).equals("keep")) continue;
                Integer number = number(words.get(i + 1));
                if (number != null) {
                    keep = number;
                    break;
                }
            }
            boolean requesting = toOwner || keep >= 0 || hasClauseVerb(words);
            clauses.add(new Clause(first, last, requesting, toOwner, eachOfUs, keep));
        }
        return clauses;
    }

    /**
     * Which clause owns each word. A clause with no request of its own and one item word continues the previous
     * action, so "give me 2 bread and 4 oak logs" hands both over while "give me 2 bread and look at the stone"
     * leaves the stone alone. A trailing retained share with no item of its own is kept by the item action before it,
     * so "give me 3 bread and keep 2" reads as the owner receiving one loaf.
     */
    private static Clause[] clarify(List<Clause> clauses, List<String> tokens) {
        Clause[] byToken = new Clause[tokens.size()];
        for (int c = 0; c < clauses.size(); c++) {
            Clause clause = clauses.get(c);
            Clause effective = clause;
            if (!clause.requesting() && carriesItem(tokens, clause) && continuesList(tokens, clause)) {
                // An item list after a request ("give me 2 bread and 4 oak logs") is one action with several items.
                // A clause that opens with work of its own ("and look at the stone") asks for nothing instead.
                Clause before = c == 0 ? null : clauses.get(c - 1);
                if (before != null && before.requesting()) {
                    effective = new Clause(
                            clause.first(), clause.last(), true, before.toOwner(), before.eachOfUs(), before.keep());
                }
            }
            for (int i = clause.first(); i <= clause.last(); i++) byToken[i] = effective;
        }
        // A clause carrying only a retained share belongs to the item action it follows.
        for (int c = 1; c < clauses.size(); c++) {
            Clause clause = clauses.get(c);
            if (clause.requesting() && !clause.toOwner() && clause.keep() >= 0 && !carriesItem(tokens, clause)) {
                // Fold the kept share into the preceding item clause instead of creating an order of its own.
                Clause before = previousClause(byToken, clause.first());
                if (before != null && before.keep() < 0) {
                    Clause folded = new Clause(
                            before.first(), clause.last(), true, before.toOwner(), before.eachOfUs(), clause.keep());
                    for (int i = before.first(); i <= clause.last(); i++) byToken[i] = folded;
                }
            }
        }
        return byToken;
    }

    /** The clause owning the word before this index, skipping the connector that split the clauses. */
    private static Clause previousClause(Clause[] byToken, int index) {
        for (int i = index - 1; i >= 0; i--) {
            if (byToken[i] != null) return byToken[i];
        }
        return null;
    }

    /**
     * Whether a request-less clause with an item extends the request before it: it opens like a list (a number, a
     * determiner, an item name or a tool word), not like an action of its own.
     */
    private static boolean continuesList(List<String> tokens, Clause clause) {
        String first = tokens.get(clause.first());
        return number(first) != null
                || first.equals("a")
                || first.equals("an")
                || first.equals("the")
                || first.equals("some")
                || first.equals("more")
                || TOOL_SETS.containsKey(first)
                || itemId(tokens, clause.first()) != null;
    }

    /** A clause's own order verb; a verbless clause is a continuation, not a new request. */
    private static boolean hasClauseVerb(List<String> words) {
        for (String word : words) {
            if (ORDER_VERBS.contains(word)) return true;
        }
        return false;
    }

    /** Whether the clause names a measurable item, in either the plain or the set/tool form. */
    private static boolean carriesItem(List<String> tokens, Clause clause) {
        for (int i = clause.first(); i <= clause.last(); i++) {
            if (TOOL_SETS.containsKey(tokens.get(i)) || itemId(tokens, i) != null) return true;
        }
        return false;
    }

    /** The clause that owns a token, read through the word list so every token has one. */
    private static Clause clauseAt(List<Clause> clauses, Clause[] byToken, int index) {
        Clause clause = byToken[index];
        if (clause != null) return clause;
        // The token was the connector that split the clauses: it belongs to neither side, and the order's own
        // possession question is the only reading left. An empty clause asks nothing.
        return new Clause(index, index, false, false, false, -1);
    }

    private static void addNeed(
            List<ItemNeed> items, Set<String> seen, String item, int count, Clause clause, boolean possession) {
        if (items.size() >= MAX_ITEMS || !seen.add(item)) return;
        int owner;
        int companion;
        if (possession) {
            owner = count;
            companion = 0;
        } else if (clause.keep() >= 0) {
            companion = Math.min(clause.keep(), count);
            owner = Math.max(0, count - companion);
        } else if (clause.eachOfUs()) {
            owner = count;
            companion = count;
        } else if (clause.toOwner()) {
            owner = count;
            companion = 0;
        } else {
            owner = 0;
            companion = count;
        }
        if (owner == 0 && companion == 0) return;
        items.add(new ItemNeed(item, owner, companion));
    }

    private static boolean setWordNearby(List<String> tokens, int index) {
        for (int i = index + 1; i < Math.min(tokens.size(), index + 4); i++) {
            String next = tokens.get(i);
            if (next.equals("tool") || next.equals("tools") || next.equals("kit") || next.equals("set")) {
                return true;
            }
        }
        return false;
    }

    private static String itemId(List<String> tokens, int index) {
        String token = tokens.get(index);
        if (token.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return token;
        String plain = singular(token);
        if (PLAIN_ITEMS.containsKey(plain)) return PLAIN_ITEMS.get(plain);
        if ((plain.equals("log") || plain.equals("logs"))
                && index > 0
                && WOOD_LOGS.containsKey(tokens.get(index - 1))) {
            return WOOD_LOGS.get(tokens.get(index - 1));
        }
        if (WOOD_LOGS.containsKey(plain) && index + 1 < tokens.size()) {
            String next = singular(tokens.get(index + 1));
            if (next.equals("log") || next.equals("logs")) return WOOD_LOGS.get(plain);
        }
        return null;
    }

    private static String singular(String token) {
        if (token.endsWith("es") && token.length() > 3) return token.substring(0, token.length() - 2);
        if (token.endsWith("s") && token.length() > 2) return token.substring(0, token.length() - 1);
        return token;
    }

    private static int countBefore(List<String> tokens, int index) {
        for (int i = index - 1; i >= Math.max(0, index - 3); i--) {
            String token = tokens.get(i);
            if (token.equals("a") || token.equals("an") || token.equals("the")) continue;
            Integer number = number(token);
            if (number != null) return number;
            break;
        }
        return 1;
    }

    private static Integer number(String token) {
        if (token.matches("[0-9]{1,3}")) return Integer.parseInt(token);
        return switch (token) {
            case "one" -> 1;
            case "two" -> 2;
            case "three" -> 3;
            case "four" -> 4;
            case "five" -> 5;
            case "six" -> 6;
            case "seven" -> 7;
            case "eight" -> 8;
            case "nine" -> 9;
            case "ten" -> 10;
            case "eleven" -> 11;
            case "twelve" -> 12;
            case "twenty" -> 20;
            default -> null;
        };
    }

    private static boolean hasOrderVerb(List<String> tokens) {
        for (String token : tokens) {
            if (ORDER_VERBS.contains(token) || token.equals("build")) return true;
        }
        return false;
    }

    private static List<String> tokens(String text) {
        List<String> tokens = new ArrayList<>();
        for (String token : text.toLowerCase(Locale.ROOT).split("[^a-z0-9_:]+")) {
            if (!token.isBlank()) tokens.add(token);
        }
        return tokens;
    }

    public String text() {
        return text;
    }

    public List<ItemNeed> items() {
        return items;
    }

    public List<BuildNeed> builds() {
        return builds;
    }

    public List<String> unresolved() {
        return unresolved;
    }

    public boolean possession() {
        return possession;
    }

    public boolean recognised() {
        return !items.isEmpty() || !builds.isEmpty();
    }
}
