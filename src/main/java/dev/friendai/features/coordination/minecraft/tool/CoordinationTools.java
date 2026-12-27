package dev.friendai.features.coordination.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HelpRequest;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;

/**
 * Owner-only coordination between companions. Each expiring request authorizes just the named help or handoff.
 */
public final class CoordinationTools implements FeatureToolContributor {
    private final CoordinationAccess access;

    public CoordinationTools(CoordinationAccess access) {
        this.access = java.util.Objects.requireNonNull(access);
    }

    private static final int MIN_SECONDS = 10;
    private static final int MAX_SECONDS = 600;
    private static final int DEFAULT_SECONDS = 120;

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTool(
                tool(
                        "request_help",
                        "Ask another owner's companion for one bounded piece of help. The request expires and an "
                                + "acceptance authorizes only that help; it never grants access to your other work.",
                        SchemaBuilder.object()
                                .string("owner", "The other owner's player name")
                                .string("help", "One short bounded request, such as 'bring 8 oak logs'")
                                .integer("expires_in", "Seconds until the request expires", MIN_SECONDS, MAX_SECONDS)
                                .required("owner", "help")
                                .build(),
                        this::request),
                metadata("request_help"));
        registry.registerTool(
                tool(
                        "accept_help",
                        "Accept the open help request from another owner. It authorizes only the help that request "
                                + "names.",
                        SchemaBuilder.object()
                                .string("owner", "The requesting owner's player name")
                                .required("owner")
                                .build(),
                        this::accept),
                metadata("accept_help"));
        registry.registerTool(
                tool(
                        "decline_help",
                        "Decline the open help request from another owner. No work or transfer happens.",
                        SchemaBuilder.object()
                                .string("owner", "The requesting owner's player name")
                                .required("owner")
                                .build(),
                        this::decline),
                metadata("decline_help"));
        registry.registerTool(
                tool(
                        "offer_handoff",
                        "Offer another owner's companion an exact item or a small mixed bundle. Both owners must "
                                + "accept; acceptance authorizes only that transfer and the giving companion then walks "
                                + "to the receiving companion's live position. Coordinates are optional reference "
                                + "only.",
                        SchemaBuilder.object()
                                .string("owner", "The recipient owner's player name")
                                .string("item", "One exact item id; omit when using items")
                                .integer("count", "Exact quantity for item", 1, HandoffRequest.MAX_COUNT)
                                .array(
                                        "items",
                                        "A mixed bundle of up to 6 exact items or tags",
                                        itemEntrySchema(),
                                        1,
                                        6)
                                .integer(
                                        "x",
                                        "Optional reference x",
                                        -HandoffRequest.COORDINATE_MAX,
                                        HandoffRequest.COORDINATE_MAX)
                                .integer("y", "Optional reference y", -64, 320)
                                .integer(
                                        "z",
                                        "Optional reference z",
                                        -HandoffRequest.COORDINATE_MAX,
                                        HandoffRequest.COORDINATE_MAX)
                                .integer("expires_in", "Seconds until the offer expires", MIN_SECONDS, MAX_SECONDS)
                                .required("owner")
                                .build(),
                        this::offerHandoff),
                metadata("offer_handoff"));
        registry.registerTool(
                tool(
                        "accept_handoff",
                        "Accept another owner's handoff offer. Both owners must consent and both companions must be in "
                                + "the offered dimension within approach range; the giving companion walks to the "
                                + "receiving companion's live position and places the exact bundle on the ground for the "
                                + "other to pick up.",
                        SchemaBuilder.object()
                                .string("owner", "The offering owner's player name")
                                .required("owner")
                                .build(),
                        this::acceptHandoff),
                metadata("accept_handoff"));
        registry.registerTool(
                tool(
                        "set_leader",
                        "Make one of your owner's companions the leader: the main companion crew orders and legacy "
                                + "owner commands resolve to. Omit the name to make the speaking companion the leader.",
                        SchemaBuilder.object()
                                .string("name", "Companion name; omit to make this companion the leader")
                                .build(),
                        this::setLeader),
                metadata("set_leader"));
        registry.registerTool(
                tool(
                        "tell_teammate",
                        "Say one short line to a named teammate, starting with their name as if speaking to them directly. "
                                + "Ask for a reply only for a concrete work or resource question.",
                        SchemaBuilder.object()
                                .string("name", "Teammate name")
                                .string(
                                        "message",
                                        "One short message, at most " + BrainEvent.TeammateSaid.MAX_TEXT
                                                + " characters (up to 500 accepted; longer lines are trimmed at a"
                                                + " sentence or word boundary)",
                                        500)
                                .bool(
                                        "expects_reply",
                                        "True for one concrete question that needs a teammate's answer; defaults to false")
                                .required("name", "message")
                                .build(),
                        this::tellTeammate),
                metadata("tell_teammate"));
        registry.registerTool(
                tool(
                        "assign_task",
                        "As the owner's leader, hand one plannable task to a named teammate. It runs on that companion's "
                                + "normal queue with the owner's authority; any live same-owner teammate in your "
                                + "dimension can take it, not only one in earshot, and a refused call changes nothing. "
                                + "Keep the crew busy: when the owner gives multi-part work or asks to develop the base, "
                                + "split the independent parts across idle teammates and keep your own share, but hand out"
                                + " one teammate per step: make one assign_task call, wait for its result, then tell the"
                                + " next teammate in the following step so each starts after its order. Address the "
                                + "spoken message to that teammate by name.",
                        SchemaBuilder.object()
                                .string("name", "Teammate name")
                                .string("tool", "A queueable task tool name, such as mine_blocks or obtain_item")
                                .string("arguments", "The task tool's arguments as a JSON object")
                                .string(
                                        "message",
                                        "Optional short spoken task request to the teammate, at most "
                                                + BrainEvent.TeammateSaid.MAX_TEXT
                                                + " characters",
                                        BrainEvent.TeammateSaid.MAX_TEXT)
                                .required("name", "tool", "arguments")
                                .build(),
                        this::assignTask),
                metadata("assign_task"));
        registry.registerTool(
                tool(
                        "lead_follow",
                        "As the owner's leader, tell one named teammate or every in-earshot teammate to follow you. "
                                + "The order is refused outside the leader role or when the named teammate is out of "
                                + "earshot. Keep the spoken message short, in your own words, without diagnostics.",
                        SchemaBuilder.object()
                                .string("name", "Teammate name; omit to address every in-earshot teammate")
                                .string(
                                        "message",
                                        "Optional short spoken line, at most " + BrainEvent.TeammateSaid.MAX_TEXT
                                                + " characters",
                                        BrainEvent.TeammateSaid.MAX_TEXT)
                                .build(),
                        this::orderFollow),
                metadata("lead_follow"));
        registry.registerTool(
                tool(
                        "start_shared_objective",
                        "As the owner's leader, commission one shared objective of 1 to 8 branches, each an independent or "
                                + "prerequisite-linked queueable task handed to a live teammate in your dimension through "
                                + "that teammate's normal queue. A dependent branch starts only after its prerequisite's "
                                + "verified evidence; stock each quantity needs is reserved up front, so a second order "
                                + "sees the remainder. A refused call changes nothing. Use it for base development or any "
                                + "multi-part order that needs several workers; prefer assign_task for one hand-off.",
                        SchemaBuilder.object()
                                .string("objective", "One short sentence naming the shared objective")
                                .array(
                                        "branches",
                                        "Independent or prerequisite-linked branches; at most 8",
                                        branchSchema(),
                                        1,
                                        8)
                                .required("objective", "branches")
                                .build(),
                        (companion, args) -> startSharedObjective(companion, args)),
                metadata("start_shared_objective"));
        registry.registerTool(
                ownerTool(
                        "share_items",
                        "Give one exact stack or a small mixed bundle of carried items to a named teammate of the same "
                                + "owner when the owner asks. Both companions must be free and in the same dimension. "
                                + "Tags resolve to the concrete carried stacks. The giver walks up once and tosses the "
                                + "items; the recipient must actually pick them up, with per-item receipts.",
                        SchemaBuilder.object()
                                .string("name", "Receiving teammate name")
                                .string("item", "One exact item ID, such as minecraft:oak_log; omit when using items")
                                .integer(
                                        "count",
                                        "Exact quantity carried by the giving companion",
                                        1,
                                        HandoffRequest.MAX_COUNT)
                                .array(
                                        "items",
                                        "A mixed bundle of up to 6 exact items or tags",
                                        itemEntrySchema(),
                                        1,
                                        6)
                                .required("name")
                                .build(),
                        this::shareItems),
                metadata("share_items"));
        registry.registerTool(
                tool(
                        "request_team_item",
                        "Ask a named teammate to hand over an exact item or a small mixed bundle when both companions "
                                + "are free. The donor reserves only its own surplus, walks over once and tosses the "
                                + "items; the requester must actually pick them up before treating the request as "
                                + "fulfilled. Set deliver_to to have this companion relay only the received amount to "
                                + "the owner or another named teammate as one order.",
                        SchemaBuilder.object()
                                .string("name", "Teammate name")
                                .string("item", "One exact item ID; omit when using items")
                                .integer("count", "Exact quantity requested", 1, HandoffRequest.MAX_COUNT)
                                .array(
                                        "items",
                                        "A mixed bundle of up to 6 exact items or tags",
                                        itemEntrySchema(),
                                        1,
                                        6)
                                .string(
                                        "deliver_to",
                                        "Optional relay destination: owner, or another teammate name; omit for a plain request")
                                .required("name")
                                .build(),
                        this::requestTeamItem),
                metadata("request_team_item"));
        registry.registerTool(
                ownerTool(
                        "swap_items",
                        "Swap one exact stack or mixed bundle with a named teammate in one trip when the owner asks. "
                                + "Both directions are validated before either companion moves; any shortage, reserved "
                                + "stock, full bag or busy body refuses the whole swap without changing either bag. Both "
                                + "walk together and toss real drops; each must pick up the incoming bundle.",
                        SchemaBuilder.object()
                                .string("name", "Teammate name to swap with")
                                .array(
                                        "give",
                                        "What this companion gives (up to 6 exact items or tags)",
                                        itemEntrySchema(),
                                        1,
                                        6)
                                .array(
                                        "want",
                                        "What this companion receives from the teammate (up to 6 exact items or tags)",
                                        itemEntrySchema(),
                                        1,
                                        6)
                                .required("name", "give", "want")
                                .build(),
                        this::swapItems),
                metadata("swap_items"));
        registry.registerTool(
                tool(
                        "collect_leftovers",
                        "Pick up exact drops left behind by an earlier handoff to this companion after a partial "
                                + "pickup or full bag. Uses the recorded drop identities and reports how much remains.",
                        SchemaBuilder.object().build(),
                        this::collectLeftovers),
                metadata("collect_leftovers"));
        registry.registerTool(
                tool(
                        "team_status",
                        "Show the owner's crew, the active team plan and each worker's verified receipts.",
                        SchemaBuilder.object().build(),
                        this::teamStatus),
                metadata("team_status"));
        registry.registerTool(
                tool(
                        "replan_plan",
                        "Ask the planner to repair one stalled queued plan, keeping its completed work. Use it when "
                                + "the plan is waiting on a cause the plan itself cannot obtain.",
                        SchemaBuilder.object()
                                .integer("plan", "Queued plan id")
                                .string("reason", "One short reason for the repair")
                                .required("plan")
                                .build(),
                        this::replan),
                metadata("replan_plan"));
    }

    private static Tool<CompanionEntity> tool(String name, String description, JsonObject schema, Action action) {
        return ownerTool(name, description, schema, (body, caller, args) -> action.run(body, args));
    }

    private static Tool<CompanionEntity> ownerTool(
            String name, String description, JsonObject schema, OwnerAction action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public AccessLevel minAccess() {
                return AccessLevel.OWNER;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return execute(companion, null, args);
            }

            @Override
            public ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args) {
                return action.run(companion, caller, args);
            }
        };
    }

    private ToolResult request(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        String help = args.get("help").getAsString().strip();
        if (help.isEmpty() || help.length() > 200) {
            return ToolResult.error("help must be one short sentence");
        }
        Optional<CoordinationAccess.OnlineOwner> target =
                access.onlineOwner(args.get("owner").getAsString());
        if (target.isEmpty()) return ToolResult.error("that owner is not online");
        if (target.get().owner().equals(context.owner)) return ToolResult.error("that is your own owner");
        int seconds = args.has("expires_in") && !args.get("expires_in").isJsonNull()
                ? args.get("expires_in").getAsInt()
                : DEFAULT_SECONDS;
        if (seconds < MIN_SECONDS || seconds > MAX_SECONDS) {
            return ToolResult.error("expires_in must be between " + MIN_SECONDS + " and " + MAX_SECONDS + " seconds");
        }
        HelpRequest request = new HelpRequest(context.owner, target.get().owner(), help, context.now + seconds * 20L);
        return access.requestHelp(request)
                ? ToolResult.ok("asked " + target.get().name() + " for help: " + help)
                : ToolResult.error("there is already an open request with that owner");
    }

    private ToolResult accept(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        Optional<CoordinationAccess.OnlineOwner> from =
                access.onlineOwner(args.get("owner").getAsString());
        if (from.isEmpty()) return ToolResult.error("that owner is not online");
        Optional<HelpRequest> accepted = access.acceptHelp(from.get().owner(), context.owner, context.now);
        return accepted.map(request -> ToolResult.ok("accepted help: " + request.help()))
                .orElseGet(() -> ToolResult.error("there is no open request from that owner"));
    }

    private ToolResult tellTeammate(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        return access.tellTeammate(
                companion,
                args.get("name").getAsString(),
                args.get("message").getAsString(),
                args.has("expects_reply") && args.get("expects_reply").getAsBoolean());
    }

    private ToolResult orderFollow(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        String name = args.has("name") && !args.get("name").isJsonNull()
                ? args.get("name").getAsString().strip()
                : "";
        String message = args.has("message") && !args.get("message").isJsonNull()
                ? args.get("message").getAsString()
                : "";
        return access.orderFollow(companion, name, message);
    }

    private ToolResult startSharedObjective(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        String branches = args.has("branches") && args.get("branches").isJsonArray()
                ? args.getAsJsonArray("branches").toString()
                : "[]";
        return access.startSharedObjective(companion, args.get("objective").getAsString(), branches);
    }

    private ToolResult assignTask(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        var arguments = args.get("arguments");
        String json =
                arguments == null ? "{}" : arguments.isJsonObject() ? arguments.toString() : arguments.getAsString();
        String message = args.has("message") ? args.get("message").getAsString() : "";
        return access.assignTask(
                companion, args.get("name").getAsString(), args.get("tool").getAsString(), json, message);
    }

    private ToolResult shareItems(CompanionEntity companion, Caller caller, JsonObject args) {
        if (!ownerCaller(companion, caller)) {
            return ToolResult.error("only the owner can direct a handoff between their companions");
        }
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        HandoffEntries.Parsed parsed = HandoffEntries.parse(args);
        if (!parsed.ok()) return ToolResult.error(parsed.error());
        return access.shareItems(companion, args.get("name").getAsString(), parsed.entries());
    }

    private ToolResult requestTeamItem(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        HandoffEntries.Parsed parsed = HandoffEntries.parse(args);
        if (!parsed.ok()) return ToolResult.error(parsed.error());
        String deliverTo = args.has("deliver_to") && !args.get("deliver_to").isJsonNull()
                ? args.get("deliver_to").getAsString().strip()
                : "";
        if (!deliverTo.isEmpty()) {
            return access.relayItems(companion, args.get("name").getAsString(), parsed.entries(), deliverTo);
        }
        return access.requestTeamItem(companion, args.get("name").getAsString(), parsed.entries());
    }

    private ToolResult swapItems(CompanionEntity companion, Caller caller, JsonObject args) {
        if (!ownerCaller(companion, caller)) {
            return ToolResult.error("only the owner can direct a swap between their companions");
        }
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        List<HandoffEntry> give = parseArray(args, "give");
        if (give == null) return ToolResult.error("give must be a list of item and count entries");
        List<HandoffEntry> want = parseArray(args, "want");
        if (want == null) return ToolResult.error("want must be a list of item and count entries");
        return access.swapItems(companion, args.get("name").getAsString(), give, want);
    }

    private ToolResult collectLeftovers(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        return access.collectLeftovers(companion);
    }

    private static boolean ownerCaller(CompanionEntity companion, Caller caller) {
        return caller != null
                && caller.access() == AccessLevel.OWNER
                && caller.uuid() != null
                && caller.uuid().equals(companion.ownerUuid());
    }

    private static List<HandoffEntry> parseArray(JsonObject args, String field) {
        if (args == null || !args.has(field) || args.get(field).isJsonNull()) return null;
        JsonObject wrapper = new JsonObject();
        wrapper.add("items", args.get(field));
        HandoffEntries.Parsed parsed = HandoffEntries.parse(wrapper);
        return parsed.ok() ? parsed.entries() : null;
    }

    private ToolResult teamStatus(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        return access.teamStatus(companion);
    }

    private ToolResult setLeader(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        String name = args.has("name") && !args.get("name").isJsonNull()
                ? args.get("name").getAsString().strip()
                : "";
        return access.setLeader(companion, name);
    }

    private ToolResult replan(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        long planId = args.get("plan").getAsLong();
        String reason = args.has("reason") && !args.get("reason").isJsonNull()
                ? args.get("reason").getAsString()
                : "";
        if (!access.requestReplan(companion, planId, reason)) {
            return ToolResult.error("plan #" + planId + " is not queued on this companion; no replan was requested");
        }
        return ToolResult.ok("A different approach was requested for the unfinished work.");
    }

    private ToolResult offerHandoff(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        Optional<CoordinationAccess.OnlineOwner> target =
                access.onlineOwner(args.get("owner").getAsString());
        if (target.isEmpty()) return ToolResult.error("that owner is not online");
        if (target.get().owner().equals(context.owner)) return ToolResult.error("that is your own owner");
        int seconds = args.has("expires_in") && !args.get("expires_in").isJsonNull()
                ? args.get("expires_in").getAsInt()
                : DEFAULT_SECONDS;
        if (seconds < MIN_SECONDS || seconds > MAX_SECONDS) {
            return ToolResult.error("expires_in must be between " + MIN_SECONDS + " and " + MAX_SECONDS + " seconds");
        }
        HandoffEntries.Parsed parsed = HandoffEntries.parse(args);
        if (!parsed.ok()) return ToolResult.error(parsed.error());
        HandoffEntries.Parsed resolved = HandoffEntries.resolveForDonor(companion, parsed.entries());
        if (!resolved.ok()) return ToolResult.error(resolved.error());
        String dimension = companion.level().dimension().identifier().toString();
        var pos = companion.blockPosition();
        int x = args.has("x") && !args.get("x").isJsonNull() ? args.get("x").getAsInt() : pos.getX();
        int y = args.has("y") && !args.get("y").isJsonNull() ? args.get("y").getAsInt() : pos.getY();
        int z = args.has("z") && !args.get("z").isJsonNull() ? args.get("z").getAsInt() : pos.getZ();
        HandoffRequest request = HandoffRequest.bundle(
                context.owner,
                target.get().owner(),
                resolved.entries(),
                dimension,
                x,
                y,
                z,
                context.now + seconds * 20L);
        return access.offerHandoff(request)
                ? ToolResult.ok("offered " + request.count() + " " + request.item()
                        + "; the giving companion will walk to the receiving companion after both owners accept")
                : ToolResult.error("there is already an open handoff with that owner");
    }

    private static JsonObject itemEntrySchema() {
        return SchemaBuilder.object()
                .string("item", "Exact item id such as minecraft:oak_log, or #tag")
                .integer("count", "Exact quantity", 1, HandoffEntry.MAX_COUNT)
                .required("item", "count")
                .build();
    }

    private ToolResult acceptHandoff(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        Optional<CoordinationAccess.OnlineOwner> from =
                access.onlineOwner(args.get("owner").getAsString());
        if (from.isEmpty()) return ToolResult.error("that owner is not online");
        return access.acceptHandoff(from.get().owner(), context.owner, context.now);
    }

    private ToolResult decline(CompanionEntity companion, JsonObject args) {
        Context context = context(companion);
        if (context.error != null) return ToolResult.error(context.error);
        Optional<CoordinationAccess.OnlineOwner> from =
                access.onlineOwner(args.get("owner").getAsString());
        if (from.isEmpty()) return ToolResult.error("that owner is not online");
        return access.declineHelp(from.get().owner(), context.owner)
                ? ToolResult.ok("declined the request")
                : ToolResult.error("there is no open request from that owner");
    }

    private Context context(CompanionEntity companion) {
        if (companion.ownerUuid() == null) return Context.error("I don't have an owner.");
        MinecraftServer server = companion.level().getServer();
        if (server == null) return Context.error("the world is not available");
        if (!access.available()) return Context.error("the server runtime is not available");
        return new Context(access, server, companion.ownerUuid(), server.getTickCount());
    }

    /** The JSON schema of one integer array item, for a branch's prerequisite index list. */
    private static com.google.gson.JsonObject intItemSchema() {
        com.google.gson.JsonObject item = new com.google.gson.JsonObject();
        item.addProperty("type", "integer");
        return item;
    }

    /** One shared-objective branch: role, tool, arguments and optional worker, description and prerequisite links. */
    private static com.google.gson.JsonObject branchSchema() {
        return SchemaBuilder.object()
                .string("role", "One of GATHER, CRAFT, DELIVER, BUILD, PROTECT")
                .string("tool", "A queueable task tool name, such as obtain_item")
                .oneOf(
                        "arguments",
                        "The task tool's arguments as a JSON object or a JSON-encoded string",
                        "object",
                        "string")
                .string("worker", "Optional teammate name; empty lets the leader pick")
                .string("description", "Optional short branch description")
                .integer(
                        "requested",
                        "Expected verified quantity for this branch; omitted or 0 reads the count from arguments",
                        0,
                        1000000)
                .integer("prerequisite", "Optional earlier branch index (0-based) this branch waits for", -1, 7)
                .array(
                        "prerequisites",
                        "Optional earlier branch indexes (0-based) this branch waits for",
                        intItemSchema(),
                        0,
                        7)
                .build();
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case "request_help" ->
                new ToolMeta(
                        name,
                        ToolGroup.TRUST,
                        false,
                        "- Use request_help only when the owner asks another owner's companion for one bounded piece of help. A request expires and acceptance authorizes only that help.",
                        java.util.List.of(),
                        Cost.LOW);
            case "accept_help" ->
                new ToolMeta(
                        name,
                        ToolGroup.TRUST,
                        false,
                        "- Use accept_help when the owner accepts the named request. It authorizes only the help that request names.",
                        java.util.List.of(),
                        Cost.LOW);
            case "offer_handoff" ->
                new ToolMeta(
                        name,
                        ToolGroup.TRUST,
                        false,
                        "- Use offer_handoff only when the owner asks to give an exact item or small mixed bundle to another owner. Both owners must accept, and the giving companion then walks to the receiving companion's live position and places the bundle in the world.",
                        java.util.List.of(),
                        Cost.LOW);
            case "swap_items" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use swap_items when the owner asks two of their companions to trade carried items. Both directions are validated before either body moves; a refusal changes no bag, and success requires both physical pickups.",
                        java.util.List.of(),
                        Cost.MEDIUM);
            case "collect_leftovers" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use collect_leftovers to pick up exact drops left behind by an earlier handoff to this companion after a partial pickup or full bag; report what actually entered the bag.",
                        java.util.List.of(),
                        Cost.LOW);
            case "set_leader" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use set_leader when the owner says who leads the crew, including \"now you are the leader\". Omit the name for the speaking companion.",
                        java.util.List.of(),
                        Cost.LOW);
            case "tell_teammate" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use tell_teammate to send one short line to a named teammate of the same owner, beginning with that teammate's name. It is crew talk, not an owner order; do not answer automatically.",
                        java.util.List.of(),
                        Cost.LOW);
            case "assign_task" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use assign_task as the owner's leader to hand one queueable task to any live same-owner teammate in your dimension. Keep idle teammates working: when the owner gives multi-part work or asks to develop the base, give one teammate a part per step, waiting for the result before the next, and keep your own share. It queues on that companion's normal queue and a refused call changes nothing.",
                        java.util.List.of(),
                        Cost.LOW);
            case "lead_follow" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use lead_follow as the owner's leader to tell one named teammate, or every teammate in earshot, to follow you. Only the actual leader may use it; a refusal names the missing companion, hearing or authority. Keep any spoken line short and in your own words.",
                        java.util.List.of(),
                        Cost.LOW);
            case "request_team_item" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use request_team_item when you need an exact item or small mixed bundle from a named teammate: reserved stock, full bags or busy bodies refuse honestly; treat success only after the actual pickup. Set deliver_to=owner or a teammate to relay only the received amount as one order.",
                        java.util.List.of(),
                        Cost.MEDIUM);
            case "start_shared_objective" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use start_shared_objective as the owner's leader to commission parts of a base development or other multi-part order as branches: independent branches run in parallel and a dependent one waits for its prerequisite's verified evidence. It reserves stock up front and queues every branch through a teammate's normal queue; a refused call changes nothing.",
                        java.util.List.of(),
                        Cost.MEDIUM);
            case "share_items" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use share_items when the owner asks this companion to give one exact item or a small mixed bundle to a sibling. Confirm receipt only after the actual pickup, with per-item counts.",
                        java.util.List.of(),
                        Cost.MEDIUM);
            case "team_status" ->
                new ToolMeta(
                        name,
                        ToolGroup.TEAM,
                        false,
                        "- Use team_status to see the owner's crew, the active team plan and each worker's verified receipts.",
                        java.util.List.of(),
                        Cost.LOW);
            case "replan_plan" ->
                new ToolMeta(
                        name,
                        ToolGroup.INFO,
                        false,
                        "- Use replan_plan only for a stalled queued plan whose remaining cause the plan cannot obtain; it keeps completed work and patches the pending step.",
                        java.util.List.of(),
                        Cost.MEDIUM);
            case "accept_handoff" ->
                new ToolMeta(
                        name,
                        ToolGroup.TRUST,
                        false,
                        "- Use accept_handoff when both owners accepted and both companions are in the offered dimension within approach range. The giving companion walks to the receiver's live position and places the exact bundle for the other to pick up; a receipt is reported after the pickup.",
                        java.util.List.of(),
                        Cost.LOW);
            case "decline_help" ->
                new ToolMeta(
                        name,
                        ToolGroup.TRUST,
                        false,
                        "- Use decline_help when the owner declines a request. No work or transfer happens.",
                        java.util.List.of(),
                        Cost.LOW);
            default -> throw new IllegalArgumentException(name);
        };
    }

    private record Context(CoordinationAccess access, MinecraftServer server, UUID owner, long now, String error) {
        Context(CoordinationAccess access, MinecraftServer server, UUID owner, long now) {
            this(access, server, owner, now, null);
        }

        static Context error(String message) {
            return new Context(null, null, null, 0L, message);
        }
    }

    @FunctionalInterface
    private interface OwnerAction {
        ToolResult run(CompanionEntity companion, Caller caller, JsonObject args);
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }
}
