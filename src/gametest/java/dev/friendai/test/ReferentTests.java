package dev.friendai.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * A contextual order means what the player pointed at when they spoke. The provider is held while the player looks
 * elsewhere, exactly like a slow response, and the companion still mines the first block.
 */
public class ReferentTests {
    private static final float EAST = -90F;
    private static final float SOUTH = 0F;
    private static final float WEST = 90F;

    /**
     * Answers the first request at once, so the turn ends; the next one is held until the test answers it with the
     * tool-group unlock, and the request after that mines the target. Later requests get text. That leaves the order
     * waiting behind the turn cooldown, exactly like a provider that is slow to be asked.
     */
    private static final class Script implements LlmGateway {
        final List<String> systems = Collections.synchronizedList(new ArrayList<>());
        volatile CompletableFuture<LlmResponse> held;
        volatile BlockPos target;
        private int calls;

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            systems.add(system);
            int call = ++calls;
            if (call == 1) {
                return CompletableFuture.completedFuture(
                        new LlmResponse("Hello.", List.of(), StopReason.END, new Usage(0, 0)));
            }
            if (held == null) {
                held = new CompletableFuture<>();
                return held;
            }
            BlockPos wanted = target;
            if (call == 3 && wanted != null) {
                return CompletableFuture.completedFuture(toolCall(wanted));
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse("On it.", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static final class Said implements Speaker {
        @Override
        public void say(String text) {}

        @Override
        public void say(UserMessage message) {}

        @Override
        public void thinking(boolean on) {}

        @Override
        public void error(UserMessage message) {}
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3600)
    public void aDelayedChatOrderMinesTheBlockTheyPointedAt(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.MANGROVE_LOG);
        h.setBlock(2, 3, 8, Blocks.OAK_LOG);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "referent-chat", 2, 2, 2, true).player();
        aim(owner, EAST);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> new Said());

        BlockPos pointed = h.absolutePos(new BlockPos(8, 3, 2));
        BlockPos now = h.absolutePos(new BlockPos(2, 3, 8));
        script.target = pointed;

        // The greeting ends a turn, so the order waits out the turn cooldown and its request is built later.
        ChatRouter.onChat(runtime, owner, "Friendai, hello");

