package dev.friendai.task.interact;

import com.mojang.authlib.GameProfile;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.placements.minecraft.PlacedService;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.targeting.Threats;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The companion's "hands": one Fabric fake player per companion, so vanilla code performs placements and
 * right-clicks (orientation, sounds, block entities) and protection sees a player.
 *
 * <p>Anything left in the fake player's inventory after an action goes back to the companion, so items are never
 * lost or duplicated.
 */
public final class CompanionHands {
    /** How long the companion keeps facing the place it clicked; long enough for a half turn at the capped rate. */
    private static final int FACE_HOLD_TICKS = 6;

    private static final ItemMatcher ARROW_MATCHER =
            ItemMatcher.parse("minecraft:arrow").orElseThrow();

    private static final ThreadLocal<MeleeStrike> ACTIVE_STRIKE = new ThreadLocal<>();

    private record MeleeStrike(CompanionEntity companion, FakePlayer attacker, Entity target) {}

    /** Keeps collateral damage and retaliation associated with the body during a synchronous vanilla swing. */
    public static void registerMeleeHooks() {
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((victim, source, amount) -> {
            MeleeStrike strike = ACTIVE_STRIKE.get();
            return strike == null
                    || source.getEntity() != strike.attacker()
                    || strike.target().is(victim)
                    || (!Threats.isProtected(victim, strike.companion())
                            && strike.companion().hasLineOfSight(victim));
        });
        ServerLivingEntityEvents.AFTER_DAMAGE.register((victim, source, baseDamage, damage, blocked) -> {
            MeleeStrike strike = ACTIVE_STRIKE.get();
            if (strike != null
                    && source.getEntity() == strike.attacker()
                    && victim.getLastHurtByMob() == strike.attacker()) {
                victim.setLastHurtByMob(strike.companion());
                if (victim instanceof Mob mob && mob.getTarget() == strike.attacker()) {
                    mob.setTarget(strike.companion());
                }
            }
        });
    }

    private final CompanionEntity companion;
    private final PlacedService placed;
    private FakePlayer player;
    private @Nullable Merchant openMerchant;
    private boolean merchantSessionAcquired;
    private Predicate<BlockPos> protectionOverride;

    public CompanionHands(CompanionEntity companion, PlacedService placed) {
        this.companion = companion;
        this.placed = java.util.Objects.requireNonNull(placed, "placed");
    }

    /** Test hook: positions matching the predicate count as protected, like spawn protection would. Null clears. */
    public void overrideProtection(Predicate<BlockPos> isProtected) {
        this.protectionOverride = isProtected;
    }

    /** Whether the companion may act on pos: the per-companion test hook and the level's own protection. */
    public boolean canInteract(BlockPos pos) {
        if (protectionOverride != null && protectionOverride.test(pos)) {
            return false;
        }
        return level().mayInteract(player(), pos);
    }

    /**
     * Places one item of {@code stack} against {@code face} of {@code against}. The whole stack is handed to the
     * fake player; whatever it does not use comes back to the companion. A placed block is recorded in the owner's
     * permanent placement ledger.
     */
    public InteractionResult place(ItemStack stack, BlockPos against, Direction face) {
        return place(stack, against, face, true, true);
    }

    /**
     * Places a two-cell block such as a bed whose orientation comes from the player's facing, with the fake player
     * turned to {@code yaw}. Bed orientation uses {@code Player.getDirection()}, which reads that yaw.
     */
    public InteractionResult placeFacing(ItemStack stack, BlockPos against, Direction face, float yaw) {
        return place(stack, against, face, true, true, yaw, null);
    }

    /** Places with an explicit look yaw and pitch, for blocks whose facing comes from the placer's gaze. */
    public InteractionResult placeDirected(ItemStack stack, BlockPos against, Direction face, float yaw, float pitch) {
        return place(stack, against, face, true, true, yaw, pitch);
    }

    /** Uses a temporary creative item that must never be inserted into either inventory. */
    public InteractionResult placeTemporary(ItemStack stack, BlockPos against, Direction face) {
        if (!companion.creativeMode()) {
            throw new IllegalStateException("temporary placement items require creative mode");
        }
        return place(stack, against, face, false, true);
    }

    /**
     * Places one item as temporary navigation or scaffold support: whatever the stack does not use comes back to the
     * companion, and the block is never recorded in the permanent placed ledger.
     */
    public InteractionResult placeTransient(ItemStack stack, BlockPos against, Direction face) {
        return place(stack, against, face, true, false);
    }

