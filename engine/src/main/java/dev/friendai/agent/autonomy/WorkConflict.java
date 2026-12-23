package dev.friendai.agent.autonomy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Refuses autonomous work the queue already holds: the same tool aimed at the same target. A second copy would
 * only repeat what is queued or running, so free time leaves it to the work that is already there. Counts, radii and
 * other amounts are ignored: the target is what matters, not how much of it one step asks for.
 *
 * <p>A target is usually a place name, and a name only means something inside one owner's place book: "home" is a
 * different block for every owner. When both sides can be resolved to a {@link Site}, the block is what is compared;
 * a name that resolves nowhere on either side keeps the string comparison it always had.
 */
public final class WorkConflict {
    /** Arguments that name what a step works on, most specific first. */
    private static final List<String> TARGET_KEYS =
            List.of("name", "place", "item", "block", "target", "entity", "recipe", "generator");

    /** One block a job works on, in a dimension, so two owners' books can be compared in world terms. */
    public record Site(String dimension, int x, int y, int z) {
        public Site {
            dimension = dimension == null ? "" : dimension.strip();
        }
    }

    /** Resolves one companion's arguments through that companion's own records; {@code null} when nothing is known. */
    @FunctionalInterface
    public interface SiteLookup {
        Site siteOf(String tool, JsonObject args);
    }

    /** Another companion's live jobs, with the lookup that resolves its own names in its own place book. */
    public record OtherQueue(List<Job> jobs, SiteLookup siteOf) {
        public OtherQueue {
            jobs = jobs == null ? List.of() : jobs;
        }
    }

    private WorkConflict() {}

    /**
     * The first candidate step the queue already holds as a live job, described as {@code tool target}, or empty
     * when nothing in the queue is equivalent. Names are compared as text: use {@link #duplicate(List, SiteLookup,
     * List)} when the queue's owner can resolve them.
     */
    public static Optional<String> duplicate(List<Job> jobs, List<ReflexStep> steps) {
        return match(jobs, null, steps, null);
    }

    /**
     * The first candidate step {@code jobs} already holds as a live job, with both sides resolved through
     * {@code siteOf}; {@code null} keeps the plain text comparison.
     */
    public static Optional<String> duplicate(List<Job> jobs, SiteLookup siteOf, List<ReflexStep> steps) {
        return match(jobs, siteOf, steps, siteOf);
    }

    /**
     * Both sides of the comparison, each resolved in the book that owns it: a job through its own owner's records,
     * a candidate step through the records of the companion that would start it.
     */
    private static Optional<String> match(
            List<Job> jobs, SiteLookup jobSites, List<ReflexStep> steps, SiteLookup stepSites) {
        if (jobs == null || jobs.isEmpty() || steps == null) {
            return Optional.empty();
        }
        for (ReflexStep step : steps) {
            for (Job job : jobs) {
                if (JobQueue.terminal(job) || !comparable(job.tool(), step.tool())) {
                    continue;
                }
                if (acquisition(job.tool()) && acquisition(step.tool())) {
                    Set<String> heldItems = requestedItems(job.args());
                    Set<String> wantedItems = requestedItems(step.args());
                    if (!heldItems.isEmpty()
                            && !wantedItems.isEmpty()
                            && !Collections.disjoint(heldItems, wantedItems)) {
                        return Optional.of(describe(step.tool(), job.args(), jobSites));
                    }
                    continue;
                }
                if (sameTarget(step.tool(), job.args(), jobSites, step.args(), stepSites)) {
                    return Optional.of(describe(step.tool(), job.args(), jobSites));
                }
            }
        }
        return Optional.empty();
    }

    /** Single-item and batch acquisition are one family for duplicate checks. */
    private static boolean comparable(String leftTool, String rightTool) {
        return leftTool.equals(rightTool) || (acquisition(leftTool) && acquisition(rightTool));
    }

    private static boolean acquisition(String tool) {
        return "obtain_item".equals(tool) || "obtain_items".equals(tool);
    }

    /**
     * A step the owner's queue does not hold but another companion's queue does. Owners never share a queue, so this
     * is the cross-companion half of the duplicate guard: the same tree, place or build is not worked twice. Each
     * queue is read through its own owner's records, so one owner's "home" is compared with another's by block, not
     * by name; a step that names nothing resolvable is still free work.
     */
    public static Optional<String> duplicateAcross(
            List<Job> own, List<OtherQueue> otherQueues, SiteLookup ownSiteOf, List<ReflexStep> steps) {
        Optional<String> ownHeld = duplicate(own, ownSiteOf, steps);
        if (ownHeld.isPresent()) {
            return ownHeld;
        }
        // Resolving one owner's names is a place-book lookup: only the steps that can be compared are resolved.
        List<ReflexStep> scoped = steps.stream()
                .filter(step -> !target(step.args()).isBlank() || known(ownSiteOf, step))
                .toList();
        if (scoped.isEmpty()) {
            return Optional.empty();
        }
        for (OtherQueue queue : otherQueues) {
            Optional<String> held = match(queue.jobs(), queue.siteOf(), scoped, ownSiteOf);
            if (held.isPresent()) {
                return held;
            }
        }
        return Optional.empty();
    }

