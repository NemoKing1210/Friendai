package dev.friendai.execution;

import dev.friendai.agent.coordination.TeamObjective;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Whether a finished branch's work result proves the effect its branch asked for.
 *
 * <p>A terminal disposition says how the work ended; only a receipt says what it actually changed. A gather, craft or
 * deliver branch is credited from the measured lines of a matching evidence kind and item, never from the requested
 * amount. A branch whose tool is not a quantity tool (a build, a delivery to the owner, an observation) is credited
 * from a successful disposition and no claimed quantities, so an unproven number never advances a dependent branch.
 *
 * <p>The check is pure and bounded: it reads the branch specification, the receipt and the disposition, and returns
 * one typed verdict for the settlement and the diagnostics.
 */
public final class BranchEvidence {
    /** Why a branch's reported effect does or does not count. */
    public enum Verdict {
        /** The branch asked for a measured quantity and the receipt proves at least that many. */
        COMPLETE,
        /** The receipt proves some of the requested quantity; the branch stays incomplete at that amount. */
        PARTIAL,
        /** The branch's tool is not a quantity tool, so a clean success is the evidence. */
        EFFECT_CONFIRMED,
        /** The task failed or was cancelled; no quantity above zero can be credited. */
        FAILED,
        /** The receipt is absent, measured zero, or about another item, so nothing may advance. */
        NO_EVIDENCE
    }

    /** One verified amount for the branch: the item the receipt named and the count it proved. */
    public record Evidence(Verdict verdict, String itemId, int verified, int requested, String note) {
        public Evidence {
            itemId = itemId == null ? "" : itemId;
            verified = Math.max(0, verified);
            requested = Math.max(0, requested);
            note = note == null ? "" : note;
        }

        public boolean advances() {
            return verdict == Verdict.COMPLETE || verdict == Verdict.PARTIAL || verdict == Verdict.EFFECT_CONFIRMED;
        }
    }

    private BranchEvidence() {}

    /**
     * Whether one finished branch is proven by its work result.
     *
     * @param branchRole the branch role, so the evidence kind a role expects is checked
     * @param requested the quantity the branch asked for; zero for a branch with no quantity
     * @param tool the task tool that ran the branch
     * @param expectedItem the item the branch asked for, as a canonical id, or empty when its arguments name none
     * @param success whether the terminal disposition was success
     * @param workResult the measured receipt, when the task reported one
     */
    public static Evidence of(
            TeamObjective.Role branchRole,
            int requested,
            String tool,
            String expectedItem,
            boolean success,
            java.util.Optional<TaskWorkResult> workResult) {
        if (!success) {
            return new Evidence(Verdict.FAILED, "", 0, requested, "the branch did not finish successfully");
        }
        if (requested <= 0 || !quantitative(tool)) {
            // A build, an interaction or a delivery has no countable line of its own; a successful disposition is
            // all the receipt the branch can give, and it must not be read as any quantity.
            return new Evidence(Verdict.EFFECT_CONFIRMED, "", requested, requested, "");
        }
        TaskWorkResult.Evidence wanted = evidenceFor(branchRole);
        String item = expectedItem == null ? "" : expectedItem.strip().toLowerCase(Locale.ROOT);
        List<TaskWorkResult.Line> matching = new ArrayList<>();
        for (TaskWorkResult.Line line : workResult.map(TaskWorkResult::lines).orElse(List.of())) {
            if (line.evidence() == wanted) matching.add(line);
        }
        if (matching.isEmpty()) {
            return new Evidence(
                    Verdict.NO_EVIDENCE, item, 0, requested, "no " + wanted.label() + " receipt was reported");
        }
        // The most the branch can be credited: only lines that name the branch's own item count, so a shared receipt
        // cannot move quantity from one item to another.
        int verified = 0;
        for (TaskWorkResult.Line line : matching) {
            String lineItem = line.itemId().toLowerCase(Locale.ROOT);
            if (!item.isEmpty() && !lineItem.equals(item)) continue;
            verified += line.verified();
        }
        if (verified <= 0) {
            return new Evidence(Verdict.NO_EVIDENCE, item, 0, requested, "the receipt measured no effect");
        }
        Verdict verdict = verified >= requested ? Verdict.COMPLETE : Verdict.PARTIAL;
        return new Evidence(verdict, item, verified, requested, "");
    }

    /**
     * The quantity a branch's arguments ask for: a direct {@code count}, or the summed counts in an
     * {@code obtain_items} batch. Zero when the arguments name no quantity.
     */
    public static int requestedCount(com.google.gson.JsonObject args) {
        if (args == null) return 0;
        com.google.gson.JsonElement count = args.get("count");
        if (count != null
                && count.isJsonPrimitive()
                && count.getAsJsonPrimitive().isNumber()) {
            return Math.max(0, count.getAsInt());
        }
        com.google.gson.JsonElement items = args.get("items");
        if (items != null && items.isJsonArray()) {
            int total = 0;
            for (com.google.gson.JsonElement entry : items.getAsJsonArray()) {
                if (!entry.isJsonObject()) continue;
                com.google.gson.JsonElement itemCount = entry.getAsJsonObject().get("count");
                total += itemCount != null
                                && itemCount.isJsonPrimitive()
                                && itemCount.getAsJsonPrimitive().isNumber()
                        ? Math.max(0, itemCount.getAsInt())
                        : 1;
            }
            return total;
        }
        return 0;
    }

    /** The item a branch asked for, from its own arguments, or empty when they name none. */
    public static String expectedItem(com.google.gson.JsonObject args) {
        if (args == null) return "";
        for (String key : List.of("item", "type", "block", "resource")) {
            var value = args.get(key);
            if (value != null
                    && value.isJsonPrimitive()
                    && value.getAsJsonPrimitive().isString()) {
                String text = value.getAsString().strip().toLowerCase(Locale.ROOT);
                if (!text.isEmpty()) return text;
            }
        }
        return "";
    }

    /** The evidence a role's own work produces: gathering is carried, handing over is delivered, and so on. */
    public static TaskWorkResult.Evidence evidenceFor(TeamObjective.Role role) {
        if (role == null) return TaskWorkResult.Evidence.CARRIED;
        return switch (role) {
            case GATHER, CRAFT, BUILD -> TaskWorkResult.Evidence.CARRIED;
            case DELIVER -> TaskWorkResult.Evidence.HANDED_OVER;
            case PROTECT -> TaskWorkResult.Evidence.PICKED_UP;
        };
    }

    /**
     * Whether a tool reports a countable receipt. A build, an interaction or a handover has no line of its own, so it
     * is verified by its disposition rather than by a number it did not produce.
     */
    public static boolean quantitative(String tool) {
        String name = tool == null ? "" : tool.strip().toLowerCase(Locale.ROOT);
        return switch (name) {
            case "obtain_item",
                    "obtain_items",
                    "craft_item",
                    "smelt_items",
                    "cook_food",
                    "collect_smelted",
                    "mine_blocks",
                    "mine_block_at",
                    "fell_tree",
                    "excavate",
                    "pickup_items",
                    "farm",
                    "tend_farm",
                    "establish_farm",
                    "give_items",
                    "share_items",
                    "trade_item",
                    "barter" -> true;
            default -> false;
        };
    }
}