    /** Same as {@link #placeTransient} for a temporary creative item that must never enter either inventory. */
    public InteractionResult placeTransientTemporary(ItemStack stack, BlockPos against, Direction face) {
        if (!companion.creativeMode()) {
            throw new IllegalStateException("temporary placement items require creative mode");
        }
        return place(stack, against, face, false, false);
    }

    private InteractionResult place(
            ItemStack stack, BlockPos against, Direction face, boolean returnRemainder, boolean record) {
        return place(stack, against, face, returnRemainder, record, null, null);
    }

    private InteractionResult place(
            ItemStack stack,
            BlockPos against,
            Direction face,
            boolean returnRemainder,
            boolean record,
            @Nullable Float forcedYaw,
            @Nullable Float forcedPitch) {
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        Vec3 hitPoint = Vec3.atCenterOf(against).relative(face, 0.5);
        sync(hands, hitPoint);
        if (forcedYaw != null) {
            hands.setYRot(forcedYaw);
            hands.setYHeadRot(forcedYaw);
        }
        if (forcedPitch != null) {
            hands.setXRot(forcedPitch);
        }
        ItemStack held = stack.copy();
        hands.setItemInHand(InteractionHand.MAIN_HAND, held);
        BlockHitResult hit = new BlockHitResult(hitPoint, face, against, false);
        // Only a block item places a block; a hoe, a seed, a bucket or bonemeal changes the world without one.
        BlockItem blockItem = stack.getItem() instanceof BlockItem item ? item : null;
        BlockPos target = against.relative(face);
        BlockState targetBefore = blockItem == null ? null : level.getBlockState(target);
        BlockState againstBefore = blockItem == null ? null : level.getBlockState(against);
        BlockState targetAboveBefore = blockItem == null ? null : level.getBlockState(target.above());
        BlockState againstAboveBefore = blockItem == null ? null : level.getBlockState(against.above());
        // Sneak while placing a block so a support with its own right-click use (crafting table, furnace, chest)
        // opens nothing and taken as a normal placement click, exactly as a player places against such a block.
        boolean wasSneaking = hands.isShiftKeyDown();
        if (blockItem != null) {
            hands.setShiftKeyDown(true);
        }
        InteractionResult result;
        try {
            result = hands.gameMode.useItemOn(hands, level, held, InteractionHand.MAIN_HAND, hit);
        } finally {
            if (blockItem != null) {
                hands.setShiftKeyDown(wasSneaking);
            }
            if (returnRemainder) {
                returnItems(hands);
            } else {
                hands.getInventory().clearContent();
                hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            }
        }
        if (blockItem != null) {
            recordPlacement(level, target, targetBefore, blockItem, record);
            recordPlacement(level, against, againstBefore, blockItem, record);
            recordPlacement(level, target.above(), targetAboveBefore, blockItem, record);
            recordPlacement(level, against.above(), againstAboveBefore, blockItem, record);
        }
        return result;
    }

    /**
     * Records a cell that now holds the placed block and did not before. Vanilla may place into the clicked
     * replaceable cell or add a second half above the target, so the choke point checks all three candidates
     * instead of assuming the clicked face is the answer.
     */
    private void recordPlacement(ServerLevel level, BlockPos pos, BlockState before, BlockItem item, boolean record) {
        BlockState after = level.getBlockState(pos);
        if (after.getBlock() == item.getBlock() && before.getBlock() != item.getBlock()) {
            if (record) {
                placed.record(companion, pos, after, placementSource());
            }
            // The placement choke point: one pace for every task, and the block shows in the hand for one swing.
            companion.placement().placed(item.getDefaultInstance());
        }
    }

    /** Forgets a placement-ledger entry, such as a scaffold position taken down or adopted from an older save. */
    public void forgetPlacement(BlockPos pos) {
        placed.forget(companion, pos);
    }

    private String placementSource() {
        String tool = companion.executionCoordinator().currentToolName();
        return tool == null || tool.isBlank() ? "direct" : tool;
    }

    /** Whether the companion's acting player may use this entity container (range and custody check). */
    public boolean canUseContainer(Entity entity) {
        if (!(entity instanceof net.minecraft.world.entity.vehicle.ContainerEntity container)) return false;
        FakePlayer hands = handsPlayer();
        sync(hands, entity.position());
        return container.stillValid(hands);
    }

