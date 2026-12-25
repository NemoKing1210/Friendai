package dev.friendai.agent.plan;

import dev.friendai.agent.goal.Criterion;
import java.util.function.UnaryOperator;

/** The two prompts of a planner call. English, LLM-facing, never shown to the player. */
public final class PlannerPrompt {
    private PlannerPrompt() {}

    public static String system() {
        return "You plan work for a Minecraft companion. Answer with one JSON object and nothing else, no markdown.\n"
                + "Shape: {\"rationale\": \"one sentence\", \"expected_outcome\": \"what will be true when it works\", \"steps\": [plan nodes]}.\n"
                + "- Keep the JSON compact: rationale at most 15 words, expected_outcome at most 20 words, stage.objective at most 12 words, and each condition or string argument at most 120 characters. Omit optional arguments and prose, and never restate the goal, tool schemas or world facts. Aim for the whole reply under 2000 tokens; a reply over 12,000 characters or 3,200 output tokens is rejected. Return only the smallest next stage (normally 1 to 4 actions, at most 8) and never include a later stage.\n"
                + "Rules:\n"
                + "- A plan node is an action {tool,args}, a conditional {when: condition, then: [nodes], else: [nodes]}, or a repeat {repeat: {steps: [nodes], until: condition, max_iterations: 1..64}}. Omit else for an empty branch.\n"
                + "- Use only the tools listed under Tools, and give every required argument. args may be a JSON object or a JSON object string.\n"
                + "- Enum values are closed: copy an exact allowed value and casing from that tool's schema; never invent synonyms. For equip_item, slot is mainhand, offhand, head, chest, legs or feet. For obtain_item, scope is local or expedition. For craft_item, station is only the optional keep-or-take policy for a station it places itself, not a station type.\n"
                + "- Conditions use a type field. Example: {\"type\":\"not\",\"condition\":{\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":16}}. all_of/any_of use {\"type\":\"all_of\",\"conditions\":[condition,...]} with 1..8 children.\n"
                + "- Other existing conditions, with their exact fields, JSON types and required flags, are: "
                + conditions()
                + ". A condition may carry only its listed fields and the listed JSON type; invalid arguments are rejected. Nesting is limited to 8.\n"
                + "- Keep the worst-case action count within the supplied queue limit; normalized plans are limited to 49152 characters and each args object to 8192 characters. Every repeat needs a cap.\n"
                + "- Plan one bounded stage of the objective at a time: the smallest next chunk that ends at a result the world can check, not the whole objective in one plan. Later stages are planned after this one is verified. Each step is one tool call, so use a composite tool once (obtain_items, mine_blocks with a count, craft_item with a count) instead of one step per item. Do not split one materials run across steps.\n"
                + "- Name the stage this plan completes with \"stage\": {\"objective\": \"one short sentence\", \"done_when\": <condition>}. done_when uses one of has_item, inventory_space, handed_over, picked_up, possesses, delivered, block_at, block_within or dimension (or all_of/any_of/not of them). The stage advances only when the world confirms that condition.\n"
                + "- When the next stage cannot be planned from the facts given (missing tool, unknown place, needs the owner's decision), answer with {\"blocker\": \"what is missing\"} and no steps instead of guessing.\n"
                + "- For an owner order with several finished items, use one obtain_items action for the batch; set each count to the owner share plus the number the companion must retain. Then queue one give_items action per exact item for the authenticated owner, with count, retain and strict=true.\n"
                + "- Goal criteria cover each requested item, quantity, recipient and retained count. A handover drop is not proof that the owner picked it up.\n"
                + "- Prefer obtain_item over hand-written gathering chains.\n"
                + "- obtain_item and obtain_items count is the total amount the companion must hold after the step, not the missing shortfall: if a craft needs 3 cobblestone and 1 is carried, ask obtain_item for 3, not 2.\n"
                + "- For a standing tree, plan one fell_tree with the tree's log type; never plan mine_blocks or mine_block_at per log.\n"
                + "- For a stock of wood, omit fell_tree limit so whole trees are felled; never repeat a one-log fell_tree climb. Set a repeat's until on the measured carried count (has_item) and give it enough max_iterations for the remaining logs.\n"
                + "- fell_tree near is only me or place:<remembered name>; omit it to search around the companion. Never use a block or item id for near.\n"
                + "- Stone and ores need the right pickaxe; obtain_item plans that tool chain. Never plan mine_blocks for a hard block before the companion has a suitable pickaxe.\n"
                + "- Use a conditional for a world-checkable branch and repeat/until for bounded retry work; the server chooses branches deterministically.\n"
                + "- Lessons list what already failed or was tried: do not repeat an approach that failed; choose a different one.\n"
                + "- When an action needs a carried item, state it with a has_item condition or guard instead of inventing a gathering chain; a missing guarded item can be repaired once.\n"
                + "- If a failure is described, plan only the work that remains and fix its cause first.\n"
                + "- Remembered resource locations are historical evidence, not guaranteed supply.\n"
                + "- A reference in the goal (an ordinal, \"that design\", \"there\") is resolved only from the dialogue, the remembered facts and the current observation. Use the evidence that is listed; if it does not settle the reference, answer with a short question for the player instead of inventing a target.\n"
                + "- Never invent tools, items or coordinates that the inputs do not support.";
    }

    /**
     * One line per guard type derived from the same metadata {@link dev.friendai.execution.queue.Guard#field} owns, so
     * the planner sees every condition the parser and runtime accept and the list can never drift from the code.
     */
    private static String conditions() {
        var rows = new java.util.ArrayList<String>();
        for (var field : dev.friendai.execution.queue.Guard.fieldVocabulary()) {
            String type = field.type();
            if (type.equals("all_of") || type.equals("any_of") || type.equals("not")) continue; // already described
            var extras = new java.util.ArrayList<String>();
            java.util.Set<String> integerKeys = field.integerKeys();
            for (String key : field.keys()) {
                if (key.equals("type")) continue;
                String jsonType = integerKeys.contains(key) ? "int" : "string";
                String requirement = field.requiredStrings().contains(key)
                                || field.requiredIntegers().contains(key)
                        ? " required"
                        : " optional";
                extras.add(key + ":" + jsonType + requirement);
            }
            java.util.Collections.sort(extras);
            rows.add(extras.isEmpty() ? type + " (no fields)" : type + " (" + String.join(", ", extras) + ")");
        }
        return String.join("; ", rows);
    }

    /** One internally consistent flat grammar for a started-plan replacement, without tree-node instructions. */
    private static String actionsSystem(PlanShape shape) {
        String tree = system();
        StringBuilder flat = new StringBuilder();
        for (String line : tree.split("\n")) {
            String lower = line.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("conditional") || lower.contains("repeat") || lower.contains("plan node is an action")) {
                continue;
            }
            if (line.startsWith("Shape:")) {
                flat.append(
                        "Shape: {\"rationale\": \"one sentence\", \"expected_outcome\": \"what will be true when it works\", \"steps\": [flat actions]}.\n");
                continue;
            }
            flat.append(line).append('\n');
        }
        flat.append("- ").append(shape.promptLine()).append('\n');
        return flat.toString().stripTrailing();
    }

    public static String system(PlannerInput input) {
        // A repair of a started plan commits through a flat replacement, so the model is told that shape before it
        // answers instead of spending a round trip on a tree the commit is guaranteed to refuse.
        String rules = input.shape() == PlanShape.TREE ? system() : actionsSystem(input.shape());
        var protocol = new dev.friendai.agent.prompt.SkillPromptSection("planner-protocol", rules, Integer.MAX_VALUE);
        var context = new dev.friendai.agent.prompt.TurnContext(
                new dev.friendai.agent.turn.Persona("", "", "auto"),
                "",
                null,
                "",
                dev.friendai.agent.turn.TurnKind.EVENT,
                "",
                java.util.List.of(),
                "",
                "",
                "",
                input.instructions());
        return new dev.friendai.agent.prompt.PromptAssembler(java.util.List.of(protocol), input.promptBudget())
                .assemble(context);
    }

    /** @param redact removes configured secrets from the text before it leaves the server */
    public static String user(PlannerInput in, UnaryOperator<String> redact) {
        StringBuilder out = new StringBuilder("Goal: ").append(in.goal().text()).append('\n');
        if (!in.pendingNodePath().isBlank()) {
            out.append("Pending action: ").append(in.pendingNodePath()).append('\n');
        }
        if (!in.goal().criteria().isEmpty()) {
            out.append("Done when:\n");
            for (Criterion c : in.goal().criteria()) {
                out.append("- ").append(c.text()).append('\n');
            }
        }
        if (in.goal().stage() != null) {
            out.append("Current stage: ")
                    .append(in.goal().stage().objective())
                    .append(" (done when: ")
                    .append(in.goal().stage().doneWhen().describe())
                    .append(")\n");
        }
        out.append("World:\n").append(in.world()).append('\n');
        if (!in.dialogue().isEmpty()) {
            out.append("Dialogue so far, oldest first:\n");
            for (String line : in.dialogue()) {
                out.append("- ").append(line).append('\n');
            }
        }
        if (!in.remembered().isBlank()) {
            out.append("What you remember about the owner and this world:\n")
                    .append(in.remembered())
                    .append('\n');
        }
        if (!in.verified().isEmpty()) {
            out.append("Already verified by earlier tasks:\n");
            for (int i = 0; i < Math.min(8, in.verified().size()); i++) {
                out.append("- ").append(in.verified().get(i)).append('\n');
            }
        }
        if (!in.knowledge().isBlank()) {
            out.append("Known places and resources:\n").append(in.knowledge()).append('\n');
        }
        in.queueState()
                .ifPresent(queue -> out.append("Current queue:\n").append(queue).append('\n'));
        if (!in.lessons().isEmpty()) {
            out.append("Lessons so far:\n");
            in.lessons().forEach(l -> out.append("- ").append(l).append('\n'));
        }
        if (!in.failure().isBlank()) {
            out.append("What just failed:\n").append(in.failure()).append('\n');
        }
        out.append("Tools:\n").append(in.toolDigest());
        return redact.apply(out.toString());
    }
}
