package dev.friendai.features.construction.minecraft.build;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.BlueprintJson;
import dev.friendai.features.construction.blueprint.PartKind;
import dev.friendai.features.construction.blueprint.StructureParts;
import dev.friendai.foundation.persistence.LatestWriteQueue;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Saved blueprints: {@code <world>/friendai/blueprints/<name>.json}. Writes go to a temporary file first and are
 * moved into place, so a crash never leaves half a blueprint behind.
 *
 * <p>Builds in progress keep their blueprint and scaffold in {@code .inprogress/<id>.json}, a hidden directory next to
 * the saved ones, so a reload can resume them. The file is deleted when the build ends.
 */
public final class BlueprintStore {
    /** A saved blueprint without its blocks, for listings. */
    public record Entry(String name, int width, int height, int depth, Optional<UUID> author, long created) {}
    /**
     * Everything needed to resume a build: its blueprint, placement, the scaffold already placed, the parts it was
     * asked for, the cells still wrong when the record was written, and who asked for it. Every field beyond
     * {@code gather} is optional in the file, so a record from an older version still loads.
     */
    public record InProgress(
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            List<BlockPos> scaffold,
            String id,
            Set<PartKind> parts,
            List<BlockPos> remaining,
            String owner,
            String dimension,
            String companion) {
        public InProgress {
            scaffold = List.copyOf(scaffold);
            parts = Set.copyOf(parts);
            remaining = List.copyOf(remaining);
            id = id == null ? "" : id;
            owner = owner == null ? "" : owner;
            dimension = dimension == null ? "" : dimension;
            companion = companion == null ? "" : companion;
        }

        /** A record from a caller that predates the companion field. */
        public InProgress(
                Blueprint blueprint,
                BlockPos origin,
                Rotation rotation,
                boolean clearSite,
                boolean gather,
                List<BlockPos> scaffold,
                String id,
                Set<PartKind> parts,
                List<BlockPos> remaining,
                String owner,
                String dimension) {
            this(blueprint, origin, rotation, clearSite, gather, scaffold, id, parts, remaining, owner, dimension, "");
        }
    }

    private static final Pattern NAME_PATTERN = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern BUILD_ID_PATTERN = Pattern.compile("[0-9a-f]{32}");
    private static final String BAD_NAME = "blueprint names use a-z, 0-9, _ and -, at most 32 characters";
    private static final String IN_PROGRESS = ".inprogress";
    private final Path dir;
    /** Queued checkpoints when the store borrows the runtime writer; null in a store that writes on its caller. */
    private final LatestWriteQueue<String, InProgress> queued;

    public BlueprintStore(Path dir) {
        this(dir, null);
    }

    /**
     * A store whose in-progress snapshots can be coalesced onto the runtime's bounded writer. The newest snapshot of a
     * build is the one that reaches the disk, so a fast scaffold costs one queued write instead of one per tick.
     */
    public BlueprintStore(Path dir, Executor writer) {
        this.dir = dir;
        this.queued = writer == null ? null : new LatestWriteQueue<>(writer, this::writeInProgress);
    }
    /**
     * The same directory over another executor: every write and delete goes to {@code executor}. A caller that has to
     * watch a checkpoint reach the disk uses this with an executor it drains itself.
     */
    public BlueprintStore onWriterThread(Executor executor) {
        return new BlueprintStore(dir, executor);
    }
    /** Whether snapshots are queued on another thread instead of written on the calling one. */
    public boolean defersWrites() {
        return queued != null;
    }
    /** The blueprint directory of the world the level belongs to. */
    public static BlueprintStore forLevel(ServerLevel level) {
        return forLevel(level, null);
    }
    /** The same directory, coalescing in-progress snapshots onto {@code writer} when it is present. */
    public static BlueprintStore forLevel(ServerLevel level, Executor writer) {
        return new BlueprintStore(
                level.getServer()
                        .getWorldPath(LevelResource.ROOT)
                        .resolve("friendai")
                        .resolve("blueprints"),
                writer);
    }