    /**
     * Right-clicks the entity with {@code stack} in the fake player's main hand; the remainder returns to the
     * companion.
     */
    public InteractionResult interact(Entity target, ItemStack stack) {
        FakePlayer hands = handsPlayer();
        if (target == null
                || target.level() != companion.level()
                || !target.isAlive()
                || !dev.friendai.world.movement.EntityApproach.hasContact(companion, target)) {
            return InteractionResult.FAIL;
        }
        ItemStack held = stack.copy();
        boolean handedOver = false;
        try {
            sync(hands, target.getEyePosition());
            hands.setItemInHand(InteractionHand.MAIN_HAND, held);
            handedOver = true;
            Vec3 hitPoint = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
            InteractionResult event = UseEntityCallback.EVENT
                    .invoker()
                    .interact(
                            hands,
                            level(),
                            InteractionHand.MAIN_HAND,
                            target,
                            new net.minecraft.world.phys.EntityHitResult(target, hitPoint));
            if (event != InteractionResult.PASS) {
                return event;
            }
            return hands.interactOn(target, InteractionHand.MAIN_HAND, hitPoint);
        } finally {
            if (handedOver) {
                // The fake player owns the handed copy now: return its remainder to the companion exactly once.
                returnItems(hands);
            } else if (!held.isEmpty()) {
                InventoryOps.insertOrDrop(companion, held);
            }
        }
    }

    /**
     * One real player-style attack from the companion's position and reach. The fake player, not the mob, is the
     * attacking Player entity, so vanilla damage rules such as the dragon's Player-only hurt filter apply exactly
     * as they do for an owner standing in the same place. The companion's main-hand weapon is used and wears as
     * usual.
     */
    public boolean attack(Entity target) {
        return attack(target, companion.getMainHandItem());
    }

    /** Player weapon reach measured from the companion's eyes to the target's hitbox. */
    public boolean inAttackRange(Entity target, ItemStack weapon) {
        var range = weapon.get(DataComponents.ATTACK_RANGE);
        boolean creative = companion.creativeMode();
        double near = 0.0;
        double far = Player.DEFAULT_ENTITY_INTERACTION_RANGE;
        if (range != null) {
            near = (creative ? range.minCreativeReach() : range.minReach()) - range.hitboxMargin();
            far = (creative ? range.maxCreativeReach() : range.maxReach()) + range.hitboxMargin();
        } else if (creative) {
            far += Player.CREATIVE_ENTITY_INTERACTION_RANGE_MODIFIER_VALUE;
        }
        double distance = target.getBoundingBox().distanceToSqr(companion.getEyePosition());
        return distance <= far * far && (near <= 0.0 || distance >= near * near);
    }

    /** One player-style attack with an explicit weapon stack; the stack wears through the fake player's attack. */
    public boolean attack(Entity target, ItemStack weapon) {
        if (target == null
                || target.level() != companion.level()
                || !target.isAlive()
                || target.isRemoved()
                || !target.isAttackable()
                || !companion.hasLineOfSight(target)) {
            return false;
        }
        ItemStack held = weapon == null ? ItemStack.EMPTY : weapon;
        if (!inAttackRange(target, held)) return false;
        Vec3 center = target.getBoundingBox().getCenter();
        FakePlayer hands = handsPlayer();
        sync(hands, center);
        if (!held.isEmpty()) hands.setItemInHand(InteractionHand.MAIN_HAND, held);
        // The companion is a mob, not a ticked ServerPlayer: its weapon damage, a full attack-strength swing and the
        // falling state a player critical hit, sweep or mace smash reads are carried over explicitly so the hit
        // matches an owner swinging the same weapon in the same situation.
        var attackDamage = hands.getAttribute(Attributes.ATTACK_DAMAGE);
        if (attackDamage != null) attackDamage.setBaseValue(companion.getAttributeValue(Attributes.ATTACK_DAMAGE));
        var attackSpeed = hands.getAttribute(Attributes.ATTACK_SPEED);
        if (attackSpeed != null) attackSpeed.setBaseValue(10000.0);
        double oldFall = hands.fallDistance;
        boolean oldGround = hands.onGround();
        hands.fallDistance = companion.fallDistance;
        hands.setOnGround(companion.onGround());
        MeleeStrike previous = ACTIVE_STRIKE.get();
        ACTIVE_STRIKE.set(new MeleeStrike(companion, hands, target));
        try {
            hands.attack(target);
        } finally {
            if (previous == null) ACTIVE_STRIKE.remove();
            else ACTIVE_STRIKE.set(previous);
            hands.fallDistance = oldFall;
            hands.setOnGround(oldGround);
            hands.getInventory().clearContent();
            hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }
        return true;
    }

    /**
     * Fires a real Player-owned arrow from the companion's eye toward {@code target}, using the companion's bow and
     * consuming one arrow unless the bow has Infinity. The fake player owns the arrow, so vanilla Player-only
     * projectile rules (the dragon's hurt filter) apply as for an owner pulling the bow.
     */
    public @Nullable AbstractArrow shootAt(Entity target, ItemStack bow, float speed, float inaccuracy) {
        if (target == null || target.level() != companion.level() || !target.isAlive() || target.isRemoved()) {
            return null;
        }
        return shootAt(target.getBoundingBox().getCenter(), bow, speed, inaccuracy);
    }

