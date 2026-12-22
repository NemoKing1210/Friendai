package dev.friendai.client.ui;

import dev.friendai.foundation.diagnostics.LogEntry;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.presentation.companion.LogViewFilter;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

/**
 * The brain log: filter chips per entry kind above colour-coded, timestamped rows. The text can be selected with the
 * mouse (drag, or double-click for a whole entry) and copied with Ctrl+C or the Copy button.
 */
final class LogTab extends StatefulMenuTab {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final int CHIP_HEIGHT = 14;
    private static final int GAP = 4;

    private final Set<LogKind> enabled = EnumSet.allOf(LogKind.class);
    private final ScrollView view = new ScrollView(true);
    private final List<Chip> chips = new ArrayList<>();

    private List<Row> rows = List.of();
    private String rowsKey = "";
    private boolean paused;
    private List<LogEntry> frozen = List.of();
    private FlatButton pauseButton;
    private int chipTop;
    private int chipWidth;
    private EditBox search;
    private FlatButton severityButton;
    private FlatButton bodyButton;
    private FlatButton eventButton;
    private String severityFilter = "";
    private String bodyFilter = "";
    private String eventFilter = "";
    private int bodyIndex = -1;
    private int eventIndex = -1;
    private int filterTop;
    private int detailTop;
    private long pendingJumpId = -1L;
    private static final int DETAIL_HEIGHT = 26;

    private record Chip(LogKind kind, int x, int y, int w) {}

    /** A wrapped line of an entry's text: the {@code [start, end)} range of {@link LogEntry#text()}. */
    private record Span(int start, int end) {}

    private record Row(LogEntry entry, List<Span> lines, int height) {}

    /** A caret position: a character offset into one entry's text. */
    private record Pos(long id, int offset) {}

    private static final int AUTOSCROLL_MAX = 12;

    private Pos anchor;
    private Pos caret;
    private boolean selecting;
    private int textX;
    private int areaTop;
    private int areaBottom;

    private static String kindKey(LogKind kind) {
        return switch (kind) {
            case USER -> "friendai.menu.log.kind.user";
            case ASSISTANT -> "friendai.menu.log.kind.assistant";
            case TOOL_CALL -> "friendai.menu.log.kind.tool_call";
            case TOOL_RESULT -> "friendai.menu.log.kind.tool_result";
            case ERROR -> "friendai.menu.log.kind.error";
            case TASK -> "friendai.menu.log.kind.task";
            case MANUAL -> "friendai.menu.log.kind.manual";
            case PLANNER -> "friendai.menu.log.kind.planner";
            case REQUEST -> "friendai.menu.log.kind.request";
            case RESPONSE -> "friendai.menu.log.kind.response";
        };
    }

    private static int kindColor(LogKind kind) {
        return switch (kind) {
            case USER -> Ui.ACCENT;
            case ASSISTANT -> Ui.GOOD;
            case TOOL_CALL -> Ui.PURPLE;
            case TOOL_RESULT -> Ui.PALETTE[5];
            case ERROR -> Ui.BAD;
            case TASK -> Ui.WARN;
            case MANUAL -> Ui.PALETTE[6];
            case PLANNER -> Ui.PALETTE[5];
            case REQUEST -> Ui.PALETTE[4];
            case RESPONSE -> Ui.PALETTE[2];
        };
    }

