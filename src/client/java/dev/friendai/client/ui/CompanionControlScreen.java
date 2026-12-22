package dev.friendai.client.ui;

import dev.friendai.client.companion.session.CompanionClientSession;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.CompanionViewState;
import dev.friendai.presentation.layout.MenuStripLayout;
import dev.friendai.presentation.layout.MenuTheme;
import dev.friendai.presentation.layout.SideNavLayout;
import dev.friendai.protocol.build.BuildRequest;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.protocol.memory.MemoryRequest;
import dev.friendai.protocol.places.PlaceRequest;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The companion menu: a window with a strip of companion tabs across the top of the window and a navigation rail of
 * feature tabs down its left side, painted with the game's own window, widget sprites and text colours
 * ({@link MenuTheme}). One strip tab is one companion and the strip's {@code +} creates another; the rail's status
 * and actions are for everyone, the log and debug tools are operator-only and last on the rail. It subscribes to the
 * server's snapshot stream while it is open.
 */
public final class CompanionControlScreen extends Screen implements MenuTab.Host {
    private static final int RAIL_STEP = 18;
    private static final int DONE_WIDTH = 120;
    private static final int DONE_HEIGHT = 20;

    private enum Page {
        OVERVIEW("friendai.menu.tab.overview", ControlTab::new),
        FEELING("friendai.menu.tab.feeling", FeelingTab::new),
        TASKS("friendai.menu.tab.tasks", TasksTab::new),
        BUILD("friendai.menu.tab.build", BuildTab::new),
        MEMORY("friendai.menu.tab.memory", MemoryTab::new),
        SKILLS("friendai.menu.tab.skills", SkillsTab::new),
        PLACES("friendai.menu.tab.places", PlacesTab::new),
        RECOVERY("friendai.menu.tab.recovery", RecoveryTab::new),
        MAP("friendai.menu.tab.map", MapTab::new),
        APPEARANCE("friendai.menu.tab.appearance", AppearanceTab::new),
        TRADERS("friendai.menu.tab.traders", TradersTab::new),
        LOG("friendai.menu.tab.log", LogTab::new),
        DEBUG("friendai.menu.tab.debug", DebugTab::new),
        SETTINGS("friendai.menu.tab.settings", SettingsTab::new);

        private final String titleKey;
        private final Supplier<StatefulMenuTab> factory;

        Page(String titleKey, Supplier<StatefulMenuTab> factory) {
            this.titleKey = titleKey;
            this.factory = factory;
        }
    }

    private static final List<Page> OWNER_PAGES = List.of(
            Page.OVERVIEW,
            Page.FEELING,
            Page.TASKS,
            Page.BUILD,
            Page.MEMORY,
            Page.SKILLS,
            Page.PLACES,
            Page.RECOVERY,
            Page.MAP,
            Page.APPEARANCE,
            Page.TRADERS);
    private static final List<Page> OPERATOR_PAGES = List.of(Page.LOG, Page.DEBUG);

    private static final class CompanionPages {
        private final Map<Page, StatefulMenuTab> tabs = new EnumMap<>(Page.class);
        private Page selected = Page.OVERVIEW;
        private int railScroll;
    }

    private final Screen parent;
    private final CompanionClientSession session;
    private final CompanionViewState viewState;
    private final CompanionStrip strip;
    private final Map<String, CompanionPages> companionPages = new HashMap<>();
    private final CompanionPages primaryPages = new CompanionPages();
    private CompanionPages pages = primaryPages;
    private String selectedId;
    private final List<FlatButton> railButtons = new ArrayList<>();
    private final List<FlatButton> stripTabs = new ArrayList<>();
    private List<CompanionStrip.Tab> builtStripTabs = List.of();
    private FlatButton done;
    private FlatButton stripCreate;
    private FlatButton stripOverflow;
    private String builtFor = "";
    private SideNavLayout.Layout layout;
    private boolean pageBuilt;

    public CompanionControlScreen(Screen parent, CompanionClientSession session) {
        this(parent, session, RosterSource.unsupported());
    }