    /** Fires a Player-owned arrow at an explicit aim point, for lead shots at a moving target. */
    public @Nullable AbstractArrow shootAt(Vec3 aim, ItemStack bow, float speed, float inaccuracy) {
        if (bow == null || !(bow.is(Items.BOW) || bow.is(Items.CROSSBOW))) return null;
        ServerLevel level = level();
        boolean infinity = bow.is(Items.BOW) && hasInfinity(level, bow);
        ItemStack projectile = dev.friendai.features.combat.minecraft.ArrowChoice.best(companion);
        if (projectile.isEmpty()) return null;
        FakePlayer hands = handsPlayer();
        sync(hands, aim);
        hands.setItemInHand(InteractionHand.MAIN_HAND, bow);
        AbstractArrow arrow;
        try {
            ArrowItem arrowItem = projectile.getItem() instanceof ArrowItem item ? item : (ArrowItem) Items.ARROW;
            arrow = arrowItem.createArrow(level, projectile, hands, bow);
            arrow.setCritArrow(true);
            Vec3 direction = aim.subtract(hands.getEyePosition());
            if (direction.lengthSqr() < 1.0E-6) return null;
            arrow.shoot(direction.x, direction.y, direction.z, speed, inaccuracy);
            level.addFreshEntity(arrow);
        } finally {
            hands.getInventory().clearContent();
            hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }
        if (!infinity) dev.friendai.features.combat.minecraft.ArrowChoice.consumeOne(companion);
        bow.hurtAndBreak(1, companion, EquipmentSlot.MAINHAND);
        return arrow;
    }

    /**
     * Throws a carried trident as a real {@code ThrownTrident} owned by the companion, through vanilla projectile
     * physics, damage and loyalty return. One trident leaves the bag; a free hand or inventory slot is not needed.
     */
    public @Nullable net.minecraft.world.entity.projectile.arrow.ThrownTrident throwTridentAt(
            Vec3 aim, ItemStack trident) {
        if (trident == null || !trident.is(Items.TRIDENT) || !consumeOne(trident.getItem())) return null;
        ServerLevel level = level();
        ItemStack thrown = trident.copyWithCount(1);
        var projectile = new net.minecraft.world.entity.projectile.arrow.ThrownTrident(level, companion, thrown);
        projectile.pickup = net.minecraft.world.entity.projectile.arrow.AbstractArrow.Pickup.ALLOWED;
        Vec3 direction = aim.subtract(projectile.position());
        if (direction.lengthSqr() < 1.0E-6) {
            InventoryOps.insertOrDrop(companion, thrown);
            return null;
        }
        projectile.shoot(direction.x, direction.y, direction.z, 2.5F, 1.0F);
        level.addFreshEntity(projectile);
        trident.hurtAndBreak(1, companion, EquipmentSlot.MAINHAND);
        return projectile;
    }

    /**
     * Throws one carried utility projectile (snowball, egg, ender pearl or wind charge) toward {@code aim}. The
     * vanilla projectile entity is spawned at the companion's eye and one item is removed only when it spawns.
     */
    public @Nullable net.minecraft.world.entity.projectile.Projectile throwItemAt(Vec3 aim, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        Item item = stack.getItem();
        if (!(item == Items.SNOWBALL || item == Items.EGG || item == Items.ENDER_PEARL || item == Items.WIND_CHARGE))
            return null;
        ServerLevel level = level();
        Vec3 eye = companion.getEyePosition();
        net.minecraft.world.entity.projectile.Projectile projectile;
        if (item == Items.SNOWBALL) {
            projectile = new net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball(
                    level, companion, stack.copyWithCount(1));
        } else if (item == Items.EGG) {
            projectile = new net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEgg(
                    level, companion, stack.copyWithCount(1));
        } else if (item == Items.ENDER_PEARL) {
            projectile = new net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl(
                    level, companion, stack.copyWithCount(1));
        } else {
            FakePlayer hands = handsPlayer();
            sync(hands, aim);
            projectile = new net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge(
                    hands, level, hands.getX(), hands.getEyePosition().y(), hands.getZ());
        }
        Vec3 from = projectile.position();
        Vec3 direction = aim.subtract(from);
        if (direction.lengthSqr() < 1.0E-6) return null;
        if (!consumeOne(item)) return null;
        projectile.shoot(direction.x, direction.y, direction.z, 1.5F, 1.0F);
        level.addFreshEntity(projectile);
        return projectile;
    }

