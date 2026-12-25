package dev.friendai.entity;

import dev.friendai.features.combat.minecraft.CombatController;
import dev.friendai.foundation.movement.Emotes;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The companion's body language that outlives a single task: crouching, sitting, a held gaze and the small
 * preferences that shape how it idles. Ticked by the entity; none of it is saved, so a reload starts neutral.
 */
public final class CompanionBody {
    /** Shortest and longest distance the companion may keep from its owner while following. */
    public static final double MIN_FOLLOW_DISTANCE = 1.0;

    public static final double MAX_FOLLOW_DISTANCE = 8.0;
    public static final double DEFAULT_FOLLOW_DISTANCE = 3.0;

    /** Bounds between two idle gestures: 8 to 20 seconds so a nod stays occasional and not metronomic. */
    private static final int IDLE_GESTURE_COOLDOWN_MIN = 160;

    private static final int IDLE_GESTURE_COOLDOWN_SPAN = 240;
    /** Horizontal motion below this counts as standing still; a walking companion does not gesture at the air. */
    private static final double IDLE_GESTURE_STILL_SPEED_SQR = 0.0004;

    private static final Identifier SNEAK_SLOWDOWN_ID = Identifier.fromNamespaceAndPath("friendai", "sneaking");
    /** Crouch-walking is about a third slower than walking upright. */
    private static final double SNEAK_SLOWDOWN = -0.3;

    private final CompanionEntity companion;
    private boolean sneaking;
    /** Ticks of crouching left; negative while the crouch is open-ended. */
    private int sneakTicks;

    private boolean sitting;
    private boolean crouchApplied;
    private boolean crawling;
    private boolean crawlApplied;
    private int lookTicks;

    @Nullable
    private Supplier<Vec3> lookTarget;

    private boolean idleLook = true;
    private boolean idleGestures;
    private double followDistance = DEFAULT_FOLLOW_DISTANCE;

    @Nullable
    private Emotes.Kind idleGestureKind;

    private int idleGestureTicks;
    private int idleGestureCooldown;
    private float idleGestureYaw;
    /** A short-lived nod owed to the owner whose real gift just entered the bag. */
    @Nullable
    private UUID giftNodGiver;

    private int giftNodTicks;
    private int giftNodCooldown;
    private static final int GIFT_NOD_WINDOW_TICKS = 80;
    private static final int GIFT_NOD_COOLDOWN_TICKS = 80;
    private static final double GIFT_NOD_RANGE = 8.0;

    CompanionBody(CompanionEntity companion) {
        this.companion = companion;
    }

    public boolean sneaking() {
        return sneaking;
    }

    /** Crouches or stands up. {@code ticks} below 1 means until released. */
    public void setSneaking(boolean on, int ticks) {
        this.sneaking = on;
        this.sneakTicks = on && ticks > 0 ? ticks : -1;
        apply();
    }

    public boolean sitting() {
        return sitting;
    }

    /** Sits down (a low crouch) or stands up. A seated companion does not walk: the sitting task keeps it put. */
    public void setSitting(boolean on) {
        this.sitting = on;
        apply();
    }

    /** True while the body is low in a one-block passage; the pose is re-asserted like a crouch. */
    public boolean crawling() {
        return crawling;
    }

    /** Lowers the body to crawl through a one-block passage, or stands it back up. */
    public void setCrawling(boolean on) {
        this.crawling = on;
        apply();
    }

    /** True while the gaze is held on a target, so idle glances and other goals leave the look alone. */
    public boolean looking() {
        return lookTicks > 0 && lookTarget != null;
    }

    /** Keeps looking at a moving point for {@code ticks} ticks; the supplier returns null when the target is gone. */
    public void holdLook(Supplier<Vec3> target, int ticks) {
        this.lookTarget = target;
        this.lookTicks = Math.max(1, ticks);
    }

    public void releaseLook() {
        this.lookTicks = 0;
        this.lookTarget = null;
    }

    public boolean idleLook() {
        return idleLook;
    }

    public void setIdleLook(boolean on) {
        this.idleLook = on;
    }

    /** Whether the companion makes small gestures on its own while it idles beside its owner. */
    /** Requests one brief nod toward the nearby giver after a confirmed gift pickup; rate-limited and short-lived. */
    public void requestGiftNod(UUID giver) {
        if (giver == null || !idleGestures || giftNodCooldown > 0) return;
        giftNodGiver = giver;
        giftNodTicks = GIFT_NOD_WINDOW_TICKS;
    }

    public boolean giftNodPending() {
        return giftNodGiver != null;
    }

    public boolean idleGestures() {
        return idleGestures;
    }

    public void setIdleGestures(boolean on) {
        this.idleGestures = on;
        if (!on) {
            idleGestureKind = null;
            idleGestureTicks = 0;
            idleGestureCooldown = 0;
        }
    }

    public double followDistance() {
        return followDistance;
    }

    public void setFollowDistance(double blocks) {
        this.followDistance = Math.max(MIN_FOLLOW_DISTANCE, Math.min(MAX_FOLLOW_DISTANCE, blocks));
    }

    /** Puts every transient posture back: stands, uncrouches and stops looking. Used on dismissal and by {@code stop}. */
    public void reset() {
        sneaking = false;
        sitting = false;
        crawling = false;
        sneakTicks = 0;
        idleGestureKind = null;
        idleGestureTicks = 0;
        releaseLook();
        companion.facing().release();
        apply();
    }

