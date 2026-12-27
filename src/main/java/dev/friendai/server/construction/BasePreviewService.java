package dev.friendai.server.construction;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.construction.base.BasePlan;
import dev.friendai.features.construction.base.BasePlanner;
import dev.friendai.features.construction.base.BasePreview;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.features.construction.minecraft.base.BaseService;
import dev.friendai.features.construction.minecraft.task.BaseBuildTask;
import dev.friendai.protocol.build.BuildGhostView;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side complete-base layout previews: bounded outlines for the selected viable variant, bound to the saved
 * base revision. Confirmation rechecks the revision, terrain, permissions and companion before saving the chosen
 * variant and starting its build stage; cancel and refusal never change the world or the saved base.
 */
public final class BasePreviewService {
    private static final long TTL_MILLIS = GhostPreview.TTL_MILLIS;
    private static final Map<MinecraftServer, Map<UUID, Session>> SESSIONS = new WeakHashMap<>();

    private record Session(
            UUID sessionId,
            UUID owner,
            UUID companion,
            long baseId,
            long baseRevision,
            String dimension,
            List<BasePlan> variants,
            int variant,
            long expiresAtMillis) {
        boolean expired(long now) {
            return now >= expiresAtMillis;
        }

        Session withVariant(int next) {
            return new Session(
                    sessionId, owner, companion, baseId, baseRevision, dimension, variants, next, expiresAtMillis);
        }
    }

    private BasePreviewService() {}

