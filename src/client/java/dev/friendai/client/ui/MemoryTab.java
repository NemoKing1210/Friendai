package dev.friendai.client.ui;

import dev.friendai.common.Components;
import dev.friendai.features.memory.Category;
import dev.friendai.features.memory.MemoryView;
import dev.friendai.features.memory.MenuStatus;
import dev.friendai.features.memory.PersonaPresets;
import dev.friendai.features.memory.PersonaText;
import dev.friendai.presentation.companion.MemoryTabModel;
import dev.friendai.protocol.memory.MemoryRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** The memory tab: who the companion remembers on the left, their facts as cards on the right, with editing. */
final class MemoryTab extends StatefulMenuTab {
    private static final int ROW = 20;
    private static final int GAP = 4;
    private static final int LINE = 10;
    private static final int GROUP_ROW = 22;
    private static final int PAD = 8;
    private static final int PERSONA_PRESETS_Y = 4;

    private MemoryTabModel model;
    private final ScrollView groupsView = new ScrollView(false);
    private final ScrollView factsView = new ScrollView(false);
    private MemoryView lastView;

    private FlatButton trust;
    private FlatButton clear;
    private FlatButton edit;
    private FlatButton forget;
    private FlatButton pendingApprove;
    private FlatButton pendingReject;
    private FlatButton categoryButton;
    private EditBox text;
    private MultiLineEditBox personaBox;
    private FlatButton addOrSave;
    private FlatButton cancel;
    private Category draftCategory = Category.PROFILE;

    private List<Row> rows = List.of();
    private List<MemoryView.FactRow> builtFor = List.of();
    private List<MemoryView.PendingRow> builtPendingFor = List.of();
    private int builtWidth = -1;
    private int builtTranscriptWidth = -1;
    private int sideLeft;
    private int sideTop;
    private int sideWidth;
    private int sideHeight;
    private int listLeft;
    private int listTop;
    private int listWidth;
    private int listHeight;
    private int headLeft;
    private int headWidth;
    private int trustX;
    private int clearX;
    private boolean wasEditing;
    private boolean wasPersona;
    private DropdownSelect presetSelect;
    private Host host;
    private Font font;
    /** One real widget per clickable row, so Tab reaches every row and the narrator reads it. */
    private final List<FocusRow> sideRows = new ArrayList<>();

    private final List<FocusRow> factRows = new ArrayList<>();

    private record Row(
            int factId,
            MemoryView.FactRow fact,
            MemoryView.PendingRow pending,
            List<FormattedCharSequence> lines,
            int height) {}

    /**
     * One transcript row ready to draw. The age is kept as the row's own timestamp, not as a rendered string: a cached
     * string froze while the tab stayed open, so "2 min ago" never moved on to "5 min ago".
     */
    private record TranscriptLine(long id, String who, long atMillis, List<FormattedCharSequence> lines, int height) {}

    private List<TranscriptLine> transcriptRows = List.of();
    private long focusTranscriptLine = -1L;
    private long missingTranscriptLine = -1L;
    private List<MemoryView.TranscriptRow> builtTranscriptFor = List.of();

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        model = state.memoryTabModel();
        this.host = host;
        this.font = host.font();
        sideWidth = Math.max(70, Math.min(118, width / 4));
        sideLeft = left;
        sideTop = top;
        sideHeight = height;
        headLeft = left + sideWidth + GAP * 2;
        headWidth = width - sideWidth - GAP * 2;

        int clearWidth = 56;
        int trustWidth = 76;
        clearX = headLeft + headWidth - clearWidth;
        trustX = clearX - GAP - trustWidth;
        clear = host.add(new FlatButton(
                clearX,
                top,
                clearWidth,
                ROW,
                Component.translatable("friendai.menu.memory.clear"),
                Ui.BAD,
                this::clickClear));
        trust = host.add(new FlatButton(
                trustX,
                top,
                trustWidth,
                ROW,
                Component.translatable("friendai.menu.memory.trust_on"),
                Ui.GOOD,
                this::clickTrust));

        int statusY = top + height - LINE;
        int formY = statusY - GAP - ROW;
        int actionY = formY - GAP - ROW;
        listLeft = headLeft;
        listTop = top + ROW + GAP;
        listWidth = headWidth;
        listHeight = Math.max(LINE, actionY - GAP - listTop);

        sideRows.clear();
        factRows.clear();
        edit = host.add(new FlatButton(
                headLeft,
                actionY,
                70,
                ROW,
                Component.translatable("friendai.menu.memory.edit"),
                Ui.ACCENT,
                this::startEdit));
        forget = host.add(new FlatButton(
                headLeft + 70 + GAP,
                actionY,
                70,
                ROW,
                Component.translatable("friendai.menu.memory.forget"),
                Ui.WARN,
                this::clickForget));
        int pendingX = headLeft + 70 + GAP + 70 + GAP;
        pendingApprove = host.add(new FlatButton(
                pendingX,
                actionY,
                62,
                ROW,
                Component.translatable("friendai.menu.memory.pending_approve"),
                Ui.GOOD,
                this::clickPendingApprove));
        pendingReject = host.add(new FlatButton(
                Math.min(headLeft + headWidth - 62, pendingX + 66),
                actionY,
                62,
                ROW,
                Component.translatable("friendai.menu.memory.pending_reject"),
                Ui.BAD,
                this::clickPendingReject));