    private static String kindName(LogKind kind) {
        return Component.translatable(kindKey(kind)).getString();
    }

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        Font font = host.font();
        int pad = 12;
        Component copy = Component.translatable("friendai.menu.log.copy");
        Component copyPath = Component.translatable("friendai.menu.log.copy_path");
        Component openFolder = Component.translatable("friendai.menu.log.open_folder");
        Component pause = Component.translatable("friendai.menu.log.pause");
        Component resume = Component.translatable("friendai.menu.log.resume");
        int copyWidth = font.width(copy) + pad;
        int pathWidth = font.width(copyPath) + pad;
        int openWidth = font.width(openFolder) + pad;
        int pauseWidth = Math.max(font.width(pause), font.width(resume)) + pad;
        int x = left + width;
        x -= copyWidth;
        host.add(new FlatButton(x, top, copyWidth, CHIP_HEIGHT, copy, Ui.ACCENT, this::copy));
        x -= GAP + pathWidth;
        host.add(new FlatButton(
                x,
                top,
                pathWidth,
                CHIP_HEIGHT,
                copyPath,
                Ui.DIM,
                () -> dev.friendai.client.ui.LogFolder.copy(dev.friendai.client.ui.LogFolder.currentRoot())));
        x -= GAP + openWidth;
        host.add(new FlatButton(
                x,
                top,
                openWidth,
                CHIP_HEIGHT,
                openFolder,
                Ui.DIM,
                () -> dev.friendai.client.ui.LogFolder.open(dev.friendai.client.ui.LogFolder.currentRoot())));
        x -= GAP + pauseWidth;
        pauseButton = host.add(new FlatButton(x, top, pauseWidth, CHIP_HEIGHT, pause, Ui.WARN, this::togglePause));
        chipTop = top;
        chipWidth = Math.max(80, x - left - GAP);
        int chipsHeight = layoutChips(font, left, chipTop, chipWidth);
        host.add(new HitArea(left, chipTop, chipWidth, chipsHeight, this::clickChip));
        filterTop = chipTop + chipsHeight + GAP;
        int searchWidth = Math.min(150, Math.max(60, width / 4));
        search = host.add(new EditBox(
                font, left, filterTop, searchWidth, CHIP_HEIGHT, Component.translatable("friendai.menu.log.search")));
        search.setMaxLength(128);
        search.setResponder(ignored -> {
            rowsKey = "";
            anchor = null;
            caret = null;
        });
        int buttonWidth = Math.max(50, (width - searchWidth - 3 * GAP) / 3);
        severityButton = host.add(new FlatButton(
                left + searchWidth + GAP,
                filterTop,
                buttonWidth,
                CHIP_HEIGHT,
                Component.translatable("friendai.menu.log.severity", Component.translatable("friendai.menu.log.all")),
                Ui.DIM,
                this::cycleSeverity));
        bodyButton = host.add(new FlatButton(
                left + searchWidth + GAP * 2 + buttonWidth,
                filterTop,
                buttonWidth,
                CHIP_HEIGHT,
                Component.translatable("friendai.menu.log.body", Component.translatable("friendai.menu.log.all")),
                Ui.DIM,
                this::cycleBody));
        eventButton = host.add(new FlatButton(
                left + searchWidth + GAP * 3 + buttonWidth * 2,
                filterTop,
                buttonWidth,
                CHIP_HEIGHT,
                Component.translatable("friendai.menu.log.event", Component.translatable("friendai.menu.log.all")),
                Ui.DIM,
                this::cycleEvent));
        detailTop = top + height - DETAIL_HEIGHT;
        host.add(new HitArea(left, detailTop, width, DETAIL_HEIGHT, (clickX, clickY) -> clickDetail()));
        int areaTop = filterTop + CHIP_HEIGHT + GAP + 2;
        host.add(new SelectArea(left, areaTop, width, detailTop - GAP - areaTop, new SelectArea.Handler() {
            @Override
            public void press(double x, double y, boolean doubleClick) {
                LogTab.this.press(x, y, doubleClick);
            }

            @Override
            public void drag(double x, double y) {
                if (selecting) {
                    caret = hit(x, y);
                }
            }

            @Override
            public void release() {
                selecting = false;
            }

            @Override
            public boolean key(KeyEvent event) {
                return LogTab.this.key(event);
            }
        }));
    }

    private void press(double x, double y, boolean doubleClick) {
        Pos at = hit(x, y);
        anchor = at;
        caret = at;
        selecting = at != null;
        if (at != null && doubleClick) {
            int index = rowIndex(at.id());
            String text = rows.get(index).entry().text();
            anchor = new Pos(at.id(), 0);
            caret = new Pos(at.id(), text.length());
            selecting = false;
        }
    }

    private boolean key(KeyEvent event) {
        if (event.isCopy()) {
            String text = selectedText();
            if (!text.isEmpty()) {
                Minecraft.getInstance().keyboardHandler.setClipboard(text);
            }
            return true;
        }
        if (event.isSelectAll() && !rows.isEmpty()) {
            Row first = rows.get(0);
            Row last = rows.get(rows.size() - 1);
            anchor = new Pos(first.entry().id(), 0);
            caret = new Pos(last.entry().id(), last.entry().text().length());
            return true;
        }
        return false;
    }

    private int rowIndex(long id) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).entry().id() == id) {
                return i;
            }
        }
        return -1;
    }

    /** The text position under a screen point, clamped to the first and last row; null when the log is empty. */
    private Pos hit(double x, double y) {
        if (rows.isEmpty()) {
            return null;
        }
        Font font = Minecraft.getInstance().font;
        int rowY = view.contentY(y) - 2;
        int rowTop = 0;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            boolean above = i == 0 && rowY < 0;
            if (above || rowY < rowTop + row.height() || i == rows.size() - 1) {
                int line = Math.max(0, Math.min(row.lines().size() - 1, (rowY - rowTop - 2) / (font.lineHeight + 1)));
                Span span = row.lines().get(line);
                String text = row.entry().text();
                int offset = span.start();
                if (x > textX) {
                    String shown = text.substring(span.start(), span.end());
                    offset += Math.min(
                            shown.length(),
                            font.getSplitter().plainIndexAtWidth(shown, (int) (x - textX), Style.EMPTY));
                }
                return new Pos(row.entry().id(), offset);
            }
            rowTop += row.height();
        }
        return null;
    }

    private int compare(Pos a, Pos b) {
        int byRow = Integer.compare(rowIndex(a.id()), rowIndex(b.id()));
        return byRow != 0 ? byRow : Integer.compare(a.offset(), b.offset());
    }

    private String selectedText() {
        if (anchor == null || caret == null || rowIndex(anchor.id()) < 0 || rowIndex(caret.id()) < 0) {
            return "";
        }
        Pos from = compare(anchor, caret) <= 0 ? anchor : caret;
        Pos to = from == anchor ? caret : anchor;
        int first = rowIndex(from.id());
        int last = rowIndex(to.id());
        StringBuilder out = new StringBuilder();
        for (int i = first; i <= last; i++) {
            String text = rows.get(i).entry().text();
            int start = i == first ? Math.min(from.offset(), text.length()) : 0;
            int end = i == last ? Math.min(to.offset(), text.length()) : text.length();
            if (end <= start && first != last) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append('\n');
            }
            if (end > start) {
                out.append(text, start, end);
            }
        }
        return out.toString();
    }

    private LogViewFilter filter() {
        return new LogViewFilter(
                enabled,
                bodyFilter,
                severityFilter,
                eventFilter,
                search == null ? "" : search.getValue(),
                0L,
                Long.MAX_VALUE);
    }

    /** A stable key for one filter value, so a fresh filter object with the same fields still hits the cache. */
    private static String filterKey(dev.friendai.presentation.companion.LogViewFilter filter) {
        return filter.kinds() + "|" + filter.companion() + "|" + filter.severity() + "|" + filter.event() + "|"
                + filter.query() + "|" + filter.fromMillis() + "|" + filter.toMillis();
    }

    /** The filtered entries, reused for the rest of the frame: the same pass feeds layout, drawing and selection. */
    private List<LogEntry> frameEntries;

    private String frameKey;

    private List<LogEntry> visibleEntries() {
        if (paused) return frozen;
        // The filter and the buffer's newest id decide the view, so one pass per frame serves every caller; the
        // previous code rescanned the whole buffer twice a frame and rebuilt the chip layout unconditionally.
        String key = filterKey(filter()) + ":" + state.log().lastId();
        if (frameEntries == null || !key.equals(frameKey)) {
            frameEntries = state.log().view(filter());
            frameKey = key;
        }
        return frameEntries;
    }

    private void togglePause() {
        paused = !paused;
        frozen = paused ? List.copyOf(state.log().view(filter())) : List.of();
        if (pauseButton != null) {
            pauseButton.setMessage(
                    Component.translatable(paused ? "friendai.menu.log.resume" : "friendai.menu.log.pause"));
        }
    }

    private void cycleSeverity() {
        severityFilter = switch (severityFilter) {
            case "" -> "ERROR";
            case "ERROR" -> "WARN";
            case "WARN" -> "INFO";
            case "INFO" -> "DEBUG";
            default -> "";
        };
        rowsKey = "";
        anchor = null;
        caret = null;
        updateFilterLabels();
    }

    private void cycleBody() {
        List<String> bodies = state.log().companions(enabled);
        if (bodies.isEmpty()) {
            bodyFilter = "";
            bodyIndex = -1;
        } else {
            bodyIndex = (bodyIndex + 1) % (bodies.size() + 1);
            bodyFilter = bodyIndex >= bodies.size() ? "" : bodies.get(bodyIndex);
        }
        rowsKey = "";
        anchor = null;
        caret = null;
        updateFilterLabels();
    }

    private void cycleEvent() {
        List<String> events = state.log().events(enabled);
        if (events.isEmpty()) {
            eventFilter = "";
            eventIndex = -1;
        } else {
            eventIndex = (eventIndex + 1) % (events.size() + 1);
            eventFilter = eventIndex >= events.size() ? "" : events.get(eventIndex);
        }
        rowsKey = "";
        anchor = null;
        caret = null;
        updateFilterLabels();
    }

    private void updateFilterLabels() {
        if (severityButton != null) {
            severityButton.setMessage(Component.translatable(
                    "friendai.menu.log.severity",
                    severityFilter.isEmpty()
                            ? Component.translatable("friendai.menu.log.all")
                            : Component.literal(severityFilter)));
        }
        if (bodyButton != null) {
            Component shown = bodyFilter.isEmpty()
                    ? Component.translatable("friendai.menu.log.all")
                    : Component.literal(bodyFilter.length() > 8 ? bodyFilter.substring(0, 8) : bodyFilter);
            bodyButton.setMessage(Component.translatable("friendai.menu.log.body", shown));
        }
        if (eventButton != null) {
            Component shown = eventFilter.isEmpty()
                    ? Component.translatable("friendai.menu.log.all")
                    : Component.literal(eventFilter.length() > 14 ? eventFilter.substring(0, 14) : eventFilter);
            eventButton.setMessage(Component.translatable("friendai.menu.log.event", shown));
        }
    }

    private LogEntry selectedEntry() {
        if (anchor == null) return null;
        for (LogEntry entry : visibleEntries()) {
            if (entry.id() == anchor.id()) return entry;
        }
        return null;
    }

    private void clickDetail() {
        LogEntry selected = selectedEntry();
        if (selected == null || selected.causeSeq() <= 0L) return;
        state.log().parentOf(selected).ifPresent(parent -> pendingJumpId = parent.id());
    }

    /** Copies the selection, or the whole visible log when nothing is selected. */
    private void copy() {
        String selected = selectedText();
        if (!selected.isEmpty()) {
            Minecraft.getInstance().keyboardHandler.setClipboard(selected);
            return;
        }
        List<String> lines = new ArrayList<>();
        for (LogEntry e : visibleEntries()) {
            StringBuilder line = new StringBuilder();
            line.append('[')
                    .append(TIME.format(Instant.ofEpochMilli(e.timeMillis())))
                    .append("] ")
                    .append(kindName(e.kind()));
            if (!e.severity().isEmpty()) line.append(' ').append(e.severity());
            if (!e.event().isEmpty()) line.append(' ').append(e.event());
            line.append(": ").append(e.text());
            if (!e.companion().isEmpty()) {
                line.append(" | body=")
                        .append(e.companion().length() > 8 ? e.companion().substring(0, 8) : e.companion());
            }
            if (e.plan() > 0L) line.append(" plan=").append(e.plan());
            if (e.task() > 0L) line.append(" task=").append(e.task());
            if (e.causeSeq() > 0L) line.append(" parent=").append(e.causeSeq());
            lines.add(line.toString());
        }
        Minecraft.getInstance().keyboardHandler.setClipboard(String.join("\n", lines));
    }

    /** Places the chips left to right inside the area left of the action buttons; returns the height they take. */
    private int layoutChips(Font font, int left, int top, int width) {
        chips.clear();
        int right = left + Math.max(1, width);
        int x = left;
        int y = top;
        for (LogKind kind : LogKind.values()) {
            int w = font.width(kindName(kind)) + 14;
            if (x + w > right && x > left) {
                x = left;
                y += CHIP_HEIGHT + GAP;
            }
            chips.add(new Chip(kind, x, y, w));
            x += w + GAP;
        }
        return y + CHIP_HEIGHT - top;
    }

    private void drawChips(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY) {
        for (Chip chip : chips) {
            boolean on = enabled.contains(chip.kind());
            boolean hot = mouseX >= chip.x()
                    && mouseX < chip.x() + chip.w()
                    && mouseY >= chip.y()
                    && mouseY < chip.y() + CHIP_HEIGHT;
            int color = kindColor(chip.kind());
            if (on) {
                g.fill(
                        chip.x(),
                        chip.y(),
                        chip.x() + chip.w(),
                        chip.y() + CHIP_HEIGHT,
                        hot ? Ui.alpha(color, 0xE0) : color);
                Ui.text(g, font, kindName(chip.kind()), chip.x() + 6, chip.y() + 3, Ui.ON_WELL);
            } else {
                g.fill(chip.x(), chip.y(), chip.x() + chip.w(), chip.y() + CHIP_HEIGHT, hot ? Ui.CARD_HOVER : Ui.CARD);
                Ui.border(g, chip.x(), chip.y(), chip.w(), CHIP_HEIGHT, Ui.BORDER);
                Ui.text(g, font, kindName(chip.kind()), chip.x() + 6, chip.y() + 3, Ui.DIM);
            }
        }
    }

    private void rebuildRows(Font font, List<LogEntry> entries, int width) {
        String key = entries.size() + ":"
                + (entries.isEmpty() ? 0 : entries.get(entries.size() - 1).id()) + ":"
                + (entries.isEmpty() ? 0 : entries.get(0).id()) + ":" + width;
        if (key.equals(rowsKey)) {
            return;
        }
        rowsKey = key;
        int badgeWidth = 0;
        for (LogKind kind : LogKind.values()) {
            badgeWidth = Math.max(badgeWidth, Ui.badgeWidth(font, kindName(kind)));
        }
        int prefix = font.width("00:00:00") + 6 + badgeWidth + 6;
        List<Row> built = new ArrayList<>();
        for (LogEntry e : entries) {
            List<Span> lines = new ArrayList<>();
            font.getSplitter()
                    .splitLines(
                            e.text(),
                            Math.max(30, width - prefix - 12),
                            Style.EMPTY,
                            false,
                            (style, start, end) -> lines.add(new Span(start, end)));
            if (lines.isEmpty()) {
                lines.add(new Span(0, 0));
            }
            built.add(new Row(e, lines, lines.size() * (font.lineHeight + 1) + 5));
        }
        rows = built;
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        int headerHeight = layoutChips(font, left, chipTop, chipWidth > 0 ? chipWidth : width);
        drawChips(g, font, mouseX, mouseY);
        updateFilterLabels();
        int listTop = filterTop + CHIP_HEIGHT + GAP + 2;
        int listHeight = top + height - listTop - DETAIL_HEIGHT - GAP;
        Ui.well(g, left, listTop, width, listHeight);
        List<LogEntry> entries = visibleEntries();
        if (entries.isEmpty()) {
            rows = List.of();
            rowsKey = "";
            Ui.text(g, font, Component.translatable("friendai.menu.log.empty"), left + 8, listTop + 8, Ui.ON_WELL_DIM);
            drawDetail(g, font, left, width);
            return;
        }
        rebuildRows(font, entries, width - 8);
        int badgeWidth = 0;
        for (LogKind kind : LogKind.values()) {
            badgeWidth = Math.max(badgeWidth, Ui.badgeWidth(font, kindName(kind)));
        }
        int total = 0;
        for (Row row : rows) {
            total += row.height();
        }
        int timeWidth = font.width("00:00:00");
        textX = left + 8 + timeWidth + 6 + badgeWidth + 6;
        areaTop = listTop;
        areaBottom = listTop + listHeight;
        if (selecting) {
            // Dragging past an edge scrolls the log, faster the farther the pointer is, and keeps extending.
            if (mouseY < areaTop) {
                view.nudge(-Math.min(AUTOSCROLL_MAX, 2 + (areaTop - mouseY) / 4));
            } else if (mouseY > areaBottom) {
                view.nudge(Math.min(AUTOSCROLL_MAX, 2 + (mouseY - areaBottom) / 4));
            }
            caret = hit(mouseX, mouseY);
        }
        Pos from = null;
        Pos to = null;
        if (anchor != null
                && caret != null
                && rowIndex(anchor.id()) >= 0
                && rowIndex(caret.id()) >= 0
                && !anchor.equals(caret)) {
            from = compare(anchor, caret) <= 0 ? anchor : caret;
            to = from == anchor ? caret : anchor;
        }
        int firstSelected = from == null ? -1 : rowIndex(from.id());
        int lastSelected = to == null ? -1 : rowIndex(to.id());
        if (pendingJumpId >= 0L) {
            int jump = 0;
            for (Row row : rows) {
                if (row.entry().id() == pendingJumpId) {
                    view.scrollTo(jump);
                    break;
                }
                jump += row.height();
            }
            pendingJumpId = -1L;
        }
        view.begin(g, left + 1, listTop + 1, width - 2, listHeight - 2, total + 4);
        int y = view.top() + 2;
        int index = 0;
        for (Row row : rows) {
            if (view.visible(y, row.height())) {
                int color = kindColor(row.entry().kind());
                if (index % 2 == 1) {
                    g.fill(left + 1, y, left + width - 1, y + row.height(), Ui.alpha(0xFFFFFF, 0x08));
                }
                g.fill(left + 1, y, left + 3, y + row.height(), Ui.alpha(color, 0xC0));
                int x = left + 8;
                Ui.text(g, font, TIME.format(Instant.ofEpochMilli(row.entry().timeMillis())), x, y + 2, Ui.ON_WELL_DIM);
                Ui.badge(g, font, kindName(row.entry().kind()), x + timeWidth + 6, y + 1, color);
                String text = row.entry().text();
                int lineY = y + 2;
                for (Span span : row.lines()) {
                    String line = text.substring(span.start(), span.end());
                    if (index >= firstSelected && index <= lastSelected) {
                        int selStart = index == firstSelected ? Math.max(from.offset(), span.start()) : span.start();
                        int selEnd = index == lastSelected ? Math.min(to.offset(), span.end()) : span.end();
                        if (selEnd > selStart) {
                            int x0 = textX + font.width(text.substring(span.start(), selStart));
                            int x1 = textX + font.width(text.substring(span.start(), selEnd));
                            g.fill(x0, lineY - 1, x1, lineY + font.lineHeight, Ui.alpha(Ui.ACCENT, 0x70));
                        }
                    }
                    Ui.text(
                            g,
                            font,
                            line,
                            textX,
                            lineY,
                            row.entry().kind() == LogKind.ERROR ? Ui.ON_WELL_BAD : Ui.ON_WELL);
                    lineY += font.lineHeight + 1;
                }
            }
            y += row.height();
            index++;
        }
        view.end(g);
        drawDetail(g, font, left, width);
    }

    private void drawDetail(GuiGraphicsExtractor g, Font font, int left, int width) {
        Ui.well(g, left, detailTop, width, DETAIL_HEIGHT);
        LogEntry selected = selectedEntry();
        if (selected == null) {
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.log.detail"),
                    left + 8,
                    detailTop + 8,
                    Ui.ON_WELL_DIM);
            return;
        }
        Component none = Component.translatable("friendai.menu.log.none");
        Component head = Component.translatable(
                "friendai.menu.log.detail_head",
                selected.event().isEmpty() ? none : Component.literal(selected.event()),
                selected.severity().isEmpty() ? none : Component.literal(selected.severity()),
                selected.companion().isEmpty()
                        ? none
                        : Component.literal(
                                selected.companion().length() > 8
                                        ? selected.companion().substring(0, 8)
                                        : selected.companion()),
                selected.plan() > 0L ? Long.toString(selected.plan()) : "-",
                selected.task() > 0L ? Long.toString(selected.task()) : "-");
        Ui.text(g, font, head.getString(), left + 8, detailTop + 3, Ui.ON_WELL);
        if (selected.causeSeq() <= 0L) {
            return;
        }
        boolean available = state.log().parentOf(selected).isPresent();
        Component parent = Component.translatable(
                available ? "friendai.menu.log.parent" : "friendai.menu.log.parent_missing",
                Long.toString(selected.causeSeq()));
        Ui.text(g, font, parent, left + 8, detailTop + 14, available ? Ui.ACCENT : Ui.ON_WELL_DIM);
    }

    private void clickChip(double x, double y) {
        for (Chip chip : chips) {
            if (x >= chip.x() && x < chip.x() + chip.w() && y >= chip.y() && y < chip.y() + CHIP_HEIGHT) {
                if (!enabled.add(chip.kind())) {
                    enabled.remove(chip.kind());
                }
                rowsKey = "";
                anchor = null;
                caret = null;
                return;
            }
        }
    }

    @Override
    public boolean scroll(double x, double y, double amount) {
        return view.contains(x, y) && view.scroll(amount);
    }
}
