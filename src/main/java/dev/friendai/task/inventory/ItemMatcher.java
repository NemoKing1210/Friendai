package dev.friendai.task.inventory;

import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/** Matches items by id ("minecraft:oak_log") or by tag ("#minecraft:planks"). */
public interface ItemMatcher {
    boolean test(ItemStack stack);

    /** The id or #tag this matcher was built from, normalized with its namespace. */
    String label();

    /** True for the wildcard matcher that accepts every item kind. */
    default boolean isWildcard() {
        return false;
    }

    /** True when this matcher accepts the item named by {@code id}; an id that names no item is never accepted. */
    default boolean accepts(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        Identifier key = Identifier.tryParse(id);
        return key != null
                && BuiltInRegistries.ITEM.containsKey(key)
                && test(new ItemStack(BuiltInRegistries.ITEM.getValue(key)));
    }

    /** A matcher that accepts every non-empty stack, for taking whatever a container holds. */
    static ItemMatcher any() {
        return new ItemMatcher() {
            @Override
            public boolean test(ItemStack stack) {
                return stack != null && !stack.isEmpty();
            }

            @Override
            public String label() {
                return "items";
            }

            @Override
            public boolean accepts(String id) {
                return true;
            }

            @Override
            public boolean isWildcard() {
                return true;
            }
        };
    }

    /** A matcher for an item id or a {@code #tag}, or empty when the text names neither. */
    static Optional<ItemMatcher> parse(String idOrTag) {
        if (idOrTag == null || idOrTag.isBlank()) {
            return Optional.empty();
        }
        String text = idOrTag.strip();
        boolean isTag = text.startsWith("#");
        Identifier id = Identifier.tryParse(isTag ? text.substring(1) : text);
        if (id == null) {
            return Optional.empty();
        }
        if (isTag) {
            TagKey<Item> tag = TagKey.create(Registries.ITEM, id);
            return Optional.of(new ItemMatcher() {
                @Override
                public boolean test(ItemStack stack) {
                    return !stack.isEmpty() && stack.is(tag);
                }

                @Override
                public String label() {
                    return "#" + id;
                }
            });
        }
        if (!BuiltInRegistries.ITEM.containsKey(id)) {
            return Optional.empty();
        }
        Item item = BuiltInRegistries.ITEM.getValue(id);
        return Optional.of(new ItemMatcher() {
            @Override
            public boolean test(ItemStack stack) {
                return !stack.isEmpty() && stack.is(item);
            }

            @Override
            public String label() {
                return id.toString();
            }
        });
    }
}