    /** Removes one item of the given type from the main hand first, then the inventory. */
    private boolean consumeOne(Item item) {
        ItemStack main = companion.getMainHandItem();
        if (main.is(item)) {
            main.shrink(1);
            companion.inventory().setChanged();
            return true;
        }
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (stack.is(item)) {
                stack.shrink(1);
                companion.inventory().setChanged();
                return true;
            }
        }
        return false;
    }

    private static boolean hasInfinity(ServerLevel level, ItemStack bow) {
        return EnchantmentHelper.getItemEnchantmentLevel(
                        level.registryAccess()
                                .lookupOrThrow(Registries.ENCHANTMENT)
                                .getOrThrow(Enchantments.INFINITY),
                        bow)
                > 0;
    }

    /**
     * Right-clicks in the air with the stack in the fake player's hand and aims at {@code aim} — how a player places
     * water, drinks milk or throws a potion. Whatever is left in the fake player's hands comes back to the
     * companion, so a refused use never loses the item.
     */
    public InteractionResult useItem(ItemStack stack, Vec3 aim) {
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        sync(hands, aim);
        ItemStack held = stack.copy();
        hands.setItemInHand(InteractionHand.MAIN_HAND, held);
        try {
            return hands.gameMode.useItem(hands, level, held, InteractionHand.MAIN_HAND);
        } finally {
            returnItems(hands);
        }
    }

    /**
     * Breaks one block at {@code pos} through the fake player's own survival break path, so vanilla block rules
     * such as ice melting into water when broken over a solid floor apply. Protection and reach are the caller's
     * checks; anything the break drops is swept by the caller like any other block drop.
     */
    public boolean breakBlock(BlockPos pos) {
        if (!canInteract(pos)) return false;
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        sync(hands, Vec3.atCenterOf(pos));
        hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        try {
            return hands.gameMode.destroyBlock(pos);
        } finally {
            returnItems(hands);
        }
    }

    /**
     * Uses a boat item toward water from just ahead of the companion's feet. The fake player is the actor and,
     * unlike the companion entity beside it, must not be blocked by the companion's own bounding box when vanilla
     * checks entities in the line of sight.
     */
    public InteractionResult useBoatItem(ItemStack stack, Vec3 aim) {
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        Vec3 feet = companion.position();
        Vec3 flat = new Vec3(aim.x - feet.x, 0.0, aim.z - feet.z);
        if (flat.lengthSqr() > 1.0e-4) {
            Vec3 shifted = feet.add(flat.normalize().scale(0.65));
            sync(hands, shifted, aim);
        } else {
            sync(hands, aim);
        }
        ItemStack held = stack.copy();
        hands.setItemInHand(InteractionHand.MAIN_HAND, held);
        try {
            return hands.gameMode.useItem(hands, level, held, InteractionHand.MAIN_HAND);
        } finally {
            returnItems(hands);
        }
    }

    /** The outcome of reeling the active hook: the rod remainder (empty when it broke) and whether vanilla reeled. */
    public record FishingReel(ItemStack rod, boolean retrieved) {}

    /**
     * Casts {@code rod} with the fake player toward {@code aim} through vanilla's rod use. The copied rod stays in the
     * fake player's main hand while the hook is out, because vanilla discards a hook whose owner is not holding a rod.
     */
    public boolean castFishingRod(ItemStack rod, Vec3 aim) {
        if (rod == null || rod.isEmpty() || !rod.is(Items.FISHING_ROD)) return false;
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        if (hands.fishing != null && !hands.fishing.isRemoved()) {
            return false;
        }
        sync(hands, aim);
        clearFishingHand(hands);
        hands.setItemInHand(InteractionHand.MAIN_HAND, rod.copyWithCount(1));
        InteractionResult result =
                hands.gameMode.useItem(hands, level, hands.getMainHandItem(), InteractionHand.MAIN_HAND);
        if (!result.consumesAction() || hands.fishing == null || hands.fishing.isRemoved()) {
            clearFishingHand(hands);
            return false;
        }
        return true;
    }

    /** The active fishing bobber this fake player owns, or null when none is alive in the current level. */
    public @Nullable FishingHook fishingHook() {
        if (player == null
                || player.fishing == null
                || player.fishing.isRemoved()
                || player.fishing.level() != level()) {
            return null;
        }
        return player.fishing;
    }

    /** The remaining bite window on the active hook, or zero when no hook is out. */
    public int fishingNibble() {
        FishingHook hook = fishingHook();
        return hook == null ? 0 : ((dev.friendai.mixin.FishingHookAccessor) hook).friendai$nibble();
    }

    /** Shortens a deterministic test wait to a real vanilla bite window of one tick. */
    public void lureFishingBite() {
        FishingHook hook = fishingHook();
        if (hook != null) {
            ((dev.friendai.mixin.FishingHookAccessor) hook).friendai$setNibble(1);
        }
    }

    /** Reels the active hook through vanilla rod use and returns the rod remainder without inserting it anywhere. */
    public FishingReel reelFishingRod() {
        FakePlayer hands = handsPlayer();
        FishingHook hook = fishingHook();
        if (hook == null) {
            clearFishingHand(hands);
            return new FishingReel(ItemStack.EMPTY, false);
        }
        ItemStack held = hands.getMainHandItem();
        InteractionResult result = hands.gameMode.useItem(hands, level(), held, InteractionHand.MAIN_HAND);
        ItemStack remainder = hands.getMainHandItem().copy();
        clearFishingHand(hands);
        return new FishingReel(remainder, result.consumesAction());
    }

    /** Cancels an unfinished cast without looting or wearing the rod; the companion's own rod is untouched. */
    public void abortFishingRod() {
        if (player == null) return;
        FishingHook hook = player.fishing;
        if (hook != null) {
            hook.discard();
            player.fishing = null;
        }
        clearFishingHand(player);
    }

    private static void clearFishingHand(FakePlayer hands) {
        hands.fishing = null;
        hands.getInventory().clearContent();
        hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
    }

    /** Right-clicks pos with {@code stack} in the fake player's main hand; the remainder returns to the companion. */
    public InteractionResult useOnBlock(BlockPos pos, ItemStack stack) {
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        BlockState state = level.getBlockState(pos);
        Direction face = faceToward(pos, hands);
        Vec3 hitPoint = Vec3.atCenterOf(pos).relative(face, 0.5);
        sync(hands, hitPoint);
        ItemStack held = stack.copy();
        hands.setItemInHand(InteractionHand.MAIN_HAND, held);
        BlockHitResult hit = new BlockHitResult(hitPoint, face, pos, false);
        try {
            return hands.gameMode.useItemOn(hands, level, held, InteractionHand.MAIN_HAND, hit);
        } finally {
            returnItems(hands);
        }
    }

    /** Right-clicks pos with an empty hand. */
    public InteractionResult use(BlockPos pos) {
        ServerLevel level = level();
        FakePlayer hands = handsPlayer();
        BlockState state = level.getBlockState(pos);
        Direction face = faceToward(pos, hands);
        Vec3 hitPoint = Vec3.atCenterOf(pos).relative(face, 0.5);
        sync(hands, hitPoint);
        hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        BlockHitResult hit = new BlockHitResult(hitPoint, face, pos, false);
        try {
            return state.useWithoutItem(level, hands, hit);
        } finally {
            returnItems(hands);
        }
    }

    /**
     * Right-clicks pos with an empty hand and returns the vanilla menu that opened for the fake player, or null when
     * none did. The companion's experience is mirrored into the fake player first, so menus that charge levels see
     * them; {@link #closeMenu()} copies it back.
     */
    public @Nullable AbstractContainerMenu openMenu(BlockPos pos) {
        FakePlayer hands = handsPlayer();
        mirrorExperienceIn(hands);
        use(pos);
        if (hands.containerMenu == hands.inventoryMenu) {
            // Fabric's FakePlayer swallows openMenu, so install the block's menu by hand; the menu works server-side
            // without the open-screen packet.
            MenuProvider provider = level().getBlockState(pos).getMenuProvider(level(), pos);
            AbstractContainerMenu menu = provider == null ? null : provider.createMenu(1, hands.getInventory(), hands);
            if (menu == null) {
                return null;
            }
            hands.containerMenu = menu;
        }
        return hands.containerMenu;
    }

    /**
     * Opens a storage block the way a player does: the vanilla menu provider decides whether it may be opened at all
     * (a blocked lid and a locked block are refused there), and the caller then reads or writes the merged container —
     * both halves of a double chest are one container by vanilla's own rules. The session owns the open/close
     * animation and is closed exactly once.
     */
    public @Nullable Storage openStorage(BlockPos pos) {
        FakePlayer hands = handsPlayer();
        mirrorExperienceIn(hands);
        BlockState state = level().getBlockState(pos);
        MenuProvider provider = state.getMenuProvider(level(), pos);
        if (provider == null) {
            return null;
        }
        if (!mayOpenStorage(pos, state, hands)) {
            return null;
        }
        AbstractContainerMenu menu = provider.createMenu(1, hands.getInventory(), hands);
        if (menu == null) {
            return null;
        }
        Container container = ContainerAccess.at(level(), pos).orElse(null);
        if (container == null) {
            return null;
        }
        hands.containerMenu = menu;
        return new Storage(hands);
    }

    /** Rechecks access without opening a menu or unpacking a loot table. */
    public boolean mayReadStorage(BlockPos pos) {
        if (!canInteract(pos) || !hasUnpackedStorage(pos)) return false;
        BlockState state = level().getBlockState(pos);
        if (state.hasProperty(ChestBlock.TYPE) && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            BlockPos other = ChestBlock.getConnectedBlockPos(pos, state);
            if (!level().hasChunkAt(other) || !canInteract(other) || !hasUnpackedStorage(other)) return false;
        }
        return state.getMenuProvider(level(), pos) != null && mayOpenStorage(pos, state, handsPlayer());
    }

    private boolean hasUnpackedStorage(BlockPos pos) {
        return level().getBlockEntity(pos) instanceof BaseContainerBlockEntity storage
                && (!(storage instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity loot)
                        || loot.getLootTable() == null);
    }

    /** Vanilla's own lock rule for the block and, for a double chest, for the other half as well. */
    private boolean mayOpenStorage(BlockPos pos, BlockState state, FakePlayer hands) {
        if (!(level().getBlockEntity(pos) instanceof BaseContainerBlockEntity blockEntity)) {
            return true;
        }
        if (!blockEntity.canOpen(hands)) {
            return false;
        }
        if (state.hasProperty(ChestBlock.TYPE) && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            BlockPos other = ChestBlock.getConnectedBlockPos(pos, state);
            return !(level().getBlockEntity(other) instanceof BaseContainerBlockEntity neighbour)
                    || neighbour.canOpen(hands);
        }
        return true;
    }

    /**
     * One storage container opened through the fake player. Transfers go through the container, not through menu
     * slots, so closing only has to run vanilla's menu teardown once; it is idempotent.
     */
    public static final class Storage implements AutoCloseable {
        private final FakePlayer viewer;
        private boolean closed;

        private Storage(FakePlayer viewer) {
            this.viewer = viewer;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (viewer.containerMenu != viewer.inventoryMenu) {
                viewer.containerMenu.removed(viewer);
                viewer.containerMenu = viewer.inventoryMenu;
            }
        }
    }

    /**
     * Opens a merchant as this companion's own acting player. Vanilla interaction initializes personalized prices;
     * only Fabric's swallowed screen opening is replaced. The caller must close the session in a finally block.
     */
    public @Nullable MerchantMenu openMerchant(Entity target) {
        FakePlayer hands = handsPlayer();
        if (!(target instanceof Merchant merchant)
                || target.level() != level()
                || !target.isAlive()
                || merchant.getTradingPlayer() != null
                || hands.containerMenu != hands.inventoryMenu
                || !canInteract(target.blockPosition())) {
            return null;
        }
        sync(hands, target.getEyePosition());
        if (!hands.isWithinEntityInteractionRange(target, 0.0)) {
            return null;
        }
        mirrorExperienceIn(hands);
        openMerchant = merchant;
        merchantSessionAcquired = false;
        boolean opened = false;
        try {
            hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            // The Fabric callback normally lives in the network handler, which these server-side hands bypass.
            InteractionResult event = UseEntityCallback.EVENT
                    .invoker()
                    .interact(
                            hands,
                            level(),
                            InteractionHand.MAIN_HAND,
                            target,
                            new EntityHitResult(target, target.position().add(0.0, target.getBbHeight() * 0.5, 0.0)));
            if (event != InteractionResult.PASS) {
                return null;
            }
            interact(target, ItemStack.EMPTY);
            if (merchant.getTradingPlayer() != hands) {
                return null;
            }
            merchantSessionAcquired = true;
            if (hands.containerMenu == hands.inventoryMenu) {
                hands.containerMenu = new MerchantMenu(1, hands.getInventory(), merchant);
            }
            if (!(hands.containerMenu instanceof MerchantMenu menu) || !menu.stillValid(hands)) {
                return null;
            }
            menu.setCanRestock(merchant.canRestock());
            menu.setShowProgressBar(merchant.showProgressBar());
            opened = true;
            return menu;
        } finally {
            if (!opened) {
                closeMenu();
            }
        }
    }

    /**
     * Closes the fake player's menu: vanilla hands the menu's input slots back to the fake player, everything it holds
     * returns to the companion, and block-menu experience costs are copied back. Merchant XP stays on the companion.
     */
    public void closeMenu() {
        if (player == null) {
            return;
        }
        FakePlayer hands = player;
        Merchant merchant = openMerchant;
        boolean acquiredMerchant = merchantSessionAcquired;
        openMerchant = null;
        merchantSessionAcquired = false;
        boolean ownsMerchant = merchant != null && merchant.getTradingPlayer() == hands;
        boolean hasMenu = hands.containerMenu != hands.inventoryMenu;
        if (!hasMenu && merchant == null) {
            return;
        }
        try {
            if (hands.containerMenu instanceof MerchantMenu && merchant != null && !ownsMerchant) {
                // MerchantMenu.removed unconditionally clears the customer (and their special prices). A stale
                // menu may only return its own unpaid inputs; its result is a preview, never an owned item.
                for (int slot = 0; slot < 2; slot++) {
                    ItemStack input = hands.containerMenu.getSlot(slot).remove(Integer.MAX_VALUE);
                    hands.getInventory().placeItemBackInInventory(input, Prediction.SERVER_ONLY);
                }
                ItemStack carried = hands.containerMenu.getCarried();
                hands.containerMenu.setCarried(ItemStack.EMPTY);
                hands.getInventory().placeItemBackInInventory(carried, Prediction.SERVER_ONLY);
                hands.containerMenu = hands.inventoryMenu;
            } else if (hasMenu) {
                hands.closeContainer();
            }
        } finally {
            if (merchant != null && merchant.getTradingPlayer() == hands) {
                merchant.setTradingPlayer(null);
            }
            if (merchant != null && (acquiredMerchant || ownsMerchant) && merchant.getTradingPlayer() == null) {
                // 26.3 recalculates special prices on open, but leaves them on offers after vanilla close.
                merchant.getOffers().forEach(offer -> offer.resetSpecialPriceDiff());
            }
            returnItems(hands);
            if (merchant == null) {
                // Block menus can spend levels. Merchant rewards are orbs collected by the companion itself, so
                // copying the merchant's old mirrored snapshot back would erase XP picked up while it was open.
                companion.experience().loadLevel(hands.experienceLevel, hands.experienceProgress);
            }
            companion.syncExperience();
        }
    }

    private void mirrorExperienceIn(FakePlayer hands) {
        hands.experienceLevel = companion.experience().level();
        hands.experienceProgress = companion.experience().progress();
        hands.totalExperience = companion.experience().points();
    }

    /** The fake player, for container open/close animations. */
    public ServerPlayer player() {
        return handsPlayer();
    }

    private FakePlayer handsPlayer() {
        ServerLevel level = level();
        if (player == null || player.level() != level) {
            UUID uuid =
                    UUID.nameUUIDFromBytes(("friendai-hands:" + companion.getUUID()).getBytes(StandardCharsets.UTF_8));
            player = FakePlayer.get(level, new GameProfile(uuid, "Friendai"));
        }
        return player;
    }

    private ServerLevel level() {
        return (ServerLevel) companion.level();
    }

    private void sync(FakePlayer hands, Vec3 lookAt) {
        sync(hands, companion.position(), lookAt);
    }

    private void sync(FakePlayer hands, Vec3 feet, Vec3 lookAt) {
        hands.snapTo(feet.x, feet.y, feet.z);
        hands.setDeltaMovement(Vec3.ZERO);
        Vec3 eye = hands.getEyePosition();
        double dx = lookAt.x - eye.x;
        double dy = lookAt.y - eye.y;
        double dz = lookAt.z - eye.z;
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        hands.setYRot(yaw);
        hands.setXRot(pitch);
        hands.setYHeadRot(yaw);
        GameType desiredGameMode = companion.creativeMode() ? GameType.CREATIVE : GameType.SURVIVAL;
        if (hands.gameMode.getGameModeForPlayer() != desiredGameMode) {
            hands.setGameMode(desiredGameMode);
        }
        companion.facing().lookAt(lookAt, FACE_HOLD_TICKS);
        companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
    }

    private void returnItems(FakePlayer hands) {
        Inventory inventory = hands.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty()) {
                InventoryOps.insertOrDrop(companion, stack.copy());
            }
        }
        inventory.clearContent();
        hands.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
    }

    private static Direction faceToward(BlockPos pos, ServerPlayer player) {
        Vec3 direction = player.getEyePosition().subtract(Vec3.atCenterOf(pos));
        double x = Math.abs(direction.x);
        double y = Math.abs(direction.y);
        double z = Math.abs(direction.z);
        if (y > x && y > z) {
            return direction.y > 0 ? Direction.UP : Direction.DOWN;
        }
        if (x > z) {
            return direction.x > 0 ? Direction.EAST : Direction.WEST;
        }
        return direction.z > 0 ? Direction.SOUTH : Direction.NORTH;
    }
}
