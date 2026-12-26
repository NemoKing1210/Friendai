package dev.friendai.features.animals.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.animals.HorseBond;
import dev.friendai.features.animals.minecraft.Animals;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.OwnerItemWait;
import dev.friendai.world.movement.Approach;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.equine.AbstractChestedHorse;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/** Tames a wolf, cat or parrot for the companion's owner. */
public final class TameTask implements Task {
    private static final int RADIUS = 16;
    private static final int ATTEMPT_INTERVAL = 20;
    private static final int REQUEST_TIMEOUT_TICKS = 600;
    private final String target;
    private final int count;
    private final String id;
    private final String foodPhrase;
    private final List<Item> foods;
    private final Set<UUID> unreachable = new HashSet<>();
    private Vec3 origin;
    private boolean preflightDone;
    private boolean failed;
    private boolean finished;
    private String summary = "";
    private Animal animal;
    private Approach approach;
    private int cooldown;
    private int tamed;
    private boolean saddleEquipped;
    private String gearNote = "";
    private int mountedTicks;
    private OwnerItemWait itemWait;

    public TameTask(String target, int count) {
        this.target = target;
        this.count = count;
        this.foods = switch (target) {
            case "wolf" -> List.of(Items.BONE);
            case "cat" -> List.of(Items.COD, Items.SALMON);
            case "parrot" -> List.of(Items.WHEAT_SEEDS, Items.MELON_SEEDS, Items.PUMPKIN_SEEDS, Items.BEETROOT_SEEDS);
            case "horse", "donkey", "mule", "llama" -> List.of();
            default -> throw new IllegalArgumentException("unknown tame target: " + target);
        };
        this.foodPhrase = switch (target) {
            case "wolf" -> "bone";
            case "cat" -> "raw cod or salmon";
            case "horse", "donkey", "mule", "llama" -> "";
            default -> "wheat, melon, pumpkin or beetroot seeds";
        };
        EntityType<?> type = switch (target) {
            case "wolf" -> EntityTypes.WOLF;
            case "cat" -> EntityTypes.CAT;
            case "parrot" -> EntityTypes.PARROT;
            case "horse" -> EntityTypes.HORSE;
            case "donkey" -> EntityTypes.DONKEY;
            case "mule" -> EntityTypes.MULE;
            case "llama" -> EntityTypes.LLAMA;
            default -> throw new IllegalArgumentException("unknown tame target: " + target);
        };
        this.id = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return "tame_animal";
    }

