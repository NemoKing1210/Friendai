package dev.friendai.entity;

import com.mojang.serialization.Codec;
import dev.friendai.execution.tool.InventoryAccess;
import dev.friendai.features.combat.CombatSettings;
import dev.friendai.features.combat.minecraft.CombatController;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.minecraft.build.PreviewOutline;
import dev.friendai.features.cooking.minecraft.FurnaceJobs;
import dev.friendai.features.cooking.minecraft.task.CollectStationTask;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.StationLease;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.fire.minecraft.FireReflex;
import dev.friendai.features.inventory.OwnerGiftRetries;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.navigation.minecraft.FollowTargets;
import dev.friendai.features.survival.ExperienceModel;
import dev.friendai.features.survival.minecraft.AreaEffectMirror;
import dev.friendai.features.survival.minecraft.HungerWatcher;
import dev.friendai.features.survival.minecraft.SleepTogetherReflex;
import dev.friendai.features.survival.minecraft.selfcare.AutoMealReflex;
import dev.friendai.features.survival.minecraft.selfcare.RescueReflex;
import dev.friendai.features.survival.minecraft.selfcare.SelfCareReflex;
import dev.friendai.features.survival.minecraft.task.SleepTask;
import dev.friendai.foundation.body.Difficulty;
import dev.friendai.foundation.body.HungerModel;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.movement.Facing;
import dev.friendai.foundation.movement.PaceMode;
import dev.friendai.foundation.spatial.PathStep;
import dev.friendai.menu.FriendaiMenus;
import dev.friendai.server.companion.CompanionExecution;
import dev.friendai.server.companion.CompanionNames;
import dev.friendai.server.companion.CompanionPickup;
import dev.friendai.server.companion.persistence.CompanionBodyCodec;
import dev.friendai.server.companion.persistence.CompanionCarryCodec;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.ExecutionHold;
import dev.friendai.server.execution.HoldReason;
import dev.friendai.server.execution.persistence.TaskPersistenceCoordinator;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import dev.friendai.task.Task;
import dev.friendai.task.TaskExecutionPort;
import dev.friendai.task.interact.CompanionHands;
import dev.friendai.world.equipment.Equipment;
import dev.friendai.world.food.EatingController;
import dev.friendai.world.movement.Pace;
import dev.friendai.world.movement.PassageYield;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Entity.RemovalReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** The player's AI companion: a player-looking mob that never despawns and carries its own inventory. */
public class CompanionEntity extends PathfinderMob {
    private static final Codec<UUID> UUID_CODEC = UUIDUtil.CODEC;
    /** Synced to the client so it can draw the thought bubble above the head while the brain waits for the model. */
    private static final EntityDataAccessor<Boolean> DATA_THINKING =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    /** Synced so the owner's inventory window can show the companion's hunger bar. */
    private static final EntityDataAccessor<Integer> DATA_FOOD =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);
    /** Synced so the inventory window and the HUD can show the level and the progress bar. */
    private static final EntityDataAccessor<Integer> DATA_XP_LEVEL =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);

    private static final EntityDataAccessor<Float> DATA_XP_PROGRESS =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.FLOAT);
    /** Synced hash of the custom skin; empty means the default look. Clients fetch the image by this hash. */
    private static final EntityDataAccessor<String> DATA_SKIN =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);

    private static final EntityDataAccessor<Boolean> DATA_SLIM =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> DATA_CREATIVE_MODE =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    /**
     * The block currently visible in the companion's hand while it places: a display copy from the block item, never
     * the real stack, because the placement itself goes through the hands' fake player.
     */
    private static final EntityDataAccessor<ItemStack> DATA_PLACE_ITEM =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.ITEM_STACK);
    /**
     * The owner's UUID, synced so the owner's client can find its own companion for the outline. Nothing else is
     * derived from it on the client, and the bond never rides an accessor.
     */
    private static final EntityDataAccessor<String> DATA_OWNER =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);

    /**
     * The companion's logical identity, synced so a client can match the body it sees to the roster selection it made.
     * {@link #ownerUuid} and the identity are otherwise server-only; without this the client entity has no id.
     */
    private static final EntityDataAccessor<String> DATA_COMPANION_ID =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.STRING);

    /** Synced body language; see {@link MoodModel}. */
    private static final EntityDataAccessor<Integer> DATA_MOOD =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);

    /**
     * The owner's outline switch for this companion, synced so the owner's renderer reads the world's own choice
     * instead of a client-wide preference. It is only ever drawn for the owner, like the owner id above.
     */
    private static final EntityDataAccessor<Boolean> DATA_OUTLINE =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);
    /** Synced so the client can mark the owner's leader with a star before its name tag. */
    private static final EntityDataAccessor<Boolean> DATA_LEADER =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.BOOLEAN);

    private static final EntityDataAccessor<Integer> DATA_BUNDLED_SKIN =
            SynchedEntityData.defineId(CompanionEntity.class, EntityDataSerializers.INT);

    private final dev.friendai.features.social.MoodModel moodModel = new dev.friendai.features.social.MoodModel();
    private final dev.friendai.features.social.BondLedger bondLedger = new dev.friendai.features.social.BondLedger();
    /** The bond is read from the owner's memory book once, on first use, and written back after every change. */
    private boolean bondLoaded;
    /** Tick count of the last owner hit that counted, so the cooldown spans hits without being saved. */
    private long lastCountedOwnerHitTick = -dev.friendai.features.social.BondRules.OWNER_HIT_COOLDOWN_TICKS;

    private dev.friendai.foundation.social.Traits traits = dev.friendai.foundation.social.Traits.NEUTRAL;
    private boolean traitsLoaded;
    /**
     * The hand-overs this body performed itself: what it dropped for its owner, for delivery evidence. Server-only
     * and not synced; it is saved with the body so a live goal keeps its proof across a reload.
     */
    private dev.friendai.features.inventory.DeliveredLedger delivered =
            dev.friendai.features.inventory.DeliveredLedger.EMPTY;
    /** Exact owner pickups attributed to the drop entity a hand-over created; server-only, bounded. */
    private final Map<UUID, Integer> ownerPickedDrops = new java.util.LinkedHashMap<>();
    /** Retry memory for owner gifts the companion could not collect; runtime-only and bounded. */
    private final OwnerGiftRetries ownerGiftRetries = new OwnerGiftRetries();
    /** Latest owner pickup of a matching item that was not a recorded hand-over drop; suppresses baseline guesses. */
    private final Map<String, Long> ownerForeignPickupTicks = new java.util.LinkedHashMap<>();

    private static final int MAX_OWNER_PICKUP_RECEIPTS = 128;
    /** The material the planned work still needs, composed by the runner on transitions; server-only. */
    private dev.friendai.foundation.spatial.MaterialReserve materialReserve =
            dev.friendai.foundation.spatial.MaterialReserve.EMPTY;

    private int moodTicks;
    // The last face input tuple that reached the debug log, plus when it was sampled; runtime only.
    private boolean faceInputsDanger;
    private boolean faceInputsFire;
    private boolean faceInputsCombat;
    private boolean faceInputsWork;
    private int faceInputsSampledTick;

    /** How often the face inputs are sampled for the 38.1 measurement; one line per change per window. */
    private static final int FACE_INPUT_SAMPLE_INTERVAL = 200;

    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    /** Vanilla exhaustion per block broken, per attack, per hit taken and per jump. */
    public static final float EXHAUSTION_BLOCK = 0.005f;

    public static final float EXHAUSTION_ATTACK = 0.1f;
    private static final float EXHAUSTION_DAMAGE = 0.1f;
    private static final float EXHAUSTION_JUMP = 0.05f;
    private static final float EXHAUSTION_JUMP_SPRINTING = 0.2f;
    private static final float EXHAUSTION_SWIM_PER_METER = 0.01f;
    private static final float EXHAUSTION_SPRINT_PER_METER = 0.1f;
    /** How often, and how far, the companion notices items the owner threw: "here, take this". */
    private static final int OWNER_PICKUP_INTERVAL = 10;

    /** The reach in which an owner's throw is noticed and walked to. */
    private static final double OWNER_PICKUP_RADIUS = 8.0;
    /** Experience orbs inside the pull radius drift toward the companion; inside the pickup radius they are absorbed. */
    public static final double XP_PULL_RADIUS = 8.0;

    public static final double XP_PICKUP_RADIUS = 1.0;

    /** Every this many server ticks the companion looks for nearby experience orbs. */
    public static final int ORB_SCAN_INTERVAL = 5;
    /** How often the companion looks for stations it left out, and how far it will walk back for one. */
    private static final int STATION_WATCH_INTERVAL = 20;

    private static final double STATION_RECOVERY_RADIUS = 32.0;
    /** How far the listener of a reply may stand and still be faced while the companion speaks. */
    private static final double SPEECH_LOOK_RADIUS = 16.0;
    /** How long a reply holds the gaze, scaled by the text it says. */
    private static final int SPEECH_LOOK_MIN_TICKS = 60;

    private static final int SPEECH_LOOK_MAX_TICKS = 240;
    /** How long an idle listener keeps its attention on the teammate who just spoke to it. */
    private static final int TEAMMATE_ACK_TICKS = 40;

    private UUID ownerUuid;
    /** The permanent logical identity, absent until a body written before the roster imports it deterministically. */
    private dev.friendai.foundation.companion.CompanionId companionId;
    /** Transient automatic regroup target set after a delegated job succeeded; never an owner choice. */
    private dev.friendai.foundation.companion.CompanionId autoRegroupLeader;

    /** The runners attached to this body; normally one, and tests may drive a task through a separate runner. */
    private final List<ExecutionCoordinator> runners = new java.util.ArrayList<>();

    private long creativeModeRevision;
    private final SimpleContainer inventory = new SimpleContainer(27);
    private final HungerModel hunger = new HungerModel();
    private final ExperienceModel experience = new ExperienceModel();
    private final ExecutionCoordinator executionCoordinator = new ExecutionCoordinator(
            this,
            () -> serverSettings().tasks().taskTimeoutSec(),
            () -> serverSettings().tasks().defaultFollow(),
            this::mayFollowOwner,
            this::serverSettings);
    private final CombatController combatController = new CombatController(this);
    private final FireReflex fireReflex = new FireReflex(this);
    private final SelfCareReflex selfCare = new SelfCareReflex(this);
    private final RescueReflex rescue = new RescueReflex(this);
    private final AreaEffectMirror areaEffectMirror = new AreaEffectMirror(this);
    private final AutoMealReflex autoMeal = new AutoMealReflex(this);
    private final dev.friendai.features.survival.minecraft.RecoveryReflex recoveryReflex =
            new dev.friendai.features.survival.minecraft.RecoveryReflex(this);
    private final dev.friendai.features.interaction.minecraft.RoomGuard roomGuard =
            new dev.friendai.features.interaction.minecraft.RoomGuard(this);
    private final dev.friendai.features.interaction.minecraft.DoorCloseController doorCloser =
            new dev.friendai.features.interaction.minecraft.DoorCloseController(this);
    private final dev.friendai.features.navigation.minecraft.LavaBridgeRuntime lavaBridgeRuntime =
            new dev.friendai.features.navigation.minecraft.LavaBridgeRuntime(this);
    private final FurnaceJobs furnaceJobs = new FurnaceJobs();
    private final HungerWatcher hungerWatcher =
            new HungerWatcher(this, HungerWatcher.DEFAULT_AUTO_DELAY_TICKS, HungerWatcher.DEFAULT_COOL_DOWN_TICKS);
    private final SleepTogetherReflex sleepTogether = new SleepTogetherReflex(this);
    private final StationLease stationLease = new StationLease();
    /** The listener a reply was addressed to and the ticks left to face them; runtime only, never saved. */
    private transient UUID speechLookTarget;

    private transient int speechLookTicks;
    /** The speaking teammate an idle listener briefly turns toward, and how long that attention lasts. */
    private UUID teammateLookTarget;

    private transient int teammateLookTicks;
    private transient CompanionHands hands;
    private transient Blueprint lastPreview;
    private transient dev.friendai.features.construction.minecraft.build.PreviewIntent previewIntent;
    private transient PreviewOutline previewOutline;
    private transient AABB pathBounds;
    /** Ticks left in which the path executor is known to be driving the companion. Not saved. */
    private transient int pathingTicks;
    /** The navigator that ticked most recently and when; read by the movement debug overlay. Not saved. */
    private transient dev.friendai.world.movement.Navigator lastNavigator;

    private transient long lastNavigatorTick;
    /** Flight and landing are runtime-only; the mode preference itself is persisted separately. */
    private transient boolean creativeFlightActive;

    private transient boolean creativeLanding;
    private transient int creativeLandingTicks;
    private int furnaceWatchTicks;
    private int hungerWatchTicks;
    private int stationWatchTicks;
    private int ownerPickupTicks;
    private int petWatchTicks;
    private int orbScanTicks;
    private int automaticBedSearchTicks;
    private int equipmentWatchTicks;
    private int lastArmorHash;
    /** How many players have the companion's inventory window open; the runner stands still while it is above zero. */
    private int inventoryViewers;

    /**
     * The raw execution payload a newer mod build wrote and this one cannot read. It is written back unchanged, so a
     * downgrade that loads and autosaves the world does not erase the newer build's queue and checkpoints.
     */
    private transient java.util.List<String> unsupportedExecution;

    private ExecutionHold inventoryHold;
    /** Capture once: a second death path (external setHealth, a command) must not append another death. */
    private transient boolean deathCaptured;

    private CombatSettings combatSettings = CombatSettings.defaults();
    private PaceMode paceMode = PaceMode.AUTO;
    private final Pace pace = new Pace(this);
    private final CompanionBody body = new CompanionBody(this);
    private final CompanionSwim swim = new CompanionSwim(this);
    private final CompanionPlacement placement = new CompanionPlacement(this);
    private final CompanionFacing facing = new CompanionFacing(this);
    private final PassageYield passageYield = new PassageYield(this);

    public CompanionEntity(EntityType<? extends CompanionEntity> type, Level level) {
        super(type, level);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_THINKING, false);
        builder.define(DATA_FOOD, HungerModel.MAX_FOOD);
        builder.define(DATA_XP_LEVEL, 0);
        builder.define(DATA_XP_PROGRESS, 0.0f);
        builder.define(DATA_SKIN, "");
        builder.define(DATA_SLIM, false);
        builder.define(DATA_CREATIVE_MODE, false);
        builder.define(DATA_PLACE_ITEM, ItemStack.EMPTY);
        builder.define(DATA_OWNER, "");
        builder.define(DATA_COMPANION_ID, "");
        builder.define(DATA_MOOD, 0);
        builder.define(DATA_OUTLINE, false);
        builder.define(DATA_LEADER, false);
        builder.define(DATA_BUNDLED_SKIN, BundledCompanionSkin.GREEN.ordinal());
    }
    /** The companion's experience; after changing it directly call {@link #syncExperience()}. */
    public ExperienceModel experience() {
        return experience;
    }
    /** The companion's total experience points on the server. */
    public int experiencePoints() {
        return experience.points();
    }
    /** The experience level as the client sees it. */
    public int syncedXpLevel() {
        return entityData.get(DATA_XP_LEVEL);
    }
    /** The progress through the current level (0 to 1) as the client sees it. */
    public float syncedXpProgress() {
        return entityData.get(DATA_XP_PROGRESS);
    }
    /** Adds experience points and refreshes the synced fields. */
    public void addExperience(int points) {
        experience.add(points);
        syncExperience();
    }
    /** Copies the model into the synced fields the client reads. */
    public void syncExperience() {
        entityData.set(DATA_XP_LEVEL, experience.level());
        entityData.set(DATA_XP_PROGRESS, experience.progress());
    }
    /** Pulls orbs in the pull radius toward the chest, like vanilla does for a player, and absorbs those in reach. */
    private void collectExperienceOrbs() {
        List<ExperienceOrb> orbs =
                level().getEntitiesOfClass(ExperienceOrb.class, getBoundingBox().inflate(XP_PULL_RADIUS));
        if (orbs.isEmpty()) {
            return;
        }
        net.minecraft.world.phys.Vec3 target = position().add(0.0, getBbHeight() / 2.0, 0.0);
        boolean absorbed = false;
        for (ExperienceOrb orb : orbs) {
            if (orb.isRemoved()) {
                continue;
            }
            net.minecraft.world.phys.Vec3 toward = target.subtract(orb.position());
            double distance = toward.length();
            if (distance <= XP_PICKUP_RADIUS || orb.getBoundingBox().intersects(getBoundingBox())) {
                experience.add(orb.getValue());
                orb.discard();
                absorbed = true;
                continue;
            }
            double pull = 1.0 - distance / XP_PULL_RADIUS;
            if (pull > 0.0) {
                // The scan runs once per interval, so one scaled impulse keeps the same average pull per tick.
                double impulse = pull * pull * 0.1 * ORB_SCAN_INTERVAL;
                orb.setDeltaMovement(
                        orb.getDeltaMovement().add(toward.normalize().scale(impulse)));
            }
        }
        if (absorbed) {
            syncExperience();
            playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.1f, 0.5f + random.nextFloat() * 0.5f);
        }
    }
    /** Hash of the custom skin, or empty for the default look. */
    public String getSkinHash() {
        return entityData.get(DATA_SKIN);
    }

    public boolean isSlimSkin() {
        return entityData.get(DATA_SLIM);
    }

    public void setSkin(String hash, boolean slim) {
        entityData.set(DATA_SKIN, hash);
        entityData.set(DATA_SLIM, slim);
    }

    public BundledCompanionSkin syncedBundledSkin() {
        return BundledCompanionSkin.byIndex(entityData.get(DATA_BUNDLED_SKIN));
    }

    public void setBundledSkin(BundledCompanionSkin skin) {
        entityData.set(DATA_BUNDLED_SKIN, skin.ordinal());
    }
    /** True while the brain is waiting for the model; the client draws a thought bubble above the head. */
    public boolean isThinking() {
        return entityData.get(DATA_THINKING);
    }

    public void setThinking(boolean thinking) {
        entityData.set(DATA_THINKING, thinking);
    }

    /** The body language the client may draw; the server owns the model. */
    public dev.friendai.features.social.Mood syncedMood() {
        int ordinal = entityData.get(DATA_MOOD);
        dev.friendai.features.social.Mood[] values = dev.friendai.features.social.Mood.values();
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : dev.friendai.features.social.Mood.CALM;
    }
    /** The food level as the client sees it; the server ticks the model, the client only reads this field. */
    public int syncedFood() {
        return entityData.get(DATA_FOOD);
    }

    public ExecutionCoordinator executionCoordinator() {
        return executionCoordinator;
    }

    /** Shared passage etiquette: steps aside for a sibling or holds still while another passes. */
    public PassageYield passageYield() {
        return passageYield;
    }

    /** The task currently running on this companion, for feature code that must not name the server coordinator. */
    public @Nullable Task currentTask() {
        return executionCoordinator.current().orElse(null);
    }

    public TaskExecutionPort taskExecution() {
        return executionCoordinator;
    }
    /** The immutable effective config snapshot owned by this companion's server. */
    public ServerSettings serverSettings() {
        var server = level().getServer();
        return server == null
                ? ServerSettings.DEFAULTS
                : ServerRuntimeRegistry.getOrCreate(server).settings();
    }
    /**
     * The idle fallback may walk to the owner unless free time is the companion's own business right now or the owner
     * switched following off. Both are persisted, so a reload does not turn the companion back into a follower.
     */
    public boolean mayFollowOwner() {
        var server = level().getServer();
        if (server == null || ownerUuid == null) {
            return true;
        }
        var runtime = ServerRuntimeRegistry.getOrCreate(server);
        var cfg = runtime.config();
        boolean inCombat =
                getTarget() != null || isSleeping() || combatController.state() != CombatController.State.IDLE;
        return dev.friendai.agent.autonomy.DefaultActivityPolicy.shouldFollow(
                runtime.freeTime().state(ownerUuid),
                cfg.freeTime.toSettings(),
                dev.friendai.agent.turn.AgentSettings.Initiative.parse(cfg.agent.initiative),
                followMode(),
                executionCoordinator.busyWithOther() || executionCoordinator.ownerWorkQueued(),
                inCombat);
    }
    /**
     * Whether the companion walks to its owner on its own initiative. The owner's choice is stored with their other
     * life preferences, so it survives a relog, a dismiss and a death; the config's default applies until they choose.
     */
    public boolean followMode() {
        var server = level().getServer();
        if (server == null || ownerUuid == null) {
            return serverSettings().tasks().defaultFollow();
        }
        return ServerRuntimeRegistry.getOrCreate(server)
                .companionLife()
                .followModeChoice(ownerUuid)
                .orElse(serverSettings().tasks().defaultFollow());
    }
    /** Switches following; a running default follow stops on the next tick through {@link #mayFollowOwner()}. */
    public void setFollowMode(boolean on) {
        var server = level().getServer();
        if (server == null || ownerUuid == null) {
            return;
        }
        ServerRuntimeRegistry.getOrCreate(server).companionLife().setFollowMode(ownerUuid, on);
    }

    /** The owner's explicit follow target for this companion, when they chose one in the menu. */
    public java.util.Optional<dev.friendai.agent.chat.FollowTargetSetting> explicitFollowTarget() {
        var server = level().getServer();
        if (server == null || ownerUuid == null || companionId == null) return java.util.Optional.empty();
        return ServerRuntimeRegistry.getOrCreate(server).companionLife().followTargetChoice(ownerUuid, companionId);
    }

    /** Stores the owner's per-companion follow choice and refreshes the running idle follow immediately. */
    public void setFollowTarget(dev.friendai.agent.chat.FollowTargetSetting setting) {
        var server = level().getServer();
        if (server == null || ownerUuid == null || companionId == null) return;
        autoRegroupLeader = null;
        ServerRuntimeRegistry.getOrCreate(server).companionLife().setFollowTarget(ownerUuid, companionId, setting);
        executionCoordinator.refreshDefaultFollow();
    }

    /** Marks the assigning leader as this worker's idle regroup target after successful delegated work. */
    public void setAutoRegroupLeader(dev.friendai.foundation.companion.CompanionId leader) {
        if (leader == null
                || leader.equals(companionId)
                || explicitFollowTarget().isPresent()) return;
        autoRegroupLeader = leader;
        executionCoordinator.refreshDefaultFollow();
    }

    /** Clears a transient automatic regroup target; explicit owner choices are never touched. */
    public void clearAutoRegroup() {
        if (autoRegroupLeader == null) return;
        autoRegroupLeader = null;
        executionCoordinator.refreshDefaultFollow();
    }

    public dev.friendai.foundation.companion.CompanionId autoRegroupLeader() {
        return autoRegroupLeader;
    }

    /**
     * The idle follow target this companion should use beyond the legacy owner switch, or empty when the ordinary
     * owner-follow fallback applies. A named target that was retired or became self clears the stale choice; the
     * leader role resolves live and a promoted leader stays put instead of following itself.
     */
    public java.util.Optional<dev.friendai.agent.chat.FollowTargetSetting> defaultFollowTarget() {
        var server = level().getServer();
        if (server == null || ownerUuid == null || companionId == null) return java.util.Optional.empty();
        var runtime = ServerRuntimeRegistry.getOrCreate(server);
        var roster = runtime.companions().roster().roster();
        var explicit = runtime.companionLife().followTargetChoice(ownerUuid, companionId);
        if (explicit.isPresent()) {
            var setting = explicit.get();
            if (setting.mode() == dev.friendai.agent.chat.FollowTargetSetting.Mode.NAMED) {
                if (companionId.equals(setting.companion()) || !roster.live(setting.companion())) {
                    runtime.companionLife().setFollowTarget(ownerUuid, companionId, null);
                    executionCoordinator.refreshDefaultFollow();
                    return java.util.Optional.empty();
                }
            } else if (setting.mode() == dev.friendai.agent.chat.FollowTargetSetting.Mode.LEADER) {
                var leader = roster.primaryId(ownerUuid);
                if (leader.isEmpty() || leader.get().equals(companionId)) {
                    return java.util.Optional.of(dev.friendai.agent.chat.FollowTargetSetting.STAY_SETTING);
                }
            }
            return java.util.Optional.of(setting);
        }
        if (autoRegroupLeader != null) {
            if (companionId.equals(autoRegroupLeader)
                    || !autoRegroupLeader.equals(roster.primaryId(ownerUuid).orElse(null))
                    || FollowTargets.createsCycle(
                            runtime,
                            ownerUuid,
                            companionId,
                            dev.friendai.agent.chat.FollowTargetSetting.named(autoRegroupLeader))) {
                autoRegroupLeader = null;
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(dev.friendai.agent.chat.FollowTargetSetting.named(autoRegroupLeader));
        }
        return java.util.Optional.empty();
    }

    /** Whether the idle follow may start for an explicit or automatic target, keeping free-time and combat rules. */
    public boolean mayFollowChosenTarget() {
        var server = level().getServer();
        if (server == null || ownerUuid == null) return true;
        var runtime = ServerRuntimeRegistry.getOrCreate(server);
        var cfg = runtime.config();
        boolean inCombat =
                getTarget() != null || isSleeping() || combatController.state() != CombatController.State.IDLE;
        return dev.friendai.agent.autonomy.DefaultActivityPolicy.shouldFollow(
                runtime.freeTime().state(ownerUuid),
                cfg.freeTime.toSettings(),
                dev.friendai.agent.turn.AgentSettings.Initiative.parse(cfg.agent.initiative),
                true,
                executionCoordinator.busyWithOther() || executionCoordinator.ownerWorkQueued(),
                inCombat);
    }

    public CombatController combatController() {
        return combatController;
    }

    /** Bounded room state around the owner: door ownership, inside/outside threat scoping and auto entry. */
    public dev.friendai.features.interaction.minecraft.RoomGuard roomGuard() {
        return roomGuard;
    }

    /** Whether the active room hold makes this entity an outside threat combat should ignore. */
    public boolean roomGuardIgnoresThreat(Entity entity) {
        return roomGuard.ignoresThreat(entity);
    }

    /** Route-owned wooden door and fence-gate close-behind state. */
    public dev.friendai.features.interaction.minecraft.DoorCloseController doorCloser() {
        return doorCloser;
    }

    /** Records a closed door or gate the path executor just opened, so it may be closed once passed and clear. */
    public void routeOpenedDoor(BlockPos pos, boolean woodenDoor, boolean fenceGate) {
        doorCloser.routeOpened(pos, woodenDoor, fenceGate);
        roomGuard.noteRouteOpenedDoor(pos);
    }

    /** Marks that the route has passed the door or gate it opened, allowing a close once the doorway clears. */
    public void routePassedDoor(BlockPos pos) {
        doorCloser.routePassed(pos);
    }

    /**
     * Replants one carried sapling matching a felled tree on its stump soil, using the pure chore policy and the
     * ordinary vanilla sapling placement. Returns true once the one post-felling check has run, so the caller does not
     * retry it every tick.
     */
    public boolean tryReplantFelledTree(
            dev.friendai.task.TaskContext c, String woodId, BlockPos base, boolean darkOakOrGiant) {
        BlockPos soil = base.below();
        ServerLevel level = (ServerLevel) level();
        if (!level.hasChunkAt(base)
                || !level.hasChunkAt(soil)
                || !level.getBlockState(base).isAir()) {
            return false;
        }
        double reach = dev.friendai.world.movement.Approach.REACH + 1.0;
        if (getEyePosition().distanceToSqr(Vec3.atCenterOf(base)) > reach * reach) {
            return false;
        }
        String saplingId = dev.friendai.features.interaction.ChoreRules.matchingSapling(woodId)
                .orElse("");
        if (saplingId.isEmpty()) {
            return true;
        }
        String fullSapling = saplingId.contains(":") ? saplingId : "minecraft:" + saplingId;
        dev.friendai.task.inventory.ItemMatcher matcher =
                dev.friendai.task.inventory.ItemMatcher.parse(fullSapling).orElse(null);
        if (matcher == null) {
            return true;
        }
        int carried = dev.friendai.task.inventory.InventoryOps.count(inventory, matcher);
        boolean dirt = level.getBlockState(soil).is(net.minecraft.tags.BlockTags.DIRT)
                || level.getBlockState(soil).is(Blocks.GRASS_BLOCK);
        boolean airAbove = level.getBlockState(base).isAir();
        boolean protectedOrForeign = !hands().canInteract(soil)
                || !hands().canInteract(base)
                || dev.friendai.task.autonomy.PlaceGuard.protects(c, soil)
                || dev.friendai.task.autonomy.PlaceGuard.protects(c, base);
        boolean inBuildSite = dev.friendai.task.autonomy.PlaceGuard.insideAnyPlace(c, soil)
                || dev.friendai.task.autonomy.PlaceGuard.insideAnyPlace(c, base);
        var plan = dev.friendai.features.interaction.ChoreRules.replan(
                        woodId,
                        new dev.friendai.features.interaction.ChoreRules.ReplantFacts(
                                woodId, dirt, airAbove, protectedOrForeign, inBuildSite, carried, darkOakOrGiant))
                .orElse(null);
        if (plan == null || plan.usesFour()) {
            return true;
        }
        var taken = dev.friendai.task.inventory.InventoryOps.remove(inventory, matcher, 1);
        if (taken.isEmpty()) {
            return true;
        }
        hands().place(taken.getFirst(), soil, net.minecraft.core.Direction.UP);
        return true;
    }

    /** Checks one narrow-gap bridge step against the live world and carried material. */
    public Optional<String> verifyLavaBridge(
            PathStep step, boolean beforeMoving, dev.friendai.world.movement.MaterialPicker materials) {
        return lavaBridgeRuntime.verify(step, beforeMoving, materials);
    }

    /** The live eating arbitration shared with the combat controller. */
    public EatingController eatingController() {
        return combatController();
    }

    public FireReflex fireReflex() {
        return fireReflex;
    }

    /** The emergency items the companion spends on itself; ticked before the task runner. */
    /**
     * Goes back for the drops of the last death: nearby on its own, farther only with free time allowed.
     */
    public dev.friendai.features.survival.minecraft.RecoveryReflex recoveryReflex() {
        return recoveryReflex;
    }

    public SelfCareReflex selfCare() {
        return selfCare;
    }

    /** The bounded self-rescue movement reflex; ticked before the task runner. */
    public AreaEffectMirror areaEffectMirror() {
        return areaEffectMirror;
    }

    public RescueReflex rescueReflex() {
        return rescue;
    }

    /** Routine carried-food meals; ticked before the task runner. */
    public AutoMealReflex autoMeal() {
        return autoMeal;
    }

    /** True while a player has the companion inventory window open. */
    public boolean inventoryOpen() {
        return inventoryViewers > 0;
    }

    /** The self-care reflex through the world-layer port, so combat never names the survival feature. */
    public dev.friendai.world.food.BodyUse selfCareGate() {
        return selfCare;
    }

    /** The furnaces this companion loaded; not saved, the results stay in the world instead. */
    public FurnaceJobs furnaceJobs() {
        return furnaceJobs;
    }
    /**
     * The stations this companion placed and still owns: kept out between crafts so the next one reuses them, and
     * fetched back when nothing followed. Not saved; after a reload a station left out simply stays where it is.
     */
    public StationLease stationLease() {
        return stationLease;
    }

    /** The position of a still-leased station made of {@code block}, if its lease has not run out. */
    public Optional<BlockPos> leasedStationFor(net.minecraft.world.level.block.Block block, long now) {
        for (Station station : Station.values()) {
            if (station == Station.INVENTORY || Stations.block(station) != block) continue;
            var held = stationLease.held(station, now);
            if (held.isPresent()) return Optional.of(BlockPos.of(held.getAsLong()));
        }
        return Optional.empty();
    }

    /** Releases the lease for the station standing at {@code pos}; true when one matched. */
    public boolean releaseLeasedStation(BlockPos pos) {
        for (StationLease.Kept kept : stationLease.snapshot()) {
            if (kept.posKey() == pos.asLong()) {
                stationLease.release(kept.station());
                return true;
            }
        }
        return false;
    }
    /** Hunger stages and the self-starting food quest; ticked every 20 server ticks. Not saved. */
    public HungerWatcher hungerWatcher() {
        return hungerWatcher;
    }

    /** Joins the owner's night sleep once per owner sleep when free. */
    public SleepTogetherReflex sleepTogether() {
        return sleepTogether;
    }

    /** True when no owner work is queued or running and the body is free for a small automatic errand. */
    public boolean freeForAutomaticErrand() {
        return idle()
                && !executionCoordinator.hasWork()
                && !executionCoordinator.automaticWorkBlocked()
                && !executionCoordinator.stoppedByOrder()
                && getTarget() == null
                && !isSleeping();
    }
    /** The fake player that performs placements and right-clicks. Not saved. */
    public CompanionHands hands() {
        if (hands == null) {
            var placed = level() instanceof ServerLevel serverLevel
                    ? ServerRuntimeRegistry.getOrCreate(serverLevel.getServer()).placedService()
                    : dev.friendai.features.placements.minecraft.PlacedService.unavailable();
            hands = new CompanionHands(this, placed);
        }
        return hands;
    }
    /** The blueprint {@code preview_structure} showed last, for {@code save_blueprint} without JSON. Not saved. */
    public Optional<Blueprint> lastPreview() {
        return Optional.ofNullable(lastPreview);
    }

    public void setLastPreview(Blueprint blueprint) {
        this.lastPreview = blueprint;
    }

    /**
     * The structure and site {@code preview_structure} showed last, for {@code build_structure use_preview=true}.
     * In memory only: it belongs to the conversation, like the outline.
     */
    public Optional<dev.friendai.features.construction.minecraft.build.PreviewIntent> previewIntent() {
        return Optional.ofNullable(previewIntent);
    }

    public void rememberPreview(dev.friendai.features.construction.minecraft.build.PreviewIntent intent) {
        this.previewIntent = intent;
    }
    /**
     * Test hook: confines pathing to a box, so a GameTest cannot dig or build into a neighbour's structure. Not
     * saved; null means the whole loaded world is fair game.
     */
    public void setPathBounds(@Nullable AABB bounds) {
        this.pathBounds = bounds;
    }
    /** The box pathing is confined to, or null when it is not confined. */
    public @Nullable AABB pathBounds() {
        return pathBounds;
    }
    /**
     * Whether the path executor currently drives the movement. Vanilla navigation then stays idle, so it must not be
     * what decides the companion stopped moving.
     */
    public boolean pathing() {
        return pathingTicks > 0;
    }

    public void noteNavigator(dev.friendai.world.movement.Navigator navigator) {
        this.lastNavigator = navigator;
        this.lastNavigatorTick = level().getGameTime();
    }

    /**
     * The navigator that drove the companion within the last second, or the one that still owns a planned route. A task
     * that mines, builds or fights stops ticking its navigator for many ticks while the route stays valid; a navigator
     * that was stopped clears its executor, so {@code plan() == null} is the reliable "no route any more" signal.
     */
    public dev.friendai.world.movement.Navigator activeNavigator() {
        if (lastNavigator == null) {
            return null;
        }
        if (lastNavigator.plan() != null) {
            return lastNavigator;
        }
        return level().getGameTime() - lastNavigatorTick <= 20 ? lastNavigator : null;
    }

    public void setPathing(boolean pathing) {
        this.pathingTicks = pathing ? 2 : 0;
    }
    /** Shows the owner where a structure will go; replaces any earlier outline. Not saved. */
    public void showOutline(PreviewOutline outline) {
        this.previewOutline = outline;
    }

    @Override
    public void tick() {
        super.tick();
        if (pathingTicks > 0) {
            // The executor refreshes this every tick while it drives the companion; a task that ends or is
            // cancelled does not stop it, so the flag must expire on its own.
            pathingTicks--;
        }
        if (!level().isClientSide() && isAlive()) {
            tickCreativeLanding();
            if (previewOutline != null && !previewOutline.tick((ServerLevel) level())) {
                previewOutline = null;
            }
            if (!creativeMode()) {
                tickHunger((ServerLevel) level());
            }
            if (++moodTicks % 10 == 0) {
                updateMood();
            }
            if (++orbScanTicks % ORB_SCAN_INTERVAL == 0) {
                collectExperienceOrbs();
            }
            // The cooldown advances before the tasks tick, so an interval of one still places on the very next tick.
            placement.tick();
            CompanionExecution.tick(this);
            if (!anyRunnerOwnsDropCollection()) {
                CompanionPickup.collectTouched(this);
            }
            passageYield.tick();
            sleepTogether.tick();
            tickAutomaticBedRest((ServerLevel) level());
            body.tick();
            swim.tick();
            tickSpeechLook();
            tickTeammateLook();
            facing.tick();
            if (isSprinting() && !pathing() && (getNavigation().isDone() || !canSprint())) {
                setSprinting(false);
            }
            if (++ownerPickupTicks % OWNER_PICKUP_INTERVAL == 0) {
                collectOwnerThrows();
            }
            if (++furnaceWatchTicks % 20 == 0) {
                furnaceJobs.tick(this, executionCoordinator()::notice);
            }
            if (++hungerWatchTicks % 20 == 0) {
                hungerWatcher.tick();
            }
            if (++equipmentWatchTicks % 20 == 0) {
                tickAutoArmor();
            }
            if (++stationWatchTicks % STATION_WATCH_INTERVAL == 0) {
                fetchBackLeftStations();
            }
            if (++petWatchTicks % 20 == 0 && ownerUuid != null) {
                ServerRuntimeRegistry.getOrCreate(level().getServer())
                        .petBonds()
                        .tick(this);
            }
        }
    }

    /**
     * Wears a strictly better carried armor piece within a second of it arriving, so crafted or received gear is used
     * without waiting for combat or a separate equip order. An elytra being worn or an underwater head piece stays put.
     */
    private void tickAutoArmor() {
        if (isUnderWater() || getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)) {
            return;
        }
        int hash = Equipment.armorHash(this);
        if (hash == lastArmorHash) {
            return;
        }
        Equipment.equipBestArmor(this);
        lastArmorHash = Equipment.armorHash(this);
    }

    private void tickAutomaticBedRest(ServerLevel level) {
        if (!SleepTask.isNight(level)
                || !idle()
                || executionCoordinator.hasWork()
                || executionCoordinator.automaticWorkBlocked()
                // The owner ended the work: bed rest is automatic work and waits for their next order.
                || executionCoordinator.stoppedByOrder()
                || getTarget() != null
                || isSleeping()) {
            automaticBedSearchTicks = 0;
            return;
        }
        if (++automaticBedSearchTicks < 100) {
            return;
        }
        automaticBedSearchTicks = 0;
        List<BlockPos> beds = SleepTask.findNearbyBeds(level, blockPosition());
        if (!beds.isEmpty()) {
            executionCoordinator.start(
                    SleepTask.automatic(beds), "auto_sleep", null, false, ExecutionCoordinator.ORIGIN_AUTONOMY);
        }
    }
    /**
     * Takes back a station the companion left out when no craft followed: the lease ran out, the block is still
     * there and close, and nothing else is going on. A station that is gone, out of walking distance or replaced by
     * something else is simply forgotten.
     */
    private void fetchBackLeftStations() {
        if (executionCoordinator.automaticWorkBlocked()
                // Collecting a left station is automatic work, so it waits for the order that follows a stop.
                || executionCoordinator.stoppedByOrder()
                || !idle()) {
            return;
        }
        long now = level().getGameTime();
        for (Optional<StationLease.Due> due = stationLease.due(now); due.isPresent(); due = stationLease.due(now)) {
            StationLease.Due entry = due.get();
            Station station = entry.station();
            BlockPos pos = BlockPos.of(entry.posKey());
            stationLease.release(station);
            Block block = Stations.block(station);
            if (block == null || !level().getBlockState(pos).is(block)) {
                continue;
            }
            if (distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                    > STATION_RECOVERY_RADIUS * STATION_RECOVERY_RADIUS) {
                continue;
            }
            executionCoordinator.start(
                    new CollectStationTask(station, pos),
                    "collect_station",
                    null,
                    false,
                    ExecutionCoordinator.ORIGIN_AUTONOMY);
            return;
        }
    }
    /**
     * A reply just went to {@code addressee}. While the companion is idle and not fighting, it turns toward the
     * nearby listener it answers — a player or another companion — instead of staring ahead. Work keeps the gaze:
     * a task, a held look, a fight, sleep or a ride clears the turn.
     */
    public void noteSpokenTo(UUID addressee, int textLength) {
        if (level().isClientSide() || !isAlive()) {
            return;
        }
        ServerLevel level = (ServerLevel) level();
        Entity target = nearbyAddressee(level, addressee);
        if (target == null) {
            speechLookTarget = null;
            speechLookTicks = 0;
            return;
        }
        speechLookTarget = target.getUUID();
        int hold = SPEECH_LOOK_MIN_TICKS + Math.max(0, textLength);
        speechLookTicks = Math.max(speechLookTicks, Math.min(SPEECH_LOOK_MAX_TICKS, hold));
    }

    /** True while a reply is keeping the idle companion's gaze on its listener. */
    public boolean speechLooking() {
        return speechLookTicks > 0 && speechLookTarget != null;
    }

    /**
     * Turns the body toward the listener for as long as the reply lasts. A walking companion waits for the next
     * tick so its follow route keeps the heading; real work, a held look or a fight cancels the turn.
     */
    private void tickSpeechLook() {
        if (speechLookTicks <= 0) {
            return;
        }
        speechLookTicks--;
        ServerLevel level = (ServerLevel) level();
        if (!idle()
                || body().looking()
                || isSleeping()
                || isPassenger()
                || combatController.state() != CombatController.State.IDLE) {
            speechLookTarget = null;
            return;
        }
        Entity target = speechLookTarget == null ? null : findLoaded(level, speechLookTarget);
        if (target == null || !isNearbyListener(level, target)) {
            speechLookTarget = null;
            speechLookTicks = 0;
            return;
        }
        // A walking companion keeps the travel heading; it turns as soon as it stops beside the listener.
        if (Math.abs(getX() - xo) + Math.abs(getZ() - zo) >= 0.01) {
            return;
        }
        facing().aimYaw(Facing.yawToward(target.getX() - getX(), target.getZ() - getZ()), 2);
    }

    /** The player or companion a reply was meant for, when they stand close enough to be faced. */
    private Entity nearbyAddressee(ServerLevel level, UUID addressee) {
        if (addressee == null) {
            return null;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(addressee);
        if (player != null && player.level() == level && isNearbyListener(level, player)) {
            return player;
        }
        Entity entity = level.getEntity(addressee);
        return entity != null && isNearbyListener(level, entity) ? entity : null;
    }

    private Entity findLoaded(ServerLevel level, UUID id) {
        Entity entity = level.getEntity(id);
        if (entity != null) {
            return entity;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(id);
        return player != null && player.level() == level ? player : null;
    }

    /**
     * A nearby teammate just spoke to this companion. A safe, idle listener briefly turns toward the speaker as a
     * restrained acknowledgement; a working, fighting, sleeping, held or threatened body keeps its important action,
     * and an unrelated bystander is never told about the line.
     */
    public void noteHeardTeammate(CompanionEntity speaker) {
        if (level().isClientSide() || !isAlive() || speaker == null || speaker == this || speaker.level() != level()) {
            return;
        }
        if (!canAcknowledgeTeammate()) {
            return;
        }
        if (speaker.distanceToSqr(this) > SPEECH_LOOK_RADIUS * SPEECH_LOOK_RADIUS) {
            return;
        }
        teammateLookTarget = speaker.getUUID();
        teammateLookTicks = TEAMMATE_ACK_TICKS;
    }

    /** True while a short listener acknowledgement is aimed at a teammate. */
    public boolean teammateLooking() {
        return teammateLookTicks > 0 && teammateLookTarget != null;
    }

    private boolean canAcknowledgeTeammate() {
        return idle()
                && !body().looking()
                && !isSleeping()
                && !isPassenger()
                && getTarget() == null
                && combatController.state() == CombatController.State.IDLE;
    }

    /** Turns an idle listener toward the teammate that addressed it, without overriding a reply gaze or a task. */
    private void tickTeammateLook() {
        if (teammateLookTicks <= 0) {
            return;
        }
        teammateLookTicks--;
        ServerLevel level = (ServerLevel) level();
        if (!canAcknowledgeTeammate()) {
            teammateLookTarget = null;
            teammateLookTicks = 0;
            return;
        }
        if (speechLookTicks > 0) {
            return;
        }
        Entity target = teammateLookTarget == null ? null : findLoaded(level, teammateLookTarget);
        if (target == null || !isNearbyListener(level, target)) {
            teammateLookTarget = null;
            teammateLookTicks = 0;
            return;
        }
        if (Math.abs(getX() - xo) + Math.abs(getZ() - zo) >= 0.01) {
            return;
        }
        facing().aimYaw(Facing.yawToward(target.getX() - getX(), target.getZ() - getZ()), 2);
    }

    private boolean isNearbyListener(ServerLevel level, Entity entity) {
        return entity != this
                && entity.isAlive()
                && entity.level() == level
                && distanceToSqr(entity) <= SPEECH_LOOK_RADIUS * SPEECH_LOOK_RADIUS;
    }

    /**
     * True when the default activity is all the runner is doing, so a quick errand may replace it and the companion
     * may glance at its owner. A real task owns the look, so the companion keeps its eyes on the job instead.
     */
    public boolean idle() {
        return executionCoordinator.idleCurrent();
    }

    /** Registers a runner so automatic contact pickup sees a task owned drop sweep in every attached runner. */
    public void registerRunner(ExecutionCoordinator runner) {
        if (runner != null && !runners.contains(runner)) {
            runners.add(runner);
        }
    }

    /** True while any attached runner's active task owns ground-drop collection. */
    public boolean anyRunnerOwnsDropCollection() {
        for (ExecutionCoordinator runner : runners) {
            if (runner.ownsDropCollectionCurrent()) return true;
        }
        return false;
    }
    /** The companion's food, saturation and exhaustion; ticked every server tick by {@link #tick()}. */
    public HungerModel hunger() {
        return hunger;
    }
    /** Vanilla player hunger: movement, effects, then the model; heal and starve come back from it. */
    private void tickHunger(ServerLevel level) {
        if (creativeMode()) {
            entityData.set(DATA_FOOD, hunger.food());
            return;
        }
        double dx = getX() - xo;
        double dy = getY() - yo;
        double dz = getZ() - zo;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (isInWater()) {
            // Vanilla: a swimming or head-under companion pays per metre travelled in all three axes, one paddling on
            // the surface per horizontal metre.
            double distance = isEyeInFluid(FluidTags.WATER) ? Math.sqrt(dx * dx + dy * dy + dz * dz) : horizontal;
            hunger.addExhaustion(EXHAUSTION_SWIM_PER_METER * (float) distance);
        } else if (isSprinting() && onGround() && !isPassenger()) {
            // Vanilla charges sprinting on land ten times the swimming rate; walking and crouching are free.
            hunger.addExhaustion(EXHAUSTION_SPRINT_PER_METER * (float) horizontal);
        }
        HungerModel.TickResult result = hunger.tick(
                survivalDifficulty(level.getDifficulty()),
                level.getGameRules().get(GameRules.NATURAL_HEALTH_REGENERATION),
                getHealth(),
                getMaxHealth());
        if (result.heal() > 0.0f) {
            heal(result.heal());
        }
        if (result.damage() > 0.0f) {
            hurtServer(level, damageSources().starve(), result.damage());
        }
        MobEffectInstance saturation = getEffect(MobEffects.SATURATION);
        if (saturation != null) {
            hunger.eat(saturation.getAmplifier() + 1, 1.0f);
        }
        MobEffectInstance hungerEffect = getEffect(MobEffects.HUNGER);
        if (hungerEffect != null) {
            hunger.addExhaustion(0.005f * (hungerEffect.getAmplifier() + 1));
        }
        entityData.set(DATA_FOOD, hunger.food());
    }

    private static Difficulty survivalDifficulty(net.minecraft.world.Difficulty difficulty) {
        return switch (difficulty) {
            case PEACEFUL -> Difficulty.PEACEFUL;
            case EASY -> Difficulty.EASY;
            case NORMAL -> Difficulty.NORMAL;
            case HARD -> Difficulty.HARD;
        };
    }

    /** Starts Survival elytra gliding when airborne with a durable glider; the vanilla flag then drives movement. */
    public void startGliding() {
        setSharedFlag(7, true);
    }

    @Override
    public void jumpFromGround() {
        boolean sprinting = isSprinting();
        super.jumpFromGround();
        if (!level().isClientSide() && !creativeMode()) {
            hunger.addExhaustion(sprinting ? EXHAUSTION_JUMP_SPRINTING : EXHAUSTION_JUMP);
        }
    }

    @Override
    public boolean isInvulnerableTo(ServerLevel level, DamageSource source) {
        return creativeMode() && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                || super.isInvulnerableTo(level, source);
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        boolean hurt = super.hurtServer(level, source, amount);
        if (hurt && !creativeMode()) {
            hunger.addExhaustion(EXHAUSTION_DAMAGE);
            if (source.getEntity() instanceof Player player
                    && !player.isSpectator()
                    && player.getUUID().equals(ownerUuid)) {
                // The owner hit it: a displeased face, but never over a fight it is already in.
                noteOwnerHit();
            }
        }
        return hurt;
    }

    @Override
    public void setItemSlot(EquipmentSlot slot, ItemStack stack) {
        super.setItemSlot(slot, stack);
        if (!stack.isEmpty()) {
            setGuaranteedDrop(slot);
        }
    }

    /** What this body handed over recently, for a {@code delivered} criterion that has no owner inventory to read. */
    public dev.friendai.features.inventory.DeliveredLedger delivered() {
        return delivered;
    }

    /**
     * Records one hand-over. The newest window stays regardless; an older entry survives while a live goal criterion
     * still names it, so an order that is still being worked can prove a delivery a later backlog pushed out of the
     * recent window. The ledger is saved with the body and pruned when a reference ends.
     */
    public void recordDelivery(dev.friendai.features.inventory.DeliveredLedger.Entry entry) {
        delivered = delivered.record(entry, this::deliveryReferenced);
    }

    /** Replaces the ledger with one read from a body save; the caller has already bounded it. */
    public void restoreDeliveries(dev.friendai.features.inventory.DeliveredLedger saved) {
        delivered = saved == null ? dev.friendai.features.inventory.DeliveredLedger.EMPTY : saved;
    }

    /** Records the exact quantity the owner took from one concrete drop created by this body. */
    public void recordOwnerPickup(UUID dropId, String itemId, int picked) {
        if (dropId == null || itemId == null || itemId.isBlank() || picked <= 0) return;
        var entry = delivered.entries().stream()
                .filter(row -> row.drop().equals(dropId) && row.itemId().equals(itemId))
                .findFirst()
                .orElse(null);
        if (entry != null) {
            int cap = entry.count();
            ownerPickedDrops.merge(dropId, Math.min(cap, picked), (old, add) -> Math.min(cap, old + add));
            trimPickupReceipts();
        } else {
            ownerForeignPickupTicks.put(itemId, level().getGameTime());
            trimPickupReceipts();
        }
    }

    private void trimPickupReceipts() {
        while (ownerPickedDrops.size() > MAX_OWNER_PICKUP_RECEIPTS) {
            var oldest = ownerPickedDrops.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        while (ownerForeignPickupTicks.size() > MAX_OWNER_PICKUP_RECEIPTS) {
            var oldest = ownerForeignPickupTicks.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** Verified owner pickups of matching drops for a criterion after its start tick. */
    public int confirmedOwnerPickups(String itemId, long afterTick, long nowTick) {
        int total = 0;
        for (var entry : delivered.entries()) {
            if (!entry.itemId().equals(itemId) || entry.tick() < afterTick || entry.tick() > nowTick) continue;
            total += Math.min(entry.count(), ownerPickedDrops.getOrDefault(entry.drop(), 0));
        }
        return total;
    }

    /** Whether any real owner pickup in this window makes the legacy inventory baseline unreliable for the item. */
    public boolean hasOwnerPickupEvent(String itemId, long afterTick, long nowTick) {
        Long foreign = ownerForeignPickupTicks.get(itemId);
        if (foreign != null && foreign >= afterTick && foreign <= nowTick) return true;
        for (var entry : delivered.entries()) {
            if (!entry.itemId().equals(itemId) || entry.tick() < afterTick || entry.tick() > nowTick) continue;
            if (ownerPickedDrops.containsKey(entry.drop())) return true;
        }
        return false;
    }

    /**
     * Drops saved evidence whose last live reference has ended. Called when the body is written, so a goal that
     * settled does not keep its hand-overs in the save forever.
     */
    public void pruneDeliveryEvidence() {
        if (delivered.isEmpty()) return;
        delivered = delivered.prune(this::deliveryReferenced);
    }

    /**
     * Whether a live goal criterion still asks about this hand-over: the owner's board names the item and the tick
     * is at or after that criterion's {@code after}. When the board cannot be read nothing is pruned: evidence is
     * kept rather than destroyed on a guess, and a later pass with the board in reach prunes it for real.
     */
    private boolean deliveryReferenced(dev.friendai.features.inventory.DeliveredLedger.Entry entry) {
        if (!(level() instanceof ServerLevel serverLevel) || ownerUuid == null) return true;
        var runtime = ServerRuntimeRegistry.find(serverLevel.getServer()).orElse(null);
        if (runtime == null) return true;
        var board = runtime.goals().board(ownerUuid);
        if (board == null) return true;
        for (var goal : board.all()) {
            for (var criterion : goal.criteria()) {
                var guard = criterion.check().orElse(null);
                if (guard instanceof dev.friendai.execution.queue.Guard.HandedOver handover) {
                    if (matchesDelivery(entry, handover.item(), handover.afterTick())) return true;
                } else if (guard instanceof dev.friendai.execution.queue.Guard.PickedUp pickup) {
                    if (matchesDelivery(entry, pickup.item(), pickup.afterTick())) return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesDelivery(
            dev.friendai.features.inventory.DeliveredLedger.Entry entry, String item, long afterTick) {
        return entry.itemId().equals(item) && entry.tick() >= Math.max(0L, afterTick);
    }

    /** The material the remaining queued work still needs; every block-spending path asks before it takes one. */
    public dev.friendai.foundation.spatial.MaterialReserve materialReserve() {
        return materialReserve;
    }

    /** Replaces the reserve; the runner composes it, nothing else writes it. */
    public void setMaterialReserve(dev.friendai.foundation.spatial.MaterialReserve reserve) {
        materialReserve = reserve == null ? dev.friendai.foundation.spatial.MaterialReserve.EMPTY : reserve;
    }
    /** The armor, hands and combat settings, as one LLM-facing line. */
    public String equipmentText() {
        StringBuilder text = new StringBuilder("Wearing: ");
        boolean anyArmor = false;
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack stack = getItemBySlot(slot);
            if (!stack.isEmpty()) {
                if (anyArmor) {
                    text.append(", ");
                }
                text.append(EquipmentText.itemLabel(stack));
                anyArmor = true;
            }
        }
        if (!anyArmor) {
            text.append("nothing");
        }
        text.append("; holding: ");
        ItemStack mainHand = getMainHandItem();
        text.append(mainHand.isEmpty() ? "nothing" : EquipmentText.itemLabel(mainHand));
        ItemStack offHand = getItemBySlot(EquipmentSlot.OFFHAND);
        if (!offHand.isEmpty()) {
            text.append(" (offhand: ").append(EquipmentText.itemLabel(offHand)).append(')');
        }
        text.append("; combat: ")
                .append(combatSettings.protection().label())
                .append('/')
                .append(combatSettings.style().label());
        if (paceMode != PaceMode.AUTO) {
            text.append("; pace: ").append(paceMode.label());
        }
        return EquipmentText.capLine(text.toString());
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.FOLLOW_RANGE, 48.0)
                .add(Attributes.ATTACK_DAMAGE, 1.0)
                .add(Attributes.ATTACK_SPEED, 4.0);
    }

    @Override
    protected void registerGoals() {
        // Water is swum by CompanionSwim; only lava keeps the mob's float, which is what gets a fallen companion out
        // of a hazard the pathfinder never enters on purpose.
        this.goalSelector.addGoal(0, new FloatGoal(this, FluidTags.LAVA));
        // Not the vanilla player-look goal: it runs before the tasks do and would keep turning the companion away
        // from whatever it is working on toward a player standing nearby.
        this.goalSelector.addGoal(8, new LookAtOwnerGoal(this));
    }

    /** Hostile mobs treat the companion like a creative player while its creative preference is active. */
    @Override
    public boolean canBeSeenAsEnemy() {
        return !creativeMode() && super.canBeSeenAsEnemy();
    }

    public UUID ownerUuid() {
        return ownerUuid;
    }

    /**
     * The permanent logical identity of this companion, which survives respawn, dimension change and replacement.
     *
     * <p>It is read from the body's own save when present. A body written before the roster existed has no such
     * field; its identity is derived deterministically from the owner, so every legacy body, anchor, carry and
     * profile resolves the same companion no matter which one loads first. A body with no owner has no identity.
     */
    public Optional<dev.friendai.foundation.companion.CompanionId> companionId() {
        if (companionId != null) {
            return Optional.of(companionId);
        }
        return ownerUuid == null
                ? Optional.empty()
                : Optional.of(dev.friendai.foundation.companion.CompanionId.legacy(ownerUuid));
    }

    /** Assigns the logical identity a registry admitted for this body; a body may only be admitted once. */
    public void bindCompanionId(dev.friendai.foundation.companion.CompanionId id) {
        this.companionId = id;
        entityData.set(DATA_COMPANION_ID, id == null ? "" : id.value().toString());
    }

    /** The companion's synced logical identity; empty on both sides when no identity has been bound. */
    public dev.friendai.foundation.companion.CompanionId syncedCompanionId() {
        String raw = entityData.get(DATA_COMPANION_ID);
        if (raw == null || raw.isBlank()) return null;
        try {
            return new dev.friendai.foundation.companion.CompanionId(java.util.UUID.fromString(raw));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /** The identity this body carried in its own save, before a registry decided whether to admit it. */
    public Optional<dev.friendai.foundation.companion.CompanionId> savedCompanionId() {
        return Optional.ofNullable(companionId);
    }

    /** The owner's UUID as the client sees it; empty when the body has no owner. */
    public String syncedOwner() {
        return entityData.get(DATA_OWNER);
    }

    /** Persistent owner combat preferences. Never null; malformed save data loads as documented defaults. */
    public CombatSettings combatSettings() {
        return combatSettings;
    }

    public void setCombatSettings(CombatSettings settings) {
        this.combatSettings = settings == null ? CombatSettings.defaults() : settings;
    }

    public PaceMode paceMode() {
        return paceMode;
    }

    public void setPaceMode(PaceMode mode) {
        this.paceMode = mode == null ? PaceMode.AUTO : mode;
    }

    /** Crouching, sitting, held gaze and idle preferences; transient, not saved. */
    @Override
    public net.minecraft.world.entity.EntityDimensions getDefaultDimensions(net.minecraft.world.entity.Pose pose) {
        if (pose == net.minecraft.world.entity.Pose.SWIMMING) {
            return net.minecraft.world.entity.EntityDimensions.scalable(0.6F, 0.6F);
        }
        return super.getDefaultDimensions(pose);
    }

    public CompanionBody body() {
        return body;
    }

    /** The one writer of the body's yaw, head yaw and pitch; every action feeds it. */
    public CompanionFacing facing() {
        return facing;
    }

    /** Decides between walking and running; the movement code calls it before it starts a path. */
    public Pace pace() {
        return pace;
    }

    /** Running is possible on dry land, not riding, and with enough food. */
    @Override
    public boolean canSprint() {
        return !isInWater() && !getInBlockState().is(Blocks.BUBBLE_COLUMN) && !isPassenger() && sprintFoodOk();
    }

    /** Vanilla's sprint gate: more than six food points, or creative mode, which never pays for running. */
    protected boolean sprintFoodOk() {
        return creativeMode() || hunger.hasEnoughFood();
    }

    public void setOwner(UUID owner) {
        if (!java.util.Objects.equals(this.ownerUuid, owner)) {
            entityData.set(DATA_OWNER, owner == null ? "" : owner.toString());
            this.ownerUuid = owner;
            creativeModeRevision++;
        }
        syncCreativeModePreference();
        syncOutlinePreference();
    }

    /** The persisted owner preference mirrored into entity data for clients and server-side capabilities. */
    public boolean creativeMode() {
        return entityData.get(DATA_CREATIVE_MODE);
    }

    /** Runtime generation used to revoke queued work after a mode change or entity rebinding. */
    public long creativeModeRevision() {
        return creativeModeRevision;
    }

    /** How fast the companion places blocks, and what its client sees while it does; ticked by the entity. */
    public CompanionPlacement placement() {
        return placement;
    }

    /** The block shown in the hand, as the client last received it (the server's own copy while placing). */
    public ItemStack syncedPlaceItem() {
        return entityData.get(DATA_PLACE_ITEM);
    }

    /** Written only by {@link CompanionPlacement}; a display copy, never a stack that exists elsewhere. */
    void setSyncedPlaceItem(ItemStack stack) {
        entityData.set(DATA_PLACE_ITEM, stack);
    }

    /** Applies runtime mode only; the transition service owns the canonical saved preference. */
    public void setCreativeMode(boolean enabled) {
        if (creativeMode() != enabled) {
            entityData.set(DATA_CREATIVE_MODE, enabled);
            creativeModeRevision++;
            if (enabled) {
                creativeLanding = false;
                creativeLandingTicks = 0;
                setNoGravity(false);
            } else {
                beginCreativeLanding();
            }
        }
    }

    /** Starts collision-resolved flight movement for one authorized task. */
    public void beginCreativeFlight() {
        if (!creativeMode() || level().isClientSide()) return;
        creativeFlightActive = true;
        creativeLanding = false;
        creativeLandingTicks = 0;
        setNoGravity(true);
        getNavigation().stop();
        // The flight moves by setPos; a stale move-control target would keep rewriting yRot every tick.
        getMoveControl().setWait();
    }

    /** Stops task-owned flight; disabling creative starts a separate bounded landing transition. */
    public void endCreativeFlight() {
        endCreativeFlight(false);
    }

    /** Ends a successful flight at its destination while retaining the creative hover state. */
    public void endCreativeFlight(boolean keepHovering) {
        creativeFlightActive = false;
        setNoGravity(creativeLanding || keepHovering && creativeMode());
        setDeltaMovement(Vec3.ZERO);
        fallDistance = 0;
    }

    public boolean creativeLanding() {
        return creativeLanding;
    }

    private void beginCreativeLanding() {
        creativeFlightActive = false;
        creativeLandingTicks = 0;
        setDeltaMovement(Vec3.ZERO);
        fallDistance = 0;
        if (level().isClientSide() || onGround()) {
            creativeLanding = false;
            setNoGravity(false);
            return;
        }
        creativeLanding = true;
        setNoGravity(true);
        getNavigation().stop();
    }

    private void updateMood() {
        boolean fire = isOnFire() || isInLava();
        boolean danger = getHealth() < getMaxHealth() * 0.5F || fire || isEyeInFluid(FluidTags.WATER);
        boolean combat = getTarget() != null;
        boolean work = executionCoordinator().current().isPresent()
                && !executionCoordinator().currentIsDefaultActivity();
        syncMood(moodModel.update(danger, combat, work, false, false, tickCount));
        sampleFaceInputs(danger, fire, combat, work, tickCount);
    }

    /**
     * Measurement for 38.1: how often the face inputs actually move. The tuple is taken from the values
     * {@link #updateMood()} already holds and compared with the last logged one, at most once every ten
     * seconds, so the trace is bounded to one line per change per window and allocates nothing otherwise.
     */
    private void sampleFaceInputs(boolean danger, boolean fire, boolean combat, boolean work, int tick) {
        if (ownerUuid == null || tick - faceInputsSampledTick < FACE_INPUT_SAMPLE_INTERVAL) {
            return;
        }
        faceInputsSampledTick = tick;
        if (danger == faceInputsDanger
                && fire == faceInputsFire
                && combat == faceInputsCombat
                && work == faceInputsWork) {
            return;
        }
        faceInputsDanger = danger;
        faceInputsFire = fire;
        faceInputsCombat = combat;
        faceInputsWork = work;
        if (!(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        var moods = dev.friendai.features.social.Mood.values();
        int ordinal = entityData.get(DATA_MOOD);
        String mood = ordinal >= 0 && ordinal < moods.length ? moods[ordinal].name() : "?";
        String line = "face inputs: danger=" + danger + ", fire=" + fire + ", combat=" + combat + ", work=" + work
                + ", mood=" + mood;
        ServerRuntimeRegistry.find(serverLevel.getServer())
                .ifPresent(runtime -> runtime.sessions()
                        .debug()
                        .logOf(ownerUuid)
                        .add(dev.friendai.foundation.diagnostics.LogKind.MANUAL, line));
    }

    /** Whether free time may let the companion work on its own; a plain flag, so features never name server types. */
    public boolean autonomyEnabled() {
        return serverSettings().freeTime().enabled();
    }

    /** The tier the bond has reached; loaded lazily so a body without an owner costs nothing. */
    public dev.friendai.features.social.BondLedger.Tier bondTier() {
        applyBondDay();
        return bondLedger.tier();
    }

    /** At most three remembered reasons, newest first, for the prompt and the status command. */
    public java.util.List<String> bondReasons() {
        applyBondDay();
        return bondLedger.reasons();
    }

    /**
     * A task finished or failed: a short pleased or displeased pulse, exactly as the affect model describes.
     * Danger and combat still win; a cancellation never reaches here because it is not an outcome.
     */
    public void noteTaskOutcome(boolean success) {
        syncMood(moodModel.pulse(
                success ? dev.friendai.features.social.Mood.PLEASED : dev.friendai.features.social.Mood.DISPLEASED,
                tickCount));
    }

    /**
     * The owner hit their companion: the face turns displeased and the bond loses a little, within the daily cap.
     * Hits while the body is fighting a mob, or again inside the cooldown, are not deeds and leave the bond alone.
     */
    public void noteOwnerHit() {
        long sinceLastHit = (long) tickCount - lastCountedOwnerHitTick;
        if (!dev.friendai.features.social.BondRules.ownerHitCounts(true, getTarget() != null, sinceLastHit)) {
            return;
        }
        lastCountedOwnerHitTick = tickCount;
        ensureBond();
        if (bondLedger.hurtByOwner(gameDay())) {
            saveBond();
        }
        syncMood(moodModel.pulse(dev.friendai.features.social.Mood.DISPLEASED, tickCount));
    }

    /**
     * The owner handed something over: one gift point when the stack grows past what that kind ever reached, so
     * putting the same item down and picking it up again does not pay twice.
     */
    public void noteGift(String kind, int balance) {
        ensureBond();
        if (bondLedger.gift(kind, balance, gameDay())) {
            saveBond();
            syncMood(moodModel.pulse(dev.friendai.features.social.Mood.PLEASED, tickCount));
        }
    }

    /** A kill that saved the owner: the mob that had just hurt them is dead. */
    public void noteRescue() {
        ensureBond();
        if (bondLedger.rescue(gameDay())) {
            saveBond();
            syncMood(moodModel.pulse(dev.friendai.features.social.Mood.PLEASED, tickCount));
        }
    }

    /** Work the owner asked for finished: one shared-work point, never for a free-time shift. */
    public void noteSharedWork() {
        ensureBond();
        if (bondLedger.sharedWork(gameDay())) {
            saveBond();
            syncMood(moodModel.pulse(dev.friendai.features.social.Mood.PLEASED, tickCount));
        }
    }

    /** How the companion's manner has drifted; read from the book once, neutral until something moves it. */
    public dev.friendai.foundation.social.Traits traits() {
        ensureTraits();
        return traits;
    }

    /** One step of drift, called once per applied memory compaction; never more than one per talk. */
    public void driftTrait() {
        ensureTraits();
        var next = traits.nextAllowed(rejectedManners()).map(traits::step);
        if (next.isPresent() && !next.get().equals(traits)) {
            traits = next.get();
            saveTraits();
        }
    }

    /**
     * The owner said they dislike this manner: drop it now, remember the dislike as a preference and never drift
     * back into it on its own. A null kind means the whole manner, back to neutral.
     */
    public void rejectManner(dev.friendai.foundation.social.Traits.Kind kind) {
        ensureTraits();
        var next = kind == null ? traits.dropAll() : traits.drop(kind);
        if (!next.equals(traits)) {
            traits = next;
            saveTraits();
        }
        if (kind != null) {
            rememberRejection(kind);
        }
    }

    private java.util.Set<dev.friendai.foundation.social.Traits.Kind> rejectedManners() {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return java.util.Set.of();
        }
        var found = java.util.EnumSet.noneOf(dev.friendai.foundation.social.Traits.Kind.class);
        ServerRuntimeRegistry.find(serverLevel.getServer()).ifPresent(runtime -> {
            var subject = dev.friendai.features.memory.Subject.player(ownerUuid);
            for (var fact : runtime.memory().book(ownerUuid).allFacts()) {
                if (!fact.subject().equals(subject)
                        || fact.category() != dev.friendai.features.memory.Category.PREFERENCE) {
                    continue;
                }
                for (var trait : dev.friendai.foundation.social.Traits.Kind.values()) {
                    if (fact.text().equals(rejectionText(trait))) {
                        found.add(trait);
                    }
                }
            }
        });
        return found;
    }

    private static String rejectionText(dev.friendai.foundation.social.Traits.Kind kind) {
        return "dislikes a " + kind.name().toLowerCase(java.util.Locale.ROOT) + " manner";
    }

    private void rememberRejection(dev.friendai.foundation.social.Traits.Kind kind) {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        ServerRuntimeRegistry.find(serverLevel.getServer()).ifPresent(runtime -> {
            var book = runtime.memory().book(ownerUuid);
            try {
                book.addFact(
                        dev.friendai.features.memory.Subject.player(ownerUuid),
                        dev.friendai.features.memory.Category.PREFERENCE,
                        rejectionText(kind),
                        ownerUuid,
                        book.player(ownerUuid).map(p -> p.lastName()).orElse("owner"),
                        System.currentTimeMillis(),
                        runtime.config().memory.limits());
            } catch (RuntimeException ignored) {
                // A full or refusing memory book must not undo the dropped manner.
            }
        });
    }

    /** A trait that annoyed the owner drops at once, back to neutral. */
    public void dropTrait(dev.friendai.foundation.social.Traits.Kind kind) {
        ensureTraits();
        var next = traits.drop(kind);
        if (!next.equals(traits)) {
            traits = next;
            saveTraits();
        }
    }

    private void ensureTraits() {
        if (traitsLoaded || ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        traitsLoaded = true;
        CompanionId id = companionId().orElseGet(() -> CompanionId.legacy(ownerUuid));
        ServerRuntimeRegistry.find(serverLevel.getServer()).ifPresent(runtime -> {
            var book = runtime.memory().book(ownerUuid);
            traits = book.companionTraits(id)
                    .orElseGet(() -> dev.friendai.foundation.social.Traits.initialFor(id, creationOrder(id)));
        });
    }

    private long creationOrder(CompanionId id) {
        var server = level() == null ? null : level().getServer();
        if (server == null || id == null) {
            return -1L;
        }
        try {
            return CompanionManager.get(server)
                    .roster()
                    .roster()
                    .entry(id)
                    .map(entry -> entry.creationOrder())
                    .orElse(-1L);
        } catch (RuntimeException ignored) {
            return -1L;
        }
    }

    /** Adopts a manner updated by the background conversation pass with the next prompt reading it at once. */
    public void adoptTraits(dev.friendai.foundation.social.Traits next) {
        if (next == null) return;
        ensureTraits();
        traits = next;
        saveTraits();
    }

    private void saveTraits() {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        CompanionId id = companionId().orElseGet(() -> CompanionId.legacy(ownerUuid));
        ServerRuntimeRegistry.find(serverLevel.getServer())
                .ifPresent(runtime -> runtime.memory().book(ownerUuid).setCompanionTraits(id, traits));
    }

    private int gameDay() {
        return (int) (level().getGameTime() / 24_000L);
    }

    private void ensureBond() {
        if (bondLoaded || ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        bondLoaded = true;
        ServerRuntimeRegistry.find(serverLevel.getServer())
                .ifPresent(runtime -> bondLedger.restore(
                        runtime.memory().book(ownerUuid).bond(ownerUuid).orElse(null)));
    }

    /** Applies the elapsed-day decay before a bond read and saves it when the score or daily counter moved. */
    private void applyBondDay() {
        ensureBond();
        if (ownerUuid == null || !(level() instanceof ServerLevel)) {
            return;
        }
        var before = bondLedger.snapshot();
        dev.friendai.features.social.BondRules.forDay(bondLedger, gameDay());
        var after = bondLedger.snapshot();
        if (before.points() != after.points() || before.awardedToday() != after.awardedToday()) {
            saveBond();
        }
    }

    private void saveBond() {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        ServerRuntimeRegistry.find(serverLevel.getServer())
                .ifPresent(runtime -> runtime.memory().book(ownerUuid).putBond(ownerUuid, bondLedger.snapshot()));
    }

    /** Applies what the owner explicitly said that is a recognised cue; anything else leaves the face alone. */
    public void moodCue(String text) {
        if (level().isClientSide()) {
            return;
        }
        syncMood(moodModel.cue(dev.friendai.features.social.SpeechCue.of(text), tickCount));
    }

    private void syncMood(dev.friendai.features.social.Mood mood) {
        int previous = entityData.get(DATA_MOOD);
        if (previous == mood.ordinal()) {
            return;
        }
        entityData.set(DATA_MOOD, mood.ordinal());
        logMoodChange(previous, mood);
    }

    /** One line per change, with the inputs that caused it: the trace the face was measured against. */
    private void logMoodChange(int previousOrdinal, dev.friendai.features.social.Mood mood) {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return;
        }
        var moods = dev.friendai.features.social.Mood.values();
        String from = previousOrdinal >= 0 && previousOrdinal < moods.length ? moods[previousOrdinal].name() : "?";
        ServerRuntimeRegistry.find(serverLevel.getServer())
                .ifPresent(runtime -> runtime.sessions()
                        .debug()
                        .logOf(ownerUuid)
                        .add(
                                dev.friendai.foundation.diagnostics.LogKind.MANUAL,
                                "mood " + from + " -> " + mood + " (" + moodCause() + ")"));
    }

    /** The facts behind the current face, in one short phrase; never text the owner wrote. */
    private String moodCause() {
        int healthPercent = getMaxHealth() <= 0 ? 0 : Math.round(getHealth() * 100f / getMaxHealth());
        return "health=" + healthPercent + "%, fire=" + isOnFire() + ", combat=" + (getTarget() != null) + ", work="
                + (executionCoordinator().current().isPresent());
    }

    /** Descends at a bounded speed with ordinary collision resolution; timeout returns to normal gravity. */
    private void tickCreativeLanding() {
        if (!creativeLanding) return;
        if (creativeMode()) {
            creativeLanding = false;
            creativeLandingTicks = 0;
            setNoGravity(false);
            return;
        }
        if (onGround()) {
            finishCreativeLanding();
            return;
        }
        move(MoverType.SELF, new Vec3(0.0, -0.15, 0.0));
        fallDistance = 0;
        if (onGround()) {
            finishCreativeLanding();
        } else if (++creativeLandingTicks >= 100) {
            // No safe support was reached (for example above the void); restore ordinary survival physics.
            creativeLanding = false;
            setNoGravity(false);
            fallDistance = 0;
        }
    }

    private void finishCreativeLanding() {
        creativeLanding = false;
        creativeLandingTicks = 0;
        setNoGravity(false);
        setDeltaMovement(Vec3.ZERO);
        fallDistance = 0;
    }

    /** Refreshes the runtime mirror from the single per-owner saved preference. */
    public void syncCreativeModePreference() {
        if (ownerUuid != null && level() instanceof ServerLevel serverLevel) {
            setCreativeMode(ServerRuntimeRegistry.getOrCreate(serverLevel.getServer())
                    .companionLife()
                    .creativeMode(ownerUuid));
        }
    }

    /** The owner's outline switch for this companion, stored with the world's life preferences. */
    public boolean syncedOutline() {
        return entityData.get(DATA_OUTLINE);
    }

    /** Flips the world-local outline preference and mirrors it to the owner's client. */
    public void setOutline(boolean on) {
        if (ownerUuid != null && level() instanceof ServerLevel serverLevel) {
            ServerRuntimeRegistry.getOrCreate(serverLevel.getServer())
                    .companionLife()
                    .setOutline(ownerUuid, on);
        }
        entityData.set(DATA_OUTLINE, on);
    }

    /** Refreshes the synced mirror from the world's stored preference when the body loads or is registered. */
    public void syncOutlinePreference() {
        if (ownerUuid != null && level() instanceof ServerLevel serverLevel) {
            entityData.set(
                    DATA_OUTLINE,
                    ServerRuntimeRegistry.getOrCreate(serverLevel.getServer())
                            .companionLife()
                            .outline(ownerUuid));
        }
    }

    /** Whether this companion is its owner's leader, as the client sees it. */
    public boolean syncedLeader() {
        return entityData.get(DATA_LEADER);
    }

    /** Mirrors the roster's leader selection so the client can mark the name tag. */
    public void setLeader(boolean leader) {
        entityData.set(DATA_LEADER, leader);
    }

    /**
     * Sets the name shown above the head and used in chat. The name tag is visible without a name tag item, so a
     * name given at summon or by {@code set_name} shows right away. The colour is derived from the name itself,
     * so a rename changes the colour without storing it.
     */
    public void applyName(String name) {
        if (name == null || name.isBlank()) {
            return;
        }
        setCustomName(CompanionNames.styled(name));
        setCustomNameVisible(true);
    }

    public Optional<ServerPlayer> owner() {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return Optional.empty();
        }
        return Optional.ofNullable(serverLevel.getServer().getPlayerList().getPlayer(ownerUuid));
    }

    /**
     * The owner's rule for one food, read from the owner's memory book: true if the owner allowed a food
     * that would otherwise be refused, false if the owner forbade it. Empty means the default applies.
     */
    public Optional<Boolean> foodRule(String itemId) {
        return foodBook().flatMap(book -> book.foodRule(itemId));
    }

    /** Every explicit food rule the owner set, sorted by item id. */
    public Map<String, Boolean> foodRules() {
        return foodBook().map(MemoryBook::foodRules).orElse(Map.of());
    }

    /** Stores a food rule in the owner's book. Returns false when there is no owner or no server to keep it. */
    public boolean setFoodRule(String itemId, boolean allowed) {
        return foodBook().map(book -> book.setFoodRule(itemId, allowed)).isPresent();
    }

    /** Drops an explicit food rule, so the default applies again. Returns whether one was removed. */
    public boolean clearFoodRule(String itemId) {
        return foodBook().map(book -> book.clearFoodRule(itemId)).orElse(false);
    }

    private Optional<MemoryBook> foodBook() {
        if (ownerUuid == null || !(level() instanceof ServerLevel serverLevel)) {
            return Optional.empty();
        }
        return Optional.of(ServerRuntimeRegistry.getOrCreate(serverLevel.getServer())
                .memory()
                .book(ownerUuid));
    }

    public SimpleContainer inventory() {
        return inventory;
    }

    /**
     * Withdraws every locomotion command the body may still hold: a vanilla path that ticks inside the mob's own AI
     * step, the move control's last wanted point, the walking inputs and horizontal momentum. Vertical motion is left
     * alone, so a fall or a surface float is not cancelled. Whoever takes over the body issues its own command.
     */
    public void withdrawMovement() {
        getNavigation().stop();
        getMoveControl().setWait();
        setZza(0.0f);
        setXxa(0.0f);
        setDeltaMovement(0.0, getDeltaMovement().y, 0.0);
        setPathing(false);
    }

    /** A window showing the inventory opened: the first one holds the companion so its items are not moving. */
    public void addInventoryViewer() {
        if (inventoryViewers++ == 0) {
            inventoryHold = executionCoordinator.acquireHold(HoldReason.INVENTORY);
        }
    }

    /** A window closed; the companion goes back to whatever it was doing after the last one. */
    public void removeInventoryViewer() {
        if (inventoryViewers > 0 && --inventoryViewers == 0) {
            closeHold(inventoryHold);
            inventoryHold = null;
        }
    }

    private static void closeHold(ExecutionHold hold) {
        if (hold != null) hold.close();
    }

    /** Shift+right-click by the owner opens the inventory window; anyone else is told it is not theirs. */
    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (!player.isSecondaryUseActive()) {
            return super.mobInteract(player, hand);
        }
        if (player.level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }
        InventoryAccess.Denial denial = FriendaiMenus.open(serverPlayer, this);
        if (denial == InventoryAccess.Denial.NONE) {
            return InteractionResult.CONSUME;
        }
        String key = denial == InventoryAccess.Denial.NOT_OWNER
                ? "friendai.inventory.not_owner"
                : "friendai.inventory.unavailable";
        serverPlayer.sendSystemMessage(Component.translatable(key), true);
        return InteractionResult.FAIL;
    }

    /**
     * True when the companion may pick the item up: it is still there, and the companion did not throw it itself.
     * A drop the companion made is for the player, so it never takes it back, not even after the pickup delay expires.
     */
    public boolean canCollect(ItemEntity entity) {
        return !entity.isRemoved() && entity.getOwner() != this;
    }

    /** Moves dropped item stacks within {@code radius} into the inventory. Returns the number of items moved. */
    public int collectNearbyItems(double radius) {
        return collectNearbyItems(radius, entity -> true);
    }

    /** Moves dropped stacks within {@code radius} that pass {@code filter}; returns the number of items moved. */
    public int collectNearbyItems(double radius, Predicate<ItemEntity> filter) {
        return CompanionPickup.collect(this, radius, filter);
    }

    /**
     * Notices an item the owner threw nearby and starts walking to it as a quiet errand, the way a player would pick
     * something up: the companion must reach it and wait out the vanilla pickup delay. The owner handing something
     * over needs no pickup order. Items thrown by anyone else, and the companion's own drops, stay.
     */
    private void collectOwnerThrows() {
        if (ownerUuid == null || !idle()) {
            return;
        }
        // An owner's pause, stop or a hold releases nothing: the gift stays on the ground until they order work again.
        if (executionCoordinator.automaticWorkBlocked() || executionCoordinator.stoppedByOrder()) {
            return;
        }
        if (getTarget() != null || isSleeping() || combatController.state() != CombatController.State.IDLE) {
            return;
        }
        if (!ownerGiftRetries.isEmpty()) {
            ownerGiftRetries.prune(this::dropStillPresent);
        }
        List<ItemEntity> gifts = CompanionPickup.ownerGifts(this, OWNER_PICKUP_RADIUS, ownerUuid);
        if (gifts.isEmpty()) {
            return;
        }
        ItemEntity nearest = null;
        for (ItemEntity gift : gifts) {
            if (!ownerGiftRetries.mayAttempt(
                    gift.getUUID(),
                    CompanionPickup.giftSignature(gift),
                    tickCount,
                    inventory.canAddItem(gift.getItem()))) {
                continue;
            }
            if (nearest == null || gift.distanceToSqr(this) < nearest.distanceToSqr(this)) {
                nearest = gift;
            }
        }
        if (nearest == null) {
            return;
        }
        executionCoordinator.start(
                new dev.friendai.features.inventory.minecraft.task.CollectOwnerGiftTask(nearest.getUUID()),
                "collect_owner_gift",
                null,
                false,
                ExecutionCoordinator.ORIGIN_AUTONOMY);
    }

    private boolean dropStillPresent(UUID dropId) {
        Entity entity = level().getEntity(dropId);
        return entity instanceof ItemEntity item && !item.isRemoved() && item.isAlive();
    }

    /**
     * Remembers a failed owner-gift attempt so the idle scan waits before trying the same unchanged drop again. A
     * failed pickup is a quiet errand and never pulses the mood.
     */
    public void noteOwnerGiftFailure(ItemEntity drop) {
        if (drop == null || drop.isRemoved()) {
            return;
        }
        ownerGiftRetries.failed(drop.getUUID(), CompanionPickup.giftSignature(drop), tickCount);
    }

    /** Forgets the retry bookkeeping of a drop whose errand ended cleanly or left the world. */
    public void forgetOwnerGiftFailure(UUID dropId) {
        ownerGiftRetries.forget(dropId);
    }

    /**
     * Moves one owner-thrown gift into the bag and records the gift only for what actually moved. The feature task
     * that walks to the drop calls this entity API rather than the server-side pickup helper directly.
     */
    public int takeOwnerGift(ItemEntity entity) {
        return CompanionPickup.takeOwnerGift(this, entity);
    }

    /**
     * Moves one touched item into the bag. An owner's throw goes through the gift path so its bond tracking and nod
     * still apply; anything else is an ordinary player-like pickup.
     */
    public int storeTouched(ItemEntity entity) {
        UUID owner = ownerUuid();
        if (owner != null && CompanionPickup.isOwnerGift(this, entity, owner)) {
            int moved = takeOwnerGift(entity);
            if (moved > 0) forgetOwnerGiftFailure(entity.getUUID());
            return moved;
        }
        return storeItem(entity);
    }

    /** Moves one item entity's stack into the inventory; the leftover stays on the ground. */
    public int storeItem(ItemEntity entity) {
        ItemStack stack = entity.getItem().copy();
        int before = stack.getCount();
        ItemStack leftover = inventory.addItem(stack);
        int moved = before - leftover.getCount();
        if (leftover.isEmpty()) {
            entity.discard();
        } else {
            entity.setItem(leftover);
        }
        return moved;
    }

    /** One stack that left the body, with the id of the entity that now carries it. */
    public record DeathDrop(UUID entity, String stack) {}

    /**
     * Empties every slot the companion owns onto the ground at the death spot and returns what left, in one pass.
     * The containers are cleared in the same step, so neither the replacement body nor a vanilla drop path can hand
     * out a second copy.
     */
    private List<DeathDrop> dropEverythingAtDeath(ServerLevel level) {
        List<DeathDrop> dropped = new ArrayList<>();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            ItemEntity entity = spawnCheckedDropEntity(level, stack);
            if (entity == null) continue;
            inventory.setItem(slot, ItemStack.EMPTY);
            dropped.add(new DeathDrop(entity.getUUID(), stack.getHoverName().getString() + " x" + stack.getCount()));
        }
        inventory.setChanged();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack stack = getItemBySlot(slot);
            if (stack.isEmpty()) {
                continue;
            }
            ItemEntity entity = spawnCheckedDropEntity(level, stack);
            if (entity == null) continue;
            setItemSlot(slot, ItemStack.EMPTY);
            dropped.add(new DeathDrop(entity.getUUID(), stack.getHoverName().getString() + " x" + stack.getCount()));
        }
        return dropped;
    }

    /** The measured outcome of dropping everything the body carries when it is dismissed. */
    public record DropOutcome(boolean complete, int dropped, int retained) {}

    private transient java.util.function.Predicate<ItemStack> dropRefusalForTest;

    /** Test hook: the matching stack's world insertion is refused, as when a level rejects an item entity. */
    public void refuseDropForTest(java.util.function.Predicate<ItemStack> refuse) {
        this.dropRefusalForTest = refuse;
    }

    /**
     * Empties the bag and every equipment slot onto the ground, clearing a slot only after the world accepted its
     * drop. A refused insertion leaves the exact stack in place so a failed dismissal can keep the body and identity.
     */
    public DropOutcome dropInventory() {
        if (!(level() instanceof ServerLevel serverLevel)) {
            return new DropOutcome(false, 0, 0);
        }
        int dropped = 0;
        int retained = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            if (spawnCheckedDrop(serverLevel, stack)) {
                dropped += stack.getCount();
                inventory.setItem(slot, ItemStack.EMPTY);
            } else {
                retained += stack.getCount();
            }
        }
        inventory.setChanged();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack stack = getItemBySlot(slot);
            if (stack.isEmpty()) continue;
            if (spawnCheckedDrop(serverLevel, stack)) {
                dropped += stack.getCount();
                setItemSlot(slot, ItemStack.EMPTY);
            } else {
                retained += stack.getCount();
            }
        }
        return new DropOutcome(retained == 0, dropped, retained);
    }

    private boolean spawnCheckedDrop(ServerLevel level, ItemStack stack) {
        return spawnCheckedDropEntity(level, stack) != null;
    }

    private @Nullable ItemEntity spawnCheckedDropEntity(ServerLevel level, ItemStack stack) {
        if (dropRefusalForTest != null && dropRefusalForTest.test(stack)) return null;
        ItemEntity entity = new ItemEntity(level, getX(), getY(), getZ(), stack.copy());
        entity.setDefaultPickUpDelay();
        return level.addFreshEntity(entity) ? entity : null;
    }

    /**
     * Vanilla drops a mob's loot here; the companion has already dropped everything in {@link #die}, and dropping
     * again would duplicate stacks. The override stays so that no vanilla path can spawn a second copy.
     */
    @Override
    protected void dropCustomDeathLoot(ServerLevel level, DamageSource source, boolean killedByPlayer) {}

    @Override
    public void die(DamageSource source) {
        // A death cancels admitted work that was still waiting for its announcement line, before the carry records
        // the queue, so the replacement body never resumes unannounced work.
        if (!level().isClientSide()) {
            executionCoordinator.cancelAnnouncement();
        }
        if (!level().isClientSide()
                && level() instanceof ServerLevel serverLevel
                && ownerUuid != null
                && !deathCaptured) {
            // Drop before the body is captured: the carry then holds hunger, XP, settings and the queue but no
            // loot, so the replacement cannot duplicate what already lies on the ground.
            deathCaptured = true;
            List<DeathDrop> dropped = dropEverythingAtDeath(serverLevel);
            CompanionManager.get(serverLevel.getServer()).onDeath(this, serverLevel, source, dropped);
        }
        super.die(source);
        if (!level().isClientSide() && level() instanceof ServerLevel serverLevel) {
            owner().ifPresent(p -> p.sendSystemMessage(Component.translatable("friendai.companion.died", getName())));
        }
    }

    /**
     * A cross-dimension teleport replaces the body: the game copies this entity's saved data onto a new one and
     * removes this one. The replacement has to take this body's place in the owner index, or every owner lookup —
     * the brain, the menu, the chunk loader — would keep pointing at a removed entity.
     */
    @Override
    public Entity teleport(net.minecraft.world.level.portal.TeleportTransition transition) {
        Entity moved = super.teleport(transition);
        if (moved instanceof CompanionEntity next
                && next != this
                && ownerUuid != null
                && level() instanceof ServerLevel serverLevel) {
            ServerRuntimeRegistry.find(serverLevel.getServer())
                    .ifPresent(runtime ->
                            CompanionManager.get(serverLevel.getServer()).register(next));
        }
        return moved;
    }

    /** Killing or dismissing the companion drops its anchor; unloading the chunk or changing dimension keeps it. */
    @Override
    public void remove(RemovalReason reason) {
        selfCare.stop();
        if (ownerUuid != null && !level().isClientSide() && level() instanceof ServerLevel serverLevel) {
            ServerRuntimeRegistry.find(serverLevel.getServer())
                    .ifPresent(runtime -> runtime.debugStream().closeMenu(runtime, ownerUuid));
        }
        closeHold(inventoryHold);
        inventoryHold = null;
        inventoryViewers = 0;
        executionCoordinator.releaseAllHolds();
        if (reason.shouldDestroy()
                && ownerUuid != null
                && !level().isClientSide()
                && level() instanceof ServerLevel serverLevel) {
            // The anchor is the companion's, not the owner's: forgetting by owner key alone leaves a created
            // companion's own row behind, and the loader then re-arms chunk tickets for a dismissed identity after
            // a restart. The owner-keyed rows mirror whichever body is primary, so they go with it and stay with
            // a sibling that is only unloading.
            CompanionId identity = companionId().orElse(CompanionId.legacy(ownerUuid));
            var runtime = ServerRuntimeRegistry.getOrCreate(serverLevel.getServer());
            var loader = runtime.chunkLoader();
            loader.forget(identity);
            if (!CompanionId.legacy(ownerUuid).equals(identity)
                    && runtime.companions().primaryId(ownerUuid).equals(Optional.of(identity))) {
                loader.forget(ownerUuid);
            }
        }
        super.remove(reason);
    }

    @Override
    public boolean requiresCustomPersistence() {
        return true;
    }

    @Override
    public boolean removeWhenFarAway(double distanceSqr) {
        return false;
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (ownerUuid != null) {
            output.store("Owner", UUID_CODEC, ownerUuid);
        }
        companionId().ifPresent(id -> output.store("CompanionId", UUID_CODEC, id.value()));
        CompanionBodyCodec.write(this, output, taskPersistence());
    }

    /** The persistent carry fields, shared by the world save and the death snapshot. */
    /** Writes what must survive death: the body plus the six equipment slots the superclass save covers. */
    private void saveCarry(ValueOutput output) {
        CompanionCarryCodec.write(this, output, taskPersistence());
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        creativeFlightActive = false;
        creativeLanding = false;
        creativeLandingTicks = 0;
        setNoGravity(false);
        input.read("Owner", UUID_CODEC).ifPresent(id -> {
            this.ownerUuid = id;
            entityData.set(DATA_OWNER, id.toString());
        });
        // Identity is read before anything that consults owner-scoped state: a body from a newer roster build keeps
        // the id it was admitted under, so a restarted server can match it to its roster entry exactly.
        input.read("CompanionId", UUID_CODEC)
                .map(dev.friendai.foundation.companion.CompanionId::new)
                .ifPresent(id -> this.companionId = id);
        syncCreativeModePreference();
        syncOutlinePreference();
        CompanionBodyCodec.read(this, input, taskPersistence());
    }

    /** A copy of everything this body carries, for the respawn that replaces it. */
    public CompoundTag captureCarry() {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level().registryAccess());
        saveCarry(output);
        return output.buildResult();
    }

    /**
     * Applies a capture from {@link #captureCarry()} to this fresh body. The revived body comes back rested and
     * fully fed rather than with the health and hunger it died at.
     */
    public void restoreCarry(CompoundTag carry) {
        ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, level().registryAccess(), carry.copy());
        CompanionCarryCodec.read(this, input, taskPersistence());
        hunger.reset();
        entityData.set(DATA_FOOD, hunger.food());
        setHealth(getMaxHealth());
    }

    /**
     * Keeps a payload this build cannot read, so the next save writes it back instead of replacing it with empty
     * live state. Called only for a well-formed newer document; anything else is discarded as before.
     */
    public void preserveUnsupportedExecution(java.util.List<String> parts) {
        unsupportedExecution = parts == null || parts.isEmpty() ? null : java.util.List.copyOf(parts);
    }

    /** The raw parts of an execution payload this build does not understand, or null when there are none. */
    public java.util.List<String> unsupportedExecution() {
        return unsupportedExecution;
    }

    private TaskPersistenceCoordinator taskPersistence() {
        if (!(level() instanceof ServerLevel serverLevel)) return null;
        return ServerRuntimeRegistry.getOrCreate(serverLevel.getServer()).taskPersistence();
    }
}