    void tick() {
        if (sneakTicks > 0 && --sneakTicks == 0) {
            sneaking = false;
            apply();
        }
        tickIdleGesture();
        if (looking()) {
            Vec3 target = lookTarget.get();
            if (target == null) {
                releaseLook();
            } else {
                companion.facing().lookAt(target, 2);
                lookTicks--;
            }
        }
        // The pose is re-asserted because the entity's own pose update would otherwise stand it up again.
        if (crawling && !companion.isSleeping() && companion.getPose() != Pose.SWIMMING) {
            companion.setPose(Pose.SWIMMING);
        } else if (!crawling && crouched() && !companion.isSleeping() && companion.getPose() != Pose.CROUCHING) {
            companion.setPose(Pose.CROUCHING);
        }
    }

    /**
     * Plays one small scripted gesture (a nod or a slight head shake) now and then while the companion idles beside
     * its owner. A real task, a fight, sleep, a held look, a reply turn or any movement cancels it, and the gap
     * after a gesture is bounded so it stays occasional. Nothing is allocated on an ordinary tick.
     */
    private void tickIdleGesture() {
        if (giftNodCooldown > 0) giftNodCooldown--;
        if (giftNodGiver != null) {
            giftNodTicks--;
            net.minecraft.server.level.ServerPlayer giver =
                    companion.level() instanceof net.minecraft.server.level.ServerLevel level
                                    && level.getServer() != null
                            ? level.getServer().getPlayerList().getPlayer(giftNodGiver)
                            : null;
            boolean present = giver != null
                    && giver.level() == companion.level()
                    && giver.distanceTo(companion) <= GIFT_NOD_RANGE;
            if (giftNodTicks <= 0 || !present || !idleGestures) {
                giftNodGiver = null;
            } else if (idleGestureKind == null) {
                if (!canIdleGesture()) {
                    giftNodGiver = null;
                    giftNodCooldown = GIFT_NOD_COOLDOWN_TICKS;
                } else {
                    idleGestureKind = Emotes.Kind.NOD;
                    idleGestureTicks = 0;
                    idleGestureYaw = dev.friendai.foundation.movement.Facing.yawToward(
                            giver.getX() - companion.getX(), giver.getZ() - companion.getZ());
                    giftNodGiver = null;
                    giftNodCooldown = GIFT_NOD_COOLDOWN_TICKS;
                }
            }
            if (idleGestureKind == null) return;
        }
        if (idleGestureKind != null && (!idleGestures || !canIdleGesture())) {
            idleGestureKind = null;
            idleGestureTicks = 0;
            idleGestureCooldown = nextIdleGestureCooldown();
            return;
        }
        if (idleGestureKind == null) {
            if (!idleGestures || !canIdleGesture()) {
                return;
            }
            if (idleGestureCooldown > 0) {
                idleGestureCooldown--;
                return;
            }
            idleGestureKind = companion.getRandom().nextBoolean() ? Emotes.Kind.NOD : Emotes.Kind.SHAKE_HEAD;
            idleGestureTicks = 0;
            idleGestureYaw = companion.getYRot();
        }
        companion
                .facing()
                .aim(
                        idleGestureYaw + Emotes.yawOffset(idleGestureKind, idleGestureTicks),
                        Emotes.pitch(idleGestureKind, idleGestureTicks),
                        2);
        if (++idleGestureTicks >= idleGestureKind.duration()) {
            idleGestureKind = null;
            idleGestureTicks = 0;
            idleGestureCooldown = nextIdleGestureCooldown();
        }
    }

    private int nextIdleGestureCooldown() {
        return IDLE_GESTURE_COOLDOWN_MIN + companion.getRandom().nextInt(IDLE_GESTURE_COOLDOWN_SPAN);
    }

    private boolean canIdleGesture() {
        return companion.idle()
                && !looking()
                && !companion.speechLooking()
                && !companion.teammateLooking()
                && companion.getTarget() == null
                && companion.combatController().state() == CombatController.State.IDLE
                && companion.onGround()
                && !companion.isSleeping()
                && !companion.isPassenger()
                && companion.getDeltaMovement().horizontalDistanceSqr() < IDLE_GESTURE_STILL_SPEED_SQR;
    }

    private boolean crouched() {
        return sneaking || sitting;
    }

    private void apply() {
        boolean crawl = crawling;
        if (crawl != crawlApplied) {
            crawlApplied = crawl;
            if (!companion.isSleeping()) {
                if (crawl) {
                    companion.setPose(Pose.SWIMMING);
                } else {
                    boolean crouchNow = crouched();
                    crouchApplied = crouchNow;
                    companion.setShiftKeyDown(crouchNow);
                    companion.setPose(crouchNow ? Pose.CROUCHING : Pose.STANDING);
                }
            }
        }
        if (!crawl) {
            boolean crouch = crouched();
            if (crouch != crouchApplied) {
                crouchApplied = crouch;
                companion.setShiftKeyDown(crouch);
                if (!companion.isSleeping()) {
                    companion.setPose(crouch ? Pose.CROUCHING : Pose.STANDING);
                }
            }
        }
        AttributeInstance speed = companion.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        // Sitting never walks, so only a crouch-walk is slowed.
        boolean slow = sneaking && !sitting;
        if (slow && !speed.hasModifier(SNEAK_SLOWDOWN_ID)) {
            speed.addTransientModifier(new AttributeModifier(
                    SNEAK_SLOWDOWN_ID, SNEAK_SLOWDOWN, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        } else if (!slow && speed.hasModifier(SNEAK_SLOWDOWN_ID)) {
            speed.removeModifier(SNEAK_SLOWDOWN_ID);
        }
    }
}