    public static boolean validName(String name) {
        return name != null && NAME_PATTERN.matcher(name).matches();
    }
    /** Whether {@code id} is a build id this store can map to a file. */
    public static boolean validBuildId(String id) {
        return id != null && BUILD_ID_PATTERN.matcher(id).matches();
    }
    /** The hidden directory holding the builds in progress. */
    public Path inProgressDir() {
        return dir.resolve(IN_PROGRESS);
    }
    /** The in-progress file of one build. */
    public Path inProgressFile(String id) {
        return inProgressDir().resolve(id + ".json");
    }
    /**
     * Writes the whole state of a running build: the blueprint, where it stands, and the scaffold blocks already
     * placed. Atomic, like {@link #save}. The file is replaced on every call.
     */
    public void saveInProgress(
            String id,
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            List<BlockPos> scaffold) {
        saveInProgress(id, blueprint, origin, rotation, clearSite, gather, scaffold, Set.of(), List.of(), "", "");
    }
    /**
     * Writes the whole state of a running build: the blueprint, where it stands, the scaffold already placed, the
     * parts it was asked for, the cells still wrong and its owner. Atomic, like {@link #save}. The file is replaced on
     * every call.
     */
    public void saveInProgress(
            String id,
            Blueprint blueprint,
            BlockPos origin,
            Rotation rotation,
            boolean clearSite,
            boolean gather,
            List<BlockPos> scaffold,
            Set<PartKind> parts,
            List<BlockPos> remaining,
            String owner,
            String dimension) {
        saveInProgress(new InProgress(
                blueprint, origin, rotation, clearSite, gather, scaffold, id, parts, remaining, owner, dimension, ""));
    }

    /**
     * Writes a captured snapshot now, on the calling thread, after any queued or in-flight write of the same build.
     * Used for the first checkpoint and for the terminal one, where the record must exist (or be gone) before the
     * caller returns.
     */
    public void saveInProgress(InProgress state) {
        if (state == null) throw new IllegalArgumentException("missing build state");
        if (!validBuildId(state.id())) {
            throw new IllegalArgumentException("bad build id");
        }
        if (queued == null) {
            writeInProgress(state);
        } else {
            queued.flush(state.id(), state);
        }
    }

    /**
     * Offers a snapshot to the coalescing writer. Only the newest one per build is written, by the runtime's writer
     * thread; a store without a writer writes it here instead.
     *
     * @return false when the writer refused the work; the snapshot stays pending for a later offer
     */
    public boolean saveInProgressSoon(InProgress state) {
        if (state == null || !validBuildId(state.id())) {
            throw new IllegalArgumentException("bad build id");
        }
        if (queued == null) {
            saveInProgress(state);
            return true;
        }
        return queued.submit(state.id(), state);
    }

    /** Total failed in-progress writes, for a caller that logs the first failure of an episode. */
    public long writeFailures() {
        return queued == null ? 0 : queued.writeFailures();
    }

    /**
     * Whether nothing is waiting to be written or being written for {@code id}. A caller that must not block its own
     * thread on the disk asks this on a later tick instead of calling {@link #saveInProgress(InProgress)}.
     */
    public boolean settled(String id) {
        return queued == null || !validBuildId(id) || queued.idle(id);
    }

    /** Consecutive failed in-progress writes; a success clears the episode. */
    public long consecutiveWriteFailures() {
        return queued == null ? 0 : queued.consecutiveFailures();
    }

    /** The exception type of the last failed in-progress write, or an empty string. Never a path or a value. */
    public String lastWriteFailure() {
        return queued == null ? "" : queued.lastFailure();
    }

