package dev.friendai.client.ui;

import dev.friendai.common.Components;
import dev.friendai.execution.history.TaskRecord;
import dev.friendai.execution.queue.RetryPolicy;
import dev.friendai.features.companion.view.TeamPlanView;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.QueueRow;
import dev.friendai.presentation.companion.QueueRows;
import dev.friendai.presentation.companion.TaskArgs;
import dev.friendai.presentation.companion.TaskRecordText;
import dev.friendai.protocol.control.ControlRequest;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Every queued job drawn as a chain: plans and single tasks as groups, each job a node on a vertical line with its
 * tool, arguments, why it waits and what it depends on; the history of finished tasks follows underneath. A history
 * row shows its blocker and next step first, marks text it had to drop, and opens in place to the whole stored text.
 */
final class TasksTab extends StatefulMenuTab {
    private static final int PAD = 8;
    private static final int GAP = 3;
    private static final int RAIL = 14;
    private static final int MAX_NOTE_LINES = 2;
    private static final int MAX_SUMMARY_LINES = 3;
    /** The height of the row's own Retry button, which sits inside the opened row's card. */
    private static final int BUTTON_HEIGHT = 16;

    private final ScrollView view = new ScrollView(false);

    private Host host;
    /** One focus widget per history row, so Tab reaches every row and the narrator reads it. */
    private final List<FocusRow> historyRows = new ArrayList<>();
    /** The rows the focus widgets currently stand for, in history order. */
    private List<TaskRecord> drawnHistory = List.of();
    /** One focus widget per live job row, and the rows the widgets currently stand for. */
    private final List<FocusRow> jobRows = new ArrayList<>();

    private List<QueueRow> drawnJobs = List.of();
    /** The selected job row; its identity is rechecked before an action is sent. */
    private long openJobId = -1L;

    private FlatButton jobPause;
    private FlatButton jobResume;
    private FlatButton jobDefer;
    /** The open history row, by job number: a live refresh keeps it open, a row leaving history closes it. */
    private int openHistoryId = -1;

    private int openLeft;
    private int openWidth;
    private int listTop;
    private int listBottom;
    private HistoryDetail detail;
    /** The Retry button of the opened row, and the row it belongs to, so a moving list cannot misname it. */
    private FlatButton retryButton;

    private TaskRecord retryRow;
    private FlatButton requestButton;
    private TaskRecord requestRow;
    private FlatButton crewStop;
    private boolean crewStopWanted;

    /** The laid-out content and the inputs it was built from; a frame with nothing new reuses it. */
    private List<Block> layout = List.of();

    private CompanionSnapshot layoutFor;
    private int layoutWidth = -1;
    private boolean layoutCrew;
    private int layoutOpen = Integer.MIN_VALUE;
    private long layoutJobOpen = -2L;
    private String layoutNotice = "";
    private Block layoutCrewBlock;

    /**
     * One block of the scrolling content: its height, how to draw it and, for a history row or job node, the row it
     * shows so the focus pool and buttons stay attached to that row.
     */
    private record Block(int height, Painter painter, TaskRecord history, QueueRow job) {
        Block(int height, Painter painter) {
            this(height, painter, null, null);
        }

        Block(int height, Painter painter, TaskRecord history) {
            this(height, painter, history, null);
        }

        Block(int height, Painter painter, QueueRow job) {
            this(height, painter, null, job);
        }
    }

    @FunctionalInterface
    private interface Painter {
        void paint(GuiGraphicsExtractor g, int x, int y, int width);
    }

