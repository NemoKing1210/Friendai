package dev.friendai.client.render;

import dev.friendai.entity.BundledCompanionSkin;
import dev.friendai.features.social.Mood;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/** The companion's render state: the humanoid pose plus whether the brain is waiting for the model. */
public final class CompanionRenderState extends HumanoidRenderState {
    /** When set, a thought bubble with animated dots is drawn above the head. */
    public boolean thinking;
    /** The assigned bundled texture, or the custom texture once it has arrived. */
    public Identifier skin = BundledCompanionSkin.GREEN.texture();
    /** Whether the entity uses the slim arm model; selected per state in submit, never on the shared renderer. */
    public boolean slim;
    /** The block the companion is placing right now, drawn in its main hand; empty when it is not placing. */
    public ItemStack placeItem = ItemStack.EMPTY;
    /** The synced body language; drawn as a small mark above the head when it is not calm. */
    public Mood mood = Mood.CALM;
    /** 0..1 while this companion's voice is playing on this client; the microphone mark fades with it. */
    public float speakingAlpha;
}
