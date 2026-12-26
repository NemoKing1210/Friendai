package dev.friendai.features.construction.base;

import com.google.gson.JsonObject;
import dev.friendai.features.construction.blueprint.Generators;
import dev.friendai.features.construction.blueprint.ParseResult;
import java.util.function.Predicate;

/** Builds the generator spec for one base facility from the base style and footprint. */
public final class BaseBlueprints {
    private BaseBlueprints() {}

    public static JsonObject spec(BasePlan plan, BasePlan.Facility facility) {
        JsonObject spec = new JsonObject();
        spec.addProperty("name", facility.name());
        spec.addProperty("width", facility.width());
        spec.addProperty("depth", facility.depth());
        spec.addProperty("wood", plan.wood());
        spec.addProperty("roof", plan.roof());
        spec.addProperty("frame", plan.trim());
        spec.addProperty("torches", true);
        switch (facility.kind()) {
            case HOME -> {
                spec.addProperty("type", "house");
                spec.addProperty("furnish", true);
                spec.addProperty("door_side", facility.entrance());
                spec.addProperty("door", "none");
            }
            case STORAGE, WORKSHOP -> {
                spec.addProperty("type", "house");
                spec.addProperty("furnish", true);
                spec.addProperty("door_side", facility.entrance());
                spec.addProperty("door", "none");
            }
            case FARM -> {
                spec.addProperty("type", "farm");
                spec.addProperty("crop", "wheat");
                spec.addProperty("water", true);
            }
            case MINE -> {
                spec.addProperty("type", "mine_entrance");
                spec.addProperty("door_side", facility.entrance());
            }
            case ROAD, DECORATION -> {
                spec.addProperty("type", "platform");
                spec.addProperty("block", "minecraft:stone_bricks");
            }
        }
        return spec;
    }

    public static ParseResult blueprint(BasePlan plan, BasePlan.Facility facility, Predicate<String> knownState) {
        return Generators.generate(spec(plan, facility), knownState);
    }
}