    @Override
    public void start(TaskContext c) {
        origin = c.companion().position();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) {
            return TaskStatus.FAILED;
        }
        if (finished) {
            return TaskStatus.SUCCESS;
        }
        if (itemWait != null) {
            OwnerItemWait.State state = itemWait.tick(c);
            if (state == OwnerItemWait.State.WAITING) return TaskStatus.RUNNING;
            String waitSummary = itemWait.summary();
            itemWait = null;
            if (state == OwnerItemWait.State.FAILED) {
                return fail(waitSummary);
            }
        }
        if (!preflightDone) {
            String missing = missingPreflightItem(c.companion());
            if (missing != null) {
                return awaitItem(c, missing, preflightFailure());
            }
            preflightDone = true;
        }
        if (tamed >= count) {
            return finish(c);
        }
        if (animal != null && (!animal.isAlive() || animal.isRemoved() || isTame(animal))) {
            if (isTame(animal)) {
                tameOwner(c, animal);
                if (animal instanceof AbstractHorse horse) {
                    readyHorse(c, horse);
                    horse.ejectPassengers();
                    c.companion().hands().player().stopRiding();
                    saddleEquipped = horse.isSaddled();
                    recordHorseBond(c, horse);
                }
                prepareGear(c, animal);
                tamed++;
            }
            animal = null;
            approach = null;
        }
        if (animal == null) {
            animal = nextUntamed(c);
            if (animal == null) {
                return tamed > 0 ? finish(c) : fail("no untamed " + target + " nearby");
            }
            approach = null;
            cooldown = 0;
        }
        if (animal instanceof AbstractHorse horse
                && c.companion().hands().player().getVehicle() == horse) {
            // A player settles a wild horse by staying on it: the horse may buck and move, so the companion does
            // not chase or approach while its rider is mounted.
            if (++mountedTicks >= ATTEMPT_INTERVAL) {
                mountedTicks = 0;
                horse.tameWithName(c.companion().hands().player());
            }
            return TaskStatus.RUNNING;
        }
        if (approach == null) {
            approach = new Approach(animal.blockPosition());
        }
        Approach.State state = approach.tick(c);
        if (state == Approach.State.MOVING) {
            return TaskStatus.RUNNING;
        }
        if (state == Approach.State.UNREACHABLE) {
            unreachable.add(animal.getUUID());
            animal = null;
            approach = null;
            return TaskStatus.RUNNING;
        }
        if (cooldown > 0) {
            cooldown--;
            return TaskStatus.RUNNING;
        }
        if (animal instanceof AbstractHorse horse) {
            mountedTicks = 0;
            var rider = c.companion().hands().player();
            var result = c.companion().hands().interact(horse, ItemStack.EMPTY);
            if (result.consumesAction() && !horse.isTamed()) {
                // Riding a wild horse settles it through the vanilla tame call; the owner is restored below.
                horse.tameWithName(rider);
            }
            cooldown = ATTEMPT_INTERVAL;
            return TaskStatus.RUNNING;
        }
        Item food = findFood(c.companion());
        if (food == null) {
            return awaitItem(
                    c,
                    missingFoodItem(),
                    "ran out of " + foodPhrase + " before the " + target + " trusted me (tamed " + tamed + ")");
        }
        ItemStack one = takeOne(c.companion(), food);
        if (one.isEmpty()) {
            return awaitItem(
                    c,
                    missingFoodItem(),
                    "ran out of " + foodPhrase + " before the " + target + " trusted me (tamed " + tamed + ")");
        }
        c.companion().hands().interact(animal, one);
        cooldown = ATTEMPT_INTERVAL;
        if (isTame(animal)) {
            tameOwner(c, animal);
            prepareGear(c, animal);
            tamed++;
            animal = null;
            approach = null;
        }
        return TaskStatus.RUNNING;
    }

    @Override
    public void stop(TaskContext c) {
        if (itemWait != null) {
            itemWait.cancel(c);
            itemWait = null;
        }
        c.companion().getNavigation().stop();
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (itemWait != null) {
            itemWait.cancel(c);
            itemWait = null;
        }
    }

    private String missingPreflightItem(CompanionEntity companion) {
        if (isHorse()) {
            return companion.inventory().countItem(Items.SADDLE) == 0 ? "minecraft:saddle" : null;
        }
        if (isEquine()) return null;
        if (findFood(companion) != null) return null;
        return missingFoodItem();
    }

    private String missingFoodItem() {
        return switch (target) {
            case "wolf" -> "minecraft:bone";
            case "cat" -> "minecraft:cod";
            default -> "minecraft:wheat_seeds";
        };
    }

    private TaskStatus awaitItem(TaskContext c, String itemId, String missingMessage) {
        if (!ownerOnline(c)) return fail(missingMessage);
        if (itemWait == null) {
            itemWait = new OwnerItemWait(itemId, 1, REQUEST_TIMEOUT_TICKS);
            itemWait.open(
                    c,
                    "I need 1 " + itemId + " from you to tame a " + target
                            + ". Drop it near me and I will pick it up.");
            if (itemWait.terminal()) {
                String waitSummary = itemWait.summary();
                itemWait = null;
                return fail(waitSummary);
            }
        }
        return TaskStatus.RUNNING;
    }

    private String preflightFailure() {
        if (isHorse()) return "I have no minecraft:saddle to ready a " + target;
        return "I have no " + foodPhrase + " to tame a " + target;
    }

    private static boolean ownerOnline(TaskContext c) {
        if (c.companion().ownerUuid() == null) return false;
        var owner = c.owner().orElse(null);
        return owner != null && owner.level() == c.level();
    }

    @Override
    public String describe() {
        return "taming a " + target + " for the owner";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    private Animal nextUntamed(TaskContext c) {
        ServerLevel level = c.level();
        for (Animal candidate : Animals.nearby(
                level, c.companion(), origin, RADIUS, candidateType -> candidateType == typeOf(target))) {
            if (unreachable.contains(candidate.getUUID()) || candidate.isBaby() || isTame(candidate)) {
                continue;
            }
            if (candidate.isVehicle()
                    && candidate.getFirstPassenger() != c.companion().hands().player()) {
                continue;
            }
            return candidate;
        }
        return null;
    }

    private static EntityType<?> typeOf(String target) {
        return switch (target) {
            case "wolf" -> EntityTypes.WOLF;
            case "cat" -> EntityTypes.CAT;
            case "horse" -> EntityTypes.HORSE;
            case "donkey" -> EntityTypes.DONKEY;
            case "mule" -> EntityTypes.MULE;
            case "llama" -> EntityTypes.LLAMA;
            default -> EntityTypes.PARROT;
        };
    }

    private TaskStatus finish(TaskContext c) {
        finished = true;
        summary = "tamed " + tamed + " " + id + " for " + ownerName(c)
                + (isHorse() && saddleEquipped ? "; saddled it" : "")
                + (gearNote.isEmpty() ? "" : "; " + gearNote);
        return TaskStatus.SUCCESS;
    }

    private boolean isHorse() {
        return "horse".equals(target);
    }

    private boolean isEquine() {
        return "horse".equals(target) || "donkey".equals(target) || "mule".equals(target) || "llama".equals(target);
    }

    /** Equips one carried saddle and horse armor through the vanilla interact path; each is consumed only if it takes. */
    private boolean readyHorse(TaskContext c, AbstractHorse horse) {
        boolean saddled = horse.isSaddled();
        if (!saddled) {
            ItemStack one = takeOne(c.companion(), Items.SADDLE);
            if (!one.isEmpty()) {
                c.companion().hands().interact(horse, one);
                saddled = horse.isSaddled();
            }
        }
        if (horse.getItemBySlot(EquipmentSlot.BODY).isEmpty()) {
            ItemStack armor = takeHorseArmor(c.companion());
            if (!armor.isEmpty()) {
                c.companion().hands().interact(horse, armor);
                if (horse.getItemBySlot(EquipmentSlot.BODY).isEmpty()) {
                    ref(c.companion(), armor);
                } else {
                    gearNote = joinGear(gearNote, "armored it");
                }
            }
        }
        return saddled;
    }

    /** Arms or packs a freshly tamed animal with carried gear through the same vanilla interaction. */
    private void prepareGear(TaskContext c, Animal animal) {
        if (animal instanceof Wolf wolf
                && wolf.getItemBySlot(EquipmentSlot.BODY).isEmpty()) {
            ItemStack armor = takeOne(c.companion(), Items.WOLF_ARMOR);
            if (!armor.isEmpty()) {
                // The vanilla wolf armor slot: the owner check on mobInteract cannot pass for a fake player that is
                // not the wolf's owner entity, so the equipped item is placed through the same equipment slot.
                if (!wolf.isBaby() && wolf.isEquippableInSlot(armor, EquipmentSlot.BODY)) {
                    wolf.setItemSlot(EquipmentSlot.BODY, armor.copyWithCount(1));
                    gearNote = joinGear(gearNote, "armored it");
                } else {
                    ref(c.companion(), armor);
                }
            }
        }
        if (animal instanceof AbstractChestedHorse chested && !chested.hasChest()) {
            ItemStack chest = takeOne(c.companion(), Items.CHEST);
            if (!chest.isEmpty()) {
                c.companion().hands().interact(chested, chest);
                if (!chested.hasChest()) {
                    ref(c.companion(), chest);
                } else {
                    gearNote = joinGear(gearNote, "gave it a chest");
                }
            }
        }
    }

    private static String joinGear(String current, String addition) {
        return current.isEmpty() ? addition : current + ", " + addition;
    }

    private static void ref(CompanionEntity companion, ItemStack stack) {
        if (!stack.isEmpty()) {
            dev.friendai.task.inventory.InventoryOps.insertOrDrop(companion, stack);
        }
    }

    private static ItemStack takeHorseArmor(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            if (id.endsWith("_horse_armor")) {
                ItemStack one = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
                companion.inventory().setChanged();
                return one;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Remembers the one stable companion horse bond; real ownership still points at the owner player. */
    private static void recordHorseBond(TaskContext c, AbstractHorse horse) {
        UUID owner = c.companion().ownerUuid();
        if (owner == null) return;
        long now = System.currentTimeMillis();
        HorseBond.Bond bond = new HorseBond.Bond(
                horse.getUUID(),
                owner,
                c.level().dimension().identifier().toString(),
                horse.getBlockX(),
                horse.getBlockY(),
                horse.getBlockZ(),
                horse.isSaddled(),
                now);
        c.horseBonds().record(owner, bond, now);
    }

    private TaskStatus fail(String text) {
        summary = text;
        failed = true;
        return TaskStatus.FAILED;
    }

    private static boolean isTame(Animal animal) {
        if (animal instanceof AbstractHorse horse) return horse.isTamed();
        return animal instanceof TamableAnimal tamable && tamable.isTame();
    }

    private static void tameOwner(TaskContext c, Animal animal) {
        UUID owner = c.companion().ownerUuid();
        if (owner == null) {
            return;
        }
        if (animal instanceof AbstractHorse horse) {
            if (!horse.isTamed()) return;
            var player = c.companion().owner().orElse(null);
            if (player != null) {
                horse.setOwner(player);
            } else if (horse.getOwnerReference() == null
                    || !owner.equals(horse.getOwnerReference().getUUID())) {
                horse.setOwner(null);
            }
            return;
        }
        if (!(animal instanceof TamableAnimal tamable) || !tamable.isTame()) {
            return;
        }
        UUID hands = c.companion().hands().player().getUUID();
        EntityReference<?> reference = tamable.getOwnerReference();
        if (reference != null && hands.equals(reference.getUUID())) {
            tamable.setOwnerReference(EntityReference.of(owner));
        }
    }

    private static String ownerName(TaskContext c) {
        return c.companion()
                .owner()
                .map(owner -> owner.getName().getString())
                .orElseGet(() -> c.companion().ownerUuid() == null
                        ? "nobody"
                        : c.companion().ownerUuid().toString());
    }

    private Item findFood(CompanionEntity companion) {
        for (Item food : foods) {
            for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
                if (companion.inventory().getItem(slot).is(food)) {
                    return food;
                }
            }
        }
        return null;
    }

    private static ItemStack takeOne(CompanionEntity companion, Item item) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.is(item)) {
                ItemStack one = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) {
                    companion.inventory().setItem(slot, ItemStack.EMPTY);
                }
                companion.inventory().setChanged();
                return one;
            }
        }
        return ItemStack.EMPTY;
    }
}
