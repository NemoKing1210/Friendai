package dev.friendai.agent.plan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import dev.friendai.execution.queue.PlanCodec;
import dev.friendai.execution.tool.QueueParser;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/** Turns the planner's text into a validated {@link PlanProposal}, or the failure that rejected it. */
public final class PlannerParser {
    static final int MAX_NOTE = 240;
    /** The compact planner reply bound: roughly 3,200 output tokens / 12,000 characters. */
    static final int MAX_REPLY_TOKENS = 3200;

    static final int MAX_REPLY_CHARS = 12_288;
    static final int MAX_COMPACT_ACTIONS = 8;
    private static final Gson STRICT =
            new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private PlannerParser() {}

    public record Parsed(Optional<PlanProposal> proposal, List<String> errors, PlanFailure failure) {
        public boolean ok() {
            return proposal.isPresent();
        }
    }

    /**
     * @param schemas the schemas of the tools the requester may plan with; any other tool is an error
     * @param allTools every plannable tool name the requester may use before this occasion's scoping, so a real tool
     *     outside the scope is reported as known but unusable while only a genuinely unknown name is reported as
     *     unknown
     */
    public static Parsed parse(
            String modelText,
            Map<String, JsonObject> schemas,
            Set<String> allTools,
            int maxSteps,
            int maxArgs,
            int maxTotal) {
        return parse(modelText, schemas, Map.of(), allTools, maxSteps, maxArgs, maxTotal);
    }

    /**
     * @param schemas the schemas of the tools the requester may plan with; any other tool is an error
     * @param normalizers the documented argument aliases of those tools, keyed by tool name
     * @param allTools every plannable tool name, so an unknown name is reported as unknown
     */
    public static Parsed parse(
            String modelText,
            Map<String, JsonObject> schemas,
            Map<String, UnaryOperator<JsonObject>> normalizers,
            Set<String> allTools,
            int maxSteps,
            int maxArgs,
            int maxTotal) {
        return parse(modelText, schemas, normalizers, allTools, maxSteps, maxArgs, maxTotal, PlanShape.TREE);
    }

    /**
     * @param shape what this occasion can commit; an action-only replacement rejects a tree here, where the reply is
     *     parsed, instead of at the commit that is guaranteed to refuse it
     */
    public static Parsed parse(
            String modelText,
            Map<String, JsonObject> schemas,
            Map<String, UnaryOperator<JsonObject>> normalizers,
            Set<String> allTools,
            int maxSteps,
            int maxArgs,
            int maxTotal,
            PlanShape shape) {
        if (modelText != null && modelText.length() > MAX_REPLY_CHARS)
            return failed(
                    PlanFailure.Code.TOO_LARGE,
                    "reply exceeds " + MAX_REPLY_CHARS + " characters; return the smallest next stage under "
                            + MAX_REPLY_TOKENS + " output tokens");
        if (modelText == null || modelText.isBlank())
            return failed(PlanFailure.Code.EMPTY_REPLY, "reply contains no answer text");
        JsonElement extracted;
        try {
            extracted = extract(modelText);
        } catch (RuntimeException e) {
            return failed(PlanFailure.Code.BROKEN_JSON, e.getMessage());
        }
        if (extracted == null) {
            return failed(PlanFailure.Code.NO_JSON, "reply has no JSON object or steps array");
        }
        JsonObject root = extracted.isJsonArray() ? steps(extracted.getAsJsonArray()) : extracted.getAsJsonObject();
        // A typed blocker result says what is missing for the next stage; it queues nothing, even beside steps.
        String blocker = note(root, "blocker");
        if (!blocker.isEmpty()) {
            PlanFailure failure = new PlanFailure(PlanFailure.Code.BLOCKED, blocker, 1);
            return new Parsed(Optional.empty(), List.of("blocker: " + blocker), failure);
        }
        if (!root.has("steps") || !root.get("steps").isJsonArray()) {
            return failed(PlanFailure.Code.STEPS_INVALID, "the object needs a \"steps\" array");
        }
        JsonArray steps = normalize(root.getAsJsonArray("steps"));
        QueueParser.PlanResult parsed =
                QueueParser.parsePlan(steps, schemas, normalizers, allTools, maxSteps, maxArgs, maxTotal);
        if (!parsed.ok()) {
            // An over-long reply is the one TOO_LARGE case left; a plan that broke a queue cap names the cap and its
            // observed and allowed values instead of being lumped in with it.
            // Only a plan whose every error is a cap overrun is a limit failure; a rejected step stays a rejected step
            // even when the same plan also had oversized arguments.
            boolean limit = !parsed.limits().isEmpty()
                    && parsed.errors().size() == parsed.limits().size();
            Map<String, String> facts = Map.of();
            if (limit) {
                QueueParser.LimitViolation first = parsed.limits().getFirst();
                facts = Map.of(
                        "limitKind", first.name(),
                        "observed", Long.toString(first.observed()),
                        "limit", Long.toString(first.limit()));
            }
            return new Parsed(
                    Optional.empty(),
                    parsed.errors(),
                    new PlanFailure(
                            limit ? PlanFailure.Code.LIMIT_EXCEEDED : PlanFailure.Code.STEPS_INVALID,
                            String.join("; ", parsed.errors()),
                            1,
                            facts));
        }
        if (!shape.admits(parsed.plan())) {
            return new Parsed(
                    Optional.empty(),
                    List.of(shape.refusal(parsed.plan()).orElseThrow()),
                    new PlanFailure(
                            PlanFailure.Code.STEPS_INVALID,
                            shape.refusal(parsed.plan()).orElseThrow(),
                            1));
        }
        // The proposal carries the canonical tree the parser validated, so its wire steps have the documented aliases
        // already applied; a later consumer sees the same arguments as the plan and the queue.
        dev.friendai.agent.goal.GoalStage stage = null;
        if (root.has("stage") && !root.get("stage").isJsonNull()) {
            if (!root.get("stage").isJsonObject()) {
                return failedStage("stage must be an object with objective and done_when");
            }
            Optional<dev.friendai.agent.goal.GoalStage> checked =
                    dev.friendai.agent.goal.GoalStage.fromJson(root.getAsJsonObject("stage"));
            if (checked.isEmpty()) {
                return failedStage(
                        "stage needs a short objective and a live done_when fact (has_item, inventory_space, "
                                + "handed_over, picked_up, possesses, delivered, block_at, block_within or dimension)");
            }
            stage = checked.get();
        }
        return new Parsed(
                Optional.of(new PlanProposal(
                        parsed.plan(),
                        PlanCodec.toJson(parsed.plan()),
                        note(root, "rationale"),
                        note(root, "expected_outcome"),
                        0,
                        "",
                        null,
                        stage)),
                List.of(),
                null);
    }