        // At the smallest GUI the rail leaves a narrow content column: shrink the form instead of overlapping it.
        boolean narrow = headWidth < 260;
        int formGap = narrow ? 4 : GAP;
        int cancelWidth = narrow ? 48 : 58;
        int addWidth = narrow ? 52 : 64;
        int cancelX = headLeft + headWidth - cancelWidth;
        int addX = cancelX - formGap - addWidth;
        int categoryWidth = narrow ? 68 : 92;
        int textX = headLeft + categoryWidth + formGap;
        int textWidth = Math.max(narrow ? 30 : 40, addX - formGap - textX);
        draftCategory = model.draftCategory();
        categoryButton = host.add(new FlatButton(
                headLeft,
                formY,
                categoryWidth,
                ROW,
                categoryLabel(draftCategory),
                categoryColor(draftCategory),
                this::cycleCategory));
        text = host.add(new EditBox(
                host.font(), textX, formY, textWidth, ROW, Component.translatable("friendai.menu.memory.text_hint")));
        text.setHint(Component.translatable("friendai.menu.memory.text_hint"));
        text.setMaxLength(160);
        text.setValue(model.draftText());
        text.setResponder(s -> {
            if (!model.personaSelected()) {
                model.setDraft(draftCategory, s);
            }
        });
        addOrSave = host.add(new FlatButton(
                addX, formY, addWidth, ROW, Component.translatable("friendai.menu.memory.add"), Ui.GOOD, this::submit));
        cancel = host.add(new FlatButton(
                cancelX, formY, cancelWidth, ROW, Component.translatable("friendai.menu.memory.cancel"), Ui.DIM, () -> {
                    if (model.personaSelected()) {
                        net.minecraft.client.Minecraft.getInstance()
                                .setScreenAndShow(SkillEditorScreen.description(
                                        net.minecraft.client.Minecraft.getInstance()
                                                .gui
                                                .screen(),
                                        state));
                        return;
                    }
                    model.cancelEdit();
                    text.setValue("");
                    sync();
                }));

