package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.component.WrittenBookContent;

/**
 * Bounded carried-book editing: replace the pages of a writable book, or sign that draft with a title in a separate
 * explicit order. Both actions verify the resulting vanilla item before reporting success and leave carried items
 * untouched on any refusal.
 */
public final class BookTask implements Task {
    public static final String EDIT = "write_book";
    public static final String SIGN = "sign_book";

    private final String type;
    private final List<String> pages;
    private final String title;
    private String summary = "";

    private BookTask(String type, List<String> pages, String title) {
        this.type = type;
        this.pages = pages == null ? List.of() : List.copyOf(pages);
        this.title = title == null ? "" : title;
    }

    public static BookTask edit(List<String> pages) {
        return new BookTask(EDIT, pages, "");
    }

    public static BookTask sign(String title) {
        return new BookTask(SIGN, List.of(), title);
    }

    @Override
    public String type() {
        return type;
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        CompanionEntity companion = c.companion();
        int slot = findSlot(companion, SIGN.equals(type));
        if (slot < 0) {
            summary = SIGN.equals(type)
                    ? "I'm not carrying an unsigned written draft book to sign"
                    : "I'm not carrying a writable book";
            return TaskStatus.FAILED;
        }
        ItemStack stack = companion.inventory().getItem(slot);
        if (SIGN.equals(type)) {
            return signBook(c, companion, slot, stack);
        }
        if (pages.isEmpty() || pages.size() > WritableBookContent.MAX_PAGES) {
            summary = "a written book needs 1 to " + WritableBookContent.MAX_PAGES + " pages";
            return TaskStatus.FAILED;
        }
        List<Filterable<String>> content = new ArrayList<>(pages.size());
        for (String page : pages) {
            if (page == null || page.length() > WritableBookContent.PAGE_EDIT_LENGTH) {
                summary = "a book page may hold at most " + WritableBookContent.PAGE_EDIT_LENGTH + " characters";
                return TaskStatus.FAILED;
            }
            content.add(Filterable.passThrough(page));
        }
        stack.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(content));
        companion.inventory().setChanged();
        WritableBookContent saved = stack.get(DataComponents.WRITABLE_BOOK_CONTENT);
        if (saved == null || saved.pages().size() != pages.size()) {
            summary = "the book pages did not persist";
            return TaskStatus.FAILED;
        }
        for (int i = 0; i < pages.size(); i++) {
            if (!pages.get(i).equals(saved.pages().get(i).get(false))) {
                summary = "the book pages did not persist";
                return TaskStatus.FAILED;
            }
        }
        summary = "wrote " + pages.size() + " page" + (pages.size() == 1 ? "" : "s") + " into the writable book";
        return TaskStatus.SUCCESS;
    }

    private TaskStatus signBook(TaskContext c, CompanionEntity companion, int slot, ItemStack stack) {
        WritableBookContent draft = stack.get(DataComponents.WRITABLE_BOOK_CONTENT);
        if (draft == null) {
            summary = "that book is already signed or is not a written draft";
            return TaskStatus.FAILED;
        }
        String cleanTitle = title.strip();
        if (cleanTitle.isEmpty() || cleanTitle.length() > WrittenBookContent.TITLE_MAX_LENGTH) {
            summary = "a book title needs 1 to " + WrittenBookContent.TITLE_MAX_LENGTH + " characters";
            return TaskStatus.FAILED;
        }
        List<Filterable<Component>> signedPages = new ArrayList<>(draft.pages().size());
        for (Filterable<String> page : draft.pages()) {
            String text = page.get(false);
            if (text.length() > WrittenBookContent.PAGE_LENGTH) {
                summary = "a book page is too long to sign";
                return TaskStatus.FAILED;
            }
            signedPages.add(Filterable.passThrough(Component.literal(text)));
        }
        String author = authorOf(c, companion);
        ItemStack signed = new ItemStack(Items.WRITTEN_BOOK, 1);
        signed.set(
                DataComponents.WRITTEN_BOOK_CONTENT,
                new WrittenBookContent(Filterable.passThrough(cleanTitle), author, 0, signedPages, true));
        companion.inventory().setItem(slot, signed);
        companion.inventory().setChanged();
        ItemStack check = companion.inventory().getItem(slot);
        WrittenBookContent content = check.get(DataComponents.WRITTEN_BOOK_CONTENT);
        if (!check.is(Items.WRITTEN_BOOK)
                || content == null
                || !cleanTitle.equals(content.title().get(false))
                || !author.equals(content.author())
                || content.pages().size() != draft.pages().size()) {
            summary = "the signed book did not persist correctly";
            return TaskStatus.FAILED;
        }
        summary = "signed the book \"" + cleanTitle + "\" with "
                + content.pages().size() + " page" + (content.pages().size() == 1 ? "" : "s");
        return TaskStatus.SUCCESS;
    }

    private static int findSlot(CompanionEntity companion, boolean signed) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (stack.isEmpty()) continue;
            if (signed) {
                if (stack.is(Items.WRITABLE_BOOK) && stack.has(DataComponents.WRITABLE_BOOK_CONTENT)) return i;
            } else if (stack.is(Items.WRITABLE_BOOK) || stack.has(DataComponents.WRITABLE_BOOK_CONTENT)) {
                return i;
            }
        }
        return -1;
    }

    private static String authorOf(TaskContext c, CompanionEntity companion) {
        var ownerId = companion.ownerUuid();
        var player = ownerId == null || c.level().getServer() == null
                ? null
                : c.level().getServer().getPlayerList().getPlayer(ownerId);
        if (player != null && !player.getGameProfile().name().isBlank()) {
            return player.getGameProfile().name();
        }
        return companion.getName().getString();
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return SIGN.equals(type) ? "signing a written book" : "writing pages into a book";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
