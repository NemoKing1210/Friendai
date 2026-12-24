package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.Approach;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;

/** Writes bounded text onto one chosen side of a reachable, editable sign through the normal world approach. */
public final class EditSignTask implements Task {
    private static final int MAX_LINES = 4;
    private static final int MAX_LINE_LENGTH = 15;

    private final BlockPos pos;
    private final SignTextSlot side;
    private final List<String> lines;
    private Approach approach;
    private String summary = "";
    private boolean failed;
    private boolean done;

    public EditSignTask(BlockPos pos, String sideName, List<String> lines) {
        this.pos = pos.immutable();
        String normalized = sideName == null ? "front" : sideName.strip().toLowerCase(java.util.Locale.ROOT);
        this.side = switch (normalized) {
            case "back" -> SignTextSlot.BACK;
            case "front" -> SignTextSlot.FRONT;
            default -> null;
        };
        List<String> bounded = new ArrayList<>();
        if (lines != null) {
            for (int i = 0; i < Math.min(MAX_LINES, lines.size()); i++) {
                bounded.add(lines.get(i) == null ? "" : lines.get(i));
            }
        }
        while (bounded.size() < MAX_LINES) bounded.add("");
        this.lines = List.copyOf(bounded);
    }

    @Override
    public String type() {
        return "edit_sign";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done || failed) return failed ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        if (side == null) return fail("sign side must be front or back");
        if (lines.stream().anyMatch(line -> line.length() > MAX_LINE_LENGTH)) {
            return fail("a sign line may hold at most " + MAX_LINE_LENGTH + " characters");
        }
        if (!(c.level().getBlockEntity(pos) instanceof SignBlockEntity sign)) {
            return fail("there is no sign at " + coords());
        }
        if (sign.isWaxed()) return fail("the sign at " + coords() + " is waxed and cannot be edited");
        if (approach == null) approach = new Approach(pos).walkWithoutDigging();
        switch (approach.tick(c)) {
            case UNREACHABLE -> {
                return fail("I can't reach the sign at " + coords());
            }
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case IN_REACH -> approach = null;
        }
        CompanionEntity companion = c.companion();
        if (!companion.hands().canInteract(pos)) {
            return fail("the sign at " + coords() + " is protected");
        }
        SignText current = sign.getText(side);
        SignText.Mutable edited = current.asMutable();
        for (int i = 0; i < MAX_LINES; i++) {
            edited.setLine(i, Component.literal(lines.get(i)));
        }
        SignText next = edited.asImmutable();
        sign.setText(next, side);
        c.level().sendBlockUpdated(pos, c.level().getBlockState(pos), c.level().getBlockState(pos), 3);
        SignBlockEntity check = c.level().getBlockEntity(pos) instanceof SignBlockEntity updated ? updated : null;
        if (check == null || !matches(check.getText(side))) {
            return fail("the sign text did not persist");
        }
        summary = "edited the " + (side == SignTextSlot.FRONT ? "front" : "back") + " of the sign at " + coords();
        done = true;
        return TaskStatus.SUCCESS;
    }

    private boolean matches(SignText text) {
        List<Component> messages = text.getMessages(false);
        for (int i = 0; i < MAX_LINES; i++) {
            Component message = i < messages.size() ? messages.get(i) : Component.empty();
            if (!lines.get(i).equals(message.getString())) return false;
        }
        return true;
    }

    private String coords() {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
    }

    @Override
    public String describe() {
        return "editing a sign at " + coords();
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