    private static boolean known(SiteLookup lookup, ReflexStep step) {
        return lookup != null && lookup.siteOf(step.tool(), step.args()) != null;
    }

    /** What a step's arguments point at, or empty when the tool works on nothing nameable. */
    public static String target(JsonObject args) {
        if (args == null) {
            return "";
        }
        for (String key : TARGET_KEYS) {
            JsonElement value = args.get(key);
            if (value == null || value.isJsonNull()) {
                continue;
            }
            String text = value.isJsonPrimitive() ? value.getAsString() : value.toString();
            if (!text.isBlank()) {
                return text;
            }
        }
        JsonElement batch = args.get("items");
        if (batch != null && batch.isJsonArray()) {
            return String.join(", ", itemIds(batch.getAsJsonArray()));
        }
        return "";
    }

    /** How a held job is named to the owner: its target, or the block it works at when it has no name. */
    private static String describe(String tool, JsonObject args, SiteLookup siteOf) {
        String target = target(args);
        if (!target.isBlank()) {
            return tool + " " + target;
        }
        Site site = siteOf == null ? null : siteOf.siteOf(tool, args);
        if (site == null) {
            return tool;
        }
        String block = site.x() + " " + site.y() + " " + site.z();
        return site.dimension().isEmpty() ? tool + " at " + block : tool + " at " + block + " in " + site.dimension();
    }

    /**
     * Two steps of the same tool work on the same target. A requested item set is a set: a batch request collides with
     * another request when the two share at least one item id, so an unrelated item is still free work. Every other
     * tool keeps the single-target comparison it had, unless both sides resolve to a site: the same block through two
     * owners' books is the same work, and two blocks are not.
     */
    private static boolean sameTarget(
            String tool, JsonObject left, SiteLookup leftSites, JsonObject right, SiteLookup rightSites) {
        Set<String> leftItems = requestedItems(left);
        Set<String> rightItems = requestedItems(right);
        if (!leftItems.isEmpty() && !rightItems.isEmpty()) {
            return !Collections.disjoint(leftItems, rightItems);
        }
        Site leftSite = site(leftSites, tool, left);
        Site rightSite = site(rightSites, tool, right);
        if (leftSite != null && rightSite != null) {
            return leftSite.equals(rightSite);
        }
        if (leftSite != null || rightSite != null) {
            // Only one side is known in world terms: a name proves nothing about the other owner's book.
            return false;
        }
        return target(left).equals(target(right));
    }

    private static Site site(SiteLookup lookup, String tool, JsonObject args) {
        return lookup == null ? null : lookup.siteOf(tool, args);
    }

    /**
     * The item ids a step requests through the single-item or the batch form, or empty when it names neither. A
     * higher-precedence target key keeps its existing single-target identity.
     */
    private static Set<String> requestedItems(JsonObject args) {
        if (args == null) {
            return Set.of();
        }
        JsonElement batch = args.get("items");
        JsonElement single = args.get("item");
        boolean hasBatch = batch != null && batch.isJsonArray();
        boolean hasSingle = single != null
                && single.isJsonPrimitive()
                && !single.getAsString().isBlank();
        if (!hasBatch && !hasSingle) {
            return Set.of();
        }
        for (String key : TARGET_KEYS) {
            if (key.equals("item")) {
                break;
            }
            JsonElement value = args.get(key);
            if (value != null
                    && !value.isJsonNull()
                    && !(value.isJsonPrimitive() && value.getAsString().isBlank())) {
                return Set.of();
            }
        }
        Set<String> ids = new TreeSet<>();
        if (hasSingle) {
            ids.add(single.getAsString());
        }
        if (hasBatch) {
            ids.addAll(itemIds(batch.getAsJsonArray()));
        }
        return ids;
    }

    private static Set<String> itemIds(JsonArray items) {
        Set<String> ids = new TreeSet<>();
        for (JsonElement entry : items) {
            if (entry == null || !entry.isJsonObject()) {
                continue;
            }
            JsonElement item = entry.getAsJsonObject().get("item");
            if (item != null && item.isJsonPrimitive() && !item.getAsString().isBlank()) {
                ids.add(item.getAsString());
            }
        }
        return ids;
    }
}