    private void writeInProgress(InProgress state) {
        String id = state.id();
        JsonObject root = new JsonObject();
        root.add(
                "blueprint",
                JsonParser.parseString(BlueprintJson.toJson(state.blueprint())).getAsJsonObject());
        root.add(
                "origin",
                numbers(
                        state.origin().getX(),
                        state.origin().getY(),
                        state.origin().getZ()));
        root.addProperty("rotation", state.rotation().name());
        root.addProperty("clearSite", state.clearSite());
        root.addProperty("gather", state.gather());
        root.add("scaffold", positions(state.scaffold()));
        JsonArray partNames = new JsonArray();
        for (PartKind kind : state.parts()) {
            partNames.add(kind.id());
        }
        root.add("parts", partNames);
        root.add("remaining", positions(state.remaining()));
        if (!state.owner().isBlank()) {
            root.addProperty("owner", state.owner());
        }
        if (!state.dimension().isBlank()) {
            root.addProperty("dimension", state.dimension());
        }
        if (!state.companion().isBlank()) {
            root.addProperty("companion", state.companion());
        }
        Path file = inProgressFile(id);
        try {
            Files.createDirectories(file.getParent());
            writeAtomically(file, id, root.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("could not save the build in progress " + id, e);
        }
    }

    private static JsonArray positions(List<BlockPos> positions) {
        JsonArray array = new JsonArray();
        for (BlockPos pos : positions) {
            array.add(numbers(pos.getX(), pos.getY(), pos.getZ()));
        }
        return array;
    }
    /** The state of a running build, or empty when the file is missing or broken. Never throws. */
    public Optional<InProgress> loadInProgress(String id) {
        if (!validBuildId(id)) {
            return Optional.empty();
        }
        Path file = inProgressFile(id);
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            Optional<Blueprint> blueprint =
                    BlueprintJson.fromJson(root.get("blueprint").toString());
            if (blueprint.isEmpty()) {
                return Optional.empty();
            }
            JsonArray origin = root.getAsJsonArray("origin");
            if (origin.size() != 3) {
                return Optional.empty();
            }
            Rotation rotation = Rotation.valueOf(root.get("rotation").getAsString());
            boolean clearSite = root.get("clearSite").getAsBoolean();
            boolean gather = root.get("gather").getAsBoolean();
            List<BlockPos> scaffold = readPositions(root.getAsJsonArray("scaffold"));
            Set<PartKind> parts = new HashSet<>();
            if (root.has("parts")) {
                for (JsonElement element : root.getAsJsonArray("parts")) {
                    PartKind.parse(element.getAsString()).ifPresent(parts::add);
                }
            }
            List<BlockPos> remaining = readPositions(root.getAsJsonArray("remaining"));
            String owner = root.has("owner") ? root.get("owner").getAsString() : "";
            String dimension = root.has("dimension") ? root.get("dimension").getAsString() : "";
            String companion = root.has("companion") ? root.get("companion").getAsString() : "";
            return Optional.of(new InProgress(
                    blueprint.get(),
                    new BlockPos(
                            origin.get(0).getAsInt(),
                            origin.get(1).getAsInt(),
                            origin.get(2).getAsInt()),
                    rotation,
                    clearSite,
                    gather,
                    scaffold,
                    id,
                    parts,
                    remaining,
                    owner,
                    dimension,
                    companion));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static List<BlockPos> readPositions(JsonArray array) {
        List<BlockPos> positions = new ArrayList<>();
        if (array == null) {
            return positions;
        }
        for (JsonElement element : array) {
            JsonArray entry = element.getAsJsonArray();
            if (entry.size() != 3) {
                throw new IllegalArgumentException("bad position");
            }
            positions.add(new BlockPos(
                    entry.get(0).getAsInt(),
                    entry.get(1).getAsInt(),
                    entry.get(2).getAsInt()));
        }
        return positions;
    }

    /** Unfinished records with no progress and no activity for this long are dropped on the next lookup. */
    public static final long STALE_AFTER_MILLIS = TimeUnit.DAYS.toMillis(7);

    /** Drops old records that never placed a block or scaffold; a record with progress stays until abandoned. */
    public int pruneStale() {
        return pruneStale(System.currentTimeMillis(), STALE_AFTER_MILLIS);
    }

    /** The same pruning with an explicit clock and age, for tests and maintenance calls. */
    public int pruneStale(long nowMillis, long maxAgeMillis) {
        if (!Files.isDirectory(inProgressDir())) {
            return 0;
        }
        int removed = 0;
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(inProgressDir())) {
            stream.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .forEach(files::add);
        } catch (IOException e) {
            return 0;
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            String id = name.substring(0, name.length() - ".json".length());
            long modified;
            try {
                modified = Files.getLastModifiedTime(file).toMillis();
            } catch (IOException e) {
                continue;
            }
            if (nowMillis - modified < maxAgeMillis) {
                continue;
            }
            Optional<InProgress> loaded = loadInProgress(id);
            if (loaded.isEmpty() || hasProgress(loaded.get())) {
                continue;
            }
            deleteInProgress(id);
            removed++;
        }
        return removed;
    }

    /** Whether a record changed the world or its remaining list is unknown (an older file). */
    private static boolean hasProgress(InProgress record) {
        if (!record.scaffold().isEmpty()) {
            return true;
        }
        List<BlockSpec> scoped = record.parts().isEmpty()
                ? record.blueprint().blocks()
                : StructureParts.analyse(record.blueprint()).cells(record.parts());
        int planned = 0;
        for (BlockSpec spec : scoped) {
            if (!isAir(spec.state())) {
                planned++;
            }
        }
        return record.remaining().size() < planned;
    }

    private static boolean isAir(String state) {
        int bracket = state.indexOf('[');
        String id = bracket < 0 ? state : state.substring(0, bracket);
        return id.equals("minecraft:air");
    }

    /**
     * The newest resumable record for a blueprint, its owner and dimension, or empty. When {@code requestedOrigin} is
     * given, only a record sited exactly there counts; a different explicit origin is a new build. An empty owner or
     * dimension in the record matches any, so a record written before those fields existed can still be resumed.
     */
    public Optional<InProgress> findResumable(
            Blueprint blueprint, UUID owner, String dimension, BlockPos requestedOrigin) {
        return findResumable(blueprint, owner, dimension, requestedOrigin, "");
    }

    /**
     * The best resumable record for a blueprint, its owner and dimension; a record written by the same companion is
     * preferred over another companion's and among equals the newest wins. When {@code requestedOrigin} is given,
     * only a record sited exactly there counts; a different explicit origin is a new build. An empty owner or
     * dimension in the record matches any, so a record written before those fields existed can still be resumed.
     */
    public Optional<InProgress> findResumable(
            Blueprint blueprint, UUID owner, String dimension, BlockPos requestedOrigin, String companion) {
        List<InProgress> matches = findAllResumable(blueprint, owner, dimension, requestedOrigin, companion);
        return matches.isEmpty() ? Optional.empty() : Optional.of(matches.getFirst());
    }

    /** Every resumable record matching the query, best candidate first. */
    public List<InProgress> findAllResumable(
            Blueprint blueprint, UUID owner, String dimension, BlockPos requestedOrigin, String companion) {
        if (blueprint == null || !Files.isDirectory(inProgressDir())) {
            return List.of();
        }
        pruneStale();
        String ownerId = owner == null ? "" : owner.toString();
        String companionId = companion == null ? "" : companion;
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(inProgressDir())) {
            stream.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .forEach(files::add);
        } catch (IOException e) {
            return List.of();
        }
        files.sort(Comparator.comparingLong(BlueprintStore::modified).reversed());
        List<InProgress> sameCompanion = new ArrayList<>();
        List<InProgress> otherCompanion = new ArrayList<>();
        for (Path file : files) {
            String name = file.getFileName().toString();
            String id = name.substring(0, name.length() - ".json".length());
            Optional<InProgress> loaded = loadInProgress(id);
            if (loaded.isEmpty()) {
                continue;
            }
            InProgress record = loaded.get();
            if (!sameBlueprint(blueprint, record.blueprint())) {
                continue;
            }
            if (!matches(record, ownerId, dimension)) {
                continue;
            }
            if (requestedOrigin != null && !requestedOrigin.equals(record.origin())) {
                continue;
            }
            if (!companionId.isBlank() && companionId.equals(record.companion())) {
                sameCompanion.add(record);
            } else {
                otherCompanion.add(record);
            }
        }
        List<InProgress> result = new ArrayList<>(sameCompanion.size() + otherCompanion.size());
        result.addAll(sameCompanion);
        result.addAll(otherCompanion);
        return result;
    }