        int[] step = {0};
        boolean[] answered = {false};
        h.succeedWhen(() -> {
            if (step[0] == 0) {
                if (script.systems.isEmpty()) {
                    throw new GameTestAssertException(Component.literal("the greeting must reach the provider"), 0);
                }
                aim(owner, EAST);
                ChatRouter.onChat(runtime, owner, "Friendai, break this block");
                // The line is accepted; the player turns to another block before the order's request is built.
                aim(owner, SOUTH);
                step[0] = 1;
                throw new GameTestAssertException(Component.literal("the order is posted"), 0);
            }
            if (script.held == null) {
                throw new GameTestAssertException(Component.literal("waiting for the order's request"), 0);
            }
            if (!answered[0]) {
                String prompt = script.systems.get(script.systems.size() - 1);
                h.assertTrue(
                        prompt.contains("when they spoke: block minecraft:mangrove_log at " + coords(pointed)), prompt);
                h.assertTrue(prompt.contains("looking at now: block oak_log at " + coords(now)), prompt);
                script.held.complete(unlockGathering());
                answered[0] = true;
            }
            h.assertTrue(
                    h.getBlockState(new BlockPos(8, 3, 2)).isAir(),
                    "the pointed block must be mined; task=" + taskState(companion));
            h.assertTrue(
                    h.getBlockState(new BlockPos(2, 3, 8)).is(Blocks.OAK_LOG),
                    "the block under the new gaze must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3600)
    public void aDelayedVoiceOrderMinesTheBlockTheyPointedAt(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.MANGROVE_LOG);
        h.setBlock(2, 3, 8, Blocks.OAK_LOG);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "referent-voice", 2, 2, 2, true).player();
        aim(owner, EAST);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> new Said());

        BlockPos pointed = h.absolutePos(new BlockPos(8, 3, 2));
        script.target = pointed;
        // The greeting ends a turn, so the spoken order waits out the cooldown and its request is built later.
        ChatRouter.onChat(runtime, owner, "Friendai, hello");

        int[] step = {0};
        boolean[] answered = {false};
        h.succeedWhen(() -> {
            if (step[0] == 0) {
                if (script.systems.isEmpty()) {
                    throw new GameTestAssertException(Component.literal("the greeting must reach the provider"), 0);
                }
                aim(owner, EAST);
                TestMenuRequests.voice(owner, "Friendai, break this block for me");
                aim(owner, SOUTH);
                step[0] = 1;
                throw new GameTestAssertException(Component.literal("the order is posted"), 0);
            }
            if (script.held == null) {
                throw new GameTestAssertException(Component.literal("waiting for the order's request"), 0);
            }
            if (!answered[0]) {
                String prompt = script.systems.get(script.systems.size() - 1);
                h.assertTrue(
                        prompt.contains("when they spoke: block minecraft:mangrove_log at " + coords(pointed)), prompt);
                script.held.complete(unlockGathering());
                answered[0] = true;
            }
            h.assertTrue(
                    h.getBlockState(new BlockPos(8, 3, 2)).isAir(),
                    "the pointed block must be mined from a spoken order too; task=" + taskState(companion));
            h.assertTrue(
                    h.getBlockState(new BlockPos(2, 3, 8)).is(Blocks.OAK_LOG),
                    "the block under the new gaze must stay");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void theIndicatedChestAloneIsAffected(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        Container a = chestAt(h, 8, 3, 4);
        Container b = chestAt(h, 8, 3, 6);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "chest-pointed", 2.5, 2, 4.5, true)
                .player();
        aim(owner, EAST);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        ChestScript script = new ChestScript(Mode.POINTED);
        script.target = h.absolutePos(new BlockPos(8, 3, 4));
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> new Said());
        ChatRouter.onChat(runtime, owner, "Friendai, hello");
        boolean[] asked = {false};
        boolean[] released = {false};
        BlockPos target = h.absolutePos(new BlockPos(8, 3, 4));
        BlockPos other = h.absolutePos(new BlockPos(8, 3, 6));
        h.succeedWhen(() -> {
            if (!asked[0]) {
                if (script.systems.isEmpty()) return;
                aim(owner, EAST);
                ChatRouter.onChat(runtime, owner, "Friendai, take 3 iron_ingot from that chest");
                asked[0] = true;
                return;
            }
            if (script.held == null) return;
            if (!released[0]) {
                String looking = lineContaining(script.systems.get(script.systems.size() - 1), "looking at now:");
                h.assertTrue(
                        looking.contains("chest at " + coords(target)),
                        "the pointed chest must be in context: " + looking);
                h.assertFalse(looking.contains(coords(other)), "the other chest is not the referent: " + looking);
                script.held.complete(unlockStorage());
                released[0] = true;
                return;
            }
            if (a.countItem(Items.IRON_INGOT) != 5 || companion.inventory().countItem(Items.IRON_INGOT) != 3) return;
            h.assertValueEqual(a.countItem(Items.IRON_INGOT), 5, "indicated chest lost exactly three");
            h.assertValueEqual(b.countItem(Items.IRON_INGOT), 8, "the nearby other chest was untouched");
            h.assertValueEqual(companion.inventory().countItem(Items.IRON_INGOT), 3, "companion took three");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void anUnresolvedChestReferenceTransfersNothing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        Container a = chestAt(h, 8, 3, 4);
        Container b = chestAt(h, 8, 3, 6);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "chest-missing", 2.5, 2, 4.5, true)
                .player();
        aim(owner, WEST);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        ChestScript script = new ChestScript(Mode.MISSING);
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> new Said());
        ChatRouter.onChat(runtime, owner, "Friendai, hello");
        boolean[] asked = {false};
        boolean[] released = {false};
        int[] ticks = {0};
        h.succeedWhen(() -> {
            if (!asked[0]) {
                if (script.systems.isEmpty()) return;
                aim(owner, WEST);
                ChatRouter.onChat(runtime, owner, "Friendai, take 3 iron_ingot from the chest");
                asked[0] = true;
                return;
            }
            if (script.held == null) return;
            if (!released[0]) {
                String looking = lineContaining(script.systems.get(script.systems.size() - 1), "looking at now:");
                h.assertFalse(looking.contains("chest at "), "no chest is pointed at: " + looking);
                script.held.complete(text("Which chest do you mean?"));
                released[0] = true;
                return;
            }
            if (++ticks[0] < 20) return;
            h.assertValueEqual(a.countItem(Items.IRON_INGOT), 8, "chest A untouched");
            h.assertValueEqual(b.countItem(Items.IRON_INGOT), 8, "chest B untouched");
            h.assertValueEqual(companion.inventory().countItem(Items.IRON_INGOT), 0, "nothing transferred");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1800)
    public void aLateResultCannotUndoTheCorrection(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        Container a = chestAt(h, 8, 3, 4);
        Container b = chestAt(h, 2, 3, 8);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "chest-corrected", 2.5, 2, 4.5, true)
                .player();
        aim(owner, EAST);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        ChestScript script = new ChestScript(Mode.CORRECTION);
        script.target = h.absolutePos(new BlockPos(2, 3, 8));
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> new Said());
        ChatRouter.onChat(runtime, owner, "Friendai, hello");
        boolean[] asked = {false};
        boolean[] corrected = {false};
        boolean[] staleSent = {false};
        int[] ticks = {0};
        h.succeedWhen(() -> {
            if (!asked[0]) {
                if (script.systems.isEmpty()) return;
                aim(owner, EAST);
                ChatRouter.onChat(runtime, owner, "Friendai, take 3 iron_ingot from that chest");
                asked[0] = true;
                return;
            }
            if (!corrected[0]) {
                if (script.held == null) return;
                aim(owner, SOUTH);
                ChatRouter.onChat(runtime, owner, "No, take 3 iron_ingot from that chest instead.");
                corrected[0] = true;
                return;
            }
            if (b.countItem(Items.IRON_INGOT) != 5 || companion.inventory().countItem(Items.IRON_INGOT) != 3) return;
            if (!staleSent[0]) {
                script.held.complete(takeItems(h.absolutePos(new BlockPos(8, 3, 4))));
                staleSent[0] = true;
                return;
            }
            if (++ticks[0] < 20) return;
            h.assertValueEqual(a.countItem(Items.IRON_INGOT), 8, "the stale answer did not touch the old chest");
            h.assertValueEqual(b.countItem(Items.IRON_INGOT), 5, "the amended chest lost three");
            h.assertValueEqual(companion.inventory().countItem(Items.IRON_INGOT), 3, "final inventory matches");
        });
    }

    private enum Mode {
        POINTED,
        MISSING,
        CORRECTION
    }

    private static final class ChestScript implements LlmGateway {
        private final Mode mode;
        final List<String> systems = Collections.synchronizedList(new ArrayList<>());
        volatile CompletableFuture<LlmResponse> held;
        volatile BlockPos target;
        private int calls;

        ChestScript(Mode mode) {
            this.mode = mode;
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            systems.add(system);
            int call = ++calls;
            if (call == 1) return CompletableFuture.completedFuture(text("Hello."));
            if (call == 2) {
                held = new CompletableFuture<>();
                return held;
            }
            if (call == 3) {
                return switch (mode) {
                    case POINTED -> CompletableFuture.completedFuture(takeItems(target));
                    case MISSING -> CompletableFuture.completedFuture(text("Which chest do you mean?"));
                    case CORRECTION -> CompletableFuture.completedFuture(unlockStorage());
                };
            }
            if (call == 4 && mode == Mode.CORRECTION) {
                return CompletableFuture.completedFuture(takeItems(target));
            }
            return CompletableFuture.completedFuture(text("Done."));
        }
    }

    private static Container chestAt(GameTestHelper h, int x, int y, int z) {
        h.setBlock(new BlockPos(x, y - 1, z), Blocks.STONE);
        h.setBlock(new BlockPos(x, y, z), Blocks.CHEST);
        Container chest = (Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(x, y, z)));
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 8));
        chest.setChanged();
        return chest;
    }

    private static String lineContaining(String text, String marker) {
        for (String line : text.split("\n")) {
            if (line.contains(marker)) return line;
        }
        return "";
    }

    private static void aim(ServerPlayer player, float yaw) {
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(0F);
        player.setOnGround(true);
    }

    private static LlmResponse text(String text) {
        return new LlmResponse(text, List.of(), StopReason.END, new Usage(0, 0));
    }

    private static LlmResponse unlockStorage() {
        JsonObject args = new JsonObject();
        args.addProperty("group", "storage");
        return new LlmResponse(
                "",
                List.of(new ToolCall("call_unlock", "request_tools", args, args.toString(), null)),
                StopReason.TOOL_USE,
                new Usage(0, 0));
    }

    private static LlmResponse takeItems(BlockPos target) {
        String json = "{\"item\":\"minecraft:iron_ingot\",\"count\":3,\"x\":" + target.getX() + ",\"y\":"
                + target.getY() + ",\"z\":" + target.getZ() + "}";
        return new LlmResponse(
                "",
                List.of(new ToolCall(
                        "call_take", "take_items", JsonParser.parseString(json).getAsJsonObject(), json, null)),
                StopReason.TOOL_USE,
                new Usage(0, 0));
    }

    private static LlmResponse unlockGathering() {
        JsonObject args = new JsonObject();
        args.addProperty("group", "gathering");
        return new LlmResponse(
                "",
                List.of(new ToolCall("call_unlock", "request_tools", args, args.toString(), null)),
                StopReason.TOOL_USE,
                new Usage(0, 0));
    }

    private static LlmResponse toolCall(BlockPos target) {
        String json = "{\"x\":" + target.getX() + ",\"y\":" + target.getY() + ",\"z\":" + target.getZ()
                + ",\"expect\":\"mangrove_log\",\"vein\":false}";
        return new LlmResponse(
                "",
                List.of(new ToolCall(
                        "call_1", "mine_block_at", JsonParser.parseString(json).getAsJsonObject(), json, null)),
                StopReason.TOOL_USE,
                new Usage(0, 0));
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static String taskState(CompanionEntity companion) {
        return companion
                .executionCoordinator()
                .current()
                .map(task -> task.type() + ":" + task.resultSummary())
                .orElse("none");
    }
}
