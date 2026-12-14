package dev.friendai.entity;

import dev.friendai.FriendaiMod;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.util.StringRepresentable;

/** The built-in clothing palettes available when a companion has no custom skin. */
public enum BundledCompanionSkin implements StringRepresentable {
    GREEN("green", "companion"),
    BLUE("blue", "companion_blue"),
    RED("red", "companion_red"),
    VIOLET("violet", "companion_violet"),
    AMBER("amber", "companion_amber"),
    TEAL("teal", "companion_teal"),
    PINK("pink", "companion_pink");

    public static final StringRepresentable.EnumCodec<BundledCompanionSkin> CODEC =
            StringRepresentable.fromEnum(BundledCompanionSkin::values);
    private static final BundledCompanionSkin[] OPTIONS = values();

    private final String id;
    private final Identifier texture;

    BundledCompanionSkin(String id, String textureName) {
        this.id = id;
        this.texture = FriendaiMod.id("textures/entity/" + textureName + ".png");
    }

    public static BundledCompanionSkin random(RandomSource random) {
        return OPTIONS[random.nextInt(OPTIONS.length)];
    }

    public static BundledCompanionSkin byIndex(int index) {
        return index >= 0 && index < OPTIONS.length ? OPTIONS[index] : GREEN;
    }

    public Identifier texture() {
        return texture;
    }

    @Override
    public String getSerializedName() {
        return id;
    }
}