    /**
     * @param roster the paged roster for this connection
     */
    public CompanionControlScreen(Screen parent, CompanionClientSession session, RosterSource roster) {
        super(Component.translatable("friendai.menu.title"));
        this.parent = parent;
        this.session = Objects.requireNonNull(session, "session");
        this.viewState = session.viewState();
        this.strip = new CompanionStrip(Objects.requireNonNull(roster, "roster"));
    }

    @Override
    public void added() {
        viewState.reset();
        strip.reopen(selectedId);
        CompanionRequests.send(new ControlRequest.Subscribe());
        if (!rosterSupported()) openPage();
    }

    @Override
    public void removed() {
        closePage();
        CompanionRequests.send(new ControlRequest.Unsubscribe());
    }

    private StatefulMenuTab currentTab() {
        return pages.tabs.computeIfAbsent(pages.selected, page -> {
            StatefulMenuTab tab = page.factory.get();
            tab.bind(viewState);
            tab.attach(this);
            return tab;
        });
    }

    private void closePage() {
        switch (pages.selected) {
            // The Memory tab reads memory views, not skills: opening or closing the skills stream here only added a
            // second request per page switch for a stream nothing on this tab reads.
            case MEMORY -> CompanionRequests.send(new MemoryRequest.Close());
            case PLACES -> CompanionRequests.send(new PlaceRequest.Close());
            case RECOVERY -> CompanionRequests.send(new PlaceRequest.RecoveryClose());
            case TRADERS -> {
                StatefulMenuTab tab = pages.tabs.get(Page.TRADERS);
                if (tab instanceof TradersTab traders) traders.close();
            }
            case SKILLS -> CompanionRequests.skills("close", "{}");
            default -> {}
        }
    }

    private void openPage() {
        switch (pages.selected) {
            case MEMORY -> CompanionRequests.send(new MemoryRequest.Open());
            case PLACES -> CompanionRequests.send(new PlaceRequest.Open());
            case RECOVERY -> CompanionRequests.send(new PlaceRequest.RecoveryOpen());
            case TRADERS -> ((TradersTab) currentTab()).open();
            case SKILLS -> SkillsTab.open();
            case BUILD -> CompanionRequests.send(new BuildRequest.Catalogue(""));
            default -> {}
        }
    }