    /**
     * Fenced or chatty replies are tolerated: the whole text, a fenced object, a bare array of steps or an object
     * followed by an example all yield the container the model meant.
     */
    static JsonElement extract(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        JsonElement whole = tryParse(trimmed);
        if (whole != null && (whole.isJsonObject() || whole.isJsonArray())) {
            return whole;
        }
        JsonElement firstObject = null;
        JsonElement firstArray = null;
        RuntimeException firstError = null;
        for (int i = 0; i < text.length(); i++) {
            char open = text.charAt(i);
            if (open != '{' && open != '[') {
                continue;
            }
            String container = balanced(text, i, open, open == '{' ? '}' : ']');
            JsonElement candidate;
            try {
                candidate = STRICT.fromJson(container, JsonElement.class);
            } catch (RuntimeException e) {
                if (firstError == null) firstError = e;
                // Never salvage a nested action from a broken outer plan.
                i += container.length() - 1;
                continue;
            }
            i += container.length() - 1;
            if (candidate.isJsonObject()) {
                if (candidate.getAsJsonObject().has("steps")) {
                    return candidate;
                }
                if (firstObject == null) {
                    firstObject = candidate;
                }
            } else if (candidate.isJsonArray()) {
                if (containsObjects(candidate.getAsJsonArray())) {
                    return candidate;
                }
                if (firstArray == null) {
                    firstArray = candidate;
                }
            }
        }
        if (firstObject == null && firstArray == null && firstError != null) throw firstError;
        return firstObject != null ? firstObject : firstArray;
    }

    /** The container that starts at {@code start}, with string literals and escapes respected. */
    private static String balanced(String text, int start, char open, char close) {
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    quoted = false;
                }
                continue;
            }
            if (c == '"') {
                quoted = true;
            } else if (c == open) {
                depth++;
            } else if (c == close && --depth == 0) {
                return text.substring(start, i + 1);
            }
        }
        return text.substring(start);
    }

    private static JsonElement tryParse(String json) {
        try {
            return STRICT.fromJson(json, JsonElement.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean containsObjects(JsonArray array) {
        if (array.isEmpty()) {
            return false;
        }
        for (JsonElement element : array) {
            if (!element.isJsonObject()) {
                return false;
            }
        }
        return true;
    }

    /** A bare array of steps, the shape a model sometimes answers with, becomes the usual root object. */
    private static JsonObject steps(JsonArray array) {
        JsonObject root = new JsonObject();
        root.add("steps", array);
        return root;
    }

    /** The queue wants args as a string; models often send an object, so accept both. */
    private static JsonArray normalize(JsonArray steps) {
        JsonArray out = new JsonArray();
        for (JsonElement element : steps) {
            if (element.isJsonObject()) {
                JsonObject step = element.getAsJsonObject().deepCopy();
                normalizeNode(step);
                out.add(step);
            } else {
                out.add(element);
            }
        }
        return out;
    }

    private static void normalizeNode(JsonObject node) {
        if (node.has("tool")) {
            if (node.has("args") && node.get("args").isJsonObject())
                node.addProperty("args", node.get("args").toString());
        } else if (node.has("then") && node.get("then").isJsonArray()) {
            node.add("then", normalize(node.getAsJsonArray("then")));
            if (node.has("else") && node.get("else").isJsonArray())
                node.add("else", normalize(node.getAsJsonArray("else")));
        } else if (node.has("repeat") && node.get("repeat").isJsonObject()) {
            JsonObject repeat = node.getAsJsonObject("repeat");
            if (repeat.has("steps") && repeat.get("steps").isJsonArray())
                repeat.add("steps", normalize(repeat.getAsJsonArray("steps")));
        }
    }

    private static String note(JsonObject root, String key) {
        if (!root.has(key) || !root.get(key).isJsonPrimitive()) {
            return "";
        }
        String text = root.get(key).getAsString().strip().replaceAll("\\s+", " ");
        return text.length() > MAX_NOTE ? text.substring(0, MAX_NOTE) : text;
    }

    private static Parsed failed(PlanFailure.Code code, String error) {
        PlanFailure failure = new PlanFailure(code, error, 1);
        return new Parsed(Optional.empty(), List.of(failure.detail()), failure);
    }

    private static Parsed failedStage(String error) {
        return failed(PlanFailure.Code.STEPS_INVALID, error);
    }
}
