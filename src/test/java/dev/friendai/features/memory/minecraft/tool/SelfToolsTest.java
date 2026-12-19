package dev.friendai.features.memory.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptLimits;
import dev.friendai.foundation.diagnostics.DebugLog;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogFileHeader;
import dev.friendai.foundation.diagnostics.LogJson;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogNames;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SelfToolsTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TRUSTED = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID GUEST = UUID.fromString("00000000-0000-0000-0000-0000000000a3");
    private static final Caller OWNER_CALLER = new Caller(OWNER, "Alex", AccessLevel.OWNER);
    private static final Caller TRUSTED_CALLER = new Caller(TRUSTED, "Tia", AccessLevel.TRUSTED);
    private static final Caller GUEST_CALLER = new Caller(GUEST, "Gus", AccessLevel.GUEST);

    @TempDir
    Path temp;

    private final Stub access = new Stub();
    private ToolRegistry<CompanionEntity> tools;

    @BeforeEach
    void setUp() {
        tools = new ToolRegistry<>();
        new SelfTools(access).register(new FeatureToolRegistry(tools, definition -> {
            throw new AssertionError("Self tools are not task-backed");
        }));
        access.enabled = true;
    }

    @Test
    void theToolsAreOfferedByRoleAndHiddenWhenMemoryIsDisabled() {
        assertEquals(
                Set.of("read_log", "logs_search", "recent_chat", "memory_overview", "compress_memory", "reset_manner"),
                names(tools.specs(AccessLevel.OWNER)));
        assertEquals(Set.of("recent_chat", "memory_overview"), names(tools.specs(AccessLevel.TRUSTED)));
        assertEquals(Set.of("memory_overview"), names(tools.specs(AccessLevel.GUEST)));
        access.enabled = false;
        assertEquals(Set.of(), names(tools.specs(AccessLevel.OWNER)));
    }

    @Test
    void theContributedMetadataMatchesTheCatalogDefaults() {
        ToolRegistry<CompanionEntity> registry = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(registry, definition -> {
            throw new AssertionError("Self tools are not task-backed");
        });
        new SelfTools(access).register(contributions);
        dev.friendai.agent.tools.ToolCatalog catalog = dev.friendai.agent.tools.ToolCatalog.defaults();
        assertEquals(7, contributions.catalogMetadata().size());
        contributions
                .catalogMetadata()
                .forEach(meta -> assertEquals(catalog.meta(meta.name()).orElseThrow(), meta));
    }

    @Test
    void onlyTheOwnerCanChangeCrewChatterEvenWithMemoryDisabled() {
        access.chatterAvailable = true;
        access.enabled = false;
        assertEquals(Set.of("set_companion_chatter"), names(tools.specs(AccessLevel.OWNER)));
        assertTrue(call("set_companion_chatter", args("enabled", false), TRUSTED_CALLER)
                .error());
        assertTrue(access.routineSpeech);
        assertTrue(call("set_companion_chatter", args("enabled", "maybe"), OWNER_CALLER)
                .error());
        assertTrue(access.routineSpeech);
        assertFalse(call("set_companion_chatter", args("enabled", false), OWNER_CALLER)
                .error());
        assertFalse(access.routineSpeech);
        assertFalse(call("set_companion_chatter", args("enabled", true), OWNER_CALLER)
                .error());
        assertTrue(access.routineSpeech);
    }

    @Test
    void theOwnerReadsTheLogWithIdsAndRedaction() {
        access.log.add(LogKind.USER, "[Alex]: hello");
        access.log.add(LogKind.TOOL_RESULT, "stay: key sk-abc");
        ToolResult result = call("read_log", args("order", "oldest"), OWNER_CALLER);
        assertFalse(result.error());
        assertTrue(result.content().contains("[1] USER: [Alex]: hello"));
        assertTrue(result.content().contains("[2] TOOL_RESULT: stay: key [redacted]"));
        assertTrue(result.content().contains("truncated: false"));
    }

    @Test
    void aTrustedPlayerNeverReadsTheBrainLog() {
        access.log.add(LogKind.USER, "private");
        ToolResult result = call("read_log", new JsonObject(), TRUSTED_CALLER);
        assertTrue(result.error());
        assertFalse(result.content().contains("private"));
    }

    @Test
    void logsSearchAnswersWithTheRootStateAndRefusesNonOwners() {
        ToolResult owner = call("logs_search", new JsonObject(), OWNER_CALLER);
        assertFalse(owner.error());
        assertTrue(owner.content().contains("No files yet"));
        ToolResult guest = call("logs_search", new JsonObject(), TRUSTED_CALLER);
        assertTrue(guest.error());
    }

    @Test
    void aSearchNeverSeesAnotherWorld() throws IOException {
        Path ownersA = temp.resolve("worlds/A/friendai/logs/owners").resolve(OWNER.toString());
        Path ownersB = temp.resolve("worlds/B/friendai/logs/owners").resolve(OWNER.toString());
        Path legacy = temp.resolve("legacy/owners").resolve(OWNER.toString());
        writeSession(ownersA, "decoy-world-a");
        writeSession(legacy, "decoy-legacy");
        Files.createDirectories(ownersB);
        access.logRoot = ownersB;

        ToolResult result = call("logs_search", new JsonObject(), OWNER_CALLER);

        assertFalse(result.error());
        assertTrue(result.content().contains("File logging is off"), result.content());
        assertFalse(result.content().contains("decoy-world-a"));
        assertFalse(result.content().contains("decoy-legacy"));
    }

    private static void writeSession(Path ownerRoot, String marker) throws IOException {
        Path dir = ownerRoot.resolve(LogNames.dayDir(System.currentTimeMillis()));
        Files.createDirectories(dir);
        LogFileHeader header =
                new LogFileHeader(1, "boot-1", "New World", "0.203.0", "26.3", OWNER, "Alex", "normal", List.of(), 0L);
        LogRecord record = new LogRecord(
                1L,
                System.currentTimeMillis(),
                LogLevel.INFO,
                LogCategory.TASK,
                null,
                LogEvents.TASK_START,
                OWNER,
                null,
                "s1",
                1L,
                0L,
                0L,
                0L,
                "obtain_item",
                0L,
                -1L,
                marker,
                Map.of(),
                null);
        Files.writeString(
                dir.resolve("session-1.jsonl"), LogJson.encodeHeader(header) + "\n" + LogJson.encode(record) + "\n");
    }

    @Test
    void recentChatReturnsBothSidesAndScopesByRole() {
        access.transcript.add(OWNER, "Alex", Speaker.PLAYER, "build a hut", 1_000);
        access.transcript.add(OWNER, "Alex", Speaker.COMPANION, "on it", 2_000);
        access.transcript.add(TRUSTED, "Tia", Speaker.PLAYER, "hello my secret", 3_000);

        ToolResult own = call("recent_chat", new JsonObject(), OWNER_CALLER);
        assertTrue(own.content().contains("Alex: build a hut"));
        assertTrue(own.content().contains("You: on it"));
        assertFalse(own.content().contains("Tia"));

        ToolResult other = call("recent_chat", args("player", "Tia"), OWNER_CALLER);
        assertTrue(other.content().contains("hello my [redacted]"));

        ToolResult denied = call("recent_chat", args("player", "Alex"), TRUSTED_CALLER);
        assertTrue(denied.error());
        assertFalse(denied.content().contains("build a hut"));

        assertTrue(call("recent_chat", new JsonObject(), GUEST_CALLER).error());
    }

    @Test
    void aResultNeverExceedsTheTurnBudget() {
        access.budget = 4_000;
        for (int i = 0; i < 200; i++) access.log.add(LogKind.TOOL_RESULT, "x".repeat(150) + i);
        ToolResult result = call("read_log", args("limit", 200), OWNER_CALLER);
        assertTrue(
                result.content().length() <= access.resultBudget() + 400,
                "length " + result.content().length());
        assertTrue(result.content().contains("truncated: true"));
        assertTrue(result.content().contains("continuation: read_log before="));
    }

    private void fact(dev.friendai.features.memory.Subject subject, String text, UUID author, String authorName) {
        access.book.addFact(
                subject,
                dev.friendai.features.memory.Category.NOTE,
                text,
                author,
                authorName,
                1_000,
                MemoryLimits.DEFAULTS);
    }

    @Test
    void memoryOverviewShowsIdsAndCountsAndScopesByRole() {
        fact(dev.friendai.features.memory.Subject.player(OWNER), "Likes oak", OWNER, "Alex");
        fact(dev.friendai.features.memory.Subject.player(TRUSTED), "Likes birch secret", TRUSTED, "Tia");
        fact(dev.friendai.features.memory.Subject.WORLD, "Spawn is at 0 0", OWNER, "Alex");

        ToolResult owner = call("memory_overview", args("detail", true), OWNER_CALLER);
        assertTrue(owner.content().contains("Facts: you 1/"));
        assertTrue(owner.content().contains("[1] NOTE (owner): Likes oak"));
        assertTrue(owner.content().contains("Likes birch [redacted]"));

        ToolResult guest = call("memory_overview", args("detail", true), GUEST_CALLER);
        assertFalse(guest.content().contains("Likes oak"));
        assertFalse(guest.content().contains("Spawn"));

        assertTrue(
                call("memory_overview", args("subject", "Alex"), TRUSTED_CALLER).error());
    }

    @Test
    void compressMemoryIsADryRunUntilTheOwnerApplies() {
        var me = dev.friendai.features.memory.Subject.player(OWNER);
        fact(me, "Base by the river", OWNER, "Alex");
        fact(me, "the base by the river is ready", OWNER, "Alex");
        access.book.addFact(
                me,
                dev.friendai.features.memory.Category.PROMISE,
                "Promised a house",
                OWNER,
                "Alex",
                1_000,
                MemoryLimits.DEFAULTS);
        access.book.addFact(
                me,
                dev.friendai.features.memory.Category.PROMISE,
                "Promised to bring wood",
                OWNER,
                "Alex",
                1_000,
                MemoryLimits.DEFAULTS);
        int before = access.book.allFacts().size();

        ToolResult dry = call("compress_memory", new JsonObject(), OWNER_CALLER);
        assertFalse(dry.error());
        assertTrue(dry.content().startsWith("Dry run: 1 merge(s)"));
        assertEquals(before, access.book.allFacts().size());

        ToolResult applied = call("compress_memory", args("apply", true), OWNER_CALLER);
        assertTrue(applied.content().startsWith("Compacted: 1 merge(s)"));
        assertEquals(before - 1, access.book.allFacts().size());
        assertEquals(
                2,
                access.book.allFacts().stream()
                        .filter(f -> f.category() == dev.friendai.features.memory.Category.PROMISE)
                        .count());
    }

    @Test
    void compressMemoryRefusesATrustedPlayerAndAConfigThatDisablesApplying() {
        var me = dev.friendai.features.memory.Subject.player(OWNER);
        fact(me, "Base by the river", OWNER, "Alex");
        fact(me, "the base by the river is ready", OWNER, "Alex");
        assertTrue(call("compress_memory", new JsonObject(), TRUSTED_CALLER).error());
        access.compaction = false;
        assertTrue(call("compress_memory", args("apply", true), OWNER_CALLER).error());
        assertFalse(call("compress_memory", new JsonObject(), OWNER_CALLER).error());
        assertEquals(2, access.book.allFacts().size());
    }

    private ToolResult call(String name, JsonObject arguments, Caller caller) {
        return tools.bind(null).execute(new ToolCall("id", name, arguments, arguments.toString(), null), caller);
    }

    private static JsonObject args(String key, String value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return args;
    }

    private static JsonObject args(String key, boolean value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return args;
    }

    private static JsonObject args(String key, int value) {
        JsonObject args = new JsonObject();
        args.addProperty(key, value);
        return args;
    }

    private static Set<String> names(List<ToolSpec> specs) {
        return specs.stream().map(ToolSpec::name).collect(Collectors.toSet());
    }

    private static final class Stub implements SelfAccess {
        Path logRoot;
        final DebugLog log = new DebugLog(500, 2_000, text -> text, () -> 0L);
        final TranscriptBook transcript = new TranscriptBook(TranscriptLimits.DEFAULTS);
        final MemoryBook book = new MemoryBook();
        boolean enabled;
        boolean chatterAvailable;
        boolean routineSpeech = true;
        boolean compaction = true;
        int budget;

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public boolean chatterAvailable() {
            return chatterAvailable;
        }

        @Override
        public void setRoutineSpeech(UUID owner, boolean enabled) {
            assertEquals(OWNER, owner);
            routineSpeech = enabled;
        }

        @Override
        public UUID owner(CompanionEntity companion) {
            return OWNER;
        }

        @Override
        public DebugLog log(UUID owner) {
            return log;
        }

        @Override
        public Path logRoot(UUID owner) {
            return logRoot;
        }

        @Override
        public TranscriptBook transcript(UUID owner) {
            return transcript;
        }

        @Override
        public TranscriptLimits transcriptLimits() {
            return new TranscriptLimits(200, 400, 0, 2L * 1024 * 1024);
        }

        @Override
        public MemoryBook book(UUID owner) {
            return book;
        }

        @Override
        public MemoryLimits memoryLimits() {
            return MemoryLimits.DEFAULTS;
        }

        @Override
        public int promptBudget() {
            return budget;
        }

        @Override
        public int compactAtPercent() {
            return 90;
        }

        @Override
        public boolean compactionEnabled() {
            return compaction;
        }

        @Override
        public UnaryOperator<String> redactor() {
            return text -> text.replace("sk-abc", "[redacted]").replace("secret", "[redacted]");
        }

        @Override
        public long now() {
            return 10_000;
        }
    }
}
