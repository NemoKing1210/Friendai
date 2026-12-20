package dev.friendai.server.agent.tools;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.survival.OwnerDeathLog;
import dev.friendai.features.survival.OwnerDeathView;
import dev.friendai.features.survival.minecraft.task.GuideToDeathTask;
import dev.friendai.server.agent.social.OwnerDeathStore;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * Owner-only queries and orders for the owner's recent death places. The list reads the world-save store for the
 * companion's owner only; guests and trusted players never see another player's death coordinates, and nothing here
 * logs coordinates or sends a chat notice.
 */
public final class OwnerDeathTools implements FeatureToolContributor {
    private static final String LIST = "owner_deaths";
    private static final String GUIDE = "guide_to_death_place";
    private static final String FORGET = "forget_death_place";

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return LIST;
                    }

                    @Override
                    public String description() {
                        return "Owner only. List your recent death places newest first, with coordinates, cause and "
                                + "dropped items. Use the index with guide_to_death_place or forget_death_place.";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object().build();
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return AccessLevel.OWNER;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return list(companion);
                    }
                },
                metadata(LIST));
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return FORGET;
                    }

                    @Override
                    public String description() {
                        return "Owner only. Forget one recent death place by its newest-first index (1 is the newest).";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .integer(
                                        "index",
                                        "Newest-first death place index; 1 is the newest",
                                        1,
                                        OwnerDeathLog.MAX_ENTRIES)
                                .required("index")
                                .build();
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return AccessLevel.OWNER;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return forget(companion, args);
                    }
                },
                metadata(FORGET));
        registry.registerTask(new TaskToolDefinition(
                GUIDE,
                "Owner only. Walk you back to a remembered death place (1 is the newest), waiting if you lag and "
                        + "using a supported portal route when the place is in another dimension.",
                SchemaBuilder.object()
                        .integer(
                                "index",
                                "Newest-first death place index; default 1 (newest)",
                                1,
                                OwnerDeathLog.MAX_ENTRIES)
                        .build(),
                OwnerDeathTools::guideTask,
                null,
                true,
                AccessLevel.OWNER,
                TaskToolDefinition.QueueTraits.DEFAULT,
                false,
                true,
                metadata(GUIDE)));
    }

    private static ToolResult list(CompanionEntity companion) {
        OwnerDeathStore store = store(companion);
        if (store == null || companion.ownerUuid() == null) {
            return ToolResult.error("I have no owner, so no death places are recorded.");
        }
        OwnerDeathView view = OwnerDeathView.from(store.entries(companion.ownerUuid()));
        if (view.entries().isEmpty()) return ToolResult.ok("No death places are remembered for you.");
        return ToolResult.ok(view.summary() + "\npass an index to guide_to_death_place or forget_death_place");
    }

    private static ToolResult forget(CompanionEntity companion, JsonObject args) {
        OwnerDeathStore store = store(companion);
        if (store == null || companion.ownerUuid() == null) {
            return ToolResult.error("I have no owner, so no death places are recorded.");
        }
        int index = args.has("index") && !args.get("index").isJsonNull()
                ? args.get("index").getAsInt()
                : 1;
        return store.forget(companion.ownerUuid(), index)
                ? ToolResult.ok("forgot death place #" + index)
                : ToolResult.error("there is no death place #" + index);
    }

    private static dev.friendai.task.Task guideTask(CompanionEntity companion, JsonObject args) {
        UUID owner = companion.ownerUuid();
        OwnerDeathStore store = store(companion);
        if (owner == null || store == null) throw new IllegalArgumentException("no owner death places are recorded");
        int index = args.has("index") && !args.get("index").isJsonNull()
                ? args.get("index").getAsInt()
                : 1;
        OwnerDeathLog.Entry entry = OwnerDeathLog.select(store.entries(owner), index)
                .orElseThrow(() -> new IllegalArgumentException("there is no death place #" + index));
        return new GuideToDeathTask(entry);
    }

    private static OwnerDeathStore store(CompanionEntity companion) {
        if (companion == null || !(companion.level() instanceof ServerLevel level)) return null;
        MinecraftServer server = level.getServer();
        return server == null ? null : OwnerDeathStore.get(server);
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case LIST ->
                new ToolMeta(
                        name,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use owner_deaths (owner only) to answer where the owner last died or list recent death places; coordinates are revealed only for this explicit query. Use guide_to_death_place to walk them back and wait if they lag.",
                        List.of(),
                        Cost.LOW);
            case FORGET -> new ToolMeta(name, ToolGroup.SURVIVAL, false, "", List.of(), Cost.LOW);
            case GUIDE ->
                new ToolMeta(
                        name,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use guide_to_death_place after the owner asks to be taken back to where they died; pass index (1 = newest) from owner_deaths. It walks on the normal navigator, waits for the owner and crosses only through a supported portal route.",
                        List.of(),
                        Cost.MEDIUM);
            default -> throw new IllegalArgumentException("unknown owner death tool: " + name);
        };
    }
}