    /** An opened row's full text, laid out once per width and content and reused while it is unchanged. */
    private record HistoryDetail(int id, int width, String summary, RowText text) {}

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        this.host = host;
        // A rebuild clears the screen's widgets, so every pool is rebuilt from the rows that still exist.
        historyRows.clear();
        jobRows.clear();
        jobPause = null;
        jobResume = null;
        jobDefer = null;
        openJobId = -1;
        retryButton = null;
        crewStop = null;
        // The open-request button is created lazily from the first row that bears a request; a rebuild must forget
        // it too, or syncRequestButton sees a non-null button that the layout no longer owns and the control vanishes.
        requestButton = null;
        requestRow = null;
    }

    @Override
    public void tick() {
        if (host == null) {
            return;
        }
        List<TaskRecord> records =
                state.snapshot().map(CompanionSnapshot::history).orElse(List.of());
        while (historyRows.size() < records.size()) {
            int index = historyRows.size();
            historyRows.add(host.add(new FocusRow(Component.empty(), () -> toggleHistory(index))));
        }
        for (int i = 0; i < historyRows.size(); i++) {
            FocusRow row = historyRows.get(i);
            boolean used = i < records.size();
            row.visible = used;
            row.active = used;
            if (used) {
                TaskRecord record = records.get(i);
                row.setMessage(Component.literal("#" + record.id() + " " + TaskArgs.title(record.toolName())));
            }
        }
        if (records.stream().noneMatch(record -> record.id() == openHistoryId)) {
            openHistoryId = -1;
            detail = null;
        }
        List<QueueRow> jobs = state.snapshot().map(CompanionSnapshot::queue).orElse(List.of()).stream()
                .filter(row -> row.id() > 0)
                .toList();
        while (jobRows.size() < jobs.size()) {
            int index = jobRows.size();
            jobRows.add(host.add(new FocusRow(Component.empty(), () -> toggleJob(index))));
        }
        for (int i = 0; i < jobRows.size(); i++) {
            FocusRow row = jobRows.get(i);
            boolean used = i < jobs.size();
            row.visible = used;
            row.active = used;
            if (used) {
                QueueRow job = jobs.get(i);
                row.setMessage(Component.literal("#" + job.id() + " " + TaskArgs.title(job.tool())));
            }
        }
        QueueRow openJob =
                jobs.stream().filter(row -> row.id() == openJobId).findFirst().orElse(null);
        if (openJob == null) openJobId = -1;
        boolean selectedJob = openJob != null && jobActionable(openJob) && !state.isStale();
        if (jobPause == null) {
            jobPause = host.add(new FlatButton(
                    0,
                    0,
                    0,
                    BUTTON_HEIGHT,
                    Component.translatable("friendai.menu.job.pause"),
                    Ui.WARN,
                    () -> sendJobAction("pause", 0)));
            jobResume = host.add(new FlatButton(
                    0,
                    0,
                    0,
                    BUTTON_HEIGHT,
                    Component.translatable("friendai.menu.job.resume"),
                    Ui.ACCENT,
                    () -> sendJobAction("resume", 0)));
            jobDefer = host.add(new FlatButton(
                    0,
                    0,
                    0,
                    BUTTON_HEIGHT,
                    Component.translatable("friendai.menu.job.defer"),
                    Ui.DIM,
                    () -> sendJobAction("defer", 6_000)));
        }
        for (FlatButton button : List.of(jobPause, jobResume, jobDefer)) {
            button.visible = selectedJob;
            button.active = selectedJob;
        }
        syncRetryButton(records);
        syncRequestButton(records);
        syncCrew();
    }

    /** Keeps the owner's crew plan fresh while the menu is open and offers Stop only for an active plan. */
    private void syncCrew() {
        if (crewStop == null) {
            crewStop = host.add(new FlatButton(
                    0, 0, 0, BUTTON_HEIGHT, Component.translatable("friendai.menu.crew.stop"), Ui.BAD, this::stopCrew));
        }
        boolean supported =
                CompanionRequests.crewSupported() && CompanionRequests.serverSupported() && !state.isStale();
        var model = state.teamPlanTabModel();
        long now = System.currentTimeMillis();
        if (supported && model.due(now, 1000)) {
            long requestId = CompanionRequests.send(new ControlRequest.Team());
            model.beginRequest(requestId, now);
        }
        crewStopWanted = supported && model.view().present() && model.view().active();
        if (!crewStopWanted) {
            crewStop.visible = false;
            crewStop.active = false;
            crewStop.setWidth(0);
        }
    }

    private void stopCrew() {
        long now = System.currentTimeMillis();
        long requestId = CompanionRequests.send(new ControlRequest.StopTeam());
        state.teamPlanTabModel().beginRequest(requestId, now);
    }

    /**
     * Keeps the Retry button pointing at the row the owner opened, and turns it on only when that row is a failed one
     * the peer can retry by name. The button is a real widget, so Tab reaches it and the narrator reads what it does.
     */
    private void syncRetryButton(List<TaskRecord> records) {
        if (retryButton == null) {
            retryButton = host.add(new FlatButton(
                    0,
                    0,
                    0,
                    BUTTON_HEIGHT,
                    Component.translatable("friendai.menu.history.retry"),
                    Ui.ACCENT,
                    this::retryOpen));
        }
        retryRow = records.stream()
                .filter(record -> record.id() == openHistoryId)
                .findFirst()
                .orElse(null);
        boolean retryable = retryRow != null
                && RetryPolicy.retryableOutcome(retryRow.status())
                && CompanionRequests.targetedRetrySupported()
                && CompanionRequests.serverSupported()
                && !state.isStale();
        retryButton.visible = retryable;
        retryButton.active = retryable;
        if (retryable) {
            retryButton.setMessage(
                    Component.translatable("friendai.menu.history.retry_named", TaskArgs.title(retryRow.toolName())));
        }
        if (!retryable) retryButton.setWidth(0);
    }

    private void syncRequestButton(List<TaskRecord> records) {
        if (requestButton == null) {
            requestButton = host.add(new FlatButton(
                    0,
                    0,
                    0,
                    BUTTON_HEIGHT,
                    Component.translatable("friendai.menu.history.open_request"),
                    Ui.ACCENT,
                    this::openRequest));
        }
        requestRow = records.stream()
                .filter(record -> record.id() == openHistoryId && record.sourceRequestId() > 0)
                .findFirst()
                .orElse(null);
        boolean visible = requestRow != null && CompanionRequests.serverSupported() && !state.isStale();
        requestButton.visible = visible;
        requestButton.active = visible;
        if (!visible) requestButton.setWidth(0);
    }

    private void openRequest() {
        if (requestRow == null) return;
        host.openTranscript(requestRow.sourceRequestId());
    }

    /** Sends the retry for the row the owner opened, naming that row rather than whatever started last. */
    private void retryOpen() {
        if (retryRow == null) return;
        CompanionRequests.send(new ControlRequest.RetryJob(retryRow.id(), retryRow.status()));
        // The answer arrives in the row itself; the stale notice must not be read under a different row next time.
        state.clearMenuNotice();
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        var snapshot = state.snapshot();
        if (snapshot.isEmpty()) {
            return;
        }
        CompanionSnapshot s = snapshot.get();
        int contentWidth = width - 6;
        boolean crewAvailable = CompanionRequests.crewSupported();
        String noticeKey = state.menuNotice()
                .map(notice -> notice.jobId() + ":" + notice.message())
                .orElse("");
        if (s != layoutFor
                || contentWidth != layoutWidth
                || crewAvailable != layoutCrew
                || openHistoryId != layoutOpen
                || openJobId != layoutJobOpen
                || !noticeKey.equals(layoutNotice)) {
            // Parsing, wrapping and chipping every queue and history row is the expensive part of this page; it is
            // rebuilt only when the snapshot, width, crew support, opened row or notice actually changed.
            List<Block> built = new ArrayList<>();
            Block crewBlock = crewAvailable ? crewBlock(font, contentWidth) : null;
            if (crewBlock != null) built.add(crewBlock);
            built.add(summaryBlock(font, s, contentWidth));
            addChain(built, font, s.queue(), contentWidth);
            addHistory(built, font, s.history(), contentWidth);
            layout = List.copyOf(built);
            layoutCrewBlock = crewBlock;
            layoutFor = s;
            layoutWidth = contentWidth;
            layoutCrew = crewAvailable;
            layoutOpen = openHistoryId;
            layoutJobOpen = openJobId;
            layoutNotice = noticeKey;
        }
        List<Block> blocks = layout;
        Block crew = layoutCrewBlock;
        drawnHistory = s.history();
        drawnJobs = s.queue().stream().filter(row -> row.id() > 0).toList();
        openLeft = left;
        openWidth = contentWidth;

        int total = 0;
        for (Block block : blocks) {
            total += block.height() + GAP;
        }
        view.begin(g, left, top, width, height, total);
        if (crew != null && crewStop != null && crewStopWanted) {
            crewStop.setWidth(Math.min(80, Math.max(40, contentWidth - 2 * PAD)));
            crewStop.setX(left + contentWidth - crewStop.getWidth() - 4);
            crewStop.setY(view.top() + 5);
            boolean visible = view.visible(view.top(), crew.height());
            crewStop.visible = visible;
            crewStop.active = visible;
        }
        listTop = top;
        listBottom = top + height;
        int y = view.top();
        int historyIndex = 0;
        int jobIndex = 0;
        for (Block block : blocks) {
            if (block.history() != null) {
                placeHistoryRow(historyIndex++, y, block.height());
            }
            if (block.job() != null) {
                placeJobRow(jobIndex++, y, block.height());
            }
            if (view.visible(y, block.height())) {
                block.painter().paint(g, left, y, contentWidth);
            }
            y += block.height() + GAP;
        }
        reveal(top, top + height);
        view.end(g);
    }

    private void placeJobRow(int index, int y, int height) {
        if (index < jobRows.size()) {
            jobRows.get(index)
                    .withRingWidth(Math.max(1, openWidth - RAIL))
                    .place(openLeft + RAIL, y, Math.max(1, openWidth - RAIL), height, listTop, listBottom);
        }
        boolean selected = index < drawnJobs.size() && drawnJobs.get(index).id() == openJobId;
        if (!selected || jobPause == null) return;
        int x = openLeft + RAIL + PAD;
        int available = Math.max(60, openWidth - RAIL - 2 * PAD);
        int each = Math.max(30, (available - 8) / 3);
        int by = y + height - BUTTON_HEIGHT - 4;
        jobPause.setWidth(each);
        jobPause.setX(x);
        jobPause.setY(by);
        jobResume.setWidth(each);
        jobResume.setX(x + each + 4);
        jobResume.setY(by);
        jobDefer.setWidth(each);
        jobDefer.setX(x + (each + 4) * 2);
        jobDefer.setY(by);
    }

    private void toggleJob(int index) {
        if (index >= drawnJobs.size()) return;
        long id = drawnJobs.get(index).id();
        openJobId = openJobId == id ? -1 : id;
    }

    private void sendJobAction(String action, long delay) {
        var snapshot = state.snapshot().orElse(null);
        CompanionId companion = state.shownCompanionId().orElse(null);
        QueueRow expected = drawnJobs.stream()
                .filter(row -> row.id() == openJobId)
                .findFirst()
                .orElse(null);
        if (snapshot == null || companion == null || expected == null) return;
        var request = jobRequest(snapshot, companion, expected, action, delay);
        if (request != null) CompanionRequests.send(request);
    }

    /**
     * Builds a job hold request only when the snapshot still lists the exact row the owner clicked, by identity,
     * tool and state, so a click on a vanished or replaced row never acts on a different job or sibling body.
     */
    static ControlRequest.QueueJobEdit jobRequest(
            CompanionSnapshot snapshot, CompanionId companion, QueueRow expected, String action, long delay) {
        if (snapshot == null || companion == null || expected == null || expected.id() <= 0) return null;
        QueueRow live = snapshot.queue().stream()
                .filter(row -> row.id() == expected.id())
                .filter(row -> row.tool().equals(expected.tool()))
                .filter(row -> row.state().equals(expected.state()))
                .findFirst()
                .orElse(null);
        if (live == null) return null;
        return new ControlRequest.QueueJobEdit(live.id(), companion, live.tool(), live.state(), action, delay);
    }

    private static boolean jobActionable(QueueRow row) {
        return row.state().equals("ready")
                || row.state().equals("blocked")
                || row.state().equals("running");
    }

    private void placeHistoryRow(int index, int y, int height) {
        if (index < historyRows.size()) {
            historyRows
                    .get(index)
                    .withRingWidth(Math.max(1, openWidth))
                    .place(openLeft, y, openWidth, height, listTop, listBottom);
        }
        boolean hasRetry = retryButton != null
                && retryRow != null
                && index < drawnHistory.size()
                && drawnHistory.get(index).id() == retryRow.id();
        boolean hasRequest = requestButton != null
                && requestRow != null
                && index < drawnHistory.size()
                && drawnHistory.get(index).id() == requestRow.id();
        if (!hasRetry && !hasRequest) return;
        // The buttons sit in the band the opened row keeps below its own text, so they act on the row they name.
        int textHeight = height - (BUTTON_HEIGHT + 6) - answerHeight();
        int width = Math.min(openWidth - 2 * PAD, Math.max(60, openWidth / 2));
        if (hasRetry) {
            retryButton.setWidth(hasRequest ? Math.max(40, (width - 4) / 2) : width);
            retryButton.setX(openLeft + PAD);
            retryButton.setY(y + textHeight + 2);
        } else if (retryButton != null) {
            retryButton.setWidth(0);
        }
        if (hasRequest) {
            requestButton.setWidth(hasRetry ? Math.max(40, (width - 4) / 2) : width);
            requestButton.setX(hasRetry ? openLeft + PAD + retryButton.getWidth() + 4 : openLeft + PAD);
            requestButton.setY(y + textHeight + 2);
        } else if (requestButton != null) {
            requestButton.setWidth(0);
        }
    }

    /** Keeps a row reached with the keyboard inside the list, so Tab can walk every history row without a wheel. */
    private void reveal(int viewTop, int viewBottom) {
        if (host == null || !Minecraft.getInstance().getLastInputType().isKeyboard()) {
            return;
        }
        GuiEventListener focused = host.focused();
        if (focused == null) {
            return;
        }
        int index = historyRows.indexOf(focused);
        if (index < 0) {
            return;
        }
        FocusRow row = historyRows.get(index);
        if (row.rowTop() < viewTop) {
            view.nudge(row.rowTop() - viewTop);
        } else if (row.rowHeight() <= viewBottom - viewTop && row.rowBottom() > viewBottom) {
            view.nudge(row.rowBottom() - viewBottom);
        }
    }

    /** Opens one row to its full stored text, or closes it when it is already open. */
    private void toggleHistory(int index) {
        if (index >= drawnHistory.size()) {
            return;
        }
        int id = drawnHistory.get(index).id();
        openHistoryId = openHistoryId == id ? -1 : id;
        detail = null;
    }

    /** A compact owner-only panel with the active or most recent plan counts and its bounded receipt rows. */
    private Block crewBlock(Font font, int width) {
        TeamPlanView model = state.teamPlanTabModel().view();
        int inner = width - 2 * PAD;
        String summary;
        if (!state.teamPlanTabModel().errorKey().isEmpty()) {
            summary = Component.translatable("friendai.menu.crew.error").getString();
        } else if (!model.present()) {
            summary = Component.translatable("friendai.menu.crew.empty").getString();
        } else if (model.active()) {
            summary = Component.translatable(
                            "friendai.menu.crew.active",
                            model.workers(),
                            model.verified(),
                            model.requested(),
                            model.remaining())
                    .getString();
        } else {
            summary = Component.translatable(
                            "friendai.menu.crew.finished",
                            model.workers(),
                            model.verified(),
                            model.requested(),
                            model.blocked())
                    .getString();
        }
        List<String> rowTexts = new ArrayList<>();
        for (TeamPlanView.Row row : model.rows()) {
            if (rowTexts.size() >= TeamPlanView.MAX_ROWS) break;
            Component stateLabel = Component.translatable(stateKey(row.state()));
            String text = row.itemId().isBlank()
                    ? Component.translatable("friendai.menu.crew.row_state", row.worker(), stateLabel)
                            .getString()
                    : Component.translatable(
                                    "friendai.menu.crew.row",
                                    row.worker(),
                                    row.itemId(),
                                    row.verified(),
                                    row.requested(),
                                    stateLabel)
                            .getString();
            rowTexts.add(text);
        }
        int height = 24 + font.lineHeight + rowTexts.size() * (font.lineHeight + 1) + 6;
        return new Block(height, (g, x, y, w) -> {
            Ui.card(g, x, y, w, height);
            Ui.heading(g, font, Component.translatable("friendai.menu.crew"), x + PAD, y + 6, Math.max(20, inner - 86));
            Ui.text(g, font, Ui.clip(font, summary, inner), x + PAD, y + 20, Ui.DIM);
            int rowY = y + 20 + font.lineHeight + 2;
            for (String text : rowTexts) {
                Ui.text(g, font, Ui.clip(font, text, inner), x + PAD, rowY, Ui.TEXT);
                rowY += font.lineHeight + 1;
            }
        });
    }

    private static String stateKey(String state) {
        return switch (state) {
            case "running" -> "friendai.menu.crew.state.running";
            case "queued" -> "friendai.menu.crew.state.queued";
            case "blocked" -> "friendai.menu.crew.state.blocked";
            case "partial" -> "friendai.menu.crew.state.partial";
            default -> "friendai.menu.crew.state.done";
        };
    }

    private static Block summaryBlock(Font font, CompanionSnapshot s, int width) {
        String text = s.present() ? s.currentTask() : "";
        int inner = width - 2 * PAD;
        int height = 22 + QueuePanel.draw(null, font, text, 0, 0, inner) + 4;
        return new Block(height, (g, x, y, w) -> {
            Ui.card(g, x, y, w, height);
            Ui.heading(g, font, Component.translatable("friendai.menu.activity"), x + PAD, y + 6, inner);
            QueuePanel.draw(g, font, text, x + PAD, y + 20, inner);
        });
    }

    private void addChain(List<Block> blocks, Font font, List<QueueRow> rows, int width) {
        blocks.add(new Block(
                12, (g, x, y, w) -> Ui.heading(g, font, Component.translatable("friendai.menu.chain"), x, y, w)));
        if (rows.isEmpty()) {
            blocks.add(new Block(
                    14,
                    (g, x, y, w) -> Ui.text(
                            g, font, Component.translatable("friendai.menu.activity.idle"), x + 2, y + 2, Ui.DIM)));
            return;
        }
        int index = 0;
        while (index < rows.size()) {
            long plan = rows.get(index).planId();
            int end = index;
            while (end < rows.size() && rows.get(end).planId() == plan) {
                end++;
            }
            List<QueueRow> group = rows.subList(index, end);
            blocks.add(groupHeader(font, group));
            for (int i = 0; i < group.size(); i++) {
                QueueRow row = group.get(i);
                boolean open = row.id() > 0 && row.id() == openJobId && jobActionable(row);
                blocks.add(node(font, row, i == 0, i == group.size() - 1, width, open));
            }
            index = end;
        }
        if (rows.size() >= QueueRows.MAX_ROWS) {
            blocks.add(new Block(
                    14,
                    (g, x, y, w) -> Ui.text(
                            g,
                            font,
                            Component.translatable("friendai.menu.chain.more", QueueRows.MAX_ROWS),
                            x + 2,
                            y + 2,
                            Ui.DIM)));
        }
    }

    private static Block groupHeader(Font font, List<QueueRow> group) {
        QueueRow first = group.getFirst();
        boolean direct = first.planId() == 0;
        // A structured plan's synthetic row carries the cursor's real step progress; a flat plan keeps counting the
        // rows it actually ran, so a conditional plan at step 3 of 5 shows 3/5 instead of 0/1.
        boolean measured = !direct && first.hasProgress();
        long done = measured
                ? first.progressDone()
                : group.stream()
                        .filter(r -> r.state().equals("done") || r.state().equals("skipped"))
                        .count();
        long total = measured ? first.progressTotal() : group.size();
        int color = direct ? Ui.ACCENT : planColor(first.planStatus());
        return new Block(26, (g, x, y, w) -> {
            Ui.card(g, x, y, w, 26);
            g.fill(x, y, x + 3, y + 26, color);
            Component title = direct
                    ? Component.translatable("friendai.menu.chain.direct")
                    : Component.literal(first.planGoal().isBlank() ? "#" + first.planId() : first.planGoal());
            int badgeWidth = 0;
            if (!direct) {
                Component status = Component.translatable(planKey(first.planStatus()));
                badgeWidth = Ui.badgeWidth(font, status.getString());
                Ui.badge(g, font, status.getString(), x + w - badgeWidth - 5, y + 3, color);
            }
            Ui.text(
                    g,
                    font,
                    Ui.clip(font, title.getString(), w - badgeWidth - 2 * PAD - 6),
                    x + PAD + 2,
                    y + 5,
                    Ui.TEXT);
            String progress = Component.translatable("friendai.menu.chain.progress", done, total)
                    .getString();
            Ui.text(g, font, progress, x + PAD + 2, y + 15, Ui.DIM);
            int barX = x + PAD + 2 + font.width(progress) + 6;
            Ui.bar(g, barX, y + 16, Math.max(10, x + w - PAD - barX), 5, total <= 0 ? 0f : done / (float) total, color);
        });
    }

    /**
     * The row's note as a translatable component when the server sent a structured note, so a non-English client reads
     * it in its own language; otherwise the English sentence, humanized. Null when there is nothing to show.
     */
    private static Component noteComponent(QueueRow row) {
        dev.friendai.presentation.companion.QueueNote message = row.noteMessage();
        String structured = "";
        if (message != null && message.present() && !message.key().isBlank()) {
            Object[] args = message.args().toArray();
            // If the client has no translation for the key, Component falls back to the key itself; prefer the English
            // fallback in that case so an older or partial locale still reads a sentence.
            String translated = Component.translatable(message.key(), args).getString();
            structured = translated.equals(message.key())
                    ? (message.fallback().isBlank() ? "" : TaskChips.humanize(message.fallback()))
                    : translated;
        }
        // The structured reason and the English remainder are different facts — a failure the row already had, a
        // plan's progress — so both are shown instead of the structured note replacing the rest of the line.
        String remainder = remainder(row, structured);
        String text =
                structured.isBlank() ? remainder : remainder.isBlank() ? structured : structured + "; " + remainder;
        return text.isBlank() ? null : Component.literal(text);
    }

    /** The part of the row's note the structured message does not already say. */
    private static String remainder(QueueRow row, String structured) {
        String note = row.note();
        if (note.isBlank()) return "";
        if (structured.isBlank()) return TaskChips.humanize(note);
        String humanized = TaskChips.humanize(note);
        String fallback = row.noteMessage() == null ? "" : row.noteMessage().fallback();
        for (String already : new String[] {structured, fallback}) {
            if (already.isBlank()) continue;
            String human = TaskChips.humanize(already);
            if (humanized.equals(human)) return "";
            if (humanized.startsWith(human)) {
                String rest = humanized.substring(human.length()).replaceFirst("^[;,:\\s]+", "");
                if (!rest.isBlank()) return rest;
            }
        }
        return humanized;
    }

    private static Block node(Font font, QueueRow row, boolean first, boolean last, int width, boolean open) {
        int cardX = RAIL;
        int textWidth = width - cardX - 2 * PAD;
        Component noteText = noteComponent(row);
        List<FormattedCharSequence> note =
                noteText == null ? List.of() : limit(font.split(noteText, textWidth), MAX_NOTE_LINES);
        String meta = meta(row);
        TaskChips chips = TaskChips.of(font, row.args(), textWidth);
        int chipsHeight = chips.height() == 0 ? 0 : chips.height() + 3;
        int height = 18
                + chipsHeight
                + note.size() * (font.lineHeight + 1)
                + (meta.isEmpty() ? 0 : 10)
                + 4
                + (open ? BUTTON_HEIGHT + 6 : 0);
        int color = stateColor(row.state());
        return new Block(
                height,
                (g, x, y, w) -> {
                    int railX = x + RAIL / 2;
                    g.fill(
                            railX,
                            y - (first ? 0 : GAP),
                            railX + 1,
                            y + height + (last ? 0 : GAP),
                            Ui.alpha(Ui.BORDER, 0xFF));
                    Ui.dot(g, railX - 3, y + 6, 7, color);
                    Ui.card(g, x + cardX, y, w - cardX, height);
                    g.fill(x + cardX, y, x + cardX + 2, y + height, color);
                    int tx = x + cardX + PAD;
                    Component state = Component.translatable(jobKey(row.state()));
                    int badgeWidth = Ui.badgeWidth(font, state.getString());
                    Ui.badge(g, font, state.getString(), x + w - badgeWidth - 5, y + 3, color);
                    Ui.text(g, font, "#" + row.id(), tx, y + 5, Ui.DIM);
                    int idWidth = font.width("#" + row.id()) + 5;
                    Ui.text(
                            g,
                            font,
                            Ui.clip(font, TaskArgs.title(row.tool()), w - cardX - PAD - idWidth - badgeWidth - 14),
                            tx + idWidth,
                            y + 5,
                            Ui.TEXT);
                    int lineY = y + 18;
                    if (chipsHeight > 0) {
                        chips.paint(g, font, tx, lineY);
                        lineY += chipsHeight;
                    }
                    for (FormattedCharSequence line : note) {
                        Ui.text(g, font, line, tx, lineY, noteColor(row.state()));
                        lineY += font.lineHeight + 1;
                    }
                    if (!meta.isEmpty()) {
                        Ui.text(g, font, Ui.clip(font, meta, textWidth), tx, lineY, Ui.DIM);
                    }
                },
                row.id() > 0 ? row : null);
    }

    private static String meta(QueueRow row) {
        List<String> parts = new ArrayList<>();
        if (!row.after().isEmpty()) {
            StringBuilder ids = new StringBuilder();
            for (long id : row.after()) {
                if (!ids.isEmpty()) {
                    ids.append(", ");
                }
                ids.append('#').append(id);
            }
            parts.add(Component.translatable("friendai.menu.chain.after", ids.toString())
                    .getString());
        }
        if (row.attempts() > 0 && row.maxAttempts() > 1) {
            parts.add(Component.translatable("friendai.menu.chain.attempt", row.attempts(), row.maxAttempts())
                    .getString());
        }
        return String.join("  ·  ", parts);
    }

    /** One history row's laid-out text and whether more of it was dropped. */
    private record RowText(int height, List<FormattedCharSequence> lines, boolean more) {}

    private void addHistory(List<Block> blocks, Font font, List<TaskRecord> records, int width) {
        blocks.add(new Block(
                12, (g, x, y, w) -> Ui.heading(g, font, Component.translatable("friendai.menu.history"), x, y, w)));
        if (records.isEmpty()) {
            blocks.add(new Block(
                    14,
                    (g, x, y, w) -> Ui.text(
                            g, font, Component.translatable("friendai.menu.history_empty"), x + 2, y + 2, Ui.DIM)));
            return;
        }
        int textWidth = width - 2 * PAD - 4;
        boolean answered = retryAnswerRow(records) != null;
        for (TaskRecord record : records) {
            boolean open = record.id() == openHistoryId;
            RowText text = open ? opened(font, record, textWidth) : folded(font, record, textWidth);
            String answer = open ? retryAnswerRow(records) : null;
            int extra = open ? (BUTTON_HEIGHT + 6) + (answered ? font.lineHeight + 3 : 0) : 0;
            int height = text.height() + extra;
            blocks.add(new Block(
                    height,
                    (g, x, y, w) -> {
                        drawRecord(g, font, record, text, open, x, y, w, text.height());
                        if (answer != null) {
                            Ui.text(
                                    g,
                                    font,
                                    Ui.clip(font, answer, w - 2 * PAD - 4),
                                    x + PAD + 2,
                                    y + text.height() + BUTTON_HEIGHT + 6,
                                    Ui.BAD);
                        }
                    },
                    record));
        }
    }

    /** The height one answer line needs under the opened row's button; zero while nothing answers this row. */
    private int answerHeight() {
        return retryAnswerRow(drawnHistory) == null ? 0 : Minecraft.getInstance().font.lineHeight + 3;
    }

    /**
     * The answer to this row's last action, as the server sent it, when it still belongs to the opened row; null when
     * there is nothing to explain. Text only: the row draws it, nothing else reacts to it.
     */
    private String retryAnswerRow(List<TaskRecord> records) {
        return state.menuNotice()
                .filter(notice -> notice.jobId() > 0)
                .filter(notice -> records.stream().anyMatch(record -> record.id() == notice.jobId()))
                .filter(notice -> notice.jobId() == openHistoryId)
                .map(notice -> Components.of(notice.message()).getString())
                .orElse(null);
    }

    /**
     * The parts of one row in reading order: what stopped it, why, what to do next, then what the task said in words.
     * A row without a receipt keeps its whole text as the one part.
     */
    private static List<String> parts(TaskRecord record) {
        TaskRecordText text = TaskRecordText.of(record.summary());
        List<String> parts = new ArrayList<>();
        text.receipt().ifPresent(receipt -> {
            if (!receipt.blocker().isBlank()) parts.add(label("friendai.menu.history.blocker") + receipt.blocker());
            if (!receipt.reason().isBlank()) parts.add(label("friendai.menu.history.reason") + receipt.reason());
            if (!receipt.nextAction().isBlank()) parts.add(label("friendai.menu.history.next") + receipt.nextAction());
        });
        String plain = TaskChips.humanize(text.plain());
        if (!plain.isBlank()) parts.add(plain);
        return parts;
    }

    private static String label(String key) {
        return Component.translatable(key).getString() + " ";
    }

    /** At most {@link #MAX_SUMMARY_LINES} lines; anything not shown is reported through {@link RowText#more()}. */
    private static RowText folded(Font font, TaskRecord record, int width) {
        List<FormattedCharSequence> lines = new ArrayList<>();
        boolean more = false;
        for (String part : parts(record)) {
            for (FormattedCharSequence line : font.split(Component.literal(part), width)) {
                if (lines.size() >= MAX_SUMMARY_LINES) {
                    more = true;
                    break;
                }
                lines.add(line);
            }
            if (more) break;
        }
        int height = 18 + lines.size() * (font.lineHeight + 1) + (more ? font.lineHeight + 4 : 3);
        return new RowText(height, List.copyOf(lines), more);
    }

    /** The complete stored text of the opened row, laid out once per width and content and then reused. */
    private RowText opened(Font font, TaskRecord record, int width) {
        if (detail != null
                && detail.id() == record.id()
                && detail.width() == width
                && detail.summary().equals(record.summary())) {
            return detail.text();
        }
        List<FormattedCharSequence> lines = new ArrayList<>();
        for (String part : parts(record)) {
            lines.addAll(font.split(Component.literal(part), width));
        }
        int height = 18 + lines.size() * (font.lineHeight + 1) + font.lineHeight + 6;
        RowText text = new RowText(height, List.copyOf(lines), false);
        detail = new HistoryDetail(record.id(), width, record.summary(), text);
        return text;
    }

    private static void drawRecord(
            GuiGraphicsExtractor g, Font font, TaskRecord r, RowText text, boolean open, int x, int y, int w, int h) {
        int color = historyColor(r.status());
        Ui.card(g, x, y, w, h);
        g.fill(x, y, x + 3, y + h, color);
        int textX = x + PAD + 2;
        Ui.text(g, font, "#" + r.id(), textX, y + 5, Ui.DIM);
        int idWidth = font.width("#" + r.id()) + 5;
        Component status = Component.translatable(historyKey(r.status()));
        int badgeWidth = Ui.badgeWidth(font, status.getString());
        Ui.badge(g, font, status.getString(), x + w - badgeWidth - 5, y + 3, color);
        Ui.text(
                g,
                font,
                Ui.clip(font, TaskArgs.title(r.toolName()), w - idWidth - badgeWidth - 2 * PAD - 8),
                textX + idWidth,
                y + 5,
                Ui.TEXT);
        int lineY = y + 18;
        for (FormattedCharSequence line : text.lines()) {
            Ui.text(g, font, line, textX, lineY, Ui.DIM);
            lineY += font.lineHeight + 1;
        }
        if (text.more() || open) {
            Component hint = Component.translatable(open ? "friendai.menu.history.less" : "friendai.menu.history.more");
            Ui.text(g, font, hint, textX, lineY, Ui.ACCENT);
        }
    }

    private static <T> List<T> limit(List<T> list, int max) {
        return list.size() > max ? list.subList(0, max) : list;
    }

    private static String jobKey(String state) {
        return switch (state) {
            case "running" -> "friendai.menu.job.running";
            case "ready" -> "friendai.menu.job.ready";
            case "blocked" -> "friendai.menu.job.blocked";
            case "done" -> "friendai.menu.job.done";
            case "failed" -> "friendai.menu.job.failed";
            case "skipped" -> "friendai.menu.job.skipped";
            default -> "friendai.menu.job.cancelled";
        };
    }

    private static String planKey(String status) {
        return switch (status) {
            case "needs_decision" -> "friendai.menu.plan.needs_decision";
            case "done" -> "friendai.menu.plan.done";
            case "failed" -> "friendai.menu.plan.failed";
            default -> "friendai.menu.plan.active";
        };
    }

    private static int stateColor(String state) {
        return switch (state) {
            case "running" -> Ui.ACCENT;
            case "ready" -> Ui.PURPLE;
            case "blocked" -> Ui.WARN;
            case "done" -> Ui.GOOD;
            case "failed" -> Ui.BAD;
            default -> Ui.DIM;
        };
    }

    private static int noteColor(String state) {
        return switch (state) {
            case "blocked" -> Ui.WARN;
            case "failed" -> Ui.BAD;
            default -> Ui.DIM;
        };
    }

    private static int planColor(String status) {
        return switch (status) {
            case "done" -> Ui.GOOD;
            case "failed" -> Ui.BAD;
            case "needs_decision" -> Ui.WARN;
            default -> Ui.ACCENT;
        };
    }

    private static int historyColor(String status) {
        return switch (status) {
            case "SUCCESS" -> Ui.GOOD;
            case "FAILED", "TIMED_OUT" -> Ui.BAD;
            default -> Ui.DIM;
        };
    }

    private static String historyKey(String status) {
        return switch (status) {
            case "SUCCESS" -> "friendai.menu.status.success";
            case "FAILED" -> "friendai.menu.status.failed";
            case "TIMED_OUT" -> "friendai.menu.status.timed_out";
            default -> "friendai.menu.status.cancelled";
        };
    }

    @Override
    public boolean scroll(double x, double y, double amount) {
        return view.contains(x, y) && view.scroll(amount);
    }
}