    public static BuildGhostView start(
            ServerRuntime runtime,
            ServerLevel level,
            ServerPlayer owner,
            CompanionEntity companion,
            String name,
            int variant,
            long now) {
        if (owner == null) return refused(Optional.empty(), "", GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        if (companion == null) return refused(Optional.empty(), "", GhostPreview.ConfirmResult.Reason.NO_COMPANION);
        if (!owner.getUUID().equals(companion.ownerUuid())) {
            return refused(Optional.empty(), "", GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        }
        String dimension = level.dimension().identifier().toString();
        var book = runtime.placeService().book(companion);
        BasePlan base = findBase(book, name, dimension).orElse(null);
        if (base == null) {
            return refused(Optional.empty(), name, GhostPreview.ConfirmResult.Reason.NOT_FOUND);
        }
        BaseService service =
                new BaseService(runtime.placeService(), new MinecraftObtainSubtaskFactory()::createForBuild);
        List<BasePlan> variants = new ArrayList<>();
        for (BasePlanner.Option option : service.optionsFor(companion, base)) {
            variants.add(option.plan().withIdentity(base.id(), base.revision()));
        }
        if (variants.isEmpty()) {
            return refused(Optional.empty(), base.name(), GhostPreview.ConfirmResult.Reason.NOT_FOUND);
        }
        int selected = selectVariant(variants, base, variant);
        if (selected < 0) return refused(Optional.empty(), base.name(), GhostPreview.ConfirmResult.Reason.INVALID);
        Session session = new Session(
                UUID.randomUUID(),
                owner.getUUID(),
                companion.getUUID(),
                base.id(),
                base.revision(),
                dimension,
                List.copyOf(variants),
                selected,
                now + TTL_MILLIS);
        remember(level.getServer(), owner.getUUID(), session, now);
        return view(session, now);
    }

    public static BuildGhostView switchVariant(
            ServerLevel level, ServerPlayer owner, UUID sessionId, int variant, long now) {
        Session session = lookup(level.getServer(), owner, sessionId, now);
        if (session == null)
            return refused(Optional.ofNullable(sessionId), "", GhostPreview.ConfirmResult.Reason.STALE);
        if (!session.owner().equals(owner.getUUID())) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        }
        if (session.expired(now)) {
            remove(level.getServer(), sessionId);
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.EXPIRED);
        }
        if (!session.dimension().equals(level.dimension().identifier().toString())) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.WRONG_DIMENSION);
        }
        if (variant < 0 || variant >= session.variants().size()) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.INVALID);
        }
        Session next = session.withVariant(variant);
        remember(level.getServer(), owner.getUUID(), next, now);
        return view(next, now);
    }

    public static BuildGhostView confirm(
            ServerRuntime runtime, ServerLevel level, ServerPlayer owner, UUID sessionId, long now) {
        Session session = lookup(level.getServer(), owner, sessionId, now);
        if (session == null)
            return refused(Optional.ofNullable(sessionId), "", GhostPreview.ConfirmResult.Reason.STALE);
        if (!session.owner().equals(owner.getUUID())) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        }
        if (session.expired(now)) {
            remove(level.getServer(), sessionId);
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.EXPIRED);
        }
        if (!session.dimension().equals(level.dimension().identifier().toString())) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.WRONG_DIMENSION);
        }
        CompanionEntity companion = companion(level.getServer(), owner, session.companion());
        if (companion == null || !owner.getUUID().equals(companion.ownerUuid())) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.NO_COMPANION);
        }
        BasePlan current =
                runtime.placeService().book(companion).base(session.baseId()).orElse(null);
        if (current == null || current.revision() != session.baseRevision()) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.STALE);
        }
        BasePlan selected = session.variants().get(session.variant());
        BaseService service =
                new BaseService(runtime.placeService(), new MinecraftObtainSubtaskFactory()::createForBuild);
        List<String> problems = service.validate(companion, selected);
        if (!problems.isEmpty()) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.INVALID);
        }
        service.saveVariant(companion, selected);
        remove(level.getServer(), sessionId);
        try {
            JsonObject args = new JsonObject();
            args.addProperty("name", selected.name());
            args.addProperty("stage", 1);
            BaseBuildTask task = service.build(companion, args);
            companion.executionCoordinator().start(task, "build_base");
        } catch (RuntimeException failure) {
            return refused(Optional.of(sessionId), selected.name(), GhostPreview.ConfirmResult.Reason.INVALID);
        }
        return new BuildGhostView(
                BuildGhostView.Outcome.CONFIRMED,
                Optional.empty(),
                "base:" + selected.id(),
                selected.name(),
                selected.anchor().x(),
                selected.anchor().y(),
                selected.anchor().z(),
                0,
                0,
                selected.dimension(),
                0,
                List.of(),
                Optional.empty());
    }

    public static BuildGhostView cancel(ServerLevel level, ServerPlayer owner, UUID sessionId) {
        Session session = lookup(level.getServer(), owner, sessionId, System.currentTimeMillis());
        if (session == null)
            return refused(Optional.ofNullable(sessionId), "", GhostPreview.ConfirmResult.Reason.STALE);
        if (!session.owner().equals(owner.getUUID())) {
            return refused(Optional.of(sessionId), "", GhostPreview.ConfirmResult.Reason.FOREIGN_OWNER);
        }
        remove(level.getServer(), sessionId);
        return new BuildGhostView(
                BuildGhostView.Outcome.CANCELLED,
                Optional.empty(),
                "base:" + session.baseId(),
                "",
                0,
                0,
                0,
                0,
                0,
                "",
                0,
                List.of(),
                Optional.empty());
    }

    public static void tick(ServerRuntime runtime) {
        MinecraftServer server = runtime.server();
        if (server == null) return;
        Map<UUID, Session> sessions = SESSIONS.get(server);
        if (sessions == null || sessions.isEmpty()) return;
        long now = System.currentTimeMillis();
        sessions.values().removeIf(session -> session.expired(now));
    }

    private static BuildGhostView view(Session session, long now) {
        BasePlan selected = session.variants().get(session.variant());
        BasePreview preview =
                BasePreview.of(selected, session.variant(), session.variants().size());
        return new BuildGhostView(
                BuildGhostView.Outcome.ACTIVE,
                Optional.of(session.sessionId()),
                "base:" + session.baseId(),
                selected.name(),
                selected.anchor().x(),
                selected.anchor().y(),
                selected.anchor().z(),
                0,
                0,
                session.dimension(),
                Math.max(0L, session.expiresAtMillis() - now),
                List.of(),
                Optional.empty(),
                Optional.of(preview));
    }

    private static BuildGhostView refused(
            Optional<UUID> session, String entryId, GhostPreview.ConfirmResult.Reason reason) {
        return new BuildGhostView(
                BuildGhostView.Outcome.REFUSED,
                session,
                entryId,
                "",
                0,
                0,
                0,
                0,
                0,
                "",
                0,
                List.of(),
                Optional.of(reason));
    }

    private static Optional<BasePlan> findBase(
            dev.friendai.features.places.PlaceRegistry book, String name, String dimension) {
        if (name != null && !name.isBlank()) return book.base(name, dimension);
        return book.bases().stream()
                .filter(base -> base.dimension().equals(dimension))
                .findFirst();
    }

    private static int selectVariant(List<BasePlan> variants, BasePlan current, int requested) {
        if (requested < 0 || requested >= variants.size()) return -1;
        if (requested > 0) return requested;
        for (int i = 0; i < variants.size(); i++) {
            if (sameLayout(variants.get(i), current)) return i;
        }
        return 0;
    }

    private static boolean sameLayout(BasePlan first, BasePlan second) {
        if (first == null || second == null) return false;
        if (!first.anchor().equals(second.anchor())) return false;
        if (first.facilities().size() != second.facilities().size()) return false;
        for (int i = 0; i < first.facilities().size(); i++) {
            BasePlan.Facility a = first.facilities().get(i);
            BasePlan.Facility b = second.facilities().get(i);
            if (!a.kind().equals(b.kind()) || !a.anchor().equals(b.anchor())) return false;
        }
        if (first.corridors().size() != second.corridors().size()) return false;
        for (int i = 0; i < first.corridors().size(); i++) {
            BasePlan.Corridor a = first.corridors().get(i);
            BasePlan.Corridor b = second.corridors().get(i);
            if (!a.from().equals(b.from()) || !a.to().equals(b.to())) return false;
        }
        return true;
    }

    private static void remember(MinecraftServer server, UUID owner, Session session, long now) {
        Map<UUID, Session> sessions = SESSIONS.computeIfAbsent(server, ignored -> new LinkedHashMap<>());
        sessions.values().removeIf(existing -> existing.expired(now));
        sessions.entrySet().removeIf(entry -> entry.getValue().owner().equals(owner));
        sessions.put(session.sessionId(), session);
    }

    private static Session lookup(MinecraftServer server, ServerPlayer owner, UUID sessionId, long now) {
        Map<UUID, Session> sessions = SESSIONS.get(server);
        if (sessions == null || sessionId == null) return null;
        Session session = sessions.get(sessionId);
        if (session == null) return null;
        if (session.expired(now)) {
            sessions.remove(sessionId);
            return null;
        }
        return session;
    }

    private static void remove(MinecraftServer server, UUID sessionId) {
        Map<UUID, Session> sessions = SESSIONS.get(server);
        if (sessions != null) sessions.remove(sessionId);
    }

    private static CompanionEntity companion(MinecraftServer server, ServerPlayer owner, UUID entityId) {
        CompanionManager manager = CompanionManager.get(server);
        for (CompanionEntity candidate : manager.all()) {
            if (candidate.getUUID().equals(entityId) && owner.getUUID().equals(candidate.ownerUuid())) {
                return candidate;
            }
        }
        return null;
    }
}
