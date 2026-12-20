package dev.friendai.features.interaction;

import java.util.List;

/**
 * The bounded, visible state of a mechanism or crop, as a compact phrase for the model and a short list of the facts
 * a repair can act on. It is pure data: the Minecraft adapter reads the live block state and passes only the few
 * properties here, so nothing hidden or historical is ever presented as current.
 *
 * <p>Only properties a player could see are modeled: a crop's growth, a door's open/half state, a lever or button's
 * power, a repeater or comparator's powered/delay/locked state, and a redstone lamp's lit state. Anything else stays
 * unmentioned rather than guessed.
 */
public final class MechanismState {
    /** One visible property and its value, in a stable short form. */
    public record Property(String name, String value) {
        public Property {
            name = name == null ? "" : name.strip();
            value = value == null ? "" : value.strip();
        }
    }

    private enum Family {
        CROP,
        NETHER_WART,
        BERRY,
        DOOR,
        TRAPDOOR,
        FENCE_GATE,
        LEVER,
        BUTTON,
        REPEATER,
        COMPARATOR,
        REDSTONE_LAMP,
        HOPPER,
        PISTON,
        OTHER
    }

    /**
     * @param family the mechanism kind, from the block instance
     * @param age the crop's age, or -1 when not a crop
     * @param mature whether a crop at this age is ready to harvest
     * @param open a door, trapdoor or gate's open state, or null when it has none
     * @param powered a lever, button, repeater, comparator or lamp's powered/lit state, or null when it has none
     * @param delay a repeater's delay, or -1 when not a repeater
     * @param locked a comparator's locked state, or null when not a comparator
     * @param enabled a hopper's enabled state, or null when not a hopper
     * @param extended a piston's extended state, or null when not a piston
     */
    public record Facts(
            String familyHint,
            int age,
            boolean mature,
            Boolean open,
            Boolean powered,
            int delay,
            Boolean locked,
            Boolean enabled,
            Boolean extended) {
        public Facts {
            familyHint = familyHint == null ? "" : familyHint.strip();
        }
    }

    private MechanismState() {}

    /** The properties worth reporting for these facts, in a fixed order, omitting what the block does not have. */
    public static List<Property> properties(Facts facts) {
        if (facts == null) return List.of();
        List<Property> out = new java.util.ArrayList<>();
        if (facts.age() >= 0) {
            out.add(new Property("age", Integer.toString(facts.age())));
            out.add(new Property("mature", Boolean.toString(facts.mature())));
        }
        if (facts.open() != null) out.add(new Property("open", Boolean.toString(facts.open())));
        if (facts.powered() != null) out.add(new Property("powered", Boolean.toString(facts.powered())));
        if (facts.delay() >= 0) out.add(new Property("delay", Integer.toString(facts.delay())));
        if (facts.locked() != null) out.add(new Property("locked", Boolean.toString(facts.locked())));
        if (facts.enabled() != null) out.add(new Property("enabled", Boolean.toString(facts.enabled())));
        if (facts.extended() != null) out.add(new Property("extended", Boolean.toString(facts.extended())));
        return List.copyOf(out);
    }

    /** The compact phrase for the block's line, like {@code state: mature=true, age=7}, or "" when nothing is known. */
    public static String describe(Facts facts) {
        List<Property> properties = properties(facts);
        if (properties.isEmpty()) return "";
        StringBuilder out = new StringBuilder("state: ");
        for (int i = 0; i < properties.size(); i++) {
            if (i > 0) out.append(", ");
            out.append(properties.get(i).name())
                    .append('=')
                    .append(properties.get(i).value());
        }
        return out.toString();
    }

    /** A one-word health statement for a crop, so a wrongly behaving farm is diagnosable at a glance. */
    public static String cropHealth(Facts facts) {
        if (facts == null || facts.age() < 0) return "";
        return facts.mature() ? "ripe" : "growing";
    }
}