    /** Finished or not, every in-progress record of an owner in a dimension, newest first. */
    public List<InProgress> listInProgress(UUID owner, String dimension) {
        if (!Files.isDirectory(inProgressDir())) {
            return List.of();
        }
        pruneStale();
        String ownerId = owner == null ? "" : owner.toString();
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(inProgressDir())) {
            stream.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .forEach(files::add);
        } catch (IOException e) {
            return List.of();
        }
        files.sort(Comparator.comparingLong(BlueprintStore::modified).reversed());
        List<InProgress> result = new ArrayList<>();
        for (Path file : files) {
            String name = file.getFileName().toString();
            String id = name.substring(0, name.length() - ".json".length());
            Optional<InProgress> loaded = loadInProgress(id);
            if (loaded.isEmpty()) {
                continue;
            }
            if (matches(loaded.get(), ownerId, dimension)) {
                result.add(loaded.get());
            }
        }
        return result;
    }

    private static boolean matches(InProgress record, String ownerId, String dimension) {
        if (!record.owner().isBlank() && !ownerId.isBlank() && !record.owner().equals(ownerId)) {
            return false;
        }
        return record.dimension().isBlank()
                || dimension == null
                || dimension.isBlank()
                || record.dimension().equals(dimension);
    }

    private static long modified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static boolean sameBlueprint(Blueprint wanted, Blueprint found) {
        return wanted.name().equals(found.name())
                && wanted.width() == found.width()
                && wanted.height() == found.height()
                && wanted.depth() == found.depth()
                && wanted.blocks().equals(found.blocks());
    }

    /**
     * Removes the in-progress file of a build that ended or was cancelled. A queued checkpoint is dropped and a write
     * already running is waited for, so a record deleted at the end of a build cannot be recreated afterwards.
     */
    public void deleteInProgress(String id) {
        if (!validBuildId(id)) {
            return;
        }
        if (queued == null) {
            deleteInProgressFile(id);
        } else {
            queued.delete(id, () -> deleteInProgressFile(id));
        }
    }

    /**
     * Removes the in-progress file on the store's writer thread instead of the calling one, under the same lock, so a
     * caller that must not wait for the disk never does. A queued checkpoint is dropped by the write lock itself.
     *
     * @return false when the writer refused the work; nothing was removed and a later call may retry
     */
    public boolean deleteInProgressSoon(String id) {
        if (!validBuildId(id)) {
            return true;
        }
        if (queued == null) {
            deleteInProgressFile(id);
            return true;
        }
        return queued.submitDelete(id, () -> deleteInProgressFile(id));
    }

    private void deleteInProgressFile(String id) {
        try {
            Files.deleteIfExists(inProgressFile(id));
        } catch (IOException ignored) {
            // A file that cannot be deleted is only stale data; the build itself is over.
        }
    }

    private static JsonArray numbers(int x, int y, int z) {
        JsonArray array = new JsonArray();
        array.add(x);
        array.add(y);
        array.add(z);
        return array;
    }

    /** Writes {@code text} to a temporary file in the same directory and moves it into place. */
    private static void writeAtomically(Path file, String prefix, String text) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), prefix, ".tmp");
        Files.writeString(temp, text, StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicUnsupported) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** The hidden directory holding preview intents, one per companion. */
    private Path previewDir() {
        return dir.resolve(".preview");
    }

    /**
     * Persists the structure and site {@code preview_structure} showed, so {@code build_structure use_preview=true}
     * still works after a reload or reconnect. Best effort: the caller keeps its in-memory copy either way.
     */
    public void savePreviewIntent(UUID companion, PreviewIntent intent) {
        if (companion == null || intent == null || intent.blueprint() == null) {
            return;
        }
        JsonObject root = new JsonObject();
        root.add(
                "blueprint",
                JsonParser.parseString(BlueprintJson.toJson(intent.blueprint())).getAsJsonObject());
        root.add(
                "origin",
                numbers(
                        intent.origin().getX(),
                        intent.origin().getY(),
                        intent.origin().getZ()));
        root.addProperty("rotation", intent.rotation().name());
        root.addProperty("clearSite", intent.clearSite());
        root.addProperty("gather", intent.gather());
        JsonArray partNames = new JsonArray();
        for (PartKind kind : intent.parts()) {
            partNames.add(kind.id());
        }
        root.add("parts", partNames);
        root.addProperty("dimension", intent.dimension());
        Path file = previewDir().resolve(companion + ".json");
        try {
            Files.createDirectories(file.getParent());
            writeAtomically(file, companion.toString(), root.toString());
        } catch (IOException e) {
            throw new UncheckedIOException("could not save the preview intent " + companion, e);
        }
    }

    /** The persisted preview intent of a companion, or empty when none was saved or the file is broken. */
    public Optional<PreviewIntent> loadPreviewIntent(UUID companion) {
        if (companion == null) {
            return Optional.empty();
        }
        Path file = previewDir().resolve(companion + ".json");
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            Optional<Blueprint> blueprint =
                    BlueprintJson.fromJson(root.get("blueprint").toString());
            JsonArray origin = root.getAsJsonArray("origin");
            if (blueprint.isEmpty() || origin == null || origin.size() != 3) {
                return Optional.empty();
            }
            Rotation rotation = Rotation.valueOf(root.get("rotation").getAsString());
            boolean clearSite = root.get("clearSite").getAsBoolean();
            boolean gather = root.get("gather").getAsBoolean();
            Set<PartKind> parts = new HashSet<>();
            if (root.has("parts")) {
                for (JsonElement element : root.getAsJsonArray("parts")) {
                    PartKind.parse(element.getAsString()).ifPresent(parts::add);
                }
            }
            String dimension = root.has("dimension") ? root.get("dimension").getAsString() : "";
            return Optional.of(new PreviewIntent(
                    blueprint.get(),
                    new BlockPos(
                            origin.get(0).getAsInt(),
                            origin.get(1).getAsInt(),
                            origin.get(2).getAsInt()),
                    rotation,
                    clearSite,
                    gather,
                    parts,
                    dimension));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Saves the blueprint, refusing to replace one that exists unless {@code overwrite} is set. */
    public void save(String name, Blueprint blueprint, UUID author, boolean overwrite) {
        if (!validName(name)) {
            throw new IllegalArgumentException(BAD_NAME);
        }
        Path file = dir.resolve(name + ".json");
        if (Files.exists(file) && !overwrite) {
            throw new IllegalArgumentException("a blueprint named " + name + " exists; use overwrite");
        }
        JsonObject root =
                JsonParser.parseString(BlueprintJson.toJson(blueprint)).getAsJsonObject();
        if (author != null) {
            root.addProperty("author", author.toString());
        }
        root.addProperty("created", System.currentTimeMillis());
        try {
            Files.createDirectories(dir);
            Path temp = Files.createTempFile(dir, name, ".tmp");
            Files.writeString(temp, root.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("could not save blueprint " + name, e);
        }
    }

    /** The blueprint with this name, or empty when there is none or the file is broken. */
    public Optional<Blueprint> load(String name) {
        if (!validName(name)) {
            return Optional.empty();
        }
        Path file = dir.resolve(name + ".json");
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return BlueprintJson.fromJson(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** Every saved blueprint, sorted by name; broken files are skipped. */
    public List<Entry> list() {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<Entry> entries = new ArrayList<>();
        try (var files = Files.list(dir)) {
            files.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .forEach(path -> {
                        String name = path.getFileName().toString();
                        name = name.substring(0, name.length() - ".json".length());
                        try {
                            String text = Files.readString(path, StandardCharsets.UTF_8);
                            Optional<Blueprint> blueprint = BlueprintJson.fromJson(text);
                            if (blueprint.isEmpty()) {
                                return;
                            }
                            JsonObject root = JsonParser.parseString(text).getAsJsonObject();
                            Optional<UUID> author = Optional.empty();
                            if (root.has("author")) {
                                try {
                                    author = Optional.of(
                                            UUID.fromString(root.get("author").getAsString()));
                                } catch (IllegalArgumentException ignored) {
                                    author = Optional.empty();
                                }
                            }
                            long created =
                                    root.has("created") ? root.get("created").getAsLong() : 0L;
                            Blueprint bp = blueprint.get();
                            entries.add(new Entry(name, bp.width(), bp.height(), bp.depth(), author, created));
                        } catch (IOException | RuntimeException ignored) {
                            // A broken file is simply not listed; load() reports it as missing too.
                        }
                    });
        } catch (IOException e) {
            return List.of();
        }
        entries.sort(Comparator.comparing(Entry::name));
        return entries;
    }
}
