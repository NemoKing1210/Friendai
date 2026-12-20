package dev.friendai.server.agent.social;

import com.google.gson.JsonObject;
import dev.friendai.FriendaiMod;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.conversation.ActivityOfferPolicy;
import dev.friendai.features.conversation.ConfirmationMatcher;
import dev.friendai.features.places.PlaceQuery;
import dev.friendai.features.social.ConversationCadence;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.world.targeting.Threats;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Server-side consent-gated small-chore offers. One in-memory session per owner holds at most one pending offer,
 * expires it after the policy's minute, counts ignored offers and pauses after two, and accepts only the owner's
 * explicit yes within hearing after rechecking the live world. Uses the normal dialogue event and task queue.
 */
public final class ActivityOfferService {
    private static final double OWNER_NEAR = 12.0;
    private static final double TARGET_RANGE = 48.0;
    private static final double TRADER_RANGE = 32.0;
    private static final int WATER_RADIUS = 8;

    private record TargetPlan(
            ActivityOfferPolicy.Target target,
            String tool,
            JsonObject args,
            BlockPos pos,
            UUID traderId,
            long placeId,
            String placeName,
            String dimension) {
        boolean inRange(ServerRuntime runtime, CompanionEntity companion, ServerPlayer owner) {
            ServerLevel level = (ServerLevel) companion.level();
            if (traderId != null) {
                Entity entity = level.getEntity(traderId);
                if (entity == null) return false;
                double range = TRADER_RANGE * TRADER_RANGE;
                return companion.distanceToSqr(entity) <= range
                        && (owner.level() != level || owner.distanceToSqr(entity) <= range);
            }
            if (pos == null) return false;
            double range = TARGET_RANGE * TARGET_RANGE;
            return companion.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5) <= range
                    && (owner.level() != level
                            || owner.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5) <= range);
        }

        boolean valid(ServerRuntime runtime, CompanionEntity companion) {
            if (!(companion.level() instanceof ServerLevel level)) return false;
            if (!level.dimension().identifier().toString().equals(dimension)) return false;
            return switch (target.kind()) {
                case FETCH_WATER ->
                    pos != null
                            && isWaterSource(level, pos)
                            && companion.inventory().countItem(Items.BUCKET) > 0;
                case CARRY_TO_HOME_CHEST -> placeExists(runtime, companion, placeId) && hasCarriedItems(companion);
                case HARVEST_RIPE ->
                    placeExists(runtime, companion, placeId) && hasRipeCrop(runtime, companion, placeId);
                case SCOUT_TRADERS -> {
                    Entity entity = traderId == null ? null : level.getEntity(traderId);
                    yield entity instanceof Merchant && entity.isAlive() && !entity.isRemoved();
                }
                case INVITE_FISH ->
                    pos != null && companion.inventory().countItem(Items.FISHING_ROD) > 0 && isWaterSource(level, pos);
            };
        }
    }

    private static final class OwnerState {
        final UUID owner;
        ActivityOfferPolicy.Offer open;
        TargetPlan plan;
        String companionName = "";
        CompanionId companionId;
        long lastOfferMillis;
        int consecutiveMissed;

        OwnerState(UUID owner) {
            this.owner = owner;
        }
    }

    private final Map<UUID, OwnerState> states = new HashMap<>();

    /** Attempts one offer for a quiet, free owner moment; true when an event was posted. */
    public boolean maybeOffer(
            ServerRuntime runtime,
            UUID owner,
            CompanionEntity companion,
            ServerPlayer player,
            ConversationCadence cadence,
            ConversationCadence.Scene scene,
            long gameTick) {
        if (runtime == null || owner == null || companion == null || player == null) return false;
        if (!owner.equals(player.getUUID()) || !owner.equals(companion.ownerUuid())) return false;
        long nowMillis = gameMillis(gameTick);
        OwnerState state = states.computeIfAbsent(owner, OwnerState::new);
        expire(runtime, state, nowMillis);
        if (state.open != null) return false;
        if (ActivityOfferPolicy.pausedAfterMisses(state.consecutiveMissed)) return false;
        Optional<TargetPlan> found = findTarget(runtime, owner, companion, player);
        if (found.isEmpty()) return false;
        TargetPlan plan = found.get();
        boolean idle = companion.idle()
                && !companion.executionCoordinator().paused()
                && !companion.executionCoordinator().suspended()
                && !companion.executionCoordinator().stoppedByOrder()
                && !companion.executionCoordinator().autonomousActive()
                && !companion.executionCoordinator().hasWork();
        boolean safe = companion.getTarget() == null
                && companion.getHealth() >= companion.getMaxHealth() * 0.5f
                && !companion.isOnFire()
                && player.hurtTime == 0
                && Threats.dangersNear((ServerLevel) companion.level(), companion.position(), 12, companion)
                        .isEmpty();
        boolean ownerNear = player.level() == companion.level()
                && player.distanceToSqr(companion) <= OWNER_NEAR * OWNER_NEAR
                && player.containerMenu == player.inventoryMenu;
        boolean ownerHasQueuedWork = runtime.goals()
                        .board(owner)
                        .primary()
                        .filter(goal -> goal.status() == dev.friendai.agent.goal.GoalStatus.ACTIVE)
                        .isPresent()
                || runtime.freeTime().state(owner).on();
        boolean inRange = plan.inRange(runtime, companion, player);
        boolean valid = plan.valid(runtime, companion);
        ActivityOfferPolicy.Facts facts = new ActivityOfferPolicy.Facts(
                idle,
                safe,
                ownerNear,
                ownerHasQueuedWork,
                inRange,
                valid,
                nowMillis,
                state.lastOfferMillis,
                state.consecutiveMissed);
        Optional<ActivityOfferPolicy.Offer> offered = ActivityOfferPolicy.offer(plan.target(), facts);
        if (offered.isEmpty()) return false;
        state.open = offered.get();
        state.plan = plan;
        state.companionName = companion.getName().getString();
        state.companionId = companion.companionId().orElse(null);
        state.lastOfferMillis = nowMillis;
        runtime.sessions()
                .post(
                        owner,
                        state.companionId,
                        new BrainEvent.ActivityOffer(
                                plan.target().kind().name().toLowerCase(Locale.ROOT),
                                plan.target().label()));
        FriendaiMod.LOGGER.debug(
                "Activity offer for {}: {} at {}",
                owner,
                plan.target().kind(),
                plan.target().id());
        return true;
    }

    /** Expires pending offers for every owner and counts unanswered ones as missed. */
    public void expire(ServerRuntime runtime, long gameTick) {
        long nowMillis = gameMillis(gameTick);
        for (OwnerState state : List.copyOf(states.values())) {
            expire(runtime, state, nowMillis);
        }
    }

    private void expire(ServerRuntime runtime, OwnerState state, long nowMillis) {
        if (state.open == null || !state.open.expired(nowMillis)) return;
        state.consecutiveMissed =
                ActivityOfferPolicy.missedOfferCount(state.open, nowMillis, state.consecutiveMissed, false);
        state.open = null;
        state.plan = null;
        FriendaiMod.LOGGER.debug(
                "Activity offer for {} expired unmatched ({} ignored in a row)", state.owner, state.consecutiveMissed);
    }

    /**
     * Resolves an owner's yes/no for an open offer. Only an owner within hearing of the offering companion can
     * resolve it; any other line returns false so ordinary chat continues.
     */
    public boolean answer(ServerRuntime runtime, ServerPlayer speaker, String text) {
        if (runtime == null || speaker == null || text == null) return false;
        long gameTick = runtime.server().overworld().getGameTime();
        long nowMillis = gameMillis(gameTick);
        OwnerState state = states.get(speaker.getUUID());
        if (state == null) return false;
        expire(runtime, state, nowMillis);
        if (state.open == null || state.plan == null || state.companionId == null) return false;
        CompanionEntity companion =
                runtime.companions().findById(state.companionId).orElse(null);
        if (companion == null
                || companion.ownerUuid() == null
                || !companion.ownerUuid().equals(speaker.getUUID())) {
            return false;
        }
        int hearing = Math.max(4, runtime.config().chat.hearingRadius);
        if (speaker.level() != companion.level() || speaker.distanceToSqr(companion) > (double) hearing * hearing) {
            return false;
        }
        ConfirmationMatcher.Answer answer =
                ConfirmationMatcher.match(text, companion.getName().getString());
        if (answer == ConfirmationMatcher.Answer.NONE) return false;
        boolean worldValid = state.plan.valid(runtime, companion);
        ActivityOfferPolicy.Facts now = eligibility(runtime, speaker, companion, state.plan, state, nowMillis);
        ActivityOfferPolicy.Resolution resolution = ActivityOfferPolicy.resolve(
                state.open,
                nowMillis,
                speaker.getUUID().toString(),
                state.owner.toString(),
                state.companionName,
                text,
                worldValid,
                now.eligible());
        return switch (resolution) {
            case NONE -> false;
            case DECLINED -> {
                state.open = null;
                state.plan = null;
                state.consecutiveMissed = 0;
                FriendaiMod.LOGGER.debug("Activity offer for {} declined", state.owner);
                yield true;
            }
            case TIMED_OUT -> {
                expire(runtime, state, nowMillis);
                yield false;
            }
            case TARGET_INVALID -> {
                state.open = null;
                state.plan = null;
                state.consecutiveMissed = 0;
                FriendaiMod.LOGGER.debug(
                        "Activity offer for {} accepted but the target is no longer valid", state.owner);
                yield true;
            }
            case ACCEPTED -> {
                TargetPlan plan = state.plan;
                state.open = null;
                state.plan = null;
                state.consecutiveMissed = 0;
                JsonObject args = plan.args().deepCopy();
                ToolResult result = runtime.sessions()
                        .runTool(
                                companion,
                                new ToolCall("offer-" + UUID.randomUUID(), plan.tool(), args, args.toString(), null),
                                new Caller(speaker.getUUID(), speaker.getName().getString(), AccessLevel.OWNER));
                FriendaiMod.LOGGER.debug(
                        "Activity offer for {} accepted ({}): {}",
                        state.owner,
                        plan.tool(),
                        result.error() ? "refused" : "queued");
                yield true;
            }
        };
    }

    private ActivityOfferPolicy.Facts eligibility(
            ServerRuntime runtime,
            ServerPlayer player,
            CompanionEntity companion,
            TargetPlan plan,
            OwnerState state,
            long nowMillis) {
        boolean idle = companion.idle()
                && !companion.executionCoordinator().paused()
                && !companion.executionCoordinator().suspended()
                && !companion.executionCoordinator().stoppedByOrder()
                && !companion.executionCoordinator().autonomousActive()
                && !companion.executionCoordinator().hasWork();
        boolean safe = companion.getTarget() == null
                && companion.getHealth() >= companion.getMaxHealth() * 0.5f
                && !companion.isOnFire()
                && player.hurtTime == 0
                && Threats.dangersNear((ServerLevel) companion.level(), companion.position(), 12, companion)
                        .isEmpty();
        boolean ownerNear = player.level() == companion.level()
                && player.distanceToSqr(companion) <= OWNER_NEAR * OWNER_NEAR
                && player.containerMenu == player.inventoryMenu;
        boolean ownerHasQueuedWork = runtime.goals()
                        .board(state.owner)
                        .primary()
                        .filter(goal -> goal.status() == dev.friendai.agent.goal.GoalStatus.ACTIVE)
                        .isPresent()
                || runtime.freeTime().state(state.owner).on();
        // The offer itself is current, so its own 10-minute cooldown does not invalidate the acceptance check.
        return new ActivityOfferPolicy.Facts(
                idle,
                safe,
                ownerNear,
                ownerHasQueuedWork,
                plan.inRange(runtime, companion, player),
                true,
                nowMillis,
                0L,
                0);
    }

    public void onOwnerSpoke(UUID owner) {
        OwnerState state = owner == null ? null : states.get(owner);
        if (state != null && state.open == null) state.consecutiveMissed = 0;
    }

    public void onOwnerLeft(UUID owner) {
        if (owner != null) states.remove(owner);
    }

    public void close() {
        states.clear();
    }

    public boolean hasOpen(UUID owner) {
        OwnerState state = owner == null ? null : states.get(owner);
        return state != null && state.open != null;
    }

    private static long gameMillis(long gameTick) {
        return Math.max(0L, gameTick) * 50L;
    }

    private static Optional<TargetPlan> findTarget(
            ServerRuntime runtime, UUID owner, CompanionEntity companion, ServerPlayer player) {
        if (!(companion.level() instanceof ServerLevel level)) return Optional.empty();
        String dimension = level.dimension().identifier().toString();

        if (companion.inventory().countItem(Items.BUCKET) > 0) {
            Optional<WaterTarget> water = findWater(runtime, companion, dimension);
            if (water.isPresent()) {
                WaterTarget found = water.get();
                JsonObject args = new JsonObject();
                args.addProperty("action", "fill");
                args.addProperty("x", found.pos().getX());
                args.addProperty("y", found.pos().getY());
                args.addProperty("z", found.pos().getZ());
                return Optional.of(new TargetPlan(
                        new ActivityOfferPolicy.Target(
                                ActivityOfferPolicy.Kind.FETCH_WATER,
                                "water:" + found.pos().asLong(),
                                found.label()),
                        "use_bucket",
                        args,
                        found.pos(),
                        null,
                        0L,
                        "",
                        dimension));
            }
        }

        if (hasCarriedItems(companion)) {
            Optional<Place> home = nearestPlace(runtime, companion, Set.of(PlaceKind.STORAGE, PlaceKind.HOUSE));
            if (home.isPresent()
                    && inRange(
                            companion,
                            player,
                            home.get().anchor().x(),
                            home.get().anchor().y(),
                            home.get().anchor().z())) {
                Place place = home.get();
                JsonObject args = new JsonObject();
                args.addProperty("place", place.name());
                return Optional.of(new TargetPlan(
                        new ActivityOfferPolicy.Target(
                                ActivityOfferPolicy.Kind.CARRY_TO_HOME_CHEST, "place:" + place.id(), place.name()),
                        "deposit_items",
                        args,
                        new BlockPos(
                                place.anchor().x(),
                                place.anchor().y(),
                                place.anchor().z()),
                        null,
                        place.id(),
                        place.name(),
                        dimension));
            }
        }

        Optional<Place> farm = nearestPlace(runtime, companion, Set.of(PlaceKind.FARM));
        if (farm.isPresent()
                && inRange(
                        companion,
                        player,
                        farm.get().anchor().x(),
                        farm.get().anchor().y(),
                        farm.get().anchor().z())
                && hasRipeCrop(runtime, companion, farm.get().id())) {
            Place place = farm.get();
            JsonObject args = new JsonObject();
            args.addProperty("place", place.name());
            return Optional.of(new TargetPlan(
                    new ActivityOfferPolicy.Target(
                            ActivityOfferPolicy.Kind.HARVEST_RIPE, "farm:" + place.id(), place.name()),
                    "farm",
                    args,
                    new BlockPos(
                            place.anchor().x(),
                            place.anchor().y(),
                            place.anchor().z()),
                    null,
                    place.id(),
                    place.name(),
                    dimension));
        }

        Optional<Entity> trader = nearbyTrader(level, companion, player);
        if (trader.isPresent()) {
            Entity entity = trader.get();
            JsonObject args = new JsonObject();
            args.addProperty("trader", entity.getUUID().toString());
            return Optional.of(new TargetPlan(
                    new ActivityOfferPolicy.Target(
                            ActivityOfferPolicy.Kind.SCOUT_TRADERS,
                            "trader:" + entity.getUUID(),
                            entity.getName().getString()),
                    "inspect_trader",
                    args,
                    null,
                    entity.getUUID(),
                    0L,
                    "",
                    dimension));
        }

        if (companion.inventory().countItem(Items.FISHING_ROD) > 0) {
            Optional<BlockPos> water = nearestWater(level, companion.blockPosition(), WATER_RADIUS);
            if (water.isPresent()) {
                JsonObject args = new JsonObject();
                args.addProperty("count", 1);
                return Optional.of(new TargetPlan(
                        new ActivityOfferPolicy.Target(
                                ActivityOfferPolicy.Kind.INVITE_FISH, "fish:water", "nearby water"),
                        "fish",
                        args,
                        water.get(),
                        null,
                        0L,
                        "",
                        dimension));
            }
        }
        return Optional.empty();
    }

    private record WaterTarget(BlockPos pos, String label) {}

    private static Optional<WaterTarget> findWater(ServerRuntime runtime, CompanionEntity companion, String dimension) {
        if (!(companion.level() instanceof ServerLevel level)) return Optional.empty();
        for (Place place : runtime.placeService().all(companion)) {
            if (!place.dimension().equals(dimension)) continue;
            String name = (place.name() + " " + place.label()).toLowerCase(Locale.ROOT);
            if (!name.contains("well") && !name.contains("water")) continue;
            int radius = Math.min(place.radius(), WATER_RADIUS);
            Optional<BlockPos> found = nearestWaterInPlace(level, place, radius);
            if (found.isPresent()) return Optional.of(new WaterTarget(found.get(), place.name()));
        }
        Optional<BlockPos> nearby = nearestWater(level, companion.blockPosition(), WATER_RADIUS);
        return nearby.map(pos -> new WaterTarget(pos, "a water source nearby"));
    }

    private static Optional<BlockPos> nearestWaterInPlace(ServerLevel level, Place place, int radius) {
        BlockPos origin = new BlockPos(
                place.anchor().x(), place.anchor().y(), place.anchor().z());
        for (int radiusStep = 1; radiusStep <= radius; radiusStep++) {
            Optional<BlockPos> found = nearestWater(level, origin, radiusStep);
            if (found.isPresent()
                    && place.contains(new dev.friendai.foundation.spatial.Pos(
                            found.get().getX(), found.get().getY(), found.get().getZ()))) {
                return found;
            }
        }
        return Optional.empty();
    }

    private static Optional<BlockPos> nearestWater(ServerLevel level, BlockPos origin, int radius) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos :
                BlockPos.betweenClosed(origin.offset(-radius, -2, -radius), origin.offset(radius, 2, radius))) {
            if (!isWaterSource(level, pos)) continue;
            double distance = pos.distSqr(origin);
            if (distance < bestDistance) {
                best = pos.immutable();
                bestDistance = distance;
            }
        }
        return Optional.ofNullable(best);
    }

    private static boolean isWaterSource(ServerLevel level, BlockPos pos) {
        if (pos == null || !level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isSource() && state.getFluidState().is(FluidTags.WATER);
    }

    private static Optional<Place> nearestPlace(
            ServerRuntime runtime, CompanionEntity companion, Set<PlaceKind> kinds) {
        String dimension = companion.level().dimension().identifier().toString();
        List<PlaceQuery.Result> results = runtime.placeService()
                .find(companion, new PlaceQuery.Request(Optional.empty(), kinds, Optional.empty(), 1, false));
        for (PlaceQuery.Result result : results) {
            if (result.place().dimension().equals(dimension)) return Optional.of(result.place());
        }
        return Optional.empty();
    }

    private static boolean placeExists(ServerRuntime runtime, CompanionEntity companion, long placeId) {
        String dimension = companion.level().dimension().identifier().toString();
        return runtime.placeService().all(companion).stream()
                .anyMatch(place -> place.id() == placeId && place.dimension().equals(dimension));
    }

    private static boolean inRange(CompanionEntity companion, ServerPlayer owner, int x, int y, int z) {
        double range = TARGET_RANGE * TARGET_RANGE;
        if (owner.level() != companion.level()) return companion.distanceToSqr(x + 0.5, y, z + 0.5) <= range;
        return companion.distanceToSqr(x + 0.5, y, z + 0.5) <= range
                && owner.distanceToSqr(x + 0.5, y, z + 0.5) <= range;
    }

    private static boolean hasCarriedItems(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            if (!companion.inventory().getItem(slot).isEmpty()) return true;
        }
        return false;
    }

    private static boolean hasRipeCrop(ServerRuntime runtime, CompanionEntity companion, long placeId) {
        if (!(companion.level() instanceof ServerLevel level)) return false;
        Place place = null;
        for (Place candidate : runtime.placeService().all(companion)) {
            if (candidate.id() == placeId) {
                place = candidate;
                break;
            }
        }
        if (place == null
                || !place.dimension().equals(level.dimension().identifier().toString())) return false;
        int radius = Math.min(place.radius(), WATER_RADIUS);
        BlockPos origin = new BlockPos(
                place.anchor().x(), place.anchor().y(), place.anchor().z());
        for (BlockPos pos :
                BlockPos.betweenClosed(origin.offset(-radius, -1, -radius), origin.offset(radius, 2, radius))) {
            if (!place.contains(new dev.friendai.foundation.spatial.Pos(pos.getX(), pos.getY(), pos.getZ()))) continue;
            if (!level.isLoaded(pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) return true;
        }
        return false;
    }

    private static Optional<Entity> nearbyTrader(ServerLevel level, CompanionEntity companion, ServerPlayer owner) {
        AABB box = companion.getBoundingBox().inflate(TRADER_RANGE);
        List<Entity> traders = level.getEntitiesOfClass(
                Entity.class, box, entity -> entity instanceof Merchant && entity.isAlive() && !entity.isRemoved());
        Entity best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity trader : traders) {
            double distance = trader.distanceToSqr(companion);
            if (owner.level() == level && owner.distanceToSqr(trader) > TRADER_RANGE * TRADER_RANGE) continue;
            if (distance < bestDistance) {
                best = trader;
                bestDistance = distance;
            }
        }
        return Optional.ofNullable(best);
    }
}