        List<DropdownSelect.Option> presetOptions = new ArrayList<>();
        for (PersonaPresets.Preset preset : PersonaPresets.all()) {
            presetOptions.add(new DropdownSelect.Option(Component.translatable(preset.labelKey()), () -> {
                personaBox.setValue(preset.text());
                syncPresetSelection();
            }));
        }
        presetSelect =
                host.add(new DropdownSelect(headLeft, listTop + PERSONA_PRESETS_Y, headWidth, ROW, presetOptions));
        presetSelect.setTooltip(Tooltip.create(Component.translatable("friendai.menu.description.preset_hint")));
        presetSelect.setBottomLimit(listTop + listHeight);
        int boxTop = listTop + PERSONA_PRESETS_Y + ROW + LINE + 2 * GAP;
        personaBox = host.add(MultiLineEditBox.builder()
                .setX(headLeft)
                .setY(boxTop)
                .setPlaceholder(Component.translatable("friendai.menu.description.hint"))
                .build(
                        host.font(),
                        headWidth,
                        Math.max(30, formY - GAP - boxTop),
                        Component.translatable("friendai.menu.description.title")));
        personaBox.setCharacterLimit(PersonaText.MAX_LENGTH);
        wasPersona = false;
        // The sidebar's two fixed pages get their rows here; the group rows follow as the view grows.
        sideRows.add(host.add(new FocusRow(Component.translatable("friendai.menu.description.title"), this::openPersona)
                .withRingWidth(sideWidth)));
        sideRows.add(host.add(new FocusRow(Component.translatable("friendai.menu.transcript.title"), () -> {
                    model.selectTranscript();
                    factsView.scroll(1000);
                    sync();
                })
                .withRingWidth(sideWidth)));
        refreshRows();
        ensureRows();
        sync();
        host.add(new DropdownSelect.Painter(presetSelect));
    }

    private void cycleCategory() {
        Category[] all = Category.values();
        setCategory(all[(draftCategory.ordinal() + 1) % all.length]);
        model.setDraft(draftCategory, text.getValue());
    }

    private void setCategory(Category category) {
        draftCategory = category;
        categoryButton.setMessage(categoryLabel(category));
        categoryButton.setStatus(categoryColor(category));
    }

    @Override
    public void tick() {
        state.memoryView().ifPresent(view -> {
            if (view != lastView) {
                lastView = view;
                model.onView(view);
                if (model.personaSelected()) {
                    if (view.status().isPresent() && !personaBox.isFocused()) {
                        personaBox.setValue(view.persona().text());
                    }
                } else {
                    text.setMaxLength(view.limits().maxFactChars());
                }
            }
        });
        sync();
        refreshRows();
        ensureRows();
    }

    private void openPersona() {
        model.selectPersona();
        sync();
        personaBox.setValue(model.view().map(v -> v.persona().text()).orElse(""));
        wasPersona = true;
        sync();
    }

    private void leavePersona() {
        wasPersona = false;
        text.setMaxLength(model.view().map(v -> v.limits().maxFactChars()).orElse(160));
        text.setValue("");
    }

    /** Applies the model to every control and then to the row widgets the page shows. */
    private void sync() {
        syncControls();
        syncPresetSelection();
        updateRows();
    }

    /** Keeps the dropdown label and marked option in step with the description box. */
    private void syncPresetSelection() {
        if (presetSelect == null || personaBox == null) {
            return;
        }
        String text = personaBox.getValue().strip();
        List<PersonaPresets.Preset> presets = PersonaPresets.all();
        int matching = -1;
        for (int i = 0; i < presets.size(); i++) {
            if (presets.get(i).text().equals(text)) {
                matching = i;
                break;
            }
        }
        presetSelect.setSelected(matching);
        Component label;
        if (matching >= 0) {
            label = Component.translatable(presets.get(matching).labelKey());
        } else if (text.isEmpty()) {
            label = Component.translatable("friendai.menu.description.preset");
        } else {
            label = Component.translatable("friendai.menu.description.custom");
        }
        if (!label.equals(presetSelect.getMessage())) {
            presetSelect.setMessage(label);
        }
    }

    private void syncControls() {
        boolean enabled = model.view().map(MemoryView::enabled).orElse(true);
        boolean persona = model.personaSelected();
        if (wasPersona && !persona) {
            leavePersona();
        }
        if (model.transcriptSelected()) {
            presetSelect.visible = false;
            presetSelect.close();
            personaBox.visible = false;
            trust.visible = false;
            edit.visible = false;
            forget.visible = false;
            pendingApprove.visible = false;
            pendingReject.visible = false;
            categoryButton.visible = false;
            text.visible = false;
            addOrSave.visible = false;
            cancel.visible = false;
            clear.visible = true;
            clear.active = enabled;
            clear.setMessage(Component.translatable(
                    model.clearTranscriptArmed(System.currentTimeMillis())
                            ? "friendai.menu.transcript.clear_confirm"
                            : "friendai.menu.transcript.clear"));
            return;
        }
        Optional<MemoryView.Group> group = model.group();
        boolean nowEditing = model.editing().isPresent();
        if (wasEditing && !nowEditing && !persona) {
            text.setValue("");
            setCategory(Category.PROFILE);
        }
        wasEditing = nowEditing;
        presetSelect.visible = persona;
        presetSelect.active = persona;
        if (!persona) {
            presetSelect.close();
        }
        personaBox.visible = persona;
        if (persona) {
            clear.active = false;
            trust.visible = false;
            edit.visible = false;
            forget.visible = false;
            pendingApprove.visible = false;
            pendingReject.visible = false;
            categoryButton.visible = false;
            text.visible = false;
            addOrSave.visible = true;
            addOrSave.active = true;
            addOrSave.setMessage(Component.translatable("friendai.menu.description.save"));
            cancel.visible = true;
            cancel.setMessage(Component.translatable("friendai.menu.description.details_button"));
            return;
        }
        cancel.setMessage(Component.translatable("friendai.menu.memory.cancel"));

        clear.active = group.isPresent() && enabled;
        clear.setMessage(Component.translatable(
                model.clearArmed(System.currentTimeMillis())
                        ? "friendai.menu.memory.clear_confirm"
                        : "friendai.menu.memory.clear"));
        if (group.isPresent()) {
            MemoryView.Group current = group.get();
            boolean playerGroup = current.role() == MemoryView.Role.TRUSTED || current.role() == MemoryView.Role.GUEST;
            trust.visible = playerGroup;
            boolean trusted = current.role() == MemoryView.Role.TRUSTED;
            trust.setMessage(Component.translatable(
                    trusted ? "friendai.menu.memory.trust_on" : "friendai.menu.memory.trust_off"));
            trust.setStatus(trusted ? Ui.GOOD : Ui.DIM);
        } else {
            trust.visible = false;
        }
        edit.visible = enabled;
        forget.visible = enabled;
        pendingApprove.visible = enabled;
        pendingReject.visible = enabled;
        pendingApprove.active = enabled && model.selectedPending().isPresent();
        pendingReject.active = enabled && model.selectedPending().isPresent();
        categoryButton.visible = enabled;
        text.visible = enabled;
        addOrSave.visible = enabled;
        cancel.visible = enabled && nowEditing;
        edit.active = enabled && model.selected().isPresent() && !nowEditing;
        forget.active = enabled && model.selected().isPresent();
        addOrSave.active = enabled && group.isPresent();
        addOrSave.setMessage(
                Component.translatable(nowEditing ? "friendai.menu.memory.save" : "friendai.menu.memory.add"));
    }

    private void startEdit() {
        if (model.startEdit()) {
            setCategory(model.draftCategory());
            text.setValue(model.draftText());
            sync();
        }
    }

    private void submit() {
        if (model.personaSelected()) {
            CompanionRequests.send(new MemoryRequest.PersonaSet(personaBox.getValue()));
            return;
        }
        Optional<MemoryView.Group> group = model.group();
        if (group.isEmpty()) {
            return;
        }
        OptionalInt editing = model.editing();
        if (editing.isPresent()) {
            CompanionRequests.send(
                    new MemoryRequest.FactEdit(editing.getAsInt(), categoryId(draftCategory), text.getValue()));
            model.cancelEdit();
            text.setValue("");
        } else {
            CompanionRequests.send(
                    new MemoryRequest.FactAdd(group.get().key(), categoryId(draftCategory), text.getValue()));
        }
        sync();
    }

    private void clickForget() {
        model.selected().ifPresent(id -> CompanionRequests.send(new MemoryRequest.FactForget(id)));
    }

    private void clickPendingApprove() {
        model.selectedPending().ifPresent(id -> CompanionRequests.send(new MemoryRequest.PendingApprove(id)));
    }

    private void clickPendingReject() {
        model.selectedPending().ifPresent(id -> CompanionRequests.send(new MemoryRequest.PendingReject(id)));
    }

    private void clickClear() {
        if (model.transcriptSelected()) {
            if (model.clickClearTranscript(System.currentTimeMillis())) {
                CompanionRequests.send(new MemoryRequest.TranscriptClear());
            }
            sync();
            return;
        }
        model.group().ifPresent(group -> {
            if (model.clickClear(System.currentTimeMillis())) {
                CompanionRequests.send(new MemoryRequest.FactClear(group.key()));
            }
            sync();
        });
    }

    private void clickTrust() {
        model.group().ifPresent(group -> {
            boolean trusted = group.role() == MemoryView.Role.TRUSTED;
            CompanionRequests.send(new MemoryRequest.TrustSet(java.util.UUID.fromString(group.key()), !trusted));
        });
    }

    private static int categoryId(Category category) {
        return switch (category) {
            case PROFILE -> 1;
            case PREFERENCE -> 2;
            case PLACE -> 3;
            case PROMISE -> 4;
            case NOTE -> 5;
        };
    }

    private static Component categoryLabel(Category category) {
        return Component.translatable(
                switch (category) {
                    case PROFILE -> "friendai.menu.memory.category.profile";
                    case PREFERENCE -> "friendai.menu.memory.category.preference";
                    case PLACE -> "friendai.menu.memory.category.place";
                    case PROMISE -> "friendai.menu.memory.category.promise";
                    case NOTE -> "friendai.menu.memory.category.note";
                });
    }

    private static int categoryColor(Category category) {
        return Ui.PALETTE[category.ordinal() % Ui.PALETTE.length];
    }

    private static int roleColor(MemoryView.Role role) {
        return switch (role) {
            case OWNER -> Ui.GOOD;
            case TRUSTED -> Ui.ACCENT;
            case GUEST -> Ui.DIM;
            case WORLD -> Ui.PURPLE;
        };
    }

    private static String roleKey(MemoryView.Role role) {
        return switch (role) {
            case OWNER -> "friendai.menu.memory.role.owner";
            case TRUSTED -> "friendai.menu.memory.role.trusted";
            case GUEST -> "friendai.menu.memory.role.guest";
            case WORLD -> "friendai.menu.memory.world";
        };
    }

    private static Component groupName(MemoryView.Group group) {
        return switch (group.role()) {
            case OWNER -> Component.translatable("friendai.menu.memory.you", group.name());
            case WORLD -> Component.translatable("friendai.menu.memory.world");
            default -> Component.literal(group.name());
        };
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        Optional<MemoryView> view = model.view();
        if (view.isEmpty()) {
            return;
        }
        drawSidebar(g, font, view.get(), mouseX, mouseY);
        if (model.personaSelected()) {
            drawPersona(g, font, view.get());
            drawStatus(g, font, top, height);
            return;
        }
        if (model.transcriptSelected()) {
            drawTranscriptHeader(g, font);
            drawTranscript(g, font);
            drawStatus(g, font, top, height);
            return;
        }
        model.group().ifPresent(group -> drawHeader(g, font, view.get(), group));
        if (!view.get().enabled()) {
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.memory.error.disabled"),
                    listLeft,
                    listTop + 4,
                    Ui.BAD);
        } else {
            drawFacts(g, font);
        }
        drawStatus(g, font, top, height);
    }

    private void drawSidebar(GuiGraphicsExtractor g, Font font, MemoryView view, int mouseX, int mouseY) {
        Ui.card(g, sideLeft, sideTop, sideWidth, sideHeight, Ui.CARD, Ui.BORDER);
        List<MemoryView.Group> groups = view.groups();
        reveal(sideRows, groupsView, sideTop + 1, sideTop + sideHeight - 1);
        groupsView.begin(
                g, sideLeft + 1, sideTop + 1, sideWidth - 2, sideHeight - 2, (groups.size() + 2) * GROUP_ROW + 2);
        int y = groupsView.top() + 1;
        int index = 0;
        if (groupsView.visible(y, GROUP_ROW)) {
            boolean current = model.personaSelected();
            boolean hot = groupsView.contains(mouseX, mouseY) && mouseY >= y && mouseY < y + GROUP_ROW;
            if (current) {
                g.fill(sideLeft + 1, y, sideLeft + sideWidth - 1, y + GROUP_ROW, Ui.CARD_HOVER);
                g.fill(sideLeft + 1, y, sideLeft + 3, y + GROUP_ROW, Ui.ACCENT);
            } else if (hot) {
                g.fill(sideLeft + 1, y, sideLeft + sideWidth - 1, y + GROUP_ROW, Ui.CARD_HOVER);
            }
            Ui.dot(g, sideLeft + 8, y + GROUP_ROW / 2 - 2, 4, Ui.PURPLE);
            Ui.text(
                    g,
                    font,
                    Ui.clip(
                            font,
                            Component.translatable("friendai.menu.description.title")
                                    .getString(),
                            sideWidth - 16 - 8),
                    sideLeft + 16,
                    y + (GROUP_ROW - font.lineHeight) / 2 + 1,
                    current ? Ui.TEXT : Ui.DIM);
        }
        placeSideRow(index++, y);
        y += GROUP_ROW;
        if (groupsView.visible(y, GROUP_ROW)) {
            boolean current = model.transcriptSelected();
            boolean hot = groupsView.contains(mouseX, mouseY) && mouseY >= y && mouseY < y + GROUP_ROW;
            if (current) {
                g.fill(sideLeft + 1, y, sideLeft + sideWidth - 1, y + GROUP_ROW, Ui.CARD_HOVER);
                g.fill(sideLeft + 1, y, sideLeft + 3, y + GROUP_ROW, Ui.ACCENT);
            } else if (hot) {
                g.fill(sideLeft + 1, y, sideLeft + sideWidth - 1, y + GROUP_ROW, Ui.CARD_HOVER);
            }
            Ui.dot(g, sideLeft + 8, y + GROUP_ROW / 2 - 2, 4, Ui.ACCENT);
            String count = String.valueOf(view.transcript().size());
            int nameWidth = sideWidth - 16 - 8 - font.width(count) - 6;
            Ui.text(
                    g,
                    font,
                    Ui.clip(
                            font,
                            Component.translatable("friendai.menu.transcript.title")
                                    .getString(),
                            nameWidth),
                    sideLeft + 16,
                    y + (GROUP_ROW - font.lineHeight) / 2 + 1,
                    current ? Ui.TEXT : Ui.DIM);
            Ui.text(
                    g,
                    font,
                    count,
                    sideLeft + sideWidth - 8 - font.width(count),
                    y + (GROUP_ROW - font.lineHeight) / 2 + 1,
                    Ui.DIM);
        }
        placeSideRow(index++, y);
        y += GROUP_ROW;
        String selected = model.group().map(MemoryView.Group::key).orElse("");
        for (MemoryView.Group group : groups) {
            if (groupsView.visible(y, GROUP_ROW)) {
                boolean current = group.key().equals(selected);
                boolean hot = groupsView.contains(mouseX, mouseY) && mouseY >= y && mouseY < y + GROUP_ROW;
                if (current) {
                    g.fill(sideLeft + 1, y, sideLeft + sideWidth - 1, y + GROUP_ROW, Ui.CARD_HOVER);
                    g.fill(sideLeft + 1, y, sideLeft + 3, y + GROUP_ROW, Ui.ACCENT);
                } else if (hot) {
                    g.fill(sideLeft + 1, y, sideLeft + sideWidth - 1, y + GROUP_ROW, Ui.CARD_HOVER);
                }
                Ui.dot(g, sideLeft + 8, y + GROUP_ROW / 2 - 2, 4, roleColor(group.role()));
                String count = String.valueOf(group.count());
                int nameWidth = sideWidth - 8 - 8 - 6 - font.width(count) - 8;
                Ui.text(
                        g,
                        font,
                        Ui.clip(font, groupName(group).getString(), nameWidth),
                        sideLeft + 16,
                        y + (GROUP_ROW - font.lineHeight) / 2 + 1,
                        current ? Ui.TEXT : Ui.DIM);
                Ui.text(
                        g,
                        font,
                        count,
                        sideLeft + sideWidth - 8 - font.width(count),
                        y + (GROUP_ROW - font.lineHeight) / 2 + 1,
                        Ui.DIM);
                if (group.online() && group.role() != MemoryView.Role.WORLD) {
                    Ui.dot(g, sideLeft + sideWidth - 6, y + 2, 3, Ui.GOOD);
                }
            }
            placeSideRow(index++, y);
            y += GROUP_ROW;
        }
        groupsView.end(g);
    }

    private void drawHeader(GuiGraphicsExtractor g, Font font, MemoryView view, MemoryView.Group group) {
        int limit = group.role() == MemoryView.Role.WORLD
                ? view.limits().maxWorldFacts()
                : view.limits().maxFactsPerPlayer();
        int right = (trust.visible ? trustX : clearX) - GAP;
        int y = sideTop + (ROW - font.lineHeight) / 2;
        String name = groupName(group).getString();
        String counter = group.count() + "/" + limit;
        Component role = Component.translatable(roleKey(group.role()));
        int badgeWidth = group.role() == MemoryView.Role.WORLD ? 0 : Ui.badgeWidth(font, role.getString());
        int counterWidth = font.width(counter);
        int nameWidth = Math.max(20, right - headLeft - badgeWidth - counterWidth - 12);
        String shown = Ui.clip(font, name, nameWidth);
        Ui.text(g, font, shown, headLeft, y, Ui.TEXT);
        int x = headLeft + font.width(shown) + 6;
        if (badgeWidth > 0 && x + badgeWidth <= right) {
            Ui.badge(g, font, role.getString(), x, sideTop + 4, roleColor(group.role()));
            x += badgeWidth + 6;
        }
        if (x + counterWidth <= right) {
            boolean full = group.count() >= limit;
            Ui.text(g, font, counter, x, y, full ? Ui.WARN : Ui.DIM);
        }
    }

    private void drawPersona(GuiGraphicsExtractor g, Font font, MemoryView view) {
        int y = sideTop + (ROW - font.lineHeight) / 2;
        Component title = Component.translatable("friendai.menu.description.title");
        Ui.text(g, font, title, headLeft, y, Ui.TEXT);
        if (view.persona().custom()) {
            Component custom = Component.translatable("friendai.menu.description.custom");
            Ui.badge(g, font, custom.getString(), headLeft + font.width(title) + 6, sideTop + 4, Ui.PURPLE);
        }
        String counter = personaBox.getValue().length() + "/" + PersonaText.MAX_LENGTH;
        int counterY = listTop + PERSONA_PRESETS_Y + ROW + 6;
        Ui.text(g, font, counter, headLeft + headWidth - font.width(counter), counterY, Ui.DIM);
    }

    /** Requests the transcript view and scrolls to one stable line id; a missing line shows a bounded notice. */
    void focusTranscript(long lineId) {
        focusTranscriptLine = lineId;
        missingTranscriptLine = -1L;
        model.selectTranscript();
    }

    private void drawTranscriptHeader(GuiGraphicsExtractor g, Font font) {
        int y = sideTop + (ROW - font.lineHeight) / 2;
        Ui.text(g, font, Component.translatable("friendai.menu.transcript.title"), headLeft, y, Ui.TEXT);
        String count = String.valueOf(model.transcript().size());
        int right = clearX - GAP;
        Ui.text(g, font, count, Math.min(right, headLeft + headWidth) - font.width(count), y, Ui.DIM);
    }

    private void rebuildTranscript(Font font, List<MemoryView.TranscriptRow> source, int width) {
        builtTranscriptFor = source;
        List<TranscriptLine> built = new ArrayList<>();
        for (MemoryView.TranscriptRow row : source) {
            List<FormattedCharSequence> lines =
                    font.split(Component.literal(row.text()), Math.max(20, width - 2 * PAD - 8));
            String who = row.companion()
                    ? Component.translatable("friendai.menu.transcript.companion")
                            .getString()
                    : row.playerName();
            built.add(new TranscriptLine(
                    row.id(), who, row.atMillis(), lines, 18 + lines.size() * (font.lineHeight + 1) + 4));
        }
        transcriptRows = built;
    }

    private void drawTranscript(GuiGraphicsExtractor g, Font font) {
        List<MemoryView.TranscriptRow> source = model.transcript();
        if (!source.equals(builtTranscriptFor) || builtTranscriptWidth != listWidth) {
            rebuildTranscript(font, source, listWidth);
            builtTranscriptWidth = listWidth;
        }
        if (source.isEmpty()) {
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.transcript.empty"),
                    listLeft + 2,
                    listTop + 4,
                    Ui.DIM);
            return;
        }
        int total = 0;
        int focusOffset = -1;
        for (TranscriptLine row : transcriptRows) {
            if (focusTranscriptLine > 0 && row.id() == focusTranscriptLine) focusOffset = total;
            total += row.height() + GAP;
        }
        if (focusTranscriptLine > 0) {
            if (focusOffset >= 0) {
                factsView.scrollTo(focusOffset);
                missingTranscriptLine = -1L;
            } else {
                missingTranscriptLine = focusTranscriptLine;
            }
            focusTranscriptLine = -1L;
        }
        if (missingTranscriptLine > 0) {
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.transcript.unavailable", "#" + missingTranscriptLine),
                    listLeft + 2,
                    listTop + listHeight - font.lineHeight - 3,
                    Ui.DIM);
        }
        factsView.begin(g, listLeft, listTop, listWidth, listHeight, total);
        int y = factsView.top();
        int cardWidth = listWidth - 6;
        for (TranscriptLine row : transcriptRows) {
            if (factsView.visible(y, row.height())) {
                Ui.card(g, listLeft, y, cardWidth, row.height(), Ui.CARD, Ui.BORDER);
                int x = listLeft + PAD;
                x += Ui.badge(g, font, Ui.clip(font, row.who(), cardWidth / 2), x, y + 3, Ui.ACCENT) + 5;
                Ui.text(g, font, "#" + row.id(), x, y + 5, Ui.DIM);
                String age = age(System.currentTimeMillis() - row.atMillis());
                Ui.text(g, font, age, listLeft + cardWidth - PAD - font.width(age), y + 5, Ui.DIM);
                int lineY = y + 18;
                for (FormattedCharSequence line : row.lines()) {
                    Ui.text(g, font, line, listLeft + PAD, lineY, Ui.TEXT);
                    lineY += font.lineHeight + 1;
                }
            }
            y += row.height() + GAP;
        }
        factsView.end(g);
    }

    private static String age(long millis) {
        long minutes = Math.max(0, millis) / 60_000;
        if (minutes < 60) return minutes + "m";
        long hours = minutes / 60;
        if (hours < 24) return hours + "h";
        return (hours / 24) + "d";
    }

    private void rebuildRows(
            Font font, List<MemoryView.FactRow> facts, List<MemoryView.PendingRow> pending, int width) {
        builtFor = facts;
        builtPendingFor = pending;
        builtWidth = width;
        List<Row> built = new ArrayList<>();
        for (MemoryView.PendingRow proposal : pending) {
            List<FormattedCharSequence> lines =
                    font.split(Component.literal(proposal.text()), Math.max(20, width - 2 * PAD - 8));
            built.add(new Row(0, null, proposal, lines, 18 + lines.size() * (font.lineHeight + 1) + 4));
        }
        for (MemoryView.FactRow fact : facts) {
            List<FormattedCharSequence> lines =
                    font.split(Component.literal(fact.text()), Math.max(20, width - 2 * PAD - 8));
            built.add(new Row(fact.id(), fact, null, lines, 18 + lines.size() * (font.lineHeight + 1) + 4));
        }
        rows = built;
    }

    private void drawFacts(GuiGraphicsExtractor g, Font font) {
        List<MemoryView.FactRow> facts = model.facts();
        List<MemoryView.PendingRow> pending = model.pending();
        if (!facts.equals(builtFor) || !pending.equals(builtPendingFor) || builtWidth != listWidth) {
            rebuildRows(font, facts, pending, listWidth);
        }
        if (rows.isEmpty()) {
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.memory.empty_group"),
                    listLeft + 2,
                    listTop + 4,
                    Ui.DIM);
            return;
        }
        int total = 0;
        for (Row row : rows) {
            total += row.height() + GAP;
        }
        int selected = model.selected().orElse(-1);
        int selectedPending = model.selectedPending().orElse(-1);
        reveal(factRows, factsView, listTop, listTop + listHeight);
        factsView.begin(g, listLeft, listTop, listWidth, listHeight, total);
        int y = factsView.top();
        int cardWidth = listWidth - 6;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (factsView.visible(y, row.height())) {
                boolean pendingRow = row.pending() != null;
                boolean current = pendingRow ? row.pending().id() == selectedPending : row.factId() == selected;
                Ui.card(
                        g,
                        listLeft,
                        y,
                        cardWidth,
                        row.height(),
                        current ? Ui.CARD_HOVER : Ui.CARD,
                        current ? Ui.ACCENT : Ui.BORDER);
                Category rowCategory =
                        pendingRow ? row.pending().category() : row.fact().category();
                int color = pendingRow ? Ui.WARN : categoryColor(rowCategory);
                g.fill(listLeft, y, listLeft + 3, y + row.height(), color);
                int x = listLeft + PAD;
                x += Ui.badge(g, font, categoryLabel(rowCategory).getString(), x, y + 3, color) + 5;
                Ui.text(g, font, pendingRow ? "?" + row.pending().id() : "#" + row.factId(), x, y + 5, Ui.DIM);
                if (pendingRow) {
                    if (!row.pending().sourceEntryIds().isEmpty()) {
                        String from = Component.translatable("friendai.menu.memory.pending_source")
                                .getString();
                        Ui.text(g, font, from, listLeft + cardWidth - PAD - font.width(from), y + 5, Ui.DIM);
                    }
                } else if (!row.fact().authorName().isEmpty()) {
                    String from = Component.translatable(
                                    "friendai.menu.memory.from", row.fact().authorName())
                            .getString();
                    from = Ui.clip(font, from, cardWidth / 2);
                    Ui.text(g, font, from, listLeft + cardWidth - PAD - font.width(from), y + 5, Ui.DIM);
                }
                int lineY = y + 18;
                for (FormattedCharSequence line : row.lines()) {
                    Ui.text(g, font, line, listLeft + PAD, lineY, Ui.TEXT);
                    lineY += font.lineHeight + 1;
                }
            }
            placeFactRow(i, y, row.height());
            y += row.height() + GAP;
        }
        factsView.end(g);
    }

    private void drawStatus(GuiGraphicsExtractor g, Font font, int top, int height) {
        Optional<MenuStatus> status = model.status();
        if (status.isEmpty()) {
            return;
        }
        Component message = Components.of(status.get().message());
        int color = status.get().ok() ? Ui.GOOD : Ui.BAD;
        int y = top + height - LINE;
        g.enableScissor(headLeft, y, headLeft + headWidth, y + LINE + 2);
        Ui.text(g, font, message, headLeft, y + 1, color);
        g.disableScissor();
    }

    /**
     * Keeps a row reached with the keyboard inside its list, so Tab can walk the whole page without a wheel. The row
     * keeps its own top across scrolling; {@link FocusRow#place} clips only what the pointer and the ring see.
     */
    private void reveal(List<FocusRow> widgets, ScrollView view, int viewTop, int viewBottom) {
        if (host == null) {
            return;
        }
        // Only the keyboard pulls a focused row into view: a wheel turn after a click must not be undone.
        if (!Minecraft.getInstance().getLastInputType().isKeyboard()) {
            return;
        }
        GuiEventListener focused = host.focused();
        if (focused == null) {
            return;
        }
        int index = widgets.indexOf(focused);
        if (index < 0) {
            return;
        }
        FocusRow row = widgets.get(index);
        // A row taller than the viewport only scrolls its top in; chasing its bottom would fight the next frame.
        if (row.rowTop() < viewTop) {
            view.nudge(row.rowTop() - viewTop);
        } else if (row.rowHeight() <= viewBottom - viewTop && row.rowBottom() > viewBottom) {
            view.nudge(row.rowBottom() - viewBottom);
        }
    }

    /** Puts a sidebar row on its line; scrolling only clips it, the row keeps its own position for focus. */
    private void placeSideRow(int index, int y) {
        if (index < sideRows.size()) {
            sideRows.get(index).place(sideLeft, y, sideWidth, GROUP_ROW, sideTop + 1, sideTop + sideHeight - 1);
        }
    }

    private void placeFactRow(int index, int y, int height) {
        if (index < factRows.size()) {
            factRows.get(index).place(listLeft, y, listWidth, height, listTop, listTop + listHeight);
        }
    }

    /** Wraps the facts into rows before the row widgets are matched to them; the same work render would do. */
    private void refreshRows() {
        List<MemoryView.FactRow> facts = model.facts();
        List<MemoryView.PendingRow> pending = model.pending();
        if (!facts.equals(builtFor) || !pending.equals(builtPendingFor) || builtWidth != listWidth) {
            rebuildRows(font, facts, pending, listWidth);
        }
    }

    /** Adds one focus widget the first time a row appears; the pool never shrinks, unused rows just go quiet. */
    private void ensureRows() {
        List<MemoryView.Group> groups = model.view().map(MemoryView::groups).orElse(List.of());
        while (sideRows.size() < 2 + groups.size()) {
            // The new row's own index is the current size; the first two rows are the description and transcript.
            int index = sideRows.size();
            sideRows.add(host.add(new FocusRow(Component.empty(), () -> selectGroup(index)).withRingWidth(sideWidth)));
        }
        while (factRows.size() < rows.size()) {
            int index = factRows.size();
            factRows.add(host.add(new FocusRow(Component.empty(), () -> selectFact(index))
                    .withRingWidth(Math.max(1, listWidth - 6))));
        }
        updateRows();
    }

    /** Tells every row widget whether its row is on this page and what the narrator should read for it. */
    private void updateRows() {
        List<MemoryView.Group> groups = model.view().map(MemoryView::groups).orElse(List.of());
        // Before the first snapshot arrives the page draws nothing, so no row may be a Tab stop with no position.
        boolean haveView = model.view().isPresent();
        for (int i = 0; i < sideRows.size(); i++) {
            FocusRow row = sideRows.get(i);
            boolean used = haveView && i < 2 + groups.size();
            row.visible = used;
            row.active = used;
            if (used && i >= 2) {
                row.setMessage(groupName(groups.get(i - 2)));
            }
        }
        // A disabled page shows an error instead of the list, so its old rows must stop being Tab stops.
        boolean facts = model.view().map(MemoryView::enabled).orElse(false)
                && !model.personaSelected()
                && !model.transcriptSelected();
        for (int i = 0; i < factRows.size(); i++) {
            FocusRow row = factRows.get(i);
            boolean used = facts && i < rows.size();
            row.visible = used;
            row.active = used;
            if (used) {
                Row modelRow = rows.get(i);
                row.setMessage(Component.literal(
                        modelRow.pending() != null
                                ? modelRow.pending().text()
                                : modelRow.fact().text()));
            }
        }
    }

    /** A sidebar row was activated: 0 is the description, 1 the transcript, the rest are the groups. */
    private void selectGroup(int index) {
        model.view().ifPresent(view -> {
            if (index == 0) {
                openPersona();
                return;
            }
            if (index == 1) {
                model.selectTranscript();
                factsView.scroll(1000);
                sync();
                return;
            }
            int group = index - 2;
            if (group < view.groups().size()) {
                model.selectGroup(view.groups().get(group).key());
                factsView.scroll(1000);
                sync();
            }
        });
    }

    private void selectFact(int index) {
        if (index < rows.size()) {
            Row row = rows.get(index);
            if (row.pending() != null) model.selectPending(row.pending().id());
            else model.select(row.factId());
            sync();
        }
    }

    @Override
    public boolean closeOverlay() {
        return presetSelect != null && presetSelect.closeIfOpen();
    }

    @Override
    public void dismissOverlay(double x, double y) {
        if (presetSelect != null && presetSelect.isOpen() && !presetSelect.ownsPointer(x, y)) {
            presetSelect.close();
        }
    }

    @Override
    public boolean scroll(double x, double y, double amount) {
        if (presetSelect != null && presetSelect.scroll(x, y, amount)) {
            return true;
        }
        if (groupsView.contains(x, y)) {
            return groupsView.scroll(amount);
        }
        return factsView.contains(x, y) && factsView.scroll(amount);
    }
}
