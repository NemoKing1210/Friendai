package dev.friendai.client.ui;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.ARGB;

/**
 * A select control: a vanilla button that shows the current choice and drops a list of the other choices under it.
 * The list is drawn by a {@link Painter} added above the rest of the page, while this widget sits first among the
 * page's widgets so a click on an option reaches it before the controls underneath.
 *
 * <p>Keyboard: Enter or Space opens the list and picks the highlighted option, the arrow keys walk the list and
 * Escape closes it. Losing focus or picking an option closes it too. A list taller than the space below opens in
 * a scrollable popup clamped to the page.
 */
final class DropdownSelect extends Button.Plain {
    record Option(Component label, Runnable action) {}

    static final int ROW = 20;
    private static final int BORDER = 1;
    private static final int CHEVRON = 14;
    private static final int PRESSED_DOWN = 1;

    private final List<Option> options;
    private boolean open;
    private boolean hitTest = true;
    private int selected = -1;
    private int highlighted;
    private int scroll;
    private int bottomLimit = Integer.MAX_VALUE;

    DropdownSelect(int x, int y, int width, int height, List<Option> options) {
        super(x, y, width, height, Component.empty(), button -> {}, DEFAULT_NARRATION);
        this.options = List.copyOf(options);
    }

    /** Marks the option matching the current value, or {@code -1} when the value is custom. */
    void setSelected(int index) {
        selected = index >= 0 && index < options.size() ? index : -1;
        if (selected >= 0 && !open) {
            highlighted = selected;
        }
    }

    /** Sets the lowest y the popup may reach, keeping it inside the tab content. */
    void setBottomLimit(int bottomLimit) {
        this.bottomLimit = bottomLimit;
    }

    /** Whether the pointer can hit the closed button; hidden pages turn it off. */
    void setHitTest(boolean hitTest) {
        this.hitTest = hitTest;
    }

    boolean isOpen() {
        return open;
    }

    /** Closes the popup when it is open; true when it was open. */
    boolean closeIfOpen() {
        if (!open) {
            return false;
        }
        open = false;
        return true;
    }

    void close() {
        open = false;
    }

    /** Whether a point belongs to the closed button or, while open, its popup. */
    boolean ownsPointer(double x, double y) {
        return inButton(x, y) || (open && inPopup(x, y));
    }

    /** Closes the list when a point inside its popup is scrolled; true when the scroll moved the list. */
    boolean scroll(double x, double y, double amount) {
        if (!open || !inPopup(x, y)) {
            return false;
        }
        int max = maxScroll();
        if (max <= 0) {
            return false;
        }
        scroll = Math.max(0, Math.min(max, scroll - (int) Math.round(amount * ROW)));
        return true;
    }

    @Override
    public void onPress(InputWithModifiers input) {
        if (open) {
            close();
        } else {
            open();
        }
    }

    private void open() {
        if (!isActive() || options.isEmpty()) {
            return;
        }
        open = true;
        highlighted = selected >= 0 ? selected : 0;
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
        reveal(highlighted);
    }

