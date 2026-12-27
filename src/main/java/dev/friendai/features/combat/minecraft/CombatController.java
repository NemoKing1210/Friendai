package dev.friendai.features.combat.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.combat.CombatDecision;
import dev.friendai.features.combat.CombatPolicy;
import dev.friendai.features.combat.CombatSettings;
import dev.friendai.features.combat.CombatSnapshot;
import dev.friendai.features.combat.CreeperPolicy;
import dev.friendai.features.combat.GroupPressure;
import dev.friendai.features.combat.HealPolicy;
import dev.friendai.features.combat.KitePolicy;
import dev.friendai.features.combat.PotionFacts;
import dev.friendai.features.combat.PotionPolicy;
import dev.friendai.features.combat.ProjectileThreat;
import dev.friendai.features.combat.ProtectionPolicy;
import dev.friendai.features.combat.RetreatPreference;
import dev.friendai.features.combat.ShieldPolicy;
import dev.friendai.features.combat.SpacingPolicy;
import dev.friendai.features.combat.ThreatTable;
import dev.friendai.features.combat.WeaponPolicy;
import dev.friendai.foundation.body.HungerModel;
import dev.friendai.foundation.movement.Facing;
import dev.friendai.foundation.spatial.GoalPoint;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskExecutionPort;
import dev.friendai.task.inventory.DropCollector;
import dev.friendai.world.equipment.Equipment;
import dev.friendai.world.food.EatingController;
import dev.friendai.world.food.Food;
import dev.friendai.world.movement.Navigator;
import dev.friendai.world.targeting.Threats;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Reflex combat, ticked before the task runner: fight back, defend the owner, guard. */
public final class CombatController implements EatingController {
    private TaskExecutionPort.Hold executionHold;

    public enum State {
        IDLE,
        FIGHTING,
        RETREATING,
        EATING
    }

    /** What happened to the target of the last fight the controller ended. */
    public enum FightOutcome {
        NONE,
        /** The companion's own melee, arrow or potion dealt the fatal blow. */
        KILLED,
        /** The target died to someone else: the companion makes no possession claim. */
        KILLED_BY_OTHER,
        /** The target was not dead (removed, lost or abandoned alive). */
        TARGET_GONE
    }

    private static final int SCAN_INTERVAL = 10;
    /** How long the cached threat scan stays valid between full refreshes. */
    private static final int THREAT_CACHE_TICKS = 5;
    /** Desired distance kept while healing in a fight. */
    private static final double HEAL_KITE_DISTANCE = 7.0;

    private static final int ATTACKER_MEMORY = 100;
    private static final double OWNER_DEFENSE_RANGE = 16.0;
    /** A same-owner sibling within this range may be helped when a hostile mob is endangering it. */
    private static final double TEAM_DEFENSE_RANGE = 16.0;
    /** A teammate below this health fraction counts as wounded enough to deserve cover. */
    private static final double TEAMMATE_ENDANGERED_FRACTION = 0.6;

    private static final double TARGETING_RANGE = 8.0;
    private static final double GUARD_RADIUS = 12.0;
    private static final int OUT_OF_SIGHT_TICKS = 100;
    /** How far from the kill the controller looks for the drops of the fight it just ended. */
    private static final double LOOT_RADIUS = 8.0;

    private static final int BOW_DRAW_TICKS = 20;
    private static final float ARROW_SPEED = 3.0F;
    private static final float ARROW_INACCURACY = 2.0F;
    private static final double CREEPER_FLEE_RADIUS = 5.0;
    private static final int CREEPER_ESCAPE_RANGE = 5;
    private static final int CREEPER_ESCAPE_RECHECK_TICKS = 5;
    private static final double LOW_HEALTH_FRACTION = 0.25;
    private static final double RETREAT_THREAT_RADIUS = 8.0;
    private static final double RETREAT_SAFE_RADIUS = 12.0;
    private static final int RETREAT_MAX_TICKS = 200;
    private static final double FLEE_DISTANCE = 8.0;
    /** How often the held weapon is rescored while fighting. */
    private static final int WEAPON_CHECK_TICKS = 20;
    /** Ticks between allowed splash potion throws. */
    private static final int POTION_COOLDOWN_TICKS = 100;
    /** Splash potions allowed per fight. */
    private static final int POTION_BUDGET = 3;
    /** How far sideways a dodge step goes. */
    private static final double DODGE_STEP = 2.0;
    /** Half-width of the ally corridor around a firing lane. */
    private static final double FIRING_LANE_CLEARANCE = 1.5;
    /** A mob drawing a bow at the companion or the owner inside this radius is a pre-emptive shield threat. */
    private static final double WINDUP_RADIUS = 16.0;
    /** A second hostile this close is close enough to flank. */
    private static final double CROWD_RADIUS = 4.0;

    private enum Kind {
        SELF,
        OWNER,
        TEAM,
        GUARD
    }

    private record Selection(LivingEntity entity, Kind kind) {}

    private final CompanionEntity companion;
    private final Map<String, Integer> kills = new LinkedHashMap<>();
    private State state = State.IDLE;
    private LivingEntity target;
    /** The round that walks to the drops of the last fight, ticked while idle. */
    private DropCollector loot;

    private int nextScan;
    private int attackCooldown;
    private int repathTicks;
    private Navigator meleeDetour;
    private TaskContext meleeDetourContext;
    private BlockPos meleeDetourTarget;
    private int lastSeenTick;
    private boolean taskDriven;
    /** The current task-driven fight targets the owner, who asked for it, so the self-protection check is waived. */
    private boolean ownerConsent;

    private HandSwap weaponSwap;
    private boolean usingBow;
    private int drawTicks;
    private int unreachableTicks;
    private double lastDistance = Double.MAX_VALUE;
    private int retreatTicks;
    private int retreatRepathTicks;
    private boolean retreatNoticed;
    private boolean retreatFromCreeper;
    private Vec3 retreatTarget;
    private boolean retreatBlocked;
    private String retreatBlocker = "";
    private int retreatBlockedTicks;
    private int armorCheckTicks = 20;
    private int lastArmorHash;
    private ItemStack eatingItem = ItemStack.EMPTY;
    private int eatTicks;
    private Kind targetKind = Kind.SELF;
    private Vec3 anchor = Vec3.ZERO;
    private WeaponPolicy.Band band = WeaponPolicy.Band.UNKNOWN;
    private boolean shieldRaised;
    private HandSwap shieldSwap;
    private HandSwap eatingSwap;
    private dev.friendai.task.TaskExecutionPort.Hold eatingHold;
    private int weaponCheckTicks;
    private int potionCooldown;
    private int potionBudget;
    private boolean ammoNoticed;
    private int retargetTicks;
    private int lastHurtTick;
    /** True only when the last fight's target died to the companion's own melee, arrow or potion. */
    private boolean lastFightKilled;

    /**
     * One cell of a wall the companion placed between itself and a swelling creeper, with the exact block it placed
     * there: cleanup breaks and collects only its own material, never a block a player put in the same cell.
     */
    private record WallCell(BlockPos pos, String blockId) {}

    /**
     * The cells the companion actually sealed, and when. A partial wall (only the feet cell) is recorded just the
     * same, so a block it really placed is cleaned up later instead of being forgotten in the passage.
     */
    private record CreeperWall(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            List<WallCell> cells,
            long placedTick) {
        CreeperWall {
            cells = List.copyOf(cells);
        }
    }

    private CreeperWall creeperWall;
    private long creeperWallCleanupAt;
    private static final int WALL_CLEANUP_COOLDOWN_TICKS = 60;
    private static final int WALL_CLEANUP_WINDOW_TICKS = 20 * 20;

    private FightOutcome lastFightOutcome = FightOutcome.NONE;

    private boolean eatingPotion;
    private boolean eatingResumeFight;
    private int carryCheckTicks;
    private boolean cachedHasFood;
    private boolean cachedHasGolden;
    private boolean cachedHasHealingPotion;

    private int lastThreatScanTick = Integer.MIN_VALUE;
    private int lastThreatHurtTick = Integer.MIN_VALUE;
    private List<LivingEntity> cachedThreats = List.of();
    private int lastCreeperScanTick = Integer.MIN_VALUE;
    private int nextCreeperEscapeSearch;
    private Path creeperEscapePath;
    private Creeper cachedSwellingCreeper;
    private int strafeMoveTicks;
    private int strafeSide = 1;
    private int kiteMoveTicks;

    private CombatDecision decision = CombatDecision.none();

    public CombatController(CompanionEntity companion) {
        this.companion = companion;
    }
    /** The last arbitration result, including {@code NONE} between fights. */
    public CombatDecision decision() {
        return decision;
    }

    public String activeAction() {
        return decision.action().name().toLowerCase(Locale.ROOT);
    }

    public String activeReason() {
        return decision.reason().name().toLowerCase(Locale.ROOT);
    }

    public State state() {
        return state;
    }

    /** True when the last retreat could not reach a supported, threat-free refuge and is still holding work. */
    public boolean retreatBlocked() {
        return retreatBlocked;
    }

    /** Why the retreat is blocked, empty when it is not. */
    public String retreatBlocker() {
        return retreatBlocker;
    }

    public Optional<LivingEntity> target() {
        return Optional.ofNullable(target);
    }

    /** True once a fight the tasks asked for has ended; also true while no such fight is running. */
    public boolean fightOver() {
        return state == State.IDLE;
    }

    /** True while the controller is walking to the drops of the last fight. */
    public boolean looting() {
        return loot != null;
    }

    /** Whether the most recent fight ended in a kill the companion itself dealt. Reset when a fight starts or stops. */
    public boolean lastFightKilled() {
        return lastFightKilled;
    }

    /** The typed outcome of the last ended fight, distinguishing own kills, someone else's and a gone target. */
    public FightOutcome lastFightOutcome() {
        return lastFightOutcome;
    }

    /** Drops the loot round, leaving whatever is on the ground where it lies. */
    public void stopLooting() {
        stopLootRound();
    }

    private void stopLootRound() {
        if (loot == null) {
            return;
        }
        if (companion.level() instanceof ServerLevel level) {
            loot.stop(new TaskContext(companion, level));
        }
        loot = null;
    }

    /** True while the controller is eating. */
    public boolean isEating() {
        return state == State.EATING;
    }

    /** True while the controller owns the body for a fight, a retreat or a meal. */
    public boolean busy() {
        return state != State.IDLE;
    }

    /** Starts eating from an inventory slot; false when the controller is busy. */
    public boolean eatFromSlot(int slot) {
        if (state != State.IDLE || slot < 0) {
            return false;
        }
        startEating(slot);
        return state == State.EATING;
    }

    /** Interrupts an eating attempt and returns the food to the inventory. */
    public void stopEating() {
        if (state == State.EATING && companion.level() instanceof ServerLevel level) {
            interruptEating();
        }
    }

    /** Ends a fight the tasks asked for, restoring the main hand. */
    public void stopFight() {
        if (!taskDriven || (state != State.FIGHTING && state != State.EATING && state != State.RETREATING)) {
            return;
        }
        if (state == State.EATING) {
            // A heal in the middle of a task's fight still belongs to that fight: leaving it running would resume the
            // attack after the meal with no task behind it.
            interruptEating();
        }
        stopMeleeDetour();
        companion.withdrawMovement();
        companion.stopUsingItem();
        usingBow = false;
        drawTicks = 0;
        lowerShield();
        restoreShield();
        restoreWeapon();
        state = State.IDLE;
        target = null;
        taskDriven = false;
        ownerConsent = false;
        lastFightKilled = false;
        lastFightOutcome = FightOutcome.NONE;
        band = WeaponPolicy.Band.UNKNOWN;
        decision = CombatDecision.none();
    }

    /** Starts a fight on a task's behalf: the runner is not paused and the brain gets no notices. */
    public void fight(LivingEntity enemy) {
        fight(enemy, false);
    }

    /**
     * Starts a fight on a task's behalf. {@code ownerConsent} lets the companion hit its own owner, who asked for
     * it in the turn; the owner is never a target otherwise.
     */
    public void fight(LivingEntity enemy, boolean ownerConsent) {
        if (state != State.IDLE
                || enemy == null
                || !enemy.isAlive()
                || !(companion.level() instanceof ServerLevel level)) {
            return;
        }
        beginFight(level, new Selection(enemy, Kind.SELF), true, ownerConsent && isOwner(enemy));
    }

    private boolean isOwner(LivingEntity entity) {
        return companion.owner().map(owner -> owner == entity).orElse(false);
    }

