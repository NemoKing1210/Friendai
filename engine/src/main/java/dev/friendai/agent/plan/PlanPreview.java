package dev.friendai.agent.plan;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A short owner-facing summary of the typed proposal the server validated: resolved targets, chosen build parts and
 * the resources a costly step names. It is generated from the same plan tree that admission checks, never from the
 * model's prose.
 */
public final class PlanPreview {
    private static final int MAX_CHARS = 480;
    private static final int MAX_STEPS = 12;
    private static final List<String> BUILD_PARTS = List.of("floor", "walls", "roof", "entrance", "window");

    private PlanPreview() {}

    public static String summarize(PlanProposal proposal) {
        List<String> lines = lines(proposal);
        if (lines.isEmpty()) return "";
        String text = "Preview: " + String.join("; ", lines);
        return text.length() <= MAX_CHARS ? text : text.substring(0, MAX_CHARS).strip();
    }

    /** The bounded structured lines of the validated plan, one per action or branch, for the approval card. */
    public static List<String> lines(PlanProposal proposal) {
        if (proposal == null || proposal.plan() == null) return List.of();
        Counter counter = new Counter();
        List<String> rendered = render(proposal.plan().nodes(), counter);
        List<String> bounded = new ArrayList<>();
        int chars = 0;
        for (String line : rendered) {
            if (bounded.size() >= MAX_STEPS || chars >= MAX_CHARS) break;
            String clipped = line.length() <= MAX_CHARS - chars ? line : line.substring(0, MAX_CHARS - chars);
            bounded.add(clipped);
            chars += clipped.length();
        }
        return List.copyOf(bounded);
    }

    /**
     * Renders the tree recursively so a preview of an alternative or loop never reads as a straight line of
     * guaranteed actions: an action is its own entry, a conditional is {@code if <cond> then [..] else [..]}, and a
     * repeat is {@code repeat until <cond> (max N) [..]}. The same {@link #MAX_STEPS} action cap applies, so a large
     * tree truncates rather than growing; the caller still bounds the whole line by {@link #MAX_CHARS}.
     */
    private static List<String> render(List<PlanNode> nodes, Counter counter) {
        List<String> lines = new ArrayList<>();
        for (PlanNode node : nodes) {
            if (counter.actions >= MAX_STEPS) break;
            String line = renderNode(node, counter);
            if (!line.isBlank()) lines.add(line);
        }
        return lines;
    }

    private static String renderNode(PlanNode node, Counter counter) {
        return switch (node) {
            case PlanNode.Action action -> {
                String line = describe(action.step());
                if (!line.isBlank()) counter.actions++;
                yield line;
            }
            case PlanNode.Conditional conditional -> {
                String then = renderInline(conditional.thenNodes(), counter);
                String otherwise = conditional.elseNodes().isEmpty()
                        ? ""
                        : " else " + renderInline(conditional.elseNodes(), counter);
                yield "if " + conditional.condition().describe() + " then " + then + otherwise;
            }
            case PlanNode.Repeat repeat ->
                "repeat until " + repeat.until().describe() + " (max " + repeat.maxIterations() + ") "
                        + renderInline(repeat.body(), counter);
        };
    }

    private static String renderInline(List<PlanNode> nodes, Counter counter) {
        List<String> parts = new ArrayList<>();
        for (PlanNode node : nodes) {
            if (counter.actions >= MAX_STEPS) break;
            String part = renderNode(node, counter);
            if (!part.isBlank()) parts.add(part);
        }
        return "[" + String.join(", ", parts) + "]";
    }

    /** The number of action descriptions rendered so far, shared across nested arms and repeat bodies. */
    private static final class Counter {
        int actions;
    }

    private static String describe(QueuedStep step) {
        JsonObject args = step.args();
        StringBuilder text = new StringBuilder(step.tool());
        if (args.has("item") && args.get("item").isJsonPrimitive()) {
            text.append(' ').append(args.get("item").getAsString());
        }
        if (args.has("count") && args.get("count").isJsonPrimitive()) {
            text.append(" x").append(args.get("count").getAsInt());
        }
        if (hasCoordinates(args)) {
            if ("take_items".equals(step.tool()) || "check_container".equals(step.tool())) {
                text.append(" source chest at ");
            } else if ("store_items".equals(step.tool())) {
                text.append(" target chest at ");
            } else {
                text.append(" at ");
            }
            text.append(args.get("x").getAsInt())
                    .append(' ')
                    .append(args.get("y").getAsInt())
                    .append(' ')
                    .append(args.get("z").getAsInt());
        }
        if (args.has("parts") && args.get("parts").isJsonArray()) {
            JsonArray parts = args.getAsJsonArray("parts");
            Set<String> chosen = new LinkedHashSet<>();
            for (JsonElement part : parts) {
                if (part.isJsonPrimitive()) chosen.add(part.getAsString());
            }
            if (!chosen.isEmpty()) {
                text.append(" parts ").append(String.join(", ", chosen));
                List<String> excluded = new ArrayList<>();
                for (String known : BUILD_PARTS) {
                    if (!chosen.contains(known)) excluded.add(known);
                }
                if (!excluded.isEmpty()) text.append(" excluding ").append(String.join(", ", excluded));
            }
        }
        if (args.has("structure") && args.get("structure").isJsonPrimitive()) {
            text.append(" structure ").append(args.get("structure").getAsString());
        }
        if (args.has("material") && args.get("material").isJsonPrimitive()) {
            text.append(" material ").append(args.get("material").getAsString());
        }
        return text.toString();
    }

    private static boolean hasCoordinates(JsonObject args) {
        return args.has("x")
                && args.has("y")
                && args.has("z")
                && args.get("x").isJsonPrimitive()
                && args.get("y").isJsonPrimitive()
                && args.get("z").isJsonPrimitive();
    }
}