    /**
     * The menu is live: the server only sends snapshots and answers requests while it ticks, and a pausing screen
     * freezes the integrated server, which left every tab empty and every button dead. The companion keeps working
     * while the menu is open.
     */
    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.isEscape() && pageBuilt && currentTab().closeOverlay()) {
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (pageBuilt) {
            currentTab().dismissOverlay(event.x(), event.y());
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public void onClose() {
        minecraft.setScreenAndShow(parent);
    }

    @Override
    public <T extends GuiEventListener & Renderable & NarratableEntry> T add(T widget) {
        return addRenderableWidget(widget);
    }

    @Override
    public net.minecraft.client.gui.Font font() {
        return font;
    }

    @Override
    public GuiEventListener focused() {
        return getFocused();
    }

    @Override
    public void openTranscript(long lineId) {
        if (lineId <= 0) return;
        if (pages.selected != Page.MEMORY) selectPage(Page.MEMORY);
        if (currentTab() instanceof MemoryTab memory) memory.focusTranscript(lineId);
    }

    private boolean operator() {
        return viewState.snapshot().map(CompanionSnapshot::operator).orElse(false);
    }

    private boolean rosterSupported() {
        return strip.supported();
    }

    private boolean pageReady() {
        return !rosterSupported()
                || (selectedId != null
                        && selectedId.equals(strip.selectedId())
                        && !viewState.companionSelectionPending());
    }

    /** What the built widgets depend on; a change means the layout has to be rebuilt. */
    private String layoutKey() {
        return operator() + "|" + rosterSupported() + "|" + pageReady() + "|"
                + (pages.selected == Page.DEBUG
                        ? viewState
                                .snapshot()
                                .map(s -> String.valueOf(s.toolNames()))
                                .orElse("")
                        : "");
    }

    private List<Page> visiblePages() {
        if (!pageReady()) return List.of();
        List<Page> visible = new ArrayList<>(OWNER_PAGES);
        if (operator()) visible.addAll(OPERATOR_PAGES);
        visible.add(Page.SETTINGS);
        return visible;
    }

    private void selectPage(Page page) {
        if (page == pages.selected) return;
        closePage();
        pages.selected = page;
        openPage();
        rebuildWidgets();
    }

    @Override
    protected void init() {
        builtFor = layoutKey();
        List<Page> visible = visiblePages();
        if (pageReady() && !visible.contains(pages.selected)) pages.selected = Page.OVERVIEW;
        int operatorStart = visible.indexOf(Page.LOG);
        layout = SideNavLayout.arrange(width, height, visible.size(), operatorStart, rosterSupported());
        stripTabs.clear();
        builtStripTabs = List.of();
        stripCreate = null;
        stripOverflow = null;
        if (layout.strip() != null) {
            SideNavLayout.Rect band = layout.strip();
            strip.layout(band.x(), band.y(), band.width());
            MenuStripLayout.Rect plus = strip.plus();
            stripCreate = addRenderableWidget(new FlatButton(
                            plus.x(),
                            plus.y(),
                            plus.width(),
                            plus.height(),
                            Component.literal("+"),
                            Ui.GOOD,
                            this::createCompanion)
                    .narrated(Component.translatable("friendai.roster.create")));
            stripCreate.setTooltip(Tooltip.create(Component.translatable("friendai.roster.create")));
            updateStrip();
        }

        SideNavLayout.Rail rail = layout.rail();
        railButtons.clear();
        for (int i = 0; i < visible.size(); i++) {
            Page page = visible.get(i);
            Component label = Component.translatable(page.titleKey);
            FlatButton button = new FlatButton(
                            0,
                            0,
                            rail.box().width(),
                            rail.entryHeight(),
                            label,
                            OPERATOR_PAGES.contains(page) ? Ui.PURPLE : 0,
                            () -> selectPage(page))
                    .asTab(page == pages.selected);
            button.setTooltip(Tooltip.create(label));
            railButtons.add(addRenderableWidget(button));
        }
        positionRail();

        SideNavLayout.Rect content = layout.content();
        pageBuilt = pageReady();
        if (pageBuilt) {
            currentTab().init(this, content.x(), content.y(), content.width(), content.height());
        }
        SideNavLayout.Rect window = layout.window();
        done = addRenderableWidget(new FlatButton(
                window.x() + window.width() / 2 - DONE_WIDTH / 2,
                height - DONE_HEIGHT - 8,
                DONE_WIDTH,
                DONE_HEIGHT,
                CommonComponents.GUI_DONE,
                0,
                this::onClose));
    }

    /**
     * Puts every rail entry at its scrolled position. Entries outside the viewport stay visible and focusable, so
     * Tab can reach them and {@link #followRailFocus()} scrolls them in; they are simply not hit by the pointer.
     */
    private void positionRail() {
        if (layout == null) {
            return;
        }
        SideNavLayout.Rail rail = layout.rail();
        pages.railScroll = Math.max(0, Math.min(pages.railScroll, rail.maxScroll()));
        for (int i = 0; i < railButtons.size(); i++) {
            FlatButton button = railButtons.get(i);
            SideNavLayout.Slot slot = rail.slots().get(i);
            button.setX(slot.x());
            int y = slot.y() - pages.railScroll;
            button.setY(y);
            button.setHitTest(
                    y >= rail.box().y() && y + button.getHeight() <= rail.box().bottom());
        }
    }

    /** Keeps a rail entry reached with the keyboard in view when the rail is scrolled. */
    private void followRailFocus() {
        if (layout == null || layout.rail().maxScroll() == 0) {
            return;
        }
        int index = railButtons.indexOf(getFocused());
        if (index < 0) {
            return;
        }
        SideNavLayout.Slot slot = layout.rail().slots().get(index);
        int top = layout.rail().box().y();
        int bottom = layout.rail().box().bottom();
        int y = slot.y() - pages.railScroll;
        if (y < top) {
            pages.railScroll = slot.y() - top;
        } else if (y + slot.height() > bottom) {
            pages.railScroll = slot.y() + slot.height() - bottom;
        } else {
            return;
        }
        positionRail();
    }

    @Override
    public void tick() {
        if (layout.strip() != null) {
            if (viewState.takeRosterRefreshNeeded()) strip.reload();
            strip.refresh();
            strip.selectFirstIfNone();
            strip.revealSelection();
            if (syncCompanion()) return;
            updateStrip();
        }
        if (!builtFor.equals(layoutKey())) {
            boolean open = !pageBuilt && pageReady();
            boolean focusCompanion = stripTabs.contains(getFocused());
            if (pageBuilt && !pageReady()) closePage();
            rebuildWidgets();
            if (focusCompanion) focusCompanionTab();
            if (open) openPage();
            return;
        }
        followRailFocus();
        if (pageBuilt) currentTab().tick();
    }

    private boolean syncCompanion() {
        String target = strip.selectedId();
        if (Objects.equals(target, selectedId)) return false;
        selectedId = target;
        pages = target == null ? primaryPages : companionPages.computeIfAbsent(target, id -> new CompanionPages());
        rebuildWidgets();
        return true;
    }

    private void updateStrip() {
        boolean canCreate = strip.canCreate();
        if (stripCreate.active != canCreate) {
            stripCreate.active = canCreate;
            stripCreate.setTooltip(Tooltip.create(Component.translatable(
                    strip.atLimit() ? "friendai.roster.create.limit" : "friendai.roster.create")));
        }
        List<CompanionStrip.Tab> visible = strip.visibleTabs();
        if (!builtStripTabs.equals(visible)) {
            for (FlatButton button : stripTabs) {
                if (getFocused() == button) setFocused(null);
                removeWidget(button);
            }
            stripTabs.clear();
            builtStripTabs = visible;
            for (CompanionStrip.Tab tab : visible) {
                MenuStripLayout.Rect rect = tab.rect();
                FlatButton button = new FlatButton(
                                rect.x(),
                                rect.y(),
                                rect.width(),
                                rect.height(),
                                Component.literal(Ui.clip(
                                        font, (tab.leader() ? "★ " : "") + tab.name(), Math.max(1, rect.width() - 15))),
                                tab.present() ? Ui.GOOD : Ui.WIDGET_DOT,
                                () -> selectCompanion(tab.id()))
                        .asTab(tab.selected())
                        .narrated(Component.literal((tab.leader() ? "★ " : "") + tab.name()));
                button.setTooltip(Tooltip.create(tab.tooltip()));
                stripTabs.add(addRenderableWidget(button));
            }
        }
        MenuStripLayout.Rect more = strip.overflow();
        if (more != null && stripOverflow == null) {
            Component label = Component.translatable("friendai.roster.more");
            stripOverflow = addRenderableWidget(new FlatButton(
                            more.x(), more.y(), more.width(), more.height(), Component.literal("\u00bb"), 0, () -> {
                                strip.nextPage();
                                updateStrip();
                            })
                    .narrated(label));
            stripOverflow.setTooltip(Tooltip.create(label));
        } else if (more == null && stripOverflow != null) {
            if (getFocused() == stripOverflow) setFocused(null);
            removeWidget(stripOverflow);
            stripOverflow = null;
        }
    }

    private void selectCompanion(String id) {
        if (Objects.equals(id, selectedId)) return;
        if (pageBuilt) closePage();
        strip.select(id);
        if (syncCompanion()) focusCompanionTab();
    }

    private void focusCompanionTab() {
        for (int i = 0; i < builtStripTabs.size(); i++) {
            if (builtStripTabs.get(i).selected()) {
                setFocused(stripTabs.get(i));
                return;
            }
        }
    }

    private void createCompanion() {
        if (rosterSupported() && strip.canCreate()) {
            CompanionRequests.send(new ControlRequest.Create(""));
            rosterChanged();
            updateStrip();
        }
    }

    @Override
    public void rosterChanged() {
        if (rosterSupported()) strip.reload();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null
                && layout.rail().maxScroll() > 0
                && inside(layout.rail().box(), mouseX, mouseY)) {
            setFocused(null);
            pages.railScroll -= (int) Math.round(scrollY * RAIL_STEP);
            positionRail();
            return true;
        }
        if (layout.strip() != null
                && strip.overflow() != null
                && inside(layout.strip(), mouseX, mouseY)
                && scrollY != 0) {
            strip.pageByWheel(scrollY);
            updateStrip();
            return true;
        }
        return (pageBuilt
                        && inside(layout.content(), mouseX, mouseY)
                        && currentTab().scroll(mouseX, mouseY, scrollY))
                || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private static boolean inside(SideNavLayout.Rect box, double x, double y) {
        return x >= box.x() && x < box.right() && y >= box.y() && y < box.bottom();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractBackground(g, mouseX, mouseY, partialTick);
        SideNavLayout.Rect window = layout.window();
        Ui.panel(g, window.x(), window.y(), window.width(), window.height());
        Ui.text(g, font, title, window.x(), 8, MenuTheme.TITLE);
        drawConnection(g, window);

        SideNavLayout.Rect content = layout.content();
        if (pageBuilt) {
            int dividerX = content.x() - SideNavLayout.GAP / 2;
            g.fill(dividerX, content.y(), dividerX + 1, content.bottom(), Ui.BORDER);
        }
        if (layout.strip() != null) {
            SideNavLayout.Rect band = layout.strip();
            g.fill(band.x(), band.bottom() + 2, band.right(), band.bottom() + 3, Ui.BORDER);
        }

        SideNavLayout.Rail rail = layout.rail();
        int separatorY = rail.separatorY() - pages.railScroll;
        if (separatorY >= rail.box().y() && separatorY < rail.box().bottom()) {
            g.fill(rail.box().x(), separatorY, rail.box().right(), separatorY + 1, Ui.BORDER);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        SideNavLayout.Rect content = layout.content();
        if (layout.strip() != null) strip.renderMessage(g, font);
        if (pageBuilt) {
            g.enableScissor(content.x(), content.y(), content.right(), content.bottom());
            currentTab().render(g, font, content.x(), content.y(), content.width(), content.height(), mouseX, mouseY);
            g.disableScissor();
        } else if (selectedId != null) {
            Component label = Component.translatable("friendai.roster.switching");
            SideNavLayout.Rect window = layout.window();
            Ui.text(g, font, label, window.x() + (window.width() - font.width(label)) / 2, content.y() + 12, Ui.DIM);
        }
        SideNavLayout.Rail rail = layout.rail();
        for (GuiEventListener child : children()) {
            if (!(child instanceof Renderable renderable)) {
                continue;
            }
            if (railButtons.contains(renderable)) {
                g.enableScissor(
                        rail.box().x(),
                        rail.box().y(),
                        rail.box().right(),
                        rail.box().bottom());
                renderable.extractRenderState(g, mouseX, mouseY, partialTick);
                g.disableScissor();
            } else if (renderable == done
                    || renderable == stripCreate
                    || renderable == stripOverflow
                    || stripTabs.contains(renderable)) {
                renderable.extractRenderState(g, mouseX, mouseY, partialTick);
            } else {
                g.enableScissor(content.x(), content.y(), content.right(), content.bottom());
                renderable.extractRenderState(g, mouseX, mouseY, partialTick);
                g.disableScissor();
            }
        }
    }

    private void drawConnection(GuiGraphicsExtractor g, SideNavLayout.Rect window) {
        boolean connected = CompanionRequests.serverSupported() && !session.isClosed() && !viewState.isStale();
        Component label = Component.translatable(connected ? "friendai.menu.connected" : "friendai.menu.no_data");
        int color = connected ? Ui.GOOD : Ui.BAD;
        int x = window.right() - Ui.badgeWidth(font, label.getString());
        Ui.badge(g, font, label.getString(), x, 6, color);
    }
}
