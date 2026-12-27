package dev.friendai.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.friendai.FriendaiMod;
import dev.friendai.common.Components;
import dev.friendai.debug.DiagnoseAccess;
import dev.friendai.debug.DiagnosticCollector;
import dev.friendai.debug.DiagnosticSnapshot;
import dev.friendai.entity.CompanionControlResult;
import dev.friendai.entity.CompanionCreateResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.InventoryAccess;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryReport;
import dev.friendai.features.memory.PlayerRecord;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.menu.FriendaiMenus;
import dev.friendai.server.companion.CompanionNames;
import dev.friendai.server.net.Operators;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.Task;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

public final class FriendaiCommands {
    /** How many roster entries {@code /friendai list} prints before asking for the next page. */
    private static final int LIST_PAGE_SIZE = 32;

    private FriendaiCommands() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, environment) -> register(dispatcher));
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        SkillCommands.register(dispatcher);
        dispatcher.register(Commands.literal("friendai")
                .then(Commands.literal("create")
                        .executes(ctx -> create(ctx, null))
                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                .executes(ctx -> create(ctx, StringArgumentType.getString(ctx, "name")))))
                .then(Commands.literal("list").executes(FriendaiCommands::list))
                .then(Commands.literal("summon")
                        .executes(FriendaiCommands::summon)
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests(FriendaiCommands::suggestCompanionNames)
                                .executes(FriendaiCommands::summonNamed)))
                .then(Commands.literal("dismiss")
                        .executes(FriendaiCommands::dismiss)
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests(FriendaiCommands::suggestCompanionNames)
                                .executes(FriendaiCommands::dismissNamed)))
                .then(Commands.literal("stop")
                        .executes(FriendaiCommands::stop)
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests(FriendaiCommands::suggestCompanionNames)
                                .executes(FriendaiCommands::stopNamed)))
                .then(Commands.literal("leader")
                        .executes(FriendaiCommands::leader)
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests(FriendaiCommands::suggestCompanionNames)
                                .executes(FriendaiCommands::leaderNamed)))
                .then(Commands.literal("inventory").executes(FriendaiCommands::inventory))
                .then(Commands.literal("status").executes(FriendaiCommands::status))
                .then(CoordinationCommand.command())
                .then(Commands.literal("settings").executes(FriendaiCommands::settings))
                .then(Commands.literal("social")
                        .then(Commands.literal("status").executes(FriendaiCommands::socialStatus)))
                .then(Commands.literal("pause").executes(ctx -> pause(ctx, true)))
                .then(Commands.literal("resume").executes(ctx -> pause(ctx, false)))
                .then(Commands.literal("speak")
                        .then(Commands.literal("status").executes(FriendaiCommands::speakStatus)))
                .then(Commands.literal("trust")
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(FriendaiCommands::trust)))
                .then(Commands.literal("untrust")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    for (PlayerRecord record :
                                            book(ctx.getSource()).trusted()) {
                                        builder.suggest(record.lastName());
                                    }
                                    return builder.buildFuture();
                                })
                                .executes(FriendaiCommands::untrust)))
                .then(Commands.literal("trusted").executes(FriendaiCommands::trusted))
                .then(Commands.literal("pending")
                        .then(Commands.literal("confirm")
                                .then(Commands.argument("id", IntegerArgumentType.integer())
                                        .executes(ctx -> pending(ctx, true))))
                        .then(Commands.literal("cancel")
                                .then(Commands.argument("id", IntegerArgumentType.integer())
                                        .executes(ctx -> pending(ctx, false)))))
                .then(Commands.literal("plan")
                        .then(Commands.literal("approve")
                                .then(Commands.argument("id", LongArgumentType.longArg(1))
                                        .executes(FriendaiCommands::approvePlan))))
                .then(memoryCommand())
                .then(Commands.literal("freetime")
                        .then(Commands.literal("on")
                                .executes(ctx -> freeTimeOn(ctx, ""))
                                .then(Commands.argument("wish", StringArgumentType.greedyString())
                                        .executes(ctx -> freeTimeOn(ctx, StringArgumentType.getString(ctx, "wish")))))
                        .then(Commands.literal("off").executes(FriendaiCommands::freeTimeOff))
                        .then(Commands.literal("priority")
                                .then(Commands.argument("value", StringArgumentType.word())
                                        .suggests((ctx, builder) -> {
                                            for (String value :
                                                    List.of("none", "food_and_farming", "base_and_workshop")) {
                                                builder.suggest(value);
                                            }
                                            return builder.buildFuture();
                                        })
                                        .executes(ctx ->
                                                freeTimePriority(ctx, StringArgumentType.getString(ctx, "value")))))
                        .then(Commands.literal("status").executes(FriendaiCommands::freeTimeStatus)))
                .then(Commands.literal("diagnose")
                        .executes(ctx -> diagnose(ctx, false))
                        .then(Commands.literal("chat").executes(ctx -> diagnose(ctx, true)))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> diagnoseFor(ctx, EntityArgument.getPlayer(ctx, "player"), false))
                                .then(Commands.literal("chat")
                                        .executes(ctx ->
                                                diagnoseFor(ctx, EntityArgument.getPlayer(ctx, "player"), true)))))
                .then(Commands.literal("logs")
                        .then(Commands.literal("path").executes(FriendaiCommands::logsPath))
                        .then(Commands.literal("level")
                                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                                .then(Commands.argument("level", StringArgumentType.word())
                                        .suggests((ctx, builder) -> {
                                            for (String level : List.of("off", "normal", "detailed", "trace")) {
                                                builder.suggest(level);
                                            }
                                            return builder.buildFuture();
                                        })
                                        .executes(FriendaiCommands::logsLevel)))
                        .then(Commands.literal("prune")
                                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                                .executes(FriendaiCommands::logsPrune))
                        .then(Commands.literal("export")
                                .executes(ctx -> diagnose(ctx, false))
                                .then(Commands.literal("chat").executes(ctx -> diagnose(ctx, true)))
                                .then(Commands.argument("player", EntityArgument.player())
                                        .executes(
                                                ctx -> diagnoseFor(ctx, EntityArgument.getPlayer(ctx, "player"), false))
                                        .then(Commands.literal("chat")
                                                .executes(ctx -> diagnoseFor(
                                                        ctx, EntityArgument.getPlayer(ctx, "player"), true))))))
                .then(Commands.literal("reload")
                        .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                        .executes(FriendaiCommands::reload)));
        PlaceCommand.register(dispatcher);
        dispatcher.register(Commands.literal("sit").executes(FriendaiCommands::sit));
    }

    /** {@code /sit}: toggles the player onto the solid block underfoot; sneak, moving or repeating releases it. */
    private static int sit(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        boolean sitting = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .playerSeats()
                .toggle(player);
        return sitting ? 1 : 0;
    }

    private static int summon(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var server = ctx.getSource().getServer();
        CompanionEntity companion = CompanionManager.get(server).summon(player);
        if (companion == null) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.summon_unavailable"));
            return 0;
        }
        if (companion.level() != player.level()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.summon_other_dimension"));
            return 0;
        }
        ctx.getSource()
                .sendSuccess(() -> Component.translatable("friendai.command.summoned", companion.getName()), false);
        return 1;
    }

    /**
     * Creates an additional companion, refusing to exceed the server's per-owner quota.
     *
     * <p>The roster protocol and the companion tab exist, so public ingress is open: the new body can be selected
     * in the menu by its stable identity, addressed by name in chat and dismissed without touching a sibling. Every
     * refusal is the typed outcome of {@link CompanionManager#create}, never a body that does not exist.
     */
    private static int create(CommandContext<CommandSourceStack> ctx, String requested) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        CompanionManager manager = CompanionManager.get(ctx.getSource().getServer());
        var result = manager.create(player, requested);
        return switch (result) {
            case CompanionCreateResult.Created created -> {
                ctx.getSource()
                        .sendSuccess(
                                () -> Component.translatable(
                                        "friendai.command.created",
                                        CompanionNames.styled(created.name()),
                                        Component.literal(Integer.toString(manager.countedFor(player.getUUID())))),
                                false);
                yield 1;
            }
            case CompanionCreateResult.Refused refused -> {
                switch (refused.kind()) {
                    case LIMIT ->
                        ctx.getSource()
                                .sendFailure(Component.translatable(
                                        "friendai.command.create.limit", CompanionNames.styled(refused.name())));
                    case NAME_TAKEN ->
                        ctx.getSource()
                                .sendFailure(Component.translatable(
                                        "friendai.command.create.name_taken", CompanionNames.styled(refused.name())));
                    case INVALID_NAME ->
                        ctx.getSource().sendFailure(Component.translatable("friendai.command.create.invalid_name"));
                    case READ_ONLY, ID_EXISTS ->
                        ctx.getSource().sendFailure(Component.translatable("friendai.command.create.unavailable"));
                }
                yield 0;
            }
            case CompanionCreateResult.UnsafeSpawn unsafe -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.create.unsafe"));
                yield 0;
            }
            case CompanionCreateResult.InsertionFailed failed -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.create.failed"));
                yield 0;
            }
        };
    }

    /** Lists the owner's roster whatever the bodies are doing, with presence and the current activity. */
    private static int list(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        CompanionManager manager = CompanionManager.get(ctx.getSource().getServer());
        var page = manager.roster().roster().page(player.getUUID(), java.util.Optional.empty(), LIST_PAGE_SIZE);
        if (page.entries().isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.list.empty"), false);
            return 0;
        }
        int shown = manager.countedFor(player.getUUID());
        ctx.getSource()
                .sendSuccess(
                        () -> Component.translatable(
                                "friendai.command.list.header",
                                Component.literal(Integer.toString(shown)),
                                Component.literal(
                                        manager.limitPerOwner() == 0
                                                ? "\u221e"
                                                : Integer.toString(manager.limitPerOwner()))),
                        false);
        // A roster above one page is read to its end: the default quota of ten fits, but a raised or unlimited cap
        // must still list every member rather than silently hiding the rest.
        int listed = 0;
        java.util.Optional<CompanionId> cursor = java.util.Optional.empty();
        while (page != null) {
            for (var entry : page.entries()) {
                var loaded = manager.findById(entry.id());
                Component line = loaded.map(body -> Component.translatable(
                                "friendai.command.list.loaded",
                                CompanionNames.styled(entry.name()),
                                Component.literal(body.executionCoordinator().queueSummary())))
                        .orElse(Component.translatable(
                                "friendai.command.list.away", CompanionNames.styled(entry.name())));
                ctx.getSource().sendSuccess(() -> line, false);
                listed++;
            }
            cursor = page.next();
            page = cursor.isEmpty() ? null : manager.roster().roster().page(player.getUUID(), cursor, LIST_PAGE_SIZE);
        }
        return listed;
    }

    private static int summonNamed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var manager = CompanionManager.get(ctx.getSource().getServer());
        String name = StringArgumentType.getString(ctx, "name");
        var id = manager.resolveName(player.getUUID(), name);
        if (id.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.unknown_companion", name));
            return 0;
        }
        Component shown = manager.roster()
                .roster()
                .entry(id.get())
                .map(entry -> (Component) CompanionNames.styled(entry.name()))
                .orElse(Component.literal(name));
        return reportCall(ctx, manager.call(player.getUUID(), id.get()), shown);
    }

    private static int dismissNamed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var server = ctx.getSource().getServer();
        var manager = CompanionManager.get(server);
        String name = StringArgumentType.getString(ctx, "name");
        var id = manager.resolveName(player.getUUID(), name);
        if (id.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.unknown_companion", name));
            return 0;
        }
        Component shown = manager.roster()
                .roster()
                .entry(id.get())
                .map(entry -> (Component) CompanionNames.styled(entry.name()))
                .orElse(Component.literal(name));
        var result = manager.dismissTarget(player.getUUID(), id.get());
        if (result instanceof CompanionControlResult.Ok) {
            // End only the dismissed companion's free time, after a successful dismissal: a refused dismissal, or a
            // sibling's shift, must not be stopped.
            ServerRuntimeRegistry.getOrCreate(server)
                    .sessions()
                    .freeTime()
                    .stop(
                            player.getUUID(),
                            id.get(),
                            "dismissed",
                            dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_SPOKE);
        }
        return switch (result) {
            case CompanionControlResult.Ok ok -> {
                ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.dismissed", shown), false);
                yield 1;
            }
            case CompanionControlResult.Unavailable unavailable -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.dismiss.unavailable", shown));
                yield 0;
            }
            case CompanionControlResult.Missing missing -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.unknown_companion", name));
                yield 0;
            }
            default -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.dismiss.failed", shown));
                yield 0;
            }
        };
    }

    /** Prints the leader (the roster primary) the owner's crew and legacy owner-keyed operations resolve to. */
    private static int leader(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var manager = CompanionManager.get(ctx.getSource().getServer());
        var id = manager.roster().roster().primaryId(player.getUUID());
        if (id.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.leader_none"));
            return 0;
        }
        Component shown = manager.roster()
                .roster()
                .entry(id.get())
                .map(entry -> (Component) CompanionNames.styled(entry.name()))
                .orElse(Component.literal(id.get().value().toString()));
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.leader_current", shown), false);
        return 1;
    }

    /** Makes a named companion the owner's leader; the roster keeps the choice across reloads. */
    private static int leaderNamed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var manager = CompanionManager.get(ctx.getSource().getServer());
        String name = StringArgumentType.getString(ctx, "name");
        var id = manager.resolveName(player.getUUID(), name);
        if (id.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.unknown_companion", name));
            return 0;
        }
        boolean changed = manager.promote(player.getUUID(), id.get());
        boolean already = manager.roster().roster().primaryId(player.getUUID()).equals(java.util.Optional.of(id.get()));
        if (!changed && !already) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.leader_failed"));
            return 0;
        }
        Component shown = manager.roster()
                .roster()
                .entry(id.get())
                .map(entry -> (Component) CompanionNames.styled(entry.name()))
                .orElse(Component.literal(name));
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.leader_set", shown), false);
        return 1;
    }

    private static int stopNamed(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var server = ctx.getSource().getServer();
        var manager = CompanionManager.get(server);
        String name = StringArgumentType.getString(ctx, "name");
        var id = manager.resolveName(player.getUUID(), name);
        if (id.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.unknown_companion", name));
            return 0;
        }
        var companion = manager.findById(id.get());
        if (companion.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.companion_unloaded", name));
            return 0;
        }
        ServerRuntimeRegistry.getOrCreate(server).sessions().stopOne(companion.get(), "stopped by command");
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.stopped"), false);
        return 1;
    }

    private static int reportCall(
            CommandContext<CommandSourceStack> ctx, CompanionControlResult result, Component shown) {
        return switch (result) {
            case CompanionControlResult.Ok ok -> {
                ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.summoned", shown), false);
                yield 1;
            }
            case CompanionControlResult.Loading loading -> {
                ctx.getSource()
                        .sendSuccess(() -> Component.translatable("friendai.command.call.loading", shown), false);
                yield 1;
            }
            case CompanionControlResult.Unavailable unavailable -> {
                String key = switch (unavailable.reason()) {
                    case "other-dimension" -> "friendai.command.summon_other_dimension";
                    case "owner-offline" -> "friendai.command.call.owner_offline";
                    default -> "friendai.command.call.unavailable";
                };
                ctx.getSource().sendFailure(Component.translatable(key));
                yield 0;
            }
            case CompanionControlResult.Missing missing -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.unknown_companion", shown));
                yield 0;
            }
            default -> {
                ctx.getSource().sendFailure(Component.translatable("friendai.command.call.failed"));
                yield 0;
            }
        };
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestCompanionNames(CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder) {
        ServerPlayer player = ctx.getSource().getPlayer();
        if (player != null) {
            for (var entry : CompanionManager.get(ctx.getSource().getServer())
                    .roster()
                    .roster()
                    .page(player.getUUID(), java.util.Optional.empty(), 32)
                    .entries()) {
                builder.suggest(entry.name());
            }
        }
        return builder.buildFuture();
    }

    private static int dismiss(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        CompanionManager manager = CompanionManager.get(ctx.getSource().getServer());
        Component name =
                manager.find(player.getUUID()).map(CompanionEntity::getName).orElse(Component.empty());
        ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .sessions()
                .freeTime()
                .stop(player.getUUID(), "dismissed");
        if (manager.dismiss(player)) {
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.dismissed", name), false);
            return 1;
        }
        ctx.getSource().sendFailure(Component.translatable("friendai.command.no_companion"));
        return 0;
    }

    private static int freeTimeOn(CommandContext<CommandSourceStack> ctx, String wish) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var server = ctx.getSource().getServer();
        var companion = CompanionManager.get(server).find(player.getUUID());
        if (companion.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.no_companion"));
            return 0;
        }
        var driver = ServerRuntimeRegistry.getOrCreate(server).sessions().freeTime();
        if (driver.disabled()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.freetime.disabled"));
            return 0;
        }
        driver.start(companion.get(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, wish);
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.freetime.on"), false);
        return 1;
    }

    private static int freeTimePriority(CommandContext<CommandSourceStack> ctx, String value)
            throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var parsed = dev.friendai.agent.autonomy.FreeTimePriority.parse(value);
        if (parsed.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.freetime.priority.unknown", value));
            return 0;
        }
        var driver = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .sessions()
                .freeTime();
        driver.setPriority(player.getUUID(), parsed.get());
        Component label = Component.translatable(parsed.get().translationKey());
        ctx.getSource()
                .sendSuccess(() -> Component.translatable("friendai.command.freetime.priority.set", label), false);
        return 1;
    }

    private static int freeTimeOff(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .sessions()
                .freeTime()
                .stop(player.getUUID(), "owner ended free time");
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.freetime.off"), false);
        return 1;
    }

    /** Holds the companion's work or lets it continue; the owner's own switch, not a permission. */
    private static int pause(CommandContext<CommandSourceStack> ctx, boolean paused) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var companion = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .companions()
                .find(player.getUUID())
                .orElse(null);
        if (companion == null) {
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.pause.none"), false);
            return 0;
        }
        companion.executionCoordinator().setManualPause(paused);
        ctx.getSource()
                .sendSuccess(
                        () -> Component.translatable(
                                paused ? "friendai.command.pause.on" : "friendai.command.pause.off"),
                        true);
        return 1;
    }

    private static int speakStatus(CommandContext<CommandSourceStack> ctx) {
        boolean on =
                ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer()).config().chat.ambientSpeech;
        ctx.getSource()
                .sendSuccess(
                        () -> Component.translatable(on ? "friendai.command.speak.on" : "friendai.command.speak.off"),
                        false);
        return on ? 1 : 0;
    }

    private static int socialStatus(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var companion = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .companions()
                .find(player.getUUID())
                .orElse(null);
        if (companion == null) {
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.social.none"), false);
            return 0;
        }
        String reasons = companion.bondReasons().isEmpty() ? "-" : String.join("; ", companion.bondReasons());
        Component answer = Component.translatable(
                "friendai.command.social.status",
                Component.translatable(tierKey(companion.bondTier())),
                Component.translatable(moodKey(companion.syncedMood())),
                reasons);
        ctx.getSource().sendSuccess(() -> answer, false);
        return 1;
    }

    private static String tierKey(dev.friendai.features.social.BondLedger.Tier tier) {
        return switch (tier) {
            case STRANGER -> "friendai.social.tier.stranger";
            case ACQUAINTANCE -> "friendai.social.tier.acquaintance";
            case FRIEND -> "friendai.social.tier.friend";
            case CLOSE -> "friendai.social.tier.close";
        };
    }

    private static String moodKey(dev.friendai.features.social.Mood mood) {
        return switch (mood) {
            case CALM -> "friendai.social.mood.calm";
            case FOCUSED -> "friendai.social.mood.focused";
            case WORRIED -> "friendai.social.mood.worried";
            case PLEASED -> "friendai.social.mood.pleased";
            case DISPLEASED -> "friendai.social.mood.displeased";
            case COMBAT -> "friendai.social.mood.combat";
        };
    }

    private static int freeTimeStatus(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var driver = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .sessions()
                .freeTime();
        var status = driver.status(player.getUUID());
        Component answer = !status.on()
                ? Component.translatable("friendai.command.freetime.status.off", status.plannerModel())
                : Component.translatable(
                        "friendai.command.freetime.status.detail",
                        status.activity().isBlank() ? "-" : status.activity(),
                        status.why().isBlank() ? "-" : status.why(),
                        dev.friendai.agent.autonomy.FreeTimeText.decisionTranslationKey(status.next())
                                .<Component>map(Component::translatable)
                                .orElseGet(() -> Component.literal(status.next().isBlank() ? "-" : status.next())),
                        status.budget().isBlank() ? "-" : status.budget(),
                        status.last().isBlank() ? "-" : status.last(),
                        status.plannerModel().isBlank() ? "-" : status.plannerModel());
        ctx.getSource().sendSuccess(() -> answer, false);
        if (status.on() && !status.preference().isBlank()) {
            Component label = dev.friendai.agent.autonomy.FreeTimePriority.parse(status.preference())
                    .map(priority -> (Component) Component.translatable(priority.translationKey()))
                    .orElseGet(() -> Component.literal(status.preference()));
            String note = status.preferenceNote().isBlank() ? "" : "; " + status.preferenceNote();
            ctx.getSource()
                    .sendSuccess(
                            () -> Component.translatable("friendai.command.freetime.status.preference", label, note),
                            false);
        }
        if (status.on() && (!status.milestone().isBlank() || !status.blocker().isBlank())) {
            ctx.getSource()
                    .sendSuccess(
                            () -> Component.translatable(
                                    "friendai.command.freetime.status.development",
                                    status.milestone().isBlank() ? "-" : status.milestone(),
                                    status.developmentNext().isBlank() ? "-" : status.developmentNext(),
                                    status.blocker().isBlank() ? "-" : status.blocker()),
                            false);
        }
        return status.on() ? 1 : 0;
    }

    private static int logsPath(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        var sender = ctx.getSource().getPlayerOrException();
        Path path = dev.friendai.debug.LogPaths.commandPath(
                ctx.getSource().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT),
                sender.getUUID(),
                Operators.isOperator(sender));
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.logs.path", path.toString()), false);
        return 1;
    }

    private static int logsLevel(CommandContext<CommandSourceStack> ctx) {
        String level = StringArgumentType.getString(ctx, "level");
        var runtime = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer());
        try {
            List<String> problems = runtime.applyLoggingLevel(level);
            ctx.getSource()
                    .sendSuccess(
                            () -> Component.translatable("friendai.command.logs.level_set", level, problems.size()),
                            true);
            return 1;
        } catch (RuntimeException failure) {
            ctx.getSource()
                    .sendFailure(Component.translatable(
                            "friendai.command.logs.failed", failure.getClass().getSimpleName()));
            return 0;
        }
    }

    private static int logsPrune(CommandContext<CommandSourceStack> ctx) {
        var runtime = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer());
        try {
            int removed = runtime.pruneLogs();
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.logs.pruned", removed), true);
            return 1;
        } catch (RuntimeException failure) {
            ctx.getSource()
                    .sendFailure(Component.translatable(
                            "friendai.command.logs.failed", failure.getClass().getSimpleName()));
            return 0;
        }
    }

    private static int diagnose(CommandContext<CommandSourceStack> ctx, boolean includeChat)
            throws CommandSyntaxException {
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        return diagnoseFor(ctx, sender, includeChat);
    }

    private static int diagnoseFor(CommandContext<CommandSourceStack> ctx, ServerPlayer target, boolean includeChat)
            throws CommandSyntaxException {
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        CommandSourceStack source = ctx.getSource();
        if (!DiagnoseAccess.allowed(sender.getUUID(), target.getUUID(), Operators.isOperator(sender))) {
            source.sendFailure(Component.translatable("friendai.error.access"));
            return 0;
        }
        var server = source.getServer();
        var runtime = ServerRuntimeRegistry.getOrCreate(server);
        if (CompanionManager.get(server).find(target.getUUID()).isEmpty()) {
            source.sendFailure(Component.translatable("friendai.command.no_companion"));
            return 0;
        }
        Map<String, String> files;
        try {
            files = DiagnosticCollector.collect(
                    runtime, target, includeChat, runtime.sessions().debug().redactor());
        } catch (RuntimeException error) {
            source.sendFailure(Component.translatable(
                    "friendai.command.diagnose.failed", error.getClass().getSimpleName()));
            return 0;
        }
        DiagnosticSnapshot snapshot = dev.friendai.debug.DiagnosticCapture.snapshot(runtime, target);
        runtime.diagnostics()
                .writeIncident(
                        files,
                        snapshot,
                        runtime.fileLog().flushStatus(),
                        runtime.sessions().debug().redactor())
                .whenComplete((path, error) -> server.execute(() -> {
                    if (error != null) {
                        Throwable cause = error.getCause() == null ? error : error.getCause();
                        source.sendFailure(Component.translatable(
                                "friendai.command.diagnose.failed",
                                cause.getClass().getSimpleName()));
                    } else {
                        source.sendSuccess(
                                () -> Component.translatable("friendai.command.diagnose.written", path.toString()),
                                false);
                    }
                }));
        return 1;
    }

    private static String versionOf(String id) {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer(id)
                    .map(container -> container.getMetadata().getVersion().getFriendlyString())
                    .orElse("");
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static int stop(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var server = ctx.getSource().getServer();
        var companion = CompanionManager.get(server).find(player.getUUID());
        if (companion.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.no_companion"));
            return 0;
        }
        ServerRuntimeRegistry.getOrCreate(server).sessions().stopOne(companion.get(), "stopped by command");
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.stopped"), false);
        return 1;
    }

    private static int inventory(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var companion = CompanionManager.get(ctx.getSource().getServer()).find(player.getUUID());
        if (companion.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.no_companion"));
            return 0;
        }
        InventoryAccess.Denial denial = FriendaiMenus.open(player, companion.get());
        if (denial != InventoryAccess.Denial.NONE) {
            ctx.getSource()
                    .sendFailure(Component.translatable(
                            denial == InventoryAccess.Denial.NOT_OWNER
                                    ? "friendai.inventory.not_owner"
                                    : "friendai.inventory.unavailable"));
            return 0;
        }
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        var server = ctx.getSource().getServer();
        var runtime = ServerRuntimeRegistry.getOrCreate(server);
        var companion = CompanionManager.get(server).find(player.getUUID());
        if (companion.isEmpty()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.no_companion"));
            return 0;
        }
        String task = companion
                .get()
                .executionCoordinator()
                .current()
                .map(Task::describe)
                .orElse("none");
        boolean thinking = runtime.sessions()
                .brainOf(player.getUUID())
                .map(b -> b.isThinking())
                .orElse(false);
        UserMessage message = UserMessage.of(
                "friendai.command.status",
                runtime.sessions().activeProvider(),
                runtime.sessions().activeModel(),
                task,
                UserMessage.of(thinking ? "friendai.common.yes" : "friendai.common.no"));
        ctx.getSource().sendSuccess(() -> Components.of(message), false);
        if (!runtime.sessions().modelUsable()) {
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.status.offline"), false);
        }
        return 1;
    }

    private static int settings(CommandContext<CommandSourceStack> ctx) {
        var config =
                ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer()).config();
        var profile = config.profiles.getOrDefault(config.activeProfile, new ServerConfig.ProfileConfig());
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.settings.header"), false);
        settingsLine(ctx, "friendai.config.provider", profile.provider);
        settingsLine(ctx, "friendai.config.model", profile.model);
        settingsLine(ctx, "friendai.config.initiative", config.agent.initiative);
        settingsLine(
                ctx,
                "friendai.config.chunk_loading",
                config.companion.chunkLoading.enabled + " (" + config.companion.chunkLoading.radius + ")");
        settingsLine(ctx, "friendai.config.hearing_radius", Integer.toString(config.chat.hearingRadius));
        settingsLine(ctx, "friendai.config.memory.enabled", Boolean.toString(config.memory.enabled));
        settingsLine(ctx, "friendai.config.skills.enabled", Boolean.toString(config.skills.enabled));
        return 1;
    }

    private static void settingsLine(CommandContext<CommandSourceStack> ctx, String label, String value) {
        ctx.getSource()
                .sendSuccess(
                        () -> Component.translatable(
                                "friendai.command.settings.line", Component.translatable(label), value),
                        false);
    }

    private static int trust(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        ServerPlayer target = EntityArgument.getPlayer(ctx, "player");
        if (target.getUUID().equals(sender.getUUID())) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.trust.self"));
            return 0;
        }
        String name = target.getName().getString();
        boolean changed = book(ctx.getSource()).setTrusted(target.getUUID(), name, true, System.currentTimeMillis());
        if (changed) settleAuthority(ctx.getSource().getServer(), sender.getUUID());
        ctx.getSource()
                .sendSuccess(
                        () -> Component.translatable(
                                changed ? "friendai.command.trust.added" : "friendai.command.trust.already", name),
                        false);
        return changed ? 1 : 0;
    }

    private static int untrust(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        String name = StringArgumentType.getString(ctx, "name");
        var book = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .memory()
                .book(sender.getUUID());
        var record = book.findByName(name);
        if (record.isEmpty() || !record.get().trusted()) {
            ctx.getSource().sendFailure(Component.translatable("friendai.command.untrust.unknown", name));
            return 0;
        }
        book.setTrusted(record.get().uuid(), record.get().lastName(), false, System.currentTimeMillis());
        settleAuthority(ctx.getSource().getServer(), sender.getUUID());
        ctx.getSource()
                .sendSuccess(
                        () -> Component.translatable(
                                "friendai.command.untrust.removed", record.get().lastName()),
                        false);
        return 1;
    }

    /** A trust change settles the work already admitted under the old grant before the next tick can act on it. */
    private static void settleAuthority(MinecraftServer server, UUID owner) {
        ServerRuntimeRegistry.getOrCreate(server).sessions().authorityChanged(owner);
    }

    private static int trusted(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        List<PlayerRecord> records = ServerRuntimeRegistry.getOrCreate(
                        ctx.getSource().getServer())
                .memory()
                .book(sender.getUUID())
                .trusted();
        if (records.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.trusted.none"), false);
            return 0;
        }
        String names = records.stream().map(PlayerRecord::lastName).collect(Collectors.joining(", "));
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.command.trusted.list", names), false);
        return records.size();
    }

    /** Applies or cancels the player's own pending trust request; the buttons run these commands. */
    private static int pending(CommandContext<CommandSourceStack> ctx, boolean confirm) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        int id = IntegerArgumentType.getInteger(ctx, "id");
        boolean applied = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .trust()
                .apply(player.getUUID(), id, confirm);
        if (!applied) {
            ctx.getSource().sendFailure(Component.translatable("friendai.trust.none"));
            return 0;
        }
        return 1;
    }

    private static int approvePlan(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        long id = LongArgumentType.getLong(ctx, "id");
        var runtime = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer());
        var caller = new Caller(player.getUUID(), player.getName().getString(), AccessLevel.OWNER);
        // A show-only proposal lives on the brain of the companion that was asked, which may be a sibling: find the
        // proposal by its id across every loaded companion, so approving a sibling's proposal works and never
        // approves the primary's proposal of the same number.
        dev.friendai.agent.turn.CompanionBrain holder = null;
        java.util.OptionalLong pendingId = java.util.OptionalLong.empty();
        for (var brain : runtime.sessions().brainsOf(player.getUUID())) {
            var pending = brain.pendingPlanId(player.getUUID());
            if (pending.isPresent() && pending.getAsLong() == id) {
                holder = brain;
                pendingId = pending;
                break;
            }
        }
        if (holder == null) {
            ctx.getSource().sendFailure(Component.translatable("friendai.plan.not_pending", id));
            return 0;
        }
        var outcome = holder.approvePendingPlanOutcome(caller, id);
        if (!outcome.started()) {
            // The proposal existed but could not be applied (expired between the check and the approval, or refused
            // by admission). Report the real refusal, never "approved and started".
            String key = outcome.note().contains("expired") ? "friendai.plan.expired" : "friendai.plan.unavailable";
            ctx.getSource().sendFailure(Component.translatable(key, id));
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.translatable("friendai.plan.approved", id), false);
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> memoryCommand() {
        return Commands.literal("memory")
                .then(Commands.literal("list")
                        .executes(ctx -> memoryList(ctx, null))
                        .then(Commands.argument("target", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    suggestMemoryTargets(ctx.getSource(), builder, false);
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> memoryList(ctx, StringArgumentType.getString(ctx, "target")))))
                .then(Commands.literal("forget")
                        .then(Commands.argument("id", IntegerArgumentType.integer(1))
                                .executes(ctx -> memoryForget(ctx, IntegerArgumentType.getInteger(ctx, "id")))))
                .then(Commands.literal("clear")
                        .then(Commands.argument("target", StringArgumentType.word())
                                .suggests((ctx, builder) -> {
                                    suggestMemoryTargets(ctx.getSource(), builder, true);
                                    return builder.buildFuture();
                                })
                                .executes(ctx -> memoryClear(ctx, StringArgumentType.getString(ctx, "target")))));
    }

    private static void suggestMemoryTargets(CommandSourceStack source, SuggestionsBuilder builder, boolean withAll) {
        if (withAll) {
            builder.suggest("all");
        }
        builder.suggest("world");
        try {
            ServerPlayer sender = source.getPlayerOrException();
            for (PlayerRecord record : ServerRuntimeRegistry.getOrCreate(source.getServer())
                    .memory()
                    .book(sender.getUUID())
                    .players()) {
                if (record.lastName() != null && !record.lastName().isBlank()) {
                    builder.suggest(record.lastName());
                }
            }
        } catch (CommandSyntaxException e) {
            // The console has no book: only the literals are suggested.
        }
    }

    private static int memoryList(CommandContext<CommandSourceStack> ctx, String target) throws CommandSyntaxException {
        if (!memoryEnabled(ctx)) {
            return 0;
        }
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        MemoryBook book = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .memory()
                .book(sender.getUUID());
        for (UserMessage message : MemoryReport.list(book, sender.getUUID(), target)) {
            ctx.getSource().sendSuccess(() -> Components.of(message), false);
        }
        return 1;
    }

    private static int memoryForget(CommandContext<CommandSourceStack> ctx, int id) throws CommandSyntaxException {
        if (!memoryEnabled(ctx)) {
            return 0;
        }
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        MemoryBook book = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .memory()
                .book(sender.getUUID());
        UserMessage message = MemoryReport.forget(book, id);
        ctx.getSource().sendSuccess(() -> Components.of(message), false);
        return 1;
    }

    private static int memoryClear(CommandContext<CommandSourceStack> ctx, String target)
            throws CommandSyntaxException {
        if (!memoryEnabled(ctx)) {
            return 0;
        }
        ServerPlayer sender = ctx.getSource().getPlayerOrException();
        MemoryBook book = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer())
                .memory()
                .book(sender.getUUID());
        UserMessage message = MemoryReport.clear(book, target);
        ctx.getSource().sendSuccess(() -> Components.of(message), false);
        return 1;
    }

    private static boolean memoryEnabled(CommandContext<CommandSourceStack> ctx) {
        if (ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer()).config().memory.enabled) {
            return true;
        }
        ctx.getSource().sendFailure(Component.translatable("friendai.command.memory.disabled"));
        return false;
    }

    /** The sender's memory book: trust belongs to the owner, not to a companion entity. */
    private static MemoryBook book(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer sender = source.getPlayerOrException();
        return ServerRuntimeRegistry.getOrCreate(source.getServer()).memory().book(sender.getUUID());
    }

    private static int reload(CommandContext<CommandSourceStack> ctx) {
        var runtime = ServerRuntimeRegistry.getOrCreate(ctx.getSource().getServer());
        List<String> problems = runtime.reloadConfig();
        problems.forEach(p -> FriendaiMod.LOGGER.warn("Config reload: {}", p));
        ctx.getSource()
                .sendSuccess(
                        () -> problems.isEmpty()
                                ? Component.translatable("friendai.command.reloaded")
                                : Component.translatable("friendai.command.reloaded_with_fixes", problems.size()),
                        true);
        return 1;
    }
}