    public void tick() {
        if (!(companion.level() instanceof ServerLevel level) || !companion.isAlive()) {
            return;
        }
        int now = companion.tickCount;
        tickArmor();
        tickCarry();
        if (state != State.IDLE
                && now % 20 == 0
                && shieldSwap == null
                && !companion
                        .getItemBySlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND)
                        .is(Items.SHIELD)) {
            Equipment.ensureTotemOffhand(companion);
        }
        // Once a wall is no longer needed and the area is calm, take it back down; never while a creeper is swelling.
        if (state == State.IDLE && swellingCreeper(level) == null) tickCreeperWallCleanup(level, now);
        if (companion.creativeMode() && !taskDriven) {
            if (state == State.FIGHTING) {
                abandonFight();
                releaseExecutionHold();
            } else if (state == State.RETREATING) {
                finishRetreat(true);
            } else if (state == State.EATING) {
                interruptEating();
                state = State.IDLE;
                decision = CombatDecision.none();
            }
            return;
        }
        Creeper creeper = swellingCreeper(level);
        if (creeper != null && tickCreeper(level, creeper, now)) {
            return;
        }
        if (state == State.RETREATING) {
            tickRetreat(level, now, closeThreats(level));
            return;
        }
        if (state == State.EATING) {
            tickEating(level);
            return;
        }
        if (state == State.FIGHTING) {
            tickFight(level, now);
            return;
        }
        List<LivingEntity> threats = closeThreats(level);
        if (companion.getHealth() <= companion.getMaxHealth() * LOW_HEALTH_FRACTION && !threats.isEmpty()) {
            beginRetreat(level, threats, false);
            tickRetreat(level, now, threats);
            return;
        }
        if (state != State.IDLE) {
            return;
        }
        // Walk to what the last fight dropped before looking for the next one. Passively too: the companion still
        // wants the loot of a fight it fought back in. A new fight ends the round through beginFight.
        if (loot != null && loot.tick(new TaskContext(companion, level)) == DropCollector.State.DONE) {
            loot = null;
        }
        if (companion.combatSettings().protection() == ProtectionPolicy.AVOID_COMBAT) {
            decision = new CombatDecision(CombatDecision.Action.AVOID, CombatDecision.Reason.AVOID_COMBAT);
            List<LivingEntity> passiveThreats = ruleOneThreats(level).stream()
                    .filter(threat -> companion.distanceTo(threat) <= RETREAT_SAFE_RADIUS)
                    .toList();
            if (!passiveThreats.isEmpty()) {
                beginRetreat(level, passiveThreats, false);
                tickRetreat(level, now, passiveThreats);
            }
            return;
        }
        if (now >= nextScan) {
            nextScan = now + SCAN_INTERVAL;
            Selection selection = selectTarget(level);
            if (selection != null) {
                beginFight(level, selection, false);
                return;
            }
        }
    }

    private void tickCarry() {
        if (--carryCheckTicks > 0) {
            return;
        }
        carryCheckTicks = 20;
        boolean food = false;
        boolean golden = false;
        boolean potion = false;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            if (stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE)) {
                if (Food.isSafe(companion, stack, true)) {
                    golden = true;
                }
            } else if (stack.get(DataComponents.FOOD) != null && Food.isSafe(companion, stack, false)) {
                food = true;
            } else if (isHealingPotion(stack)) {
                potion = true;
            }
        }
        cachedHasFood = food;
        cachedHasGolden = golden;
        cachedHasHealingPotion = potion;
    }

    /**
     * Whether a potion is an emergency heal rather than merely "beneficial". Night vision, fire resistance or
     * swiftness do nothing about the damage that triggered the drink, so the bar only counts Instant Health or
     * Regeneration.
     */
    private static boolean isHealingPotion(ItemStack stack) {
        if (!stack.is(Items.POTION)) {
            return false;
        }
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) {
            return false;
        }
        boolean heals = false;
        for (MobEffectInstance effect : contents.getAllEffects()) {
            MobEffectCategory category = effect.getEffect().value().getCategory();
            if (category == MobEffectCategory.HARMFUL) {
                return false;
            }
            if (effect.getEffect().is(net.minecraft.world.effect.MobEffects.INSTANT_HEALTH)
                    || effect.getEffect().is(net.minecraft.world.effect.MobEffects.REGENERATION)) {
                heals = true;
            }
        }
        return heals;
    }

    private void startEating(int slot) {
        startEating(slot, false);
    }

    private void startEating(int slot, boolean resumeFight) {
        ItemStack food = companion.inventory().removeItemNoUpdate(slot);
        if (food.isEmpty()) {
            return;
        }
        stopMeleeDetour();
        eatingPotion = isHealingPotion(food);
        eatingResumeFight = resumeFight;
        eatingItem = food.copy();
        eatingSwap = HandSwap.install(companion, slot, EquipmentSlot.MAINHAND, food);
        eatingHold = companion.taskExecution().acquireSelfCareHold();
        state = State.EATING;
        decision = new CombatDecision(CombatDecision.Action.EAT, CombatDecision.Reason.RECOVER);
        eatTicks = 0;
        companion.startUsingItem(InteractionHand.MAIN_HAND);
        if (!companion.isUsingItem()) {
            returnFood();
            eatingPotion = false;
            eatingResumeFight = false;
            state = State.IDLE;
            decision = CombatDecision.none();
        }
    }

    private void tickEating(ServerLevel level) {
        eatTicks++;
        LivingEntity enemy = eatingResumeFight ? target : null;
        if (enemy != null && enemy.isAlive() && !enemy.isRemoved()) {
            kiteWhileConsuming(level, enemy);
        }
        LivingEntity attacker = companion.getLastHurtByMob();
        boolean hitRecently = attacker != null && companion.tickCount - companion.getLastHurtByMobTimestamp() <= 1;
        if (hitRecently || !companion.isUsingItem()) {
            ItemStack current = companion.getMainHandItem();
            boolean consumed;
            if (eatingPotion) {
                // Vanilla finishUsingItem already applied the potion effects and replaced the stack.
                consumed = !ItemStack.isSameItemSameComponents(eatingItem, current);
            } else {
                // Only a stack that really lost one item was eaten: a remainder (a bowl from stew) replaces the stack
                // with a different item, which is still one consumed portion; a vanished hand credits nothing.
                consumed = current.isEmpty()
                        || !ItemStack.isSameItemSameComponents(eatingItem, current)
                        || current.getCount() < eatingItem.getCount();
                if (consumed) {
                    FoodProperties food = eatingItem.get(DataComponents.FOOD);
                    if (food != null) {
                        companion.hunger().eat(food.nutrition(), food.saturation());
                    }
                }
            }
            resumeOrIdle();
            return;
        }
        if (eatTicks > 200) {
            companion.stopUsingItem();
            resumeOrIdle();
        }
    }

    private void resumeOrIdle() {
        boolean resume = eatingResumeFight && target != null && target.isAlive() && !target.isRemoved();
        returnFood();
        eatingPotion = false;
        eatingResumeFight = false;
        if (resume) {
            state = State.FIGHTING;
            decision = new CombatDecision(CombatDecision.Action.ATTACK, reasonFor(targetKind));
        } else {
            state = State.IDLE;
            decision = CombatDecision.none();
        }
    }

    private void interruptEating() {
        if (state != State.EATING) {
            return;
        }
        if (companion.isUsingItem()) {
            companion.stopUsingItem();
        }
        returnFood();
        eatingPotion = false;
        eatingResumeFight = false;
        state = State.IDLE;
        decision = CombatDecision.none();
    }

    /** Puts the food back, restores the displaced hand stack from the inventory and releases the self-care hold. */
    private void returnFood() {
        if (eatingSwap != null) {
            eatingSwap.restore(companion);
            eatingSwap = null;
        }
        if (eatingHold != null) {
            eatingHold.close();
            eatingHold = null;
        }
        eatingItem = ItemStack.EMPTY;
        eatTicks = 0;
    }

    private void kiteWhileConsuming(ServerLevel level, LivingEntity enemy) {
        if (kiteMoveTicks > 0) {
            kiteMoveTicks--;
            return;
        }
        double distance = companion.distanceTo(enemy);
        boolean safeAway = canStepAway(level, enemy.position().x, enemy.position().z);
        KitePolicy.Output kite =
                KitePolicy.decide(new KitePolicy.Input(distance, HEAL_KITE_DISTANCE, false, true, safeAway, !safeAway));
        if (kite.moveAway() && stepAwayFrom(level, enemy.position().x, enemy.position().z, 1.2)) {
            kiteMoveTicks = 3;
        }
    }

    private boolean canStepAway(ServerLevel level, double fromX, double fromZ) {
        return safeStep(level, awayPoint(companion.position(), fromX, fromZ, 1.2));
    }

    private static Vec3 awayPoint(Vec3 from, double otherX, double otherZ, double distance) {
        double dx = from.x - otherX;
        double dz = from.z - otherZ;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0E-6) {
            dx = 1.0;
            dz = 0.0;
            length = 1.0;
        }
        return new Vec3(from.x + dx / length * distance, from.y, from.z + dz / length * distance);
    }

    private boolean stepAwayFrom(ServerLevel level, double fromX, double fromZ, double distance) {
        return stepToSafe(level, awayPoint(companion.position(), fromX, fromZ, distance));
    }

    private void tickArmor() {
        if (--armorCheckTicks > 0) {
            return;
        }
        armorCheckTicks = 20;
        int hash = Equipment.armorHash(companion);
        if (hash != lastArmorHash) {
            Equipment.equipBestArmor(companion);
            lastArmorHash = Equipment.armorHash(companion);
        }
    }

    private Creeper swellingCreeper(ServerLevel level) {
        int now = companion.tickCount;
        if (now - lastCreeperScanTick < 5
                && cachedSwellingCreeper != null
                && cachedSwellingCreeper.isAlive()
                && !cachedSwellingCreeper.isRemoved()
                && cachedSwellingCreeper.getSwellDir() > 0) {
            return cachedSwellingCreeper;
        }
        lastCreeperScanTick = now;
        cachedSwellingCreeper = null;
        for (Creeper creeper : level.getEntitiesOfClass(
                Creeper.class, new AABB(companion.position(), companion.position()).inflate(CREEPER_FLEE_RADIUS))) {
            if (creeper.isAlive() && !creeper.isRemoved() && creeper.getSwellDir() > 0) {
                cachedSwellingCreeper = creeper;
                return creeper;
            }
        }
        return null;
    }

    /**
     * Handles a swelling creeper according to {@link CreeperPolicy}: shoot from range, run, raise the
     * shield in front, or finish it in melee when no other option exists.
     */
    private boolean tickCreeper(ServerLevel level, Creeper creeper, int now) {
        if (state == State.EATING) {
            interruptEating();
        }
        double distance = companion.distanceTo(creeper);
        boolean bowReady = Equipment.hasBowAndArrows(companion) && allyInLaneSafe(creeper);
        boolean safeAway = canStepAway(level, creeper.getX(), creeper.getZ());
        boolean facing = companion.hasLineOfSight(creeper) && facingPoint(creeper.getX(), creeper.getZ());
        WallPlan wall = planCreeperWall(level, creeper);
        CreeperPolicy.Action action = CreeperPolicy.decide(new CreeperPolicy.Input(
                true,
                distance,
                bowReady,
                safeAway,
                shieldAvailable(),
                facing,
                wall.enclosed(),
                wall.blocks(),
                wall.bystander()));
        if (action != CreeperPolicy.Action.WALL) creeperWallCleanupAt = 0L;
        if (!taskDriven
                && (action == CreeperPolicy.Action.RETREAT || action == CreeperPolicy.Action.MELEE)
                && tickLocalCreeperRetreat(level, creeper, safeAway, now)) {
            return true;
        }
        switch (action) {
            case KITE_SHOOT -> {
                if (state == State.FIGHTING && target != creeper) {
                    abandonFight();
                }
                if (state != State.FIGHTING) {
                    beginFight(level, new Selection(creeper, Kind.SELF), false);
                }
                decision = new CombatDecision(CombatDecision.Action.FIRE_BOW, reasonFor(targetKind));
                tickRanged(level, creeper);
                return true;
            }
            case RETREAT -> {
                if (state != State.RETREATING || !retreatFromCreeper) {
                    beginRetreat(level, List.of(creeper), true);
                }
                tickRetreat(level, now, List.of(creeper));
                return true;
            }
            case SHIELD -> {
                if (state == State.FIGHTING && target != creeper) {
                    abandonFight();
                }
                if (state != State.FIGHTING) {
                    beginFight(level, new Selection(creeper, Kind.SELF), false);
                }
                companion.getNavigation().stop();
                companion.facing().lookAt(creeper, 2);
                raiseShield();
                decision = new CombatDecision(CombatDecision.Action.SHIELD, CombatDecision.Reason.IMMINENT_DANGER);
                return true;
            }
            case WALL -> {
                if (state == State.FIGHTING || state == State.RETREATING || state == State.EATING) {
                    abandonFight();
                }
                if (tickCreeperWall(level, creeper, now)) {
                    return true;
                }
                // No usable wall this tick: fall back to the cornered-melee rule rather than standing still.
                if (state == State.IDLE) {
                    beginFight(level, new Selection(creeper, Kind.SELF), false);
                }
                if (state == State.FIGHTING && target == creeper) {
                    tickFight(level, now);
                    return true;
                }
                return false;
            }
            case MELEE -> {
                if (state == State.IDLE) {
                    beginFight(level, new Selection(creeper, Kind.SELF), false);
                }
                if (state == State.FIGHTING && target == creeper) {
                    tickFight(level, now);
                    return true;
                }
                return false;
            }
            case NONE -> {
                return false;
            }
        }
        return false;
    }

    /** A fuse is too short to path to a distant owner when a local escape is available. */
    private boolean tickLocalCreeperRetreat(ServerLevel level, Creeper creeper, boolean direct, int now) {
        var navigation = companion.getNavigation();
        boolean retreating = state == State.RETREATING && retreatFromCreeper;
        if (retreating && creeperEscapePath == navigation.getPath() && !navigation.isDone()) {
            return true;
        }
        Vec3 foot = companion.position();
        Vec3 danger = creeper.position();
        Vec3 next = direct ? awayPoint(foot, danger.x, danger.z, 1.2) : sideStepFromBlast(level, foot, danger);
        if (next != null) {
            if (!retreating) {
                beginRetreat(level, List.of(creeper), true);
            }
            navigation.stop();
            retreatTarget = null;
            creeperEscapePath = null;
            return stepToSafe(level, next);
        }
        if (now < nextCreeperEscapeSearch) {
            return false;
        }
        nextCreeperEscapeSearch = now + CREEPER_ESCAPE_RECHECK_TICKS;
        BlockPos feet = companion.blockPosition();
        Vec3 threat = creeper.position();
        Set<BlockPos> exits = new LinkedHashSet<>();
        for (BlockPos candidate : BlockPos.betweenClosed(
                feet.offset(-CREEPER_ESCAPE_RANGE, -1, -CREEPER_ESCAPE_RANGE),
                feet.offset(CREEPER_ESCAPE_RANGE, 2, CREEPER_ESCAPE_RANGE))) {
            if (Vec3.atBottomCenterOf(candidate).distanceToSqr(threat)
                            <= CreeperPolicy.BLAST_RADIUS * CreeperPolicy.BLAST_RADIUS
                    || !level.hasChunkAt(candidate)
                    || !navigation.isStableDestination(candidate)
                    || !level.noCollision(
                            companion,
                            companion
                                    .getBoundingBox()
                                    .move(
                                            candidate.getX() + 0.5 - companion.getX(),
                                            candidate.getY() - companion.getY(),
                                            candidate.getZ() + 0.5 - companion.getZ()))) {
                continue;
            }
            exits.add(candidate.immutable());
        }
        var path = exits.isEmpty() ? null : navigation.createPath(exits, 0);
        if (path == null || !path.canReach()) {
            return false;
        }
        // Do not run past the creeper to reach a distant exit on the other side of it.
        double nearestSafe = Math.min(9.0, companion.distanceToSqr(creeper));
        for (int i = 1; i < path.getNodeCount(); i++) {
            if (Vec3.atBottomCenterOf(path.getNodePos(i)).distanceToSqr(threat) + 0.25 < nearestSafe) {
                return false;
            }
        }
        if (!retreating) {
            beginRetreat(level, List.of(creeper), true);
        }
        creeperEscapePath = path;
        retreatTarget = Vec3.atBottomCenterOf(path.getTarget());
        return navigation.moveTo(path, 1.25);
    }

    /** A supported side step starts the retreat immediately when the straight line ends at a wall. */
    private @Nullable Vec3 sideStepFromBlast(ServerLevel level, Vec3 foot, Vec3 danger) {
        Vec3 best = null;
        double farthest = foot.distanceToSqr(danger) + 0.05;
        for (Direction side : Direction.Plane.HORIZONTAL) {
            Vec3 next = foot.add(side.getStepX(), 0.0, side.getStepZ());
            double distance = next.distanceToSqr(danger);
            if (distance > farthest && safeStep(level, foot.lerp(next, 0.5)) && safeStep(level, next)) {
                best = next;
                farthest = distance;
            }
        }
        return best;
    }

    /** The wall tactic's facts for the pure policy: whether a usable wall exists, how many blocks, a bystander risk. */
    private record WallPlan(boolean enclosed, int blocks, boolean bystander) {
        static final WallPlan NONE = new WallPlan(false, 0, false);
    }

    /**
     * Cheap facts for {@link CreeperPolicy}: the companion is in a roofed, closed space, carries usable solid blocks,
     * and neither the wall cells nor the far side hold the owner, a sibling or a player. This only reads the four
     * cardinal neighbours and the column above; it never scans a region.
     */
    private WallPlan planCreeperWall(ServerLevel level, Creeper creeper) {
        int blocks = countWallBlocks();
        if (blocks < 2) return WallPlan.NONE;
        BlockPos feet = companion.blockPosition();
        BlockPos head = feet.above();
        boolean roofed = !level.canSeeSky(feet.above(2));
        if (!roofed) return WallPlan.NONE;
        // The wall stands on the cardinal cell between the companion and the creeper; both feet and head must be free.
        int dx = Integer.signum((int) Math.round(creeper.getX() - companion.getX()));
        int dz = Integer.signum((int) Math.round(creeper.getZ() - companion.getZ()));
        if ((dx == 0) == (dz == 0)) return WallPlan.NONE; // diagonal or on top: no cardinal axis
        BlockPos wallFeet = feet.offset(dx, 0, dz);
        BlockPos wallHead = wallFeet.above();
        if (!replaceable(level, wallFeet) || !replaceable(level, wallHead)) return WallPlan.NONE;
        // A wall with a gap beside it does not seal: both flanks and the far side must be solid or the creeper could
        // path around. Keep this to the two adjacent flanks of the wall column.
        BlockPos flankA = wallFeet.offset(dz, 0, dx);
        BlockPos flankB = wallFeet.offset(-dz, 0, -dx);
        if (passable(level, flankA) && passable(level, flankB.above())) return WallPlan.NONE;
        boolean bystander = occupied(level, wallFeet)
                || occupied(level, wallHead)
                || occupied(level, wallFeet.offset(dx, 0, dz))
                || occupied(level, wallFeet.offset(dx, 1, dz));
        return new WallPlan(true, blocks, bystander);
    }

    /** The count of carried blocks a wall could use: a solid, non-falling, placeable block. */
    private int countWallBlocks() {
        int total = 0;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.isEmpty() && wallBlock(stack)) total += stack.getCount();
        }
        return total;
    }

    private static boolean wallBlock(ItemStack stack) {
        if (!(stack.getItem() instanceof net.minecraft.world.item.BlockItem item)) return false;
        var block = item.getBlock();
        var state = block.defaultBlockState();
        return state.isSolidRender() && !(block instanceof net.minecraft.world.level.block.FallingBlock);
    }

    private static boolean replaceable(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return state.isAir() || state.canBeReplaced();
    }

    private static boolean passable(ServerLevel level, BlockPos pos) {
        var state = level.getBlockState(pos);
        return state.isAir() || state.canBeReplaced();
    }

    private boolean occupied(ServerLevel level, BlockPos pos) {
        var box = new net.minecraft.world.phys.AABB(pos);
        for (var entity : level.getEntities(companion, box.inflate(0.1))) {
            if (entity.isAlive() && !(entity instanceof Creeper)) return true;
        }
        return false;
    }

    /**
     * Places one carried block per tick to seal the passage between the companion and a swelling creeper, then holds
     * behind it. Returns false when no placement is possible this tick, so the caller falls back to melee.
     */
    private boolean tickCreeperWall(ServerLevel level, Creeper creeper, int now) {
        companion.getNavigation().stop();
        companion.facing().lookAt(creeper, 2);
        decision = new CombatDecision(CombatDecision.Action.SHIELD, CombatDecision.Reason.IMMINENT_DANGER);
        BlockPos feet = companion.blockPosition();
        int dx = Integer.signum((int) Math.round(creeper.getX() - companion.getX()));
        int dz = Integer.signum((int) Math.round(creeper.getZ() - companion.getZ()));
        if ((dx == 0) == (dz == 0)) return false;
        BlockPos wallFeet = feet.offset(dx, 0, dz);
        BlockPos wallHead = wallFeet.above();
        if (creeperWall == null || !creeperWall.dimension().equals(level.dimension())) {
            // Record exactly the cells that really received a block: a partial attempt is cleaned up too, and when
            // nothing could be placed the caller falls back to melee instead of trusting a wall that is not there.
            List<WallCell> placed = new ArrayList<>(2);
            WallCell foot = placeWallBlock(level, wallFeet);
            if (foot != null) placed.add(foot);
            WallCell head = placeWallBlock(level, wallHead);
            if (head != null) placed.add(head);
            if (placed.isEmpty()) return false;
            creeperWall = new CreeperWall(level.dimension(), placed, now);
            return true;
        }
        // The wall is up: the creeper cannot see or reach the companion. Keep it there until the fuse is out.
        return true;
    }

    private WallCell placeWallBlock(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos).canBeReplaced()
                && !level.getBlockState(pos).isAir()) return null;
        if (!companion.hands().canInteract(pos)) return null;
        // Check the support before withdrawing anything: a refused cell must not cost the companion its block.
        var below = level.getBlockState(pos.below());
        if (!below.isSolidRender()) return null;
        ItemStack block = takeWallBlock();
        if (block.isEmpty()) return null;
        String expected = BuiltInRegistries.BLOCK
                .getKey(((net.minecraft.world.item.BlockItem) block.getItem()).getBlock())
                .toString();
        companion.hands().place(block, pos.below(), net.minecraft.core.Direction.UP);
        // Verify the cell really holds what was placed; vanilla may refuse it and hand the stack back to the bag.
        if (!BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(pos).getBlock())
                .toString()
                .equals(expected)) {
            return null;
        }
        return new WallCell(pos.immutable(), expected);
    }

    private ItemStack takeWallBlock() {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.isEmpty() && wallBlock(stack)) {
                ItemStack taken = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) companion.inventory().setItem(i, ItemStack.EMPTY);
                return taken;
            }
        }
        return ItemStack.EMPTY;
    }

    /**
     * Once the creeper is gone and the area is calm, break the companion's own wall blocks and collect the drops.
     * Bounded to one block per call and abandoned if the wall is no longer the companion's own or another entity is
     * in the way. Called once per combat tick while idle, never while a swelling creeper is near.
     */
    private void tickCreeperWallCleanup(ServerLevel level, int now) {
        if (creeperWall == null) return;
        if (!creeperWall.dimension().equals(level.dimension())) {
            creeperWall = null;
            return;
        }
        if (now < creeperWallCleanupAt) return;
        if (!calmForWallCleanup(level)) {
            creeperWallCleanupAt = now + WALL_CLEANUP_WINDOW_TICKS;
            return;
        }
        if (now - creeperWall.placedTick() < WALL_CLEANUP_COOLDOWN_TICKS) return;
        for (WallCell cell : creeperWall.cells()) {
            BlockPos pos = cell.pos();
            var state = level.getBlockState(pos);
            if (state.isAir()) continue;
            // Only the companion's own material is its block: a player's replacement in that cell stays untouched.
            if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(cell.blockId())) continue;
            if (!companion.hands().canInteract(pos)) continue;
            if (occupied(level, pos)) return;
            if (companion.hands().breakBlock(pos)) {
                collectWallDrops(cell.blockId());
                creeperWallCleanupAt = now + WALL_CLEANUP_COOLDOWN_TICKS;
                return;
            }
        }
        creeperWall = null;
    }

    /** Sweeps the drops of one broken wall block through the ordinary pickup path, never a broader vacuum. */
    private void collectWallDrops(String blockId) {
        var id = net.minecraft.resources.Identifier.tryParse(blockId);
        if (id == null) return;
        var item = BuiltInRegistries.BLOCK.getValue(id).asItem();
        if (item == net.minecraft.world.item.Items.AIR) return;
        companion.collectNearbyItems(3.0, entity -> entity.getItem().is(item));
    }

    private boolean calmForWallCleanup(ServerLevel level) {
        BlockPos feet = creeperWall.cells().getFirst().pos();
        var box = new net.minecraft.world.phys.AABB(feet).inflate(8.0);
        for (var entity : level.getEntities(companion, box)) {
            if (entity instanceof Creeper creeper && creeper.getSwellDir() > 0) return false;
            if (entity instanceof net.minecraft.world.entity.monster.Monster monster
                    && monster.isAlive()
                    && companion.distanceTo(monster) <= 6.0) return false;
        }
        return true;
    }

    /** True when the companion's horizontal look vector points at the given position. */
    private boolean facingPoint(double x, double z) {
        Vec3 look = companion.getLookAngle();
        double dx = x - companion.getX();
        double dz = z - companion.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0E-6) {
            return true;
        }
        return (look.x * dx + look.z * dz) / length >= 0.25;
    }

    /** Rule 1: what attacked the companion or the owner, or is targeting either of them nearby. */
    private List<LivingEntity> ruleOneThreats(ServerLevel level) {
        Set<LivingEntity> threats = new LinkedHashSet<>();
        LivingEntity attacker = companion.getLastHurtByMob();
        if (validAttacker(attacker) && companion.tickCount - companion.getLastHurtByMobTimestamp() <= ATTACKER_MEMORY) {
            threats.add(attacker);
        }
        ServerPlayer owner = companion.owner().filter(o -> o.level() == level).orElse(null);
        if (owner != null && companion.distanceTo(owner) <= OWNER_DEFENSE_RANGE) {
            LivingEntity ownerAttacker = owner.getLastHurtByMob();
            if (validAttacker(ownerAttacker)
                    && owner.tickCount - owner.getLastHurtByMobTimestamp() <= ATTACKER_MEMORY) {
                threats.add(ownerAttacker);
            }
        }
        for (LivingEntity entity : level.getEntitiesOfClass(
                LivingEntity.class, new AABB(companion.position(), companion.position()).inflate(TARGETING_RANGE))) {
            if (!validAttacker(entity) || !(entity instanceof Mob mob)) {
                continue;
            }
            if (mob.getTarget() == companion || (owner != null && mob.getTarget() == owner)) {
                threats.add(entity);
            }
        }
        if (threats.isEmpty() || companion.combatSettings().protection().defendsOwner()) {
            threats.addAll(teamThreats(level));
        }
        return List.copyOf(threats);
    }

    /**
     * Actual hostile mobs attacking an endangered same-owner sibling nearby. Only a real attacker of a wounded or
     * recently hurt teammate counts; a peaceful or disabled protection setting never starts a team-wide fight.
     */
    private List<LivingEntity> teamThreats(ServerLevel level) {
        var ownerId = companion.ownerUuid();
        if (!companion.combatSettings().protection().defendsOwner() || ownerId == null) {
            return List.of();
        }
        var manager = CompanionManager.get(level.getServer());
        Set<LivingEntity> found = new LinkedHashSet<>();
        for (CompanionEntity sibling : manager.loadedForOwner(ownerId)) {
            if (sibling == companion || !sibling.isAlive() || sibling.isRemoved() || sibling.level() != level) {
                continue;
            }
            if (companion.distanceTo(sibling) > TEAM_DEFENSE_RANGE) continue;
            boolean wounded = sibling.getHealth() <= sibling.getMaxHealth() * TEAMMATE_ENDANGERED_FRACTION;
            LivingEntity attacker = sibling.getLastHurtByMob();
            boolean recentlyHurt = validAttacker(attacker)
                    && sibling.tickCount - sibling.getLastHurtByMobTimestamp() <= ATTACKER_MEMORY;
            if (!wounded && !recentlyHurt) continue;
            if (recentlyHurt && Threats.isAttackable(attacker, companion)) {
                found.add(attacker);
            }
            for (LivingEntity entity : level.getEntitiesOfClass(
                    LivingEntity.class, new AABB(sibling.position(), sibling.position()).inflate(TARGETING_RANGE))) {
                if (!validAttacker(entity) || !(entity instanceof Mob mob)) continue;
                if (mob.getTarget() == sibling && Threats.isAttackable(entity, companion)) {
                    found.add(entity);
                }
            }
        }
        return List.copyOf(found);
    }

    /**
     * Rule 1 plus any hostile mob within reach; used by the low-health retreat and spacing checks. The scan is
     * cached for a few ticks and invalidated immediately when a new attacker hits the companion, so the idle
     * and combat loops do not run an entity plus teammate scan every server tick.
     */
    private List<LivingEntity> threatsNear(ServerLevel level) {
        int now = companion.tickCount;
        int hurtStamp = companion.getLastHurtByMobTimestamp();
        if (lastThreatScanTick == Integer.MIN_VALUE
                || now - lastThreatScanTick >= THREAT_CACHE_TICKS
                || hurtStamp != lastThreatHurtTick) {
            lastThreatScanTick = now;
            lastThreatHurtTick = hurtStamp;
            List<LivingEntity> threats = new ArrayList<>(ruleOneThreats(level));
            for (LivingEntity hostile :
                    Threats.dangersNear(level, companion.position(), RETREAT_THREAT_RADIUS, companion)) {
                if (!threats.contains(hostile) && !companion.roomGuardIgnoresThreat(hostile)) {
                    threats.add(hostile);
                }
            }
            cachedThreats = List.copyOf(threats);
        }
        if (cachedThreats.isEmpty()) {
            return List.of();
        }
        List<LivingEntity> alive = new ArrayList<>(cachedThreats.size());
        for (LivingEntity threat : cachedThreats) {
            if (threat != null && threat.isAlive() && !threat.isRemoved() && threat.level() == level) {
                alive.add(threat);
            }
        }
        return alive;
    }

    /** Threats already cached by {@link #threatsNear} that are inside the retreat safety radius. */
    private List<LivingEntity> closeThreats(ServerLevel level) {
        List<LivingEntity> threats = threatsNear(level);
        if (threats.isEmpty()) {
            return List.of();
        }
        List<LivingEntity> close = new ArrayList<>(threats.size());
        for (LivingEntity threat : threats) {
            if (companion.distanceTo(threat) <= RETREAT_SAFE_RADIUS) {
                close.add(threat);
            }
        }
        return close;
    }

    private void beginRetreat(ServerLevel level, List<LivingEntity> threats, boolean fromCreeper) {
        interruptEating();
        stopLootRound();
        if (state == State.FIGHTING) {
            abandonFight();
        }
        state = State.RETREATING;
        decision = new CombatDecision(CombatDecision.Action.RETREAT, CombatDecision.Reason.IMMINENT_DANGER);
        retreatTicks = 0;
        retreatRepathTicks = 0;
        retreatNoticed = false;
        retreatFromCreeper = fromCreeper;
        retreatTarget = null;
        retreatBlocked = false;
        retreatBlocker = "";
        retreatBlockedTicks = 0;
        acquireExecutionHold();
        retreatNoticed();
        if (!threats.isEmpty() && !fromCreeper) {
            retreatTarget = chooseRetreatTarget(level, threats);
        }
    }

    private void tickRetreat(ServerLevel level, int now, List<LivingEntity> threats) {
        retreatTicks++;
        if (retreatFromCreeper) {
            if (swellingCreeper(level) == null) {
                finishRetreat(true);
                return;
            }
        } else if (threats.isEmpty() && safeStanding(level)) {
            finishRetreat(true);
            return;
        }
        if (--retreatRepathTicks <= 0 || retreatTarget == null) {
            retreatTarget = chooseRetreatTarget(level, threats);
            retreatRepathTicks = 10;
        }
        if (retreatTarget != null) {
            companion.getNavigation().moveTo(retreatTarget.x, retreatTarget.y, retreatTarget.z, 1.2);
        }
        boolean supported = safeStanding(level);
        boolean farEnough = threats.isEmpty()
                || threats.stream().allMatch(threat -> companion.distanceTo(threat) > RETREAT_THREAT_RADIUS);
        boolean atRefuge = retreatTarget == null
                || companion.position().distanceTo(retreatTarget) <= 1.5
                || (farEnough && supported);
        if (supported && farEnough && atRefuge) {
            finishRetreat(true);
            return;
        }
        if (retreatTicks > RETREAT_MAX_TICKS) {
            // Keep the dangerous stage held instead of releasing it into the same unsafe state. Re-evaluating on later
            // ticks lets a barrier or threat that actually clears finish the retreat, while an impossible route stays
            // visibly blocked and never silently resumes the ordered work.
            if (!retreatBlocked) {
                retreatBlocked = true;
                retreatBlocker = !supported
                        ? "no supported footing"
                        : !farEnough ? "threats still within reach" : "refuge route blocked";
            }
            retreatBlockedTicks++;
            if (retreatBlockedTicks % 20 == 0) {
                companion.getNavigation().stop();
                retreatTarget = chooseRetreatTarget(level, threats);
                retreatRepathTicks = 10;
            }
        }
    }

    /** Solid or liquid footing away from fire, lava and damaging ground; a fall in progress is not safe. */
    private boolean safeStanding(ServerLevel level) {
        if (!companion.onGround() && !companion.isInWater()) return false;
        if (companion.isOnFire() || companion.isInLava()) return false;
        BlockPos below = companion.blockPosition().below();
        var state = level.getBlockState(below);
        return !state.is(Blocks.LAVA) && !state.is(Blocks.FIRE) && !state.is(Blocks.MAGMA_BLOCK);
    }

    private Vec3 chooseRetreatTarget(ServerLevel level, List<LivingEntity> threats) {
        if (threats.isEmpty()) {
            return null;
        }
        Vec3 centroid = Vec3.ZERO;
        for (LivingEntity threat : threats) {
            centroid = centroid.add(threat.position());
        }
        centroid = centroid.scale(1.0 / threats.size());
        ServerPlayer owner = companion.owner().filter(o -> o.level() == level).orElse(null);
        if (owner != null
                && owner.position().distanceToSqr(centroid)
                        > companion.position().distanceToSqr(centroid)) {
            return owner.position();
        }
        Vec3 away = DefaultRandomPos.getPosAway(companion, (int) FLEE_DISTANCE, (int) FLEE_DISTANCE, centroid);
        if (away != null) {
            return away;
        }
        Vec3 direction = companion.position().subtract(centroid);
        if (direction.lengthSqr() < 1.0E-4) {
            direction = new Vec3(1.0, 0.0, 0.0);
        }
        return companion.position().add(direction.normalize().scale(FLEE_DISTANCE));
    }

    private void retreatNoticed() {
        if (retreatNoticed) {
            return;
        }
        retreatNoticed = true;
        String text = "retreating: health " + number(companion.getHealth()) + "/" + number(companion.getMaxHealth());
        companion.taskExecution().notice(Food.choose(companion, false).isEmpty() ? text + ", I have no food" : text);
    }

    private void acquireExecutionHold() {
        if (executionHold == null) executionHold = companion.taskExecution().acquireCombatHold();
    }

    private void releaseExecutionHold() {
        if (executionHold == null) return;
        executionHold.close();
        executionHold = null;
    }

    private void finishRetreat(boolean safe) {
        if (!safe) {
            retreatBlocked = true;
            if (retreatBlocker.isEmpty()) retreatBlocker = "refuge not verified";
            return;
        }
        state = State.IDLE;
        decision = CombatDecision.none();
        retreatTarget = null;
        retreatFromCreeper = false;
        creeperEscapePath = null;
        retreatBlocked = false;
        retreatBlocker = "";
        retreatBlockedTicks = 0;
        companion.getNavigation().stop();
        releaseExecutionHold();
    }

    private Selection selectTarget(ServerLevel level) {
        CombatSettings settings = companion.combatSettings();
        if (settings.protection() == ProtectionPolicy.AVOID_COMBAT) {
            return null;
        }
        List<Scored> scored = threatCandidates(level, settings);
        if (scored.isEmpty()) {
            return null;
        }
        List<ThreatTable.Candidate> facts = new ArrayList<>(scored.size());
        List<Double> bonuses = new ArrayList<>(scored.size());
        for (Scored candidate : scored) {
            facts.add(candidate.facts());
            bonuses.add(priorityBonus(candidate.entity()));
        }
        int best = ThreatTable.best(facts, settings.pursuitLimitBlocks(), bonuses);
        if (best < 0) {
            return null;
        }
        Scored chosen = scored.get(best);
        return new Selection(chosen.entity(), chosen.kind());
    }

    /** Explosive, ranged and healing mobs outrank routine melee threats when selecting a target. */
    private static double priorityBonus(LivingEntity entity) {
        boolean explosive = entity instanceof Creeper;
        boolean ranged = entity instanceof RangedAttackMob;
        boolean healer = entity instanceof Witch;
        return GroupPressure.priorityBonus(explosive, ranged, healer);
    }

    /** One believable threat and the facts the ranking needs. */
    private record Scored(LivingEntity entity, Kind kind, ThreatTable.Candidate facts) {}

    /**
     * Every entity that may be fought now, deduplicated with the first kind winning: the last attacker, the
     * owner's attacker, mobs targeting either, then hostile mobs near the guarded area.
     */
    private List<Scored> threatCandidates(ServerLevel level, CombatSettings settings) {
        List<Scored> scored = new ArrayList<>();
        // Before a fight starts the stored anchor is still unset; score against the protected anchor now.
        Vec3 pursuitAnchor = state == State.FIGHTING ? anchor : currentAnchor(level);
        LivingEntity attacker = companion.getLastHurtByMob();
        if (validAttacker(attacker) && companion.tickCount - companion.getLastHurtByMobTimestamp() <= ATTACKER_MEMORY) {
            addCandidate(scored, attacker, Kind.SELF, true, pursuitAnchor);
        }

        ServerPlayer owner = companion.owner().filter(o -> o.level() == level).orElse(null);
        if (owner != null
                && companion.distanceTo(owner) <= OWNER_DEFENSE_RANGE
                && settings.protection().defendsOwner()) {
            LivingEntity ownerAttacker = owner.getLastHurtByMob();
            if (validAttacker(ownerAttacker)
                    && owner.tickCount - owner.getLastHurtByMobTimestamp() <= ATTACKER_MEMORY) {
                addCandidate(scored, ownerAttacker, Kind.OWNER, false, pursuitAnchor);
            }
        }

        for (LivingEntity entity : level.getEntitiesOfClass(
                LivingEntity.class, new AABB(companion.position(), companion.position()).inflate(TARGETING_RANGE))) {
            if (!validAttacker(entity) || !(entity instanceof Mob mob)) {
                continue;
            }
            if (mob.getTarget() == companion) {
                addCandidate(scored, entity, Kind.SELF, false, pursuitAnchor);
            } else if (owner != null
                    && mob.getTarget() == owner
                    && settings.protection().defendsOwner()) {
                addCandidate(scored, entity, Kind.OWNER, false, pursuitAnchor);
            }
        }
        if (settings.protection().defendsOwner()) {
            for (LivingEntity endangered : teamThreats(level)) {
                // Only a healthy enough protector takes the fight; a wounded member retreats instead of rushing in.
                if (companion.getHealth() >= companion.getMaxHealth() * 0.5 || target == endangered) {
                    addCandidate(scored, endangered, Kind.TEAM, false, pursuitAnchor);
                }
            }
        }

        if (settings.protection().guardsArea()) {
            Vec3 center = owner != null ? owner.position() : companion.position();
            for (LivingEntity entity : Threats.threatsNear(level, center, GUARD_RADIUS, companion)) {
                if (!Threats.isProtected(entity, companion)
                        && !companion.roomGuardIgnoresThreat(entity)
                        && companion.hasLineOfSight(entity)) {
                    addCandidate(scored, entity, Kind.GUARD, false, pursuitAnchor);
                }
            }
        }
        return scored;
    }

    private void addCandidate(
            List<Scored> scored, LivingEntity entity, Kind kind, boolean attackedUs, Vec3 pursuitAnchor) {
        for (Scored existing : scored) {
            if (existing.entity() == entity) {
                return;
            }
        }
        double dx = entity.getX() - companion.getX();
        double dz = entity.getZ() - companion.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        double vertical = Math.abs(entity.getY() - companion.getY());
        boolean reachesNow =
                companion.isWithinMeleeAttackRange(entity) || (distance <= meleeReach(entity) && vertical <= 2.0);
        scored.add(new Scored(
                entity,
                kind,
                new ThreatTable.Candidate(
                        distance,
                        reachesNow,
                        attackedUs,
                        entity == target,
                        entity.position().distanceTo(pursuitAnchor))));
    }

    /** Drops the old target's per-target state and stops a draw that no longer belongs to the fight. */
    private void switchTarget(Selection selection) {
        target = selection.entity();
        targetKind = selection.kind();
        lastSeenTick = companion.tickCount;
        unreachableTicks = 0;
        lastDistance = Double.MAX_VALUE;
        band = WeaponPolicy.Band.UNKNOWN;
        attackCooldown = 0;
        repathTicks = 0;
        companion.getNavigation().stop();
        if (usingBow || isRangedHeld()) {
            cancelBow();
            swapToMelee(selection.entity());
        }
        decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, reasonFor(targetKind));
    }

    /** The protected anchor now: where the owner stands, or the companion when there is no owner in this level. */
    private Vec3 currentAnchor(ServerLevel level) {
        return companion
                .owner()
                .filter(owner -> owner.level() == level)
                .map(owner -> owner.position())
                .orElse(companion.position());
    }

    /** True while the current reflex engagement is still allowed by the owner's protection policy. */
    private boolean stillPermitted(Kind kind) {
        return switch (kind) {
            case SELF -> true;
            case OWNER -> companion.combatSettings().protection().defendsOwner();
            case TEAM -> companion.combatSettings().protection().defendsOwner();
            case GUARD -> companion.combatSettings().protection().guardsArea();
        };
    }

    private static CombatDecision.Reason reasonFor(Kind kind) {
        return switch (kind) {
            case SELF -> CombatDecision.Reason.DEFEND_SELF;
            case OWNER -> CombatDecision.Reason.DEFEND_OWNER;
            case TEAM -> CombatDecision.Reason.DEFEND_TEAMMATE;
            case GUARD -> CombatDecision.Reason.GUARD;
        };
    }

    private boolean validAttacker(LivingEntity entity) {
        if (entity == null || entity == companion || entity.isRemoved() || !entity.isAlive()) {
            return false;
        }
        if (companion.roomGuardIgnoresThreat(entity)) {
            return false;
        }
        if (entity instanceof CompanionEntity) {
            return false;
        }
        if (companion.owner().map(owner -> owner == entity).orElse(false)) {
            return false;
        }
        if (entity instanceof ServerPlayer player) {
            return Threats.mayFightPlayer(companion, player);
        }
        if (entity instanceof Player) {
            return false;
        }
        return !entity.isInvulnerable();
    }

    private void beginFight(ServerLevel level, Selection selection, boolean ordered) {
        beginFight(level, selection, ordered, false);
    }

    private void beginFight(ServerLevel level, Selection selection, boolean ordered, boolean ownerConsent) {
        state = State.FIGHTING;
        stopLootRound();
        target = selection.entity();
        targetKind = selection.kind();
        taskDriven = ordered;
        this.ownerConsent = ownerConsent;
        attackCooldown = 0;
        repathTicks = 0;
        unreachableTicks = 0;
        lastDistance = Double.MAX_VALUE;
        drawTicks = 0;
        usingBow = false;
        lastSeenTick = companion.tickCount;
        lastFightKilled = false;
        lastFightOutcome = FightOutcome.NONE;
        kills.clear();
        anchor = companion
                .owner()
                .filter(owner -> owner.level() == level)
                .map(owner -> owner.position())
                .orElse(companion.position());
        band = WeaponPolicy.Band.UNKNOWN;
        weaponCheckTicks = 0;
        potionCooldown = 0;
        potionBudget = POTION_BUDGET;
        ammoNoticed = false;
        retargetTicks = SCAN_INTERVAL;
        lastHurtTick = companion.getLastHurtByMobTimestamp();
        decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, reasonFor(selection.kind()));
        companion.stopUsingItem();
        equipWeapon(selection.entity());
        if (!ordered) {
            acquireExecutionHold();
            companion.taskExecution().notice(startNotice(selection));
        }
    }

    private void equipWeapon(LivingEntity enemy) {
        weaponSwap = null;
        int slot = WeaponChoice.bestSlot(companion, WeaponChoice.targetTraits(enemy));
        if (slot < 0) {
            return;
        }
        weaponSwap = HandSwap.equip(companion, slot, EquipmentSlot.MAINHAND);
    }

    private void restoreWeapon() {
        if (weaponSwap == null) {
            return;
        }
        weaponSwap.restore(companion);
        weaponSwap = null;
    }

    /** True when a shield is in the offhand or anywhere in the inventory. */
    private boolean shieldAvailable() {
        if (companion.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.SHIELD)) {
            return true;
        }
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            if (companion.inventory().getItem(i).is(Items.SHIELD)) {
                return true;
            }
        }
        return false;
    }

    /** Moves a shield to the offhand, preserving whatever was there. */
    private void equipShield() {
        if (shieldSwap != null || companion.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.SHIELD)) {
            return;
        }
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            if (!companion.inventory().getItem(i).is(Items.SHIELD)) {
                continue;
            }
            shieldSwap = HandSwap.equip(companion, i, EquipmentSlot.OFFHAND);
            return;
        }
    }

    private void raiseShield() {
        equipShield();
        if (!companion.getItemBySlot(EquipmentSlot.OFFHAND).is(Items.SHIELD)) {
            return;
        }
        if (!companion.isUsingItem()) {
            companion.startUsingItem(InteractionHand.OFF_HAND);
        }
        // A bow draw holds the use slot; only report the shield as raised when it is really the active item.
        shieldRaised = companion.isUsingItem()
                && companion.getItemInHand(companion.getUsedItemHand()).is(Items.SHIELD);
    }

    private void lowerShield() {
        if (!shieldRaised) {
            return;
        }
        companion.stopUsingItem();
        shieldRaised = false;
    }

    /** Returns the displaced offhand stack, spawning overflow rather than dropping it silently. */
    private void restoreShield() {
        lowerShield();
        if (shieldSwap == null) {
            return;
        }
        shieldSwap.restore(companion);
        shieldSwap = null;
    }

    private void tickFight(ServerLevel level, int now) {
        if (strafeMoveTicks > 0) {
            strafeMoveTicks--;
        }
        LivingEntity enemy = target;
        if (enemy == null || enemy.isRemoved() || !enemy.isAlive()) {
            endFight(level, enemy);
            return;
        }
        // A settings change revalidates the reflex engagement immediately.
        if (!taskDriven && companion.combatSettings().protection() == ProtectionPolicy.AVOID_COMBAT) {
            endFight(level, enemy);
            return;
        }
        if (!taskDriven && !stillPermitted(targetKind)) {
            endFight(level, enemy);
            return;
        }
        if (enemy instanceof ServerPlayer player
                && !Threats.mayFightPlayer(companion, player)
                && !(ownerConsent && isOwner(player))) {
            endFight(level, enemy);
            return;
        }
        if (!validAttacker(enemy) && !(ownerConsent && isOwner(enemy))) {
            endFight(level, enemy);
            return;
        }
        if (enemy.position().distanceTo(anchor) > companion.combatSettings().pursuitLimitBlocks()) {
            decision = new CombatDecision(CombatDecision.Action.DISENGAGE, CombatDecision.Reason.OUT_OF_PURSUIT);
            endFight(level, enemy);
            return;
        }
        boolean visible = companion.hasLineOfSight(enemy);
        if (visible) {
            lastSeenTick = now;
        } else if (now - lastSeenTick > OUT_OF_SIGHT_TICKS) {
            endFight(level, enemy);
            return;
        }

        // The swing recharges on every tick of the fight, as a player's attack strength does. A cooldown that ran only
        // in reach stalled whenever a hit knocked the two apart, so a mob on its own steady timer out-hit the sword.
        if (attackCooldown > 0) {
            attackCooldown--;
        }

        // A nearer attacker that lands a hit becomes the target without waiting for the next scan.
        int hurtTick = companion.getLastHurtByMobTimestamp();
        if (!taskDriven && hurtTick != lastHurtTick) {
            lastHurtTick = hurtTick;
            retargetTicks = 0;
        }
        if (!taskDriven && --retargetTicks <= 0) {
            retargetTicks = SCAN_INTERVAL;
            Selection better = selectTarget(level);
            if (better != null && better.entity() != enemy) {
                switchTarget(better);
                enemy = target;
                visible = companion.hasLineOfSight(enemy);
            }
        }

        Vec3 aim = enemy.getBoundingBox().getCenter();
        companion.facing().lookAt(aim, 2);
        if (visible) stopMeleeDetour();
        double distance = companion.distanceTo(enemy);
        double reach = meleeReach(enemy);
        boolean inReach = visible && companion.hands().inAttackRange(enemy, companion.getMainHandItem());
        CombatSettings settings = companion.combatSettings();
        if (settings.retreatPreference() == RetreatPreference.CONSERVATIVE
                && companion.getHealth() <= companion.getMaxHealth() * CombatPolicy.CONSERVATIVE_RETREAT_HEALTH) {
            beginRetreat(level, List.of(enemy), false);
            return;
        }

        // Physical danger is independent of protective eligibility: every preset may block, dodge or deflect.
        // A shooter's draw raises the shield before the arrow exists; an arrow in flight always wins over a swing.
        ProjectileThreat.Facts incoming = incomingProjectile(level);
        LivingEntity windup = rangedWindup(level);
        boolean frontal = incoming != null ? incoming.frontal() : windup != null;
        boolean hasShield = shieldAvailable();
        ShieldPolicy.Need shield =
                ShieldPolicy.decide(hasShield, shieldRaised, incoming != null, windup != null, frontal, inReach);
        if (shield != ShieldPolicy.Need.LOWER) {
            if (usingBow) {
                // The shield and the bow share the use slot; a draw must yield to the block.
                cancelBow();
            }
            if (windup != null) {
                companion.facing().lookAt(windup, 2);
            } else if (incoming != null) {
                face(incoming);
            }
            raiseShield();
            decision = new CombatDecision(CombatDecision.Action.SHIELD, CombatDecision.Reason.BLOCK_PROJECTILE);
            return;
        }
        lowerShield();
        if (incoming != null && tryDodge(level, incoming)) {
            decision = new CombatDecision(CombatDecision.Action.DODGE, CombatDecision.Reason.EVADE_PROJECTILE);
            return;
        }

        if (tryCombatHeal(level, enemy, distance, reach)) {
            return;
        }

        // The shared arbiter decides the top-level action from the real situation; healing and spacing refine it.
        boolean bowAvailable = Equipment.hasBowAndArrows(companion);
        boolean bowHeld = isRangedHeld();
        boolean laneClear = allyInLaneSafe(enemy);
        boolean bowWanted = bowAvailable && laneClear && shouldUseBow(enemy, bowHeld, bowAvailable, laneClear);
        boolean dodgeSafe = incoming != null && canDodge(level, incoming);
        CombatDecision planned = CombatPolicy.decide(
                new CombatSnapshot(
                        new CombatSnapshot.Self(
                                companion.getHealth() / Math.max(1.0F, companion.getMaxHealth()),
                                companion.getHealth() <= companion.getMaxHealth() * LOW_HEALTH_FRACTION
                                        && !threatsNear(level).isEmpty(),
                                cachedHasFood || cachedHasGolden || cachedHasHealingPotion,
                                canStepAway(level, enemy.getX(), enemy.getZ()),
                                hasShield,
                                shieldRaised,
                                frontal,
                                incoming != null || (enemy instanceof Creeper c && c.getSwellDir() > 0),
                                dodgeSafe,
                                false,
                                bowWanted,
                                laneClear,
                                false,
                                false,
                                false,
                                false,
                                potionBudget,
                                windup != null),
                        new CombatSnapshot.Target(
                                true,
                                visible,
                                validAttacker(enemy),
                                targetKind == Kind.SELF,
                                targetKind == Kind.OWNER || targetKind == Kind.TEAM,
                                enemy instanceof net.minecraft.world.entity.monster.Enemy,
                                distance,
                                enemy.position().distanceTo(anchor),
                                isFlying(enemy),
                                distance < lastDistance),
                        new CombatSnapshot.Options(inReach, 0.0, band == WeaponPolicy.Band.IN_REACH)),
                settings);
        if (planned.action() == CombatDecision.Action.DISENGAGE) {
            decision = planned;
            endFight(level, enemy);
            return;
        }
        if (planned.action() == CombatDecision.Action.RETREAT
                && planned.reason() != CombatDecision.Reason.AVOID_COMBAT) {
            beginRetreat(level, List.of(enemy), false);
            return;
        }

        if (--weaponCheckTicks <= 0) {
            weaponCheckTicks = WEAPON_CHECK_TICKS;
            if (!usingBow) {
                refillWeapon(enemy);
            }
        }

        if (tickPotion(level, enemy, windup != null)) {
            return;
        }

        boolean ranged = shouldUseBow(enemy, bowHeld, bowAvailable, laneClear);
        if (ranged && visible) {
            decision = new CombatDecision(CombatDecision.Action.FIRE_BOW, reasonFor(targetKind));
            tickRanged(level, enemy);
            return;
        }
        if (usingBow) {
            cancelBow();
        }
        if (!ranged && bowHeld) {
            swapToMelee(enemy);
        }

        if (distance + 0.05 < lastDistance) {
            lastDistance = distance;
            unreachableTicks = 0;
        } else {
            unreachableTicks++;
        }
        if (unreachableTicks > OUT_OF_SIGHT_TICKS) {
            endFight(level, enemy);
            return;
        }
        double distanceSqr = distance * distance;
        band = WeaponPolicy.band(distance, reach, band);
        // A weapon may have been swapped or replaced since the arbiter took its snapshot.
        inReach = visible && companion.hands().inAttackRange(enemy, companion.getMainHandItem());
        if (inReach) {
            lowerShield();
            companion.getNavigation().stop();
            boolean facing = attackCooldown <= 0 && facingMelee(aim);
            if (facing && enemy.getInvulnerableTime() <= 10) {
                // Permission is rechecked at the action, not only when the target was selected.
                if (!validAttacker(enemy) && !(ownerConsent && isOwner(enemy))) {
                    endFight(level, enemy);
                    return;
                }
                decision = new CombatDecision(CombatDecision.Action.ATTACK, reasonFor(targetKind));
                float vitality = enemy.getHealth() + enemy.getAbsorptionAmount();
                if (companion.hands().attack(enemy)) {
                    companion.hunger().addExhaustion(CompanionEntity.EXHAUSTION_ATTACK);
                    attackCooldown = attackInterval();
                    if (enemy.getHealth() + enemy.getAbsorptionAmount() < vitality) {
                        unreachableTicks = 0;
                        lastDistance = distance;
                        crowdStep(level, enemy);
                    }
                }
            } else {
                // Finish turning or recharging before taking the next step out of sword reach.
                boolean moved = !facing && spacingMove(level, enemy, distance, reach);
                boolean cautiousShield =
                        settings.style() == dev.friendai.features.combat.FightingStyle.CAUTIOUS && hasShield;
                if (cautiousShield) {
                    raiseShield();
                    decision = new CombatDecision(CombatDecision.Action.SHIELD, CombatDecision.Reason.POSITION);
                } else if (moved) {
                    decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, CombatDecision.Reason.POSITION);
                } else {
                    decision = new CombatDecision(CombatDecision.Action.ATTACK, reasonFor(targetKind));
                }
            }
        } else if (settings.style() == dev.friendai.features.combat.FightingStyle.RANGED
                && bowAvailable
                && distance < 5.0
                && backOff(level, enemy)) {
            decision = new CombatDecision(CombatDecision.Action.KEEP_RANGE, CombatDecision.Reason.STYLE_RANGE);
        } else if (!visible) {
            decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, reasonFor(targetKind));
            BlockPos feet = enemy.blockPosition();
            if (meleeDetour == null || meleeDetourTarget.distSqr(feet) > 4.0) {
                stopMeleeDetour();
                companion.getNavigation().stop();
                meleeDetourContext = new TaskContext(companion, level);
                meleeDetour = new Navigator(
                        meleeDetourContext,
                        false,
                        meleeDetourContext.pathingConfig().withActions(false, false));
                meleeDetourTarget = feet.immutable();
                meleeDetour.setGoal(new GoalPoint(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0.75, 0.75));
            }
            if (meleeDetour.tick(meleeDetourContext) == Navigator.State.UNREACHABLE) endFight(level, enemy);
        } else if (distanceSqr <= 9.0) {
            // Close the last step only on a visible target. Use navigation to go around opaque cover.
            decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, reasonFor(targetKind));
            companion.getNavigation().stop();
            Vec3 approach = approachPoint(level, enemy, distance, reach);
            companion.getMoveControl().setWantedPosition(approach.x, approach.y, approach.z, 1.2);
        } else if (--repathTicks <= 0) {
            decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, reasonFor(targetKind));
            companion.getNavigation().moveTo(enemy, 1.0);
            repathTicks = 10;
        } else {
            decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, reasonFor(targetKind));
        }
    }

    private boolean facingMelee(Vec3 aim) {
        // Vanilla's look controller resets pitch before the combat tick. The hands supply the actual strike pitch.
        double dx = aim.x - companion.getX();
        double dz = aim.z - companion.getZ();
        double distance = Math.hypot(dx, dz);
        Vec3 heading = Vec3.directionFromRotation(0.0F, companion.getYHeadRot());
        return distance < 1.0E-6 || heading.x * dx + heading.z * dz >= distance * 0.70710678;
    }

    private void stopMeleeDetour() {
        if (meleeDetour != null) {
            meleeDetour.stop(meleeDetourContext);
            meleeDetour = null;
            meleeDetourContext = null;
            meleeDetourTarget = null;
        }
    }

    private boolean tryCombatHeal(ServerLevel level, LivingEntity enemy, double distance, double reach) {
        boolean threatClose = distance <= reach + 0.5;
        if (!threatClose) {
            for (LivingEntity threat : threatsNear(level)) {
                if (threat != enemy && companion.distanceTo(threat) <= 3.0) {
                    threatClose = true;
                    break;
                }
            }
        }
        HealPolicy.Choice choice = HealPolicy.choose(new HealPolicy.Input(
                companion.getHealth() / Math.max(1.0F, companion.getMaxHealth()),
                companion.hunger().food(),
                HungerModel.MAX_FOOD,
                cachedHasFood,
                cachedHasGolden,
                cachedHasHealingPotion,
                true,
                distance,
                threatClose));
        if (choice == HealPolicy.Choice.NONE) {
            return false;
        }
        int slot = consumableSlot(choice);
        if (slot < 0) {
            return false;
        }
        startEating(slot, true);
        return state == State.EATING;
    }

    private int consumableSlot(HealPolicy.Choice choice) {
        if (choice == HealPolicy.Choice.EAT_FOOD) {
            return Food.choose(companion, false).orElse(-1);
        }
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (choice == HealPolicy.Choice.EAT_GOLDEN_APPLE) {
                if ((stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE))
                        && Food.isSafe(companion, stack, true)) {
                    return i;
                }
            } else if (choice == HealPolicy.Choice.DRINK_HEALING_POTION && isHealingPotion(stack)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * One checked step during the swing cooldown: strafe around a single target, or back out of a group's reach
     * so two mobs do not hit together. Returns true when a movement step was requested this tick.
     */
    private boolean spacingMove(ServerLevel level, LivingEntity enemy, double distance, double reach) {
        if (strafeMoveTicks > 0) return true;
        List<LivingEntity> near = threatsNear(level);
        int threatsInReach = 1;
        LivingEntity other = null;
        for (LivingEntity threat : near) {
            if (threat == enemy || threat == companion) {
                continue;
            }
            double threatDistance = companion.distanceTo(threat);
            if (threatDistance <= reach + 1.0) {
                threatsInReach++;
                if (other == null || threatDistance < companion.distanceTo(other)) {
                    other = threat;
                }
            }
        }
        Vec3 toward = enemy.position().subtract(companion.position());
        double horizontal = Math.sqrt(toward.x * toward.x + toward.z * toward.z);
        if (horizontal < 1.0E-6) {
            toward = new Vec3(1.0, 0.0, 0.0);
            horizontal = 1.0;
        }
        double ux = toward.x / horizontal;
        double uz = toward.z / horizontal;
        double sideX;
        double sideZ;
        if (other != null) {
            GroupPressure.Step step = GroupPressure.sidestep(
                    companion.getX(), companion.getZ(), enemy.getX(), enemy.getZ(), other.getX(), other.getZ());
            sideX = step.dx();
            sideZ = step.dz();
        } else {
            sideX = -uz * strafeSide;
            sideZ = ux * strafeSide;
        }
        Vec3 sidePoint = companion.position().add(sideX * 0.9 + ux * 0.15, 0.0, sideZ * 0.9 + uz * 0.15);
        boolean safeSide = safeStep(level, sidePoint);
        if (!safeSide && other == null) {
            strafeSide = -strafeSide;
            sideX = -sideX;
            sideZ = -sideZ;
            sidePoint = companion.position().add(sideX * 0.9 + ux * 0.15, 0.0, sideZ * 0.9 + uz * 0.15);
            safeSide = safeStep(level, sidePoint);
        }
        Vec3 backDirection;
        if (other != null) {
            double[] positions = new double[Math.min(8, near.size()) * 2];
            int count = 0;
            for (LivingEntity threat : near) {
                if (count >= positions.length) {
                    break;
                }
                positions[count++] = threat.getX();
                positions[count++] = threat.getZ();
            }
            GroupPressure.Step away = positions.length >= 2
                    ? GroupPressure.awayFromAll(companion.getX(), companion.getZ(), positions)
                    : new GroupPressure.Step(-ux, -uz);
            backDirection = new Vec3(away.dx(), 0.0, away.dz());
        } else {
            backDirection = new Vec3(-ux, 0.0, -uz);
        }
        Vec3 backPoint = companion.position().add(backDirection.scale(1.1));
        boolean safeAway = backDirection.horizontalDistanceSqr() > 1.0E-6 && safeStep(level, backPoint);
        SpacingPolicy.Output spacing = SpacingPolicy.decide(
                new SpacingPolicy.Input(distance, reach, false, threatsInReach, safeAway, safeSide));
        switch (spacing.mode()) {
            case STRAFE -> {
                if (safeSide) {
                    companion.getNavigation().stop();
                    stepToSafe(level, sidePoint);
                    strafeMoveTicks = 3;
                    return true;
                }
            }
            case BACK_OFF -> {
                if (safeAway) {
                    companion.getNavigation().stop();
                    stepToSafe(level, backPoint);
                    strafeMoveTicks = 3;
                    return true;
                }
            }
            case APPROACH -> {
                Vec3 approach = approachPoint(level, enemy, distance, reach);
                companion.getNavigation().stop();
                companion.getMoveControl().setWantedPosition(approach.x, approach.y, approach.z, 1.2);
                strafeMoveTicks = 3;
                return true;
            }
            case STRIKE, HOLD -> {
                return false;
            }
        }
        return false;
    }

    /** An approach point offset sideways when outnumbered or cautious so mobs do not all arrive at once. */
    private Vec3 approachPoint(ServerLevel level, LivingEntity enemy, double distance, double reach) {
        List<LivingEntity> near = threatsNear(level);
        LivingEntity other = null;
        for (LivingEntity threat : near) {
            if (threat != enemy && threat != companion && companion.distanceTo(threat) <= reach + 4.0) {
                if (other == null || companion.distanceTo(threat) < companion.distanceTo(other)) {
                    other = threat;
                }
            }
        }
        boolean spread = other != null
                || companion.combatSettings().style() == dev.friendai.features.combat.FightingStyle.CAUTIOUS;
        if (!spread) {
            return enemy.position();
        }
        Vec3 toward = enemy.position().subtract(companion.position());
        double horizontal = Math.sqrt(toward.x * toward.x + toward.z * toward.z);
        if (horizontal < 1.0E-6) {
            return enemy.position();
        }
        double ux = toward.x / horizontal;
        double uz = toward.z / horizontal;
        double sx;
        double sz;
        if (other != null) {
            GroupPressure.Step step = GroupPressure.sidestep(
                    companion.getX(), companion.getZ(), enemy.getX(), enemy.getZ(), other.getX(), other.getZ());
            sx = step.dx();
            sz = step.dz();
        } else {
            sx = -uz * strafeSide;
            sz = ux * strafeSide;
        }
        return new Vec3(enemy.getX() + sx * 0.8, enemy.getY(), enemy.getZ() + sz * 0.8);
    }

    private boolean canDodge(ServerLevel level, ProjectileThreat.Facts projectile) {
        double vx = projectile.velocityX();
        double vz = projectile.velocityZ();
        double length = Math.sqrt(vx * vx + vz * vz);
        if (length < 1.0E-6) {
            return false;
        }
        double nx = -vz / length;
        double nz = vx / length;
        Vec3 left = companion.position().add(nx * DODGE_STEP, 0.0, nz * DODGE_STEP);
        Vec3 right = companion.position().add(-nx * DODGE_STEP, 0.0, -nz * DODGE_STEP);
        return safeStep(level, left) || safeStep(level, right);
    }

    private void tickRanged(ServerLevel level, LivingEntity enemy) {
        lowerShield();
        companion.getNavigation().stop();
        companion.facing().lookAt(enemy, 2);
        double distance = companion.distanceTo(enemy);
        boolean safeAway = canStepAway(level, enemy.getX(), enemy.getZ());
        KitePolicy.Output kite = KitePolicy.decide(
                new KitePolicy.Input(distance, WeaponPolicy.BOW_DISTANCE, true, false, safeAway, !safeAway));
        if (--kiteMoveTicks <= 0) {
            if (kite.moveAway() && stepAwayFrom(level, enemy.getX(), enemy.getZ(), 1.0)) {
                kiteMoveTicks = 3;
            } else {
                kiteMoveTicks = 0;
            }
        }
        if (usingBow && !isRangedHeld()) {
            // The bow broke mid-draw: stop using the stale stack and fall back to melee.
            cancelBow();
            swapToMelee(enemy);
            decision = new CombatDecision(CombatDecision.Action.MELEE_APPROACH, CombatDecision.Reason.NO_AMMUNITION);
            return;
        }
        if (!usingBow) {
            if (!holdBow()) {
                noticeAmmunition();
                decision =
                        new CombatDecision(CombatDecision.Action.MELEE_APPROACH, CombatDecision.Reason.NO_AMMUNITION);
                return;
            }
            usingBow = true;
            drawTicks = 0;
            companion.startUsingItem(InteractionHand.MAIN_HAND);
        }
        drawTicks++;
        if (drawTicks < BOW_DRAW_TICKS) {
            return;
        }
        if (!releaseAllowed(level, enemy)) {
            cancelBow();
            decision = new CombatDecision(CombatDecision.Action.KEEP_RANGE, CombatDecision.Reason.UNSAFE_LANE);
            return;
        }
        shoot(level, enemy);
        drawTicks = 0;
    }

    /** Rechecks target eligibility, obstacle occlusion and allies immediately before spawning an arrow. */
    private boolean releaseAllowed(ServerLevel level, LivingEntity enemy) {
        if (!enemy.isAlive() || !validAttacker(enemy)) {
            return false;
        }
        if (!isRangedHeld()) {
            return false;
        }
        ItemStack held = companion.getMainHandItem();
        if (held.is(Items.TRIDENT)) {
            if (!held.is(Items.TRIDENT)) return false;
        } else if (!Equipment.isBowWeapon(held)
                || dev.friendai.features.combat.minecraft.ArrowChoice.count(companion) <= 0) {
            return false;
        }
        return companion.hasLineOfSight(enemy) && !allyInLane(level, enemy);
    }

    private void noticeAmmunition() {
        if (ammoNoticed) {
            return;
        }
        ammoNoticed = true;
        companion.taskExecution().notice("out of arrows; switching to melee");
    }

    private double meleeReach(LivingEntity enemy) {
        double reach = 3.0;
        if (enemy != null) {
            reach = Math.max(reach, companion.getBbWidth() + enemy.getBbWidth() + 0.5);
        }
        return reach;
    }

    private void refillWeapon(LivingEntity enemy) {
        int slot = WeaponChoice.bestSlot(companion, WeaponChoice.targetTraits(enemy));
        if (slot >= 0) {
            Equipment.hold(companion, slot);
        }
    }

    /** Moves away from a closing melee target only to a checked safe step. */
    private boolean backOff(ServerLevel level, LivingEntity enemy) {
        Vec3 away = companion.position().subtract(enemy.position());
        if (away.horizontalDistanceSqr() < 1.0E-4) {
            away = new Vec3(1, 0, 0);
        }
        return moveToSafe(level, companion.position().add(away.normalize().scale(DODGE_STEP)));
    }

    private boolean moveToSafe(ServerLevel level, Vec3 destination) {
        if (!safeStep(level, destination)) {
            return false;
        }
        companion.getNavigation().moveTo(destination.x, destination.y, destination.z, 1.2);
        return true;
    }

    /** One direct step for a caller that keeps stopping the navigation (the melee branch does). */
    private boolean stepToSafe(ServerLevel level, Vec3 destination) {
        if (!safeStep(level, destination)) {
            return false;
        }
        companion.getMoveControl().setWantedPosition(destination.x, destination.y, destination.z, 1.2);
        return true;
    }

    private boolean safeStep(ServerLevel level, Vec3 destination) {
        var box =
                companion.getBoundingBox().move(destination.x - companion.getX(), 0, destination.z - companion.getZ());
        if (!level.noCollision(companion, box)) {
            return false;
        }
        var feet = net.minecraft.core.BlockPos.containing(destination);
        var below = feet.below();
        var floor = level.getBlockState(below);
        if (floor.getCollisionShape(level, below).isEmpty()
                || !floor.getFluidState().isEmpty()) {
            return false;
        }
        return level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                && level.getBlockState(feet.above())
                        .getCollisionShape(level, feet.above())
                        .isEmpty();
    }

    private boolean tryDodge(ServerLevel level, ProjectileThreat.Facts projectile) {
        double vx = projectile.velocityX();
        double vz = projectile.velocityZ();
        double length = Math.sqrt(vx * vx + vz * vz);
        if (length < 1.0E-6) {
            return false;
        }
        double nx = -vz / length;
        double nz = vx / length;
        Vec3 left = companion.position().add(nx * DODGE_STEP, 0, nz * DODGE_STEP);
        Vec3 right = companion.position().add(-nx * DODGE_STEP, 0, -nz * DODGE_STEP);
        return moveToSafe(level, left) || moveToSafe(level, right);
    }

    private void face(ProjectileThreat.Facts projectile) {
        double dx = projectile.x() - companion.getX();
        double dz = projectile.z() - companion.getZ();
        if (dx * dx + dz * dz < 1.0) {
            // The arrow is already on top of the body: its direction is degenerate, keep the current facing.
            return;
        }
        companion.facing().lookAt(projectile.x(), projectile.y(), projectile.z(), 2);
    }

    /** The nearest projectile whose bounded path intersects the companion. */
    private ProjectileThreat.Facts incomingProjectile(ServerLevel level) {
        ProjectileThreat.Facts best = null;
        double bestDistance = Double.MAX_VALUE;
        var ownBox = companion.getBoundingBox();
        var bounds = new ProjectileThreat.EntityBounds(
                ownBox.minX, ownBox.minY, ownBox.minZ, ownBox.maxX, ownBox.maxY, ownBox.maxZ);
        Vec3 look = companion.getLookAngle();
        for (var projectile : level.getEntitiesOfClass(
                net.minecraft.world.entity.projectile.Projectile.class,
                ownBox.inflate(16.0),
                p -> p.isAlive() && !p.isRemoved() && p.getOwner() != companion)) {
            double radius = projectile instanceof AbstractArrow ? 0.1 : 0.5;
            Vec3 velocity = projectile.getDeltaMovement();
            var facts = ProjectileThreat.Facts.of(
                    projectile.getX(),
                    projectile.getY(),
                    projectile.getZ(),
                    velocity.x,
                    velocity.y,
                    velocity.z,
                    radius,
                    ProjectileThreat.isFrontal(
                            projectile.getX(), projectile.getZ(), companion.getX(), companion.getZ(), look.x, look.z),
                    BuiltInRegistries.ENTITY_TYPE.getKey(projectile.getType()).toString());
            if (!ProjectileThreat.intersects(facts, bounds, CombatPolicy.PROJECTILE_HORIZON_TICKS)) {
                continue;
            }
            double distance = projectile.distanceToSqr(companion);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = facts;
            }
        }
        return best;
    }

    private boolean shouldUseBow(LivingEntity enemy, boolean bowHeld, boolean bowAvailable, boolean laneClear) {
        if (!bowAvailable || !laneClear) {
            return false;
        }
        if (enemy instanceof Creeper && companion.distanceTo(enemy) > 3.0) {
            // A creeper is answered at range with a bow instead of walking into its blast.
            return true;
        }
        return WeaponPolicy.bowWanted(
                companion.combatSettings().style(),
                companion.distanceTo(enemy),
                isFlying(enemy),
                unreachableTicks > 20,
                bowHeld);
    }

    /**
     * The nearest valid mob drawing a bow or crossbow at the companion or the owner, inside the windup radius. The
     * vanilla ranged goal draws for about a second through {@code startUsingItem}, which is the warning this reads.
     */
    private LivingEntity rangedWindup(ServerLevel level) {
        ServerPlayer owner = companion.owner().filter(o -> o.level() == level).orElse(null);
        LivingEntity best = null;
        double bestDistance = WINDUP_RADIUS * WINDUP_RADIUS;
        for (LivingEntity entity : level.getEntitiesOfClass(
                LivingEntity.class, companion.getBoundingBox().inflate(WINDUP_RADIUS))) {
            if (!(entity instanceof Mob mob) || !validAttacker(entity)) {
                continue;
            }
            if (mob.getTarget() != companion && (owner == null || mob.getTarget() != owner)) {
                continue;
            }
            ItemStack useItem = mob.getUseItem();
            if (!mob.isUsingItem() || !(useItem.is(Items.BOW) || useItem.is(Items.CROSSBOW))) {
                continue;
            }
            if (!companion.hasLineOfSight(entity)) {
                continue;
            }
            double distance = companion.distanceToSqr(entity);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }
        return best;
    }

    /** One bounded sidestep after a swing when a second hostile is close enough to flank. */
    private void crowdStep(ServerLevel level, LivingEntity enemy) {
        LivingEntity other = nearestOtherThreat(level, enemy);
        if (other == null) {
            return;
        }
        GroupPressure.Step step = GroupPressure.sidestep(
                companion.getX(), companion.getZ(),
                enemy.getX(), enemy.getZ(),
                other.getX(), other.getZ());
        stepToSafe(level, companion.position().add(step.dx() * DODGE_STEP, 0.0, step.dz() * DODGE_STEP));
    }

    private LivingEntity nearestOtherThreat(ServerLevel level, LivingEntity enemy) {
        LivingEntity best = null;
        double bestDistance = CROWD_RADIUS * CROWD_RADIUS;
        for (LivingEntity other : threatsNear(level)) {
            if (other == enemy || !validAttacker(other) || Threats.isProtected(other, companion)) {
                continue;
            }
            double distance = companion.distanceToSqr(other);
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = other;
            }
        }
        return best;
    }

    /** Cheap pre-check: the full lane test runs again at release. */
    private boolean allyInLaneSafe(LivingEntity enemy) {
        return companion.level() instanceof ServerLevel level && !allyInLane(level, enemy);
    }

    private boolean allyInLane(ServerLevel level, LivingEntity enemy) {
        Vec3 from = companion.getEyePosition();
        Vec3 to = enemy.getEyePosition();
        for (LivingEntity entity : level.getEntitiesOfClass(
                LivingEntity.class, companion.getBoundingBox().inflate(24.0))) {
            if (entity == companion || entity == enemy || !entity.isAlive()) {
                continue;
            }
            if (!Threats.isProtected(entity, companion)) {
                continue;
            }
            if (distanceToSegment(entity.position().add(0, entity.getBbHeight() * 0.5, 0), from, to)
                    <= FIRING_LANE_CLEARANCE) {
                return true;
            }
        }
        return false;
    }

    private static double distanceToSegment(Vec3 point, Vec3 start, Vec3 end) {
        Vec3 direction = end.subtract(start);
        double lengthSqr = direction.lengthSqr();
        if (lengthSqr < 1.0E-9) {
            return point.distanceTo(start);
        }
        double t = Math.max(0.0, Math.min(1.0, point.subtract(start).dot(direction) / lengthSqr));
        return point.distanceTo(start.add(direction.scale(t)));
    }

    private boolean tickPotion(ServerLevel level, LivingEntity enemy, boolean windup) {
        if (potionCooldown > 0) {
            potionCooldown--;
        }
        CombatSettings settings = companion.combatSettings();
        if (!settings.allowSplashPotions() || potionCooldown > 0 || potionBudget <= 0) {
            return false;
        }
        double distance = companion.distanceTo(enemy);
        if (distance < 3.0 || distance > 10.0 || !companion.hasLineOfSight(enemy)) {
            return false;
        }
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.is(Items.SPLASH_POTION) && !stack.is(Items.LINGERING_POTION)) {
                continue;
            }
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents == null) {
                continue;
            }
            boolean harmful = false;
            boolean beneficial = false;
            int shortest = Integer.MAX_VALUE;
            for (MobEffectInstance effect : contents.getAllEffects()) {
                MobEffectCategory category = effect.getEffect().value().getCategory();
                if (category == MobEffectCategory.HARMFUL) {
                    harmful = true;
                } else if (category == MobEffectCategory.BENEFICIAL) {
                    beneficial = true;
                }
                if (!effect.getEffect().value().isInstantaneous()) {
                    shortest = Math.min(shortest, effect.getDuration());
                }
            }
            if (!harmful) {
                // A beneficial or plain potion is not a reason to stop looking for a harmful one in a later slot.
                continue;
            }
            if (shortest == Integer.MAX_VALUE) {
                shortest = PotionFacts.MIN_USEFUL_DURATION;
            }
            PotionFacts facts = new PotionFacts(
                    harmful,
                    beneficial,
                    harmful && beneficial,
                    shortest,
                    protectedNear(level, enemy.position(), enemy),
                    1,
                    true,
                    true,
                    potionBudget);
            if (!PotionPolicy.evaluate(facts, snapshotFor(level, enemy, windup), settings)
                    .allowed()) {
                continue;
            }
            throwPotion(level, enemy, i, stack);
            return true;
        }
        return false;
    }

    private int protectedNear(ServerLevel level, Vec3 center, LivingEntity enemy) {
        int count = 0;
        for (LivingEntity entity :
                level.getEntitiesOfClass(LivingEntity.class, new AABB(center, center).inflate(4.0))) {
            if (entity == companion || entity == enemy || !entity.isAlive()) {
                continue;
            }
            if (Threats.isProtected(entity, companion)) {
                count++;
            }
        }
        // Players are not part of the entity-section query on every level implementation; check them directly.
        for (ServerPlayer player : level.players()) {
            if (player == enemy || !player.isAlive()) {
                continue;
            }
            if (player.position().distanceTo(center) <= 4.0) {
                count++;
            }
        }
        return count;
    }

    private CombatSnapshot snapshotFor(ServerLevel level, LivingEntity enemy, boolean windup) {
        boolean lowHealthThreats = companion.getHealth() <= companion.getMaxHealth() * LOW_HEALTH_FRACTION
                && !threatsNear(level).isEmpty();
        boolean canEat = cachedHasFood || cachedHasGolden || cachedHasHealingPotion;
        return new CombatSnapshot(
                new CombatSnapshot.Self(
                        companion.getHealth() / Math.max(1.0F, companion.getMaxHealth()),
                        lowHealthThreats,
                        canEat,
                        canStepAway(level, enemy.getX(), enemy.getZ()),
                        shieldAvailable(),
                        shieldRaised,
                        windup,
                        false,
                        false,
                        false,
                        Equipment.hasBowAndArrows(companion),
                        !allyInLane(level, enemy),
                        false,
                        potionBudget > 0,
                        true,
                        potionCooldown <= 0,
                        potionBudget,
                        windup),
                new CombatSnapshot.Target(
                        true,
                        companion.hasLineOfSight(enemy),
                        validAttacker(enemy),
                        targetKind == Kind.SELF,
                        targetKind == Kind.OWNER || targetKind == Kind.TEAM,
                        enemy instanceof net.minecraft.world.entity.monster.Enemy,
                        companion.distanceTo(enemy),
                        enemy.position().distanceTo(anchor),
                        isFlying(enemy),
                        companion.distanceTo(enemy) < lastDistance),
                new CombatSnapshot.Options(
                        companion.isWithinMeleeAttackRange(enemy), 0.0, band == WeaponPolicy.Band.IN_REACH));
    }

    private void throwPotion(ServerLevel level, LivingEntity enemy, int slot, ItemStack stack) {
        companion.facing().lookAt(enemy, 2);
        Vec3 eye = companion.getEyePosition();
        Vec3 target = enemy.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion potion =
                stack.is(Items.LINGERING_POTION)
                        ? new net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownLingeringPotion(
                                level, companion, stack.copy())
                        : new ThrownSplashPotion(level, companion, stack.copy());
        potion.shootFromRotation(
                companion, Facing.pitchToward(dx, dy, dz), Facing.yawToward(dx, dz), -20.0F, 0.7F, 1.0F);
        level.addFreshEntity(potion);
        companion.inventory().removeItem(slot, 1);
        potionCooldown = POTION_COOLDOWN_TICKS;
        potionBudget--;
        decision = new CombatDecision(CombatDecision.Action.THROW_POTION, reasonFor(targetKind));
    }

    /** True when the main hand is a ranged weapon this controller can fire or throw. */
    private boolean isRangedHeld() {
        ItemStack held = companion.getMainHandItem();
        return Equipment.isBowWeapon(held) || held.is(Items.TRIDENT);
    }

    private boolean holdBow() {
        if (isRangedHeld()) {
            return true;
        }
        boolean hasArrows = dev.friendai.features.combat.minecraft.ArrowChoice.count(companion) > 0;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack candidate = companion.inventory().getItem(i);
            if (!(Equipment.isBowWeapon(candidate) || candidate.is(Items.TRIDENT))) {
                continue;
            }
            if (Equipment.isBowWeapon(candidate) && !hasArrows) continue;
            // Put the fight's original weapon back first so the bow swap parks the true original main hand and
            // restoreWeapon puts it back when the ranged fight ends, even when no melee swap was recorded.
            restoreWeapon();
            weaponSwap = HandSwap.equip(companion, i, EquipmentSlot.MAINHAND);
            return true;
        }
        return false;
    }

    private void swapToMelee(LivingEntity enemy) {
        restoreWeapon();
        int slot = WeaponChoice.bestSlot(companion, WeaponChoice.targetTraits(enemy));
        if (slot < 0) {
            return;
        }
        weaponSwap = HandSwap.equip(companion, slot, EquipmentSlot.MAINHAND);
    }

    private void cancelBow() {
        if (usingBow) {
            companion.stopUsingItem();
        }
        usingBow = false;
        drawTicks = 0;
    }

    private void shoot(ServerLevel level, LivingEntity enemy) {
        ItemStack bow = companion.getMainHandItem();
        ItemStack projectile = ArrowChoice.best(companion);
        Vec3 eye = companion.getEyePosition();
        Vec3 velocity = enemy.getDeltaMovement();
        CombatPolicy.Lead lead = CombatPolicy.leadPoint(
                enemy.getX(),
                enemy.getEyeY(),
                enemy.getZ(),
                velocity.x,
                velocity.y,
                velocity.z,
                eye.x,
                eye.y,
                eye.z,
                ARROW_SPEED,
                CombatPolicy.MAX_LEAD_TICKS);
        Vec3 aim = new Vec3(lead.x(), lead.y(), lead.z());
        if (bow.is(Items.TRIDENT)) {
            if (companion.hands().throwTridentAt(aim, bow) == null) {
                cancelBow();
                return;
            }
            companion.stopUsingItem();
            usingBow = false;
            drawTicks = 0;
            return;
        }
        if (!Equipment.isBowWeapon(bow) || projectile.isEmpty()) {
            cancelBow();
            return;
        }
        AbstractArrow arrow = ProjectileUtil.getMobArrow(companion, projectile, ARROW_SPEED, bow);
        Vec3 direction = aim.subtract(eye);
        arrow.shoot(direction.x, direction.y, direction.z, ARROW_SPEED, ARROW_INACCURACY);
        level.addFreshEntity(arrow);
        if (!bow.is(Items.BOW) || !hasInfinity(level, bow)) {
            consumeArrow();
        }
        bow.hurtAndBreak(1, companion, EquipmentSlot.MAINHAND);
        companion.stopUsingItem();
        usingBow = false;
        drawTicks = 0;
    }

    private static boolean hasInfinity(ServerLevel level, ItemStack bow) {
        return EnchantmentHelper.getItemEnchantmentLevel(
                        level.registryAccess()
                                .lookupOrThrow(Registries.ENCHANTMENT)
                                .getOrThrow(Enchantments.INFINITY),
                        bow)
                > 0;
    }

    private void consumeArrow() {
        ArrowChoice.consumeOne(companion);
    }

    private static boolean isFlying(LivingEntity entity) {
        return entity instanceof Phantom || entity instanceof Blaze || entity instanceof Ghast || entity instanceof Vex;
    }

    private void abandonFight() {
        stopMeleeDetour();
        LivingEntity ended = target;
        settleKill(ended);
        companion.getNavigation().stop();
        companion.stopUsingItem();
        usingBow = false;
        drawTicks = 0;
        restoreShield();
        restoreWeapon();
        decision = CombatDecision.none();
        band = WeaponPolicy.Band.UNKNOWN;
        if (!taskDriven) {
            companion.taskExecution().notice(endNotice(ended));
        }
        state = State.IDLE;
        target = null;
        taskDriven = false;
        ownerConsent = false;
        unreachableTicks = 0;
        lastDistance = Double.MAX_VALUE;
    }

    private int attackInterval() {
        return Math.max(1, (int) Math.ceil(20.0 / Math.max(0.1, companion.getAttributeValue(Attributes.ATTACK_SPEED))));
    }

    private static boolean confirmedDead(LivingEntity ended) {
        return ended != null && (ended.isDeadOrDying() || ended.getHealth() <= 0.0F);
    }

    /**
     * Records whether the companion itself dealt the fatal blow. The target's last damage source names the causing
     * entity: melee names the companion, an arrow names its owner, and a splash potion's harmful effect names its
     * thrower, while an owner or another mob's blow names that actor. No source means the target merely went away.
     */
    private boolean creditedKill(LivingEntity ended) {
        return creditedKill(companion, ended);
    }

    /**
     * Records whether the companion itself dealt the fatal blow. The target's last damage source names the causing
     * entity: melee names the companion, an arrow names its owner, and a splash potion's harmful effect names its
     * thrower, while an owner or another mob's blow names that actor. No source means the target merely went away.
     */
    public static boolean creditedKill(CompanionEntity companion, @Nullable LivingEntity ended) {
        if (ended == null) {
            return false;
        }
        // The companion strikes through its fake player (`CompanionHands`), so the damage source names that player,
        // not the mob; an arrow names the fake player too. Any other actor, or a fire tick with no source, is not
        // this companion's kill.
        var source = ended.getLastDamageSource();
        if (source == null) return false;
        return source.getEntity() == companion
                || source.getEntity() == companion.hands().player();
    }

    private void settleKill(LivingEntity ended) {
        boolean dead = confirmedDead(ended);
        lastFightKilled = dead && creditedKill(ended);
        if (!dead) {
            lastFightOutcome = FightOutcome.TARGET_GONE;
        } else if (lastFightKilled) {
            lastFightOutcome = FightOutcome.KILLED;
            kills.merge(nameOf(ended), 1, Integer::sum);
        } else {
            lastFightOutcome = FightOutcome.KILLED_BY_OTHER;
        }
    }

    private void endFight(ServerLevel level, LivingEntity ended) {
        stopMeleeDetour();
        settleKill(ended);
        // The loot is on the ground where the fight ended: walk to it once the fight is over.
        loot = new DropCollector(companion.position(), (int) LOOT_RADIUS);
        companion.withdrawMovement();
        companion.stopUsingItem();
        usingBow = false;
        drawTicks = 0;
        restoreShield();
        restoreWeapon();
        decision = CombatDecision.none();
        band = WeaponPolicy.Band.UNKNOWN;
        state = State.IDLE;
        target = null;
        unreachableTicks = 0;
        lastDistance = Double.MAX_VALUE;
        if (!taskDriven) {
            companion.taskExecution().notice(endNotice(ended));
            releaseExecutionHold();
        }
        taskDriven = false;
        ownerConsent = false;
    }

    private String startNotice(Selection selection) {
        return switch (selection.kind()) {
            case SELF -> "a " + nameOf(selection.entity()) + " attacked me; fighting back";
            case OWNER -> "a " + nameOf(selection.entity()) + " attacked " + ownerName() + "; defending";
            case TEAM -> "a " + nameOf(selection.entity()) + " is attacking a teammate; defending them";
            case GUARD -> "guarding: attacking a " + nameOf(selection.entity());
        };
    }

    private String endNotice(LivingEntity ended) {
        StringBuilder text = new StringBuilder("fight over: ");
        if (!kills.isEmpty()) {
            text.append("killed ")
                    .append(kills.entrySet().stream()
                            .map(kill -> kill.getValue() + " " + kill.getKey())
                            .collect(Collectors.joining(", ")));
        } else if (lastFightOutcome == FightOutcome.KILLED_BY_OTHER && ended != null) {
            // Another actor landed the fatal blow: no possession claim, and no "killed" wording.
            text.append("the ").append(nameOf(ended)).append(" died to someone else");
        } else {
            text.append("nothing killed");
        }
        return text.append(", health ")
                .append(number(companion.getHealth()))
                .append('/')
                .append(number(companion.getMaxHealth()))
                .toString();
    }

    private String ownerName() {
        return companion.owner().map(owner -> owner.getName().getString()).orElse("the owner");
    }

    private static String nameOf(LivingEntity entity) {
        if (entity instanceof Player player) {
            return player.getName().getString();
        }
        Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }

    private static String number(float value) {
        return value == Math.rint(value) ? String.valueOf((int) value) : String.format(Locale.ROOT, "%.1f", value);
    }
}
