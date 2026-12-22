package dev.friendai.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.friendai.FriendaiMod;
import dev.friendai.client.skin.SkinCache;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.social.Mood;
import dev.friendai.presentation.companion.CompanionOutline;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.ArmorModelSet;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.phys.Vec3;

/**
 * Renders the companion with the player model and its selected skin, plus a thought indicator while it thinks.
 */
public class CompanionRenderer
        extends HumanoidMobRenderer<CompanionEntity, CompanionRenderState, HumanoidModel<CompanionRenderState>> {
    private final HumanoidModel<CompanionRenderState> wideModel;
    private final HumanoidModel<CompanionRenderState> slimModel;
    /** The colour of the glow silhouette; the same cyan the old box used, drawn around every model part. */
    private static final int OUTLINE_COLOR = 0xFF7FE0FF;
    /** How long one dot of the thinking animation stays on screen. */
    private static final float TICKS_PER_DOT = 8.0F;

    private static final int DOTS = 3;
    /** Where the dots float above the hitbox. High enough to leave the name tag clear underneath them. */
    private static final double THOUGHT_HEIGHT = 0.6;
    /** The mood mark sits just above the thought bubble so the two never overlap. */
    private static final double MOOD_HEIGHT = 0.9;
    /** The microphone while the companion's voice plays here, in the mood mark's slot. The two never share it. */
    private static final Identifier SPEAKING_TEXTURE = FriendaiMod.id("textures/entity/speaking_mic.png");

    private static final RenderType SPEAKING_RENDER_TYPE = RenderTypes.entityTranslucentEmissive(SPEAKING_TEXTURE);

    /** Small enough to sit beside the name tag like another player-made mark rather than a HUD badge. */
    private static final float SPEAKING_SCALE = 0.45F;

    /** Marks the owner's leader before its name tag, matching the menu strip. */
    private static final String LEADER_MARK = "\u2605 ";

    public CompanionRenderer(EntityRendererProvider.Context context) {
        super(context, new CompanionModel(context.bakeLayer(ModelLayers.PLAYER)), 0.5F);
        this.wideModel = this.model;
        this.slimModel = new CompanionModel(context.bakeLayer(ModelLayers.PLAYER_SLIM));
        this.addLayer(new CompanionArmorLayer(this, context));
    }

    @Override
    public CompanionRenderState createRenderState() {
        return new CompanionRenderState();
    }

    @Override
    protected Component getNameTag(CompanionEntity companion) {
        Component name = super.getNameTag(companion);
        return companion.syncedLeader() ? Component.literal(LEADER_MARK).append(name) : name;
    }

    @Override
    public void extractRenderState(CompanionEntity companion, CompanionRenderState state, float partialTick) {
        super.extractRenderState(companion, state, partialTick);
        state.thinking = companion.isThinking();
        state.mood = companion.syncedMood();
        state.speakingAlpha = SpeakingIndicator.alpha(companion.getUUID());
        Identifier customSkin = SkinCache.textureFor(companion.getSkinHash());
        state.skin =
                customSkin != null ? customSkin : companion.syncedBundledSkin().texture();
        showPlacedBlock(companion, state);
        // The arm shape travels in the render state: extraction and submission can be decoupled, so the shared
        // renderer model must not be chosen here for another companion's draw.
        state.slim = customSkin != null && companion.isSlimSkin();
        if (outlineVisible(companion)) {
            // The render state's outline colour makes the vanilla pass draw the glow silhouette around the model's
            // own parts, which is what the owner sees through terrain.
            state.outlineColor = OUTLINE_COLOR;
        }
    }

    /**
     * Only when the Display option is on, this is the owner's own companion, and it is far away or out of sight. The
     * same pure rule the old box used; the sight check is guarded so a failed raycast never breaks the frame.
     */
    private static boolean outlineVisible(CompanionEntity companion) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return false;
        }
        boolean enabled = companion.syncedOutline();
        boolean ownerViewing = player.getUUID().toString().equals(companion.syncedOwner());
        if (!CompanionOutline.applies(enabled, ownerViewing)) {
            return false;
        }
        double distanceSquared = player.distanceToSqr(companion);
        // The far rule already decides the outline: do not cast a sight ray when distance alone answers it.
        if (CompanionOutline.shouldDraw(enabled, ownerViewing, distanceSquared, true)) {
            return true;
        }
        try {
            return CompanionOutline.shouldDraw(
                    enabled, ownerViewing, distanceSquared, player.hasLineOfSight(companion));
        } catch (RuntimeException failure) {
            FriendaiMod.LOGGER.debug("Companion outline skipped after a sight check failed", failure);
            return false;
        }
    }

    /**
     * Draws the block the companion is placing in its main hand. It is a display copy the server sends while the
     * placement window is open; the real stack is in the companion's inventory and never moves for the animation.
     */
    private void showPlacedBlock(CompanionEntity companion, CompanionRenderState state) {
        state.placeItem = companion.syncedPlaceItem();
        if (state.placeItem.isEmpty()) {
            return;
        }
        boolean right = companion.getMainArm() == HumanoidArm.RIGHT;
        itemModelResolver.updateForLiving(
                right ? state.rightHandItemState : state.leftHandItemState,
                state.placeItem,
                right ? ItemDisplayContext.THIRD_PERSON_RIGHT_HAND : ItemDisplayContext.THIRD_PERSON_LEFT_HAND,
                companion);
        if (right) {
            state.rightHandItemStack = state.placeItem;
        } else {
            state.leftHandItemStack = state.placeItem;
        }
    }

    /**
     * Players raise the arm holding the item while eating or drinking; the mob renderer would leave it hanging down.
     * Reusing the player's own pose keeps the companion's meal looking exactly like theirs.
     */
    @Override
    protected HumanoidModel.ArmPose getArmPose(CompanionEntity companion, HumanoidArm arm) {
        if (!companion.syncedPlaceItem().isEmpty() && companion.getMainArm() == arm) {
            // The block is held out front; CompanionModel turns the ITEM pose into a reach toward the clicked face.
            return HumanoidModel.ArmPose.ITEM;
        }
        if (isUsingFood(companion) && companion.getUsedItemHand().asArm(companion.getMainArm()) == arm) {
            return HumanoidModel.ArmPose.ITEM;
        }
        return super.getArmPose(companion, arm);
    }

    private static boolean isUsingFood(CompanionEntity companion) {
        if (!companion.isUsingItem()) {
            return false;
        }
        ItemStack used = companion.getUseItem();
        ItemUseAnimation animation = used.getUseAnimation();
        return animation == ItemUseAnimation.EAT || animation == ItemUseAnimation.DRINK;
    }

    @Override
    public void submit(
            CompanionRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        // Pick the arm shape for this draw only, right before the vanilla submit reads the model.
        this.model = state.slim ? slimModel : wideModel;
        super.submit(state, poseStack, collector, camera);
        if (state.speakingAlpha > 0.01F) {
            // While the voice is playing, the microphone says more than a thought bubble or a face would.
            submitSpeaking(state, poseStack, collector, camera);
            return;
        }
        if (!state.thinking
                && state.mood != Mood.CALM
                && dev.friendai.client.FriendaiClient.clientConfig().social.moodMark) {
            submitMood(state, poseStack, collector, camera);
        }
        if (!state.thinking) {
            return;
        }
        // The dots grow one by one while the indicator bobs, so the thinking state reads as an animation over the head.
        int dots = 1 + ((int) (state.ageInTicks / TICKS_PER_DOT)) % DOTS;
        double bob = Math.sin(state.ageInTicks * 0.12F) * 0.06;
        collector.submitNameTag(
                poseStack,
                new Vec3(0.0, state.boundingBoxHeight + THOUGHT_HEIGHT + bob, 0.0),
                0,
                Component.literal(".".repeat(dots)),
                false,
                state.lightCoords,
                camera);
    }

    private static void submitMood(
            CompanionRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        String mark = switch (state.mood) {
            case FOCUSED -> "\u2022";
            case WORRIED -> "!";
            case PLEASED -> "^";
            case DISPLEASED -> "~";
            case COMBAT -> "!!";
            case CALM -> "";
        };
        ChatFormatting color = switch (state.mood) {
            case FOCUSED -> ChatFormatting.AQUA;
            case WORRIED -> ChatFormatting.YELLOW;
            case PLEASED -> ChatFormatting.GREEN;
            case DISPLEASED -> ChatFormatting.GRAY;
            case COMBAT -> ChatFormatting.RED;
            case CALM -> ChatFormatting.WHITE;
        };
        collector.submitNameTag(
                poseStack,
                new Vec3(0.0, state.boundingBoxHeight + MOOD_HEIGHT, 0.0),
                0,
                Component.literal(mark).withStyle(color),
                false,
                state.lightCoords,
                camera);
    }

    /**
     * Draws a small, flat microphone over the head as a camera-facing quad. It stays still and only fades with the
     * indicator, so a reply of several sentences reads as one continuous speech instead of a blinking icon.
     */
    private static void submitSpeaking(
            CompanionRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
        float alpha = Math.min(1.0F, state.speakingAlpha);
        int vertexAlpha = Math.round(alpha * 255.0F);
        int lightCoords = LightCoordsUtil.lightCoordsWithEmission(state.lightCoords, 2);
        poseStack.pushPose();
        poseStack.translate(0.0F, (float) (state.boundingBoxHeight + MOOD_HEIGHT), 0.0F);
        poseStack.rotate(camera.orientation);
        poseStack.scale(SPEAKING_SCALE, SPEAKING_SCALE, SPEAKING_SCALE);
        collector.submitCustomGeometry(poseStack, SPEAKING_RENDER_TYPE, (pose, buffer) -> {
            vertex(buffer, pose, -0.5F, 0.5F, 0.0F, 0.0F, lightCoords, vertexAlpha);
            vertex(buffer, pose, 0.5F, 0.5F, 1.0F, 0.0F, lightCoords, vertexAlpha);
            vertex(buffer, pose, 0.5F, -0.5F, 1.0F, 1.0F, lightCoords, vertexAlpha);
            vertex(buffer, pose, -0.5F, -0.5F, 0.0F, 1.0F, lightCoords, vertexAlpha);
        });
        poseStack.popPose();
    }

    private static void vertex(
            VertexConsumer buffer,
            PoseStack.Pose pose,
            float x,
            float y,
            float u,
            float v,
            int lightCoords,
            int alpha) {
        buffer.addVertex(pose, x, y, 0.0F)
                .setColor(255, 255, 255, alpha)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(lightCoords)
                .setNormal(pose, 0.0F, 0.0F, 1.0F);
    }

    @Override
    public Identifier getTextureLocation(CompanionRenderState state) {
        return state.skin;
    }

    /**
     * A player lies flat while swimming, but {@link HumanoidMobRenderer} keeps a mob upright, which is what makes a
     * swimming companion look like it crawls over the water. The avatar's own rule is reused here.
     */
    @Override
    protected void setupRotations(CompanionRenderState state, PoseStack poseStack, float bodyRot, float entityScale) {
        super.setupRotations(state, poseStack, bodyRot, entityScale);
        float swimAmount = state.swimAmount;
        if (swimAmount <= 0.0F) {
            return;
        }
        float targetPitch = state.isInWater ? -90.0F - state.xRot : -90.0F;
        poseStack.rotateDegrees(Axis.XP, Mth.lerp(swimAmount, 0.0F, targetPitch));
        if (state.isVisuallySwimming) {
            poseStack.translate(0.0F, -1.0F, 0.3F);
        }
    }
    /** Routes armor rendering to the wide or slim armor set that matches the companion's arm shape. */
    private static final class CompanionArmorLayer
            extends RenderLayer<CompanionRenderState, HumanoidModel<CompanionRenderState>> {
        private final HumanoidArmorLayer<
                        CompanionRenderState, HumanoidModel<CompanionRenderState>, HumanoidModel<CompanionRenderState>>
                wide;
        private final HumanoidArmorLayer<
                        CompanionRenderState, HumanoidModel<CompanionRenderState>, HumanoidModel<CompanionRenderState>>
                slim;

        CompanionArmorLayer(
                RenderLayerParent<CompanionRenderState, HumanoidModel<CompanionRenderState>> parent,
                EntityRendererProvider.Context context) {
            super(parent);
            this.wide = new HumanoidArmorLayer<>(
                    parent,
                    ArmorModelSet.bake(ModelLayers.PLAYER_ARMOR, context.getModelSet(), HumanoidModel::new),
                    context.getEquipmentRenderer());
            this.slim = new HumanoidArmorLayer<>(
                    parent,
                    ArmorModelSet.bake(ModelLayers.PLAYER_SLIM_ARMOR, context.getModelSet(), HumanoidModel::new),
                    context.getEquipmentRenderer());
        }

        @Override
        public void submit(
                PoseStack poseStack,
                SubmitNodeCollector collector,
                int lightCoords,
                CompanionRenderState state,
                float yRot,
                float xRot) {
            (state.slim ? this.slim : this.wide).submit(poseStack, collector, lightCoords, state, yRot, xRot);
        }
    }
}