    private void choose(int index) {
        if (index < 0 || index >= options.size()) {
            return;
        }
        open = false;
        selected = index;
        highlighted = index;
        options.get(index).action().run();
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (!isActive()) {
            return false;
        }
        if (open && inPopup(event.x(), event.y()) && !inButton(event.x(), event.y())) {
            if (isValidClickButton(event.buttonInfo())) {
                int index = optionAt(event.x(), event.y());
                if (index >= 0) {
                    playDownSound(Minecraft.getInstance().getSoundManager());
                    choose(index);
                }
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (!isActive()) {
            return false;
        }
        if (!open) {
            return super.keyPressed(event);
        }
        if (event.isDown()) {
            moveHighlight(1);
            return true;
        }
        if (event.isUp()) {
            moveHighlight(-1);
            return true;
        }
        if (event.isSelection()) {
            playDownSound(Minecraft.getInstance().getSoundManager());
            choose(highlighted);
            return true;
        }
        if (event.isEscape()) {
            close();
            return true;
        }
        return false;
    }

    private void moveHighlight(int delta) {
        int count = options.size();
        if (count == 0) {
            return;
        }
        highlighted = Math.floorMod(highlighted + delta, count);
        reveal(highlighted);
    }

    private void reveal(int index) {
        int top = index * ROW;
        int view = viewportHeight();
        if (top < scroll) {
            scroll = top;
        } else if (top + ROW > scroll + view) {
            scroll = top + ROW - view;
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    @Override
    public void setFocused(boolean focused) {
        if (!focused) {
            close();
        }
        super.setFocused(focused);
    }

    @Override
    public boolean isMouseOver(double mouseX, double mouseY) {
        return hitTest && isActive() && ownsPointer(mouseX, mouseY);
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        extractDefaultSprite(g);
        Font font = Minecraft.getInstance().font;
        int color = isActive() ? ARGB.white(getAlpha()) : 0xFFA0A0A0;
        int labelWidth = Math.max(1, getWidth() - 2 * 6 - CHEVRON);
        String label = Ui.clip(font, getMessage().getString(), labelWidth);
        int textX = getX() + (getWidth() - CHEVRON - font.width(label)) / 2;
        int textY = getY() + (getHeight() - font.lineHeight) / 2 + 1;
        g.text(font, label, Math.max(getX() + 4, textX), textY, color, true);
        drawChevron(g, color);
    }

    private void drawChevron(GuiGraphicsExtractor g, int color) {
        int left = getRight() - CHEVRON + 3;
        int middle = getY() + getHeight() / 2;
        int top = middle - PRESSED_DOWN;
        if (open) {
            g.fill(left, top, left + 5, top + 1, color);
            g.fill(left + 1, top + 1, left + 4, top + 2, color);
            g.fill(left + 2, top + 2, left + 3, top + 3, color);
        } else {
            g.fill(left, top + 2, left + 5, top + 3, color);
            g.fill(left + 1, top + 3, left + 4, top + 4, color);
            g.fill(left + 2, top + 4, left + 3, top + 5, color);
        }
    }

    @Override
    public void updateWidgetNarration(NarrationElementOutput output) {
        output.add(
                NarratedElementType.TITLE,
                Component.translatable("friendai.menu.description.preset")
                        .copy()
                        .append(": ")
                        .append(getMessage()));
        output.add(
                NarratedElementType.USAGE,
                Component.translatable(
                        isFocused() ? "narration.button.usage.focused" : "narration.button.usage.hovered"));
    }

    private int popupX() {
        return getX();
    }

    private int popupTop() {
        return getY() + getHeight() + 1;
    }

    private int popupWidth() {
        return getWidth();
    }

    private int popupHeight() {
        int wanted = options.size() * ROW + 2 * BORDER;
        int available = Math.max(2 * BORDER, bottomLimit - popupTop());
        return Math.min(wanted, available);
    }

    private int viewportHeight() {
        return Math.max(0, popupHeight() - 2 * BORDER);
    }

    private int maxScroll() {
        return Math.max(0, options.size() * ROW - viewportHeight());
    }

    private boolean inButton(double x, double y) {
        return x >= getX() && x < getRight() && y >= getY() && y < getBottom();
    }

    private boolean inPopup(double x, double y) {
        return x >= popupX() && x < popupX() + popupWidth() && y >= popupTop() && y < popupTop() + popupHeight();
    }

    private int optionAt(double x, double y) {
        if (!inPopup(x, y)) {
            return -1;
        }
        int rowY = (int) Math.floor(y) - (popupTop() + BORDER) + scroll;
        if (rowY < 0) {
            return -1;
        }
        int index = rowY / ROW;
        return index >= 0 && index < options.size() ? index : -1;
    }

    /** Paints the open popup above every other page widget; does nothing while the list is closed. */
    void renderPopup(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY) {
        if (!open) {
            return;
        }
        int x = popupX();
        int y = popupTop();
        int w = popupWidth();
        int h = popupHeight();
        Ui.card(g, x, y, w, h, Ui.CARD, Ui.ACCENT);
        int innerTop = y + BORDER;
        int innerHeight = viewportHeight();
        if (innerHeight <= 0) {
            return;
        }
        int rowLeft = x + BORDER;
        int rowWidth = w - 2 * BORDER;
        int hovered = optionAt(mouseX, mouseY);
        g.enableScissor(rowLeft, innerTop, rowLeft + rowWidth, innerTop + innerHeight);
        for (int i = 0; i < options.size(); i++) {
            int rowTop = innerTop + i * ROW - scroll;
            if (rowTop + ROW <= innerTop || rowTop >= innerTop + innerHeight) {
                continue;
            }
            boolean current = i == selected;
            if (i == hovered || i == highlighted) {
                g.fill(rowLeft, rowTop, rowLeft + rowWidth, rowTop + ROW, Ui.CARD_HOVER);
            }
            if (current) {
                g.fill(rowLeft, rowTop, rowLeft + 3, rowTop + ROW, Ui.GOOD);
            }
            int reserve = current ? 8 : 0;
            String label = Ui.clip(font, options.get(i).label().getString(), Math.max(1, rowWidth - 16 - reserve - 3));
            int textY = rowTop + (ROW - font.lineHeight) / 2 + 1;
            Ui.text(g, font, label, rowLeft + 8, textY, Ui.TEXT);
            if (current) {
                Ui.dot(g, rowLeft + rowWidth - 8, rowTop + (ROW - 4) / 2, 4, Ui.GOOD);
            }
        }
        g.disableScissor();
        Ui.scrollbar(g, x + w - 4, innerTop, innerHeight, options.size() * ROW, scroll, innerHeight);
    }

    /**
     * A paint-only widget placed after the page's widgets so the popup draws over them. It never takes a click,
     * focus or narration slot.
     */
    static final class Painter extends AbstractWidget {
        private final DropdownSelect owner;

        Painter(DropdownSelect owner) {
            super(0, 0, 0, 0, CommonComponents.EMPTY);
            this.owner = owner;
            this.active = false;
        }

        @Override
        public boolean isMouseOver(double mouseX, double mouseY) {
            return false;
        }

        @Override
        protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            owner.renderPopup(g, Minecraft.getInstance().font, mouseX, mouseY);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput output) {}
    }
}
