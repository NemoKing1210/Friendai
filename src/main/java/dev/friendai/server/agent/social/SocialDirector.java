package dev.friendai.server.agent.social;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.verify.LoopMetrics;
import dev.friendai.entity.CompanionCarryData;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.social.CombatCommentary;
import dev.friendai.features.social.ConversationCadence;
import dev.friendai.features.social.CrewTopics;
import dev.friendai.features.social.InteractionStyle;
import dev.friendai.features.social.JokeBank;
import dev.friendai.features.social.OwnerConversation;
import dev.friendai.features.social.OwnerSmallTalk;
import dev.friendai.features.social.SocialActivity;
import dev.friendai.features.social.SocialMemoryRepository;
import dev.friendai.features.social.SocialMemorySave;
import dev.friendai.features.social.SocialTopics;
import dev.friendai.features.social.TeammateBonds;
import dev.friendai.features.social.TopicBank;
import dev.friendai.features.social.TopicCandidate;
import dev.friendai.features.social.TopicCandidates;
import dev.friendai.features.social.TopicRing;
import dev.friendai.features.social.TopicTaste;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.diagnostics.LogCategory;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.foundation.diagnostics.LogLevel;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.world.movement.EntityTargets;
import dev.friendai.world.targeting.Threats;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * Decides when the companion may speak first, and about what.
 *
 * <p>Only facts start a line: the newest death it remembers, said once, when the owner is near enough to hear it and
 * free. The pace is {@link ConversationCadence} — a per-scene gap with jitter, a quiet window after the owner speaks
 * and a backoff when a line drew nothing — so an ignored question is not repeated. One bounded
 * {@link BrainEvent.SocialOpening} rides the normal turn, which carries no tools.
 *
 * <p>A happening always wins: when there is none to tell and the pace allows a line, the companion may instead open a
 * subject of its own, taken from {@link TopicBank} in the owner's learned language and never one it already raised
 * ({@link TopicRing}). That line is {@code ORDINARY} and carries an empty happenings list, so a topic and a fact are
 * never spoken together. The raised subjects and the taste learned from answers are {@link SocialMemorySave}d by their
 * own owner record, loaded on first use and saved whenever they change, so a restart does not repeat a subject or
 * forget a preference.
 *
 * <p>Every twenty minutes each owner's {@link SocialActivity} counters — spoken, held, dropped lines, owner messages
 * and happenings seen — are written as one line to that owner's debug log and then cleared. The same window writes
 * the owner's {@link LoopMetrics} line, which counts verified and refused goals, duplicate refusals and interrupts.
 * This changes nothing about when a line is spoken: it only makes the companion's silence or noise measurable on a
 * running server.
 */
public final class SocialDirector {
    /** One look per second is plenty for a line that happens at most every couple of minutes. */
    private static final int LOOK_EVERY_TICKS = 20;
    /** An answer to a raised subject arrives within this window; after it, the silence counts against the subject. */
    private static final long ANSWER_WINDOW_TICKS = 1_800;
    /** A line nobody could hear waits this long, then is dropped once and never repeated. */
    private static final long WAIT_TICKS = 6_000;
    /** How often the per-owner counters reach the debug log: twenty minutes of server ticks. */
    private static final int REPORT_EVERY_TICKS = 24_000;
    /** Quiet-moment story gap in game milliseconds: three minutes between stories. */
    private static final long STORY_MIN_GAP_MILLIS = 180_000L;

    /** The happening keys already spoken about, per owner. */
    private final Map<UUID, java.util.Set<String>> announced = new HashMap<>();
    /** A line waiting for the owner to be free, with the tick it was first held. */
    private final Map<UUID, Held> held = new HashMap<>();
    /** The pace of unprompted lines, per owner. */
    private final Map<UUID, ConversationCadence> cadence = new HashMap<>();
    /** The subjects already raised, per owner, so an opener is not repeated. Loaded from the record on first use. */
    private final Map<UUID, TopicRing> topics = new HashMap<>();
    /** What the owner seems to like talking about, learned only from whether they answered. */
    private final Map<UUID, TopicTaste> taste = new HashMap<>();
    /** The owner record that carries the ring and the taste across a restart. */
    private final SocialMemoryRepository memory;
    /** The subject raised last, and when, so an answer or a silence can be counted once. */
    private final Map<UUID, PendingTopic> pendingTopic = new HashMap<>();
    /** What happened in the current window, per owner: logged and then cleared, never player-facing. */
    private final Map<UUID, SocialActivity> activity = new HashMap<>();
    /** The bounded combat-commentary policy beside the cadence, per owner. */
    private final Map<UUID, CombatCommentary> combat = new HashMap<>();
    /** Per-owner story cooldown and no-repeat history. */
    private final Map<UUID, JokeBank.History> jokeHistory = new HashMap<>();
    /** Per-owner casual owner-facing policy: which kinds are allowed and how far apart each kind must stay. */
    private final Map<UUID, OwnerConversation> ownerConversation = new HashMap<>();
    /** The activity state last observed for each owner, so transitions start the quiet window once, not every look. */
    private final Map<UUID, String> seenActivity = new HashMap<>();

    /** One bounded work request per owner, shared by all idle companions, with a cooldown before asking again. */
    private record WorkRequest(CompanionId speaker, long at) {}

    private static final long WORK_REQUEST_COOLDOWN_TICKS = 1_200L;
    private final Map<UUID, WorkRequest> workRequests = new HashMap<>();

    public SocialDirector(SocialMemoryRepository memory) {
        this.memory = memory;
    }

    private final Map<UUID, Boolean> routineSpeech = new HashMap<>();

    public boolean allowsRoutineSpeech(UUID owner) {
        return routineSpeech.computeIfAbsent(owner, id -> memory.state(id).routineSpeech());
    }

    public void setRoutineSpeech(UUID owner, boolean enabled) {
        if (allowsRoutineSpeech(owner) != enabled) {
            routineSpeech.put(owner, enabled);
            persist(owner);
        }
    }

    private record PendingTopic(String topic, long raisedAt) {}

    enum FactKind {
        NEWS,
        ROUTINE,
        COMBAT_ROUTINE,
        COMBAT_URGENT
    }

    /** One line worth saying and its identity, committed only when the line is actually posted. */
    record Fact(String text, String key, FactKind kind) {
        boolean deferDuringOwnerJob() {
            return kind == FactKind.ROUTINE;
        }

        BrainEvent.SocialOpening.Urgency openingUrgency() {
            return kind == FactKind.NEWS || kind == FactKind.COMBAT_URGENT
                    ? BrainEvent.SocialOpening.Urgency.HIGH
                    : BrainEvent.SocialOpening.Urgency.ORDINARY;
        }

        boolean combat() {
            return kind == FactKind.COMBAT_ROUTINE || kind == FactKind.COMBAT_URGENT;
        }

        CombatCommentary.Urgency combatUrgency() {
            return kind == FactKind.COMBAT_URGENT ? CombatCommentary.Urgency.URGENT : CombatCommentary.Urgency.ROUTINE;
        }
    }

    private record Held(Fact fact, long since) {}

    private CombatCommentary combatOf(UUID owner) {
        return combat.computeIfAbsent(owner, ignored -> new CombatCommentary());
    }

    /**
     * Whether an unprompted combat notice may reach the brain now. Ambient speech off or the owner's routine chatter
     * off suppresses every combat notice; otherwise routine start/end/ammo news shares the one-line-per-window policy
     * with danger lines, while an urgent warning (retreating) gets through sooner.
     */
    public boolean allowCombatNotice(UUID owner, String text, long gameTime, boolean ambientSpeech) {
        if (!CombatCommentary.isCombatNotice(text)) {
            return true;
        }
        if (!ambientSpeech || !allowsRoutineSpeech(owner)) {
            return false;
        }
        CombatCommentary notice = combatOf(owner);
        CombatCommentary.Urgency urgency = CombatCommentary.noticeUrgency(text);
        int tick = (int) gameTime;
        if (!notice.allowed(urgency, tick)) {
            return false;
        }
        notice.record(urgency, tick);
        return true;
    }

    /** The owner said something: no unprompted line for the cadence's quiet window. */
    public void ownerSpoke(UUID owner, long gameTime) {
        ownerSpoke(owner, gameTime, "");
    }

    /**
     * The owner's own words, so the answer window can tell a real reaction from an unrelated order. The old form keeps
     * working and teaches nothing about the subject, exactly as if the line did not engage it.
     */
    public void ownerSpoke(UUID owner, long gameTime, String latestOwnerLine) {
        activityOf(owner).ownerSpoke();
        cadence.computeIfAbsent(owner, ignored -> new ConversationCadence()).ownerSpoke((int) gameTime);
        PendingTopic pending = pendingTopic.remove(owner);
        if (pending != null && gameTime - pending.raisedAt() <= ANSWER_WINDOW_TICKS) {
            // Only an actual reaction to the subject counts: an unrelated order that arrived while the question waited
            // is not engagement, and an explicit refusal teaches the opposite.
            switch (dev.friendai.features.social.SocialRelevance.response(latestOwnerLine, pending.topic())) {
                case ENGAGED -> {
                    tasteOf(owner).answered(pending.topic());
                    persist(owner);
                }
                case REJECTED -> {
                    tasteOf(owner).ignored(pending.topic());
                    persist(owner);
                }
                case UNRELATED -> {
                    // Teach nothing: the window expired without a real answer.
                }
            }
        }
    }

    /**
     * Someone other than the owner spoke. The line is counted for the window, but it must not reset the owner's
     * cadence: the owner has been silent, so the companion may still open a line when the context allows it.
     */
    public void guestSpoke(UUID owner) {
        activityOf(owner).guestSpoke();
    }

    /** A delivered companion line starts the same quiet window without counting as an owner answer. */
    public void companionSpoke(UUID owner, long gameTime) {
        cadence.computeIfAbsent(owner, ignored -> new ConversationCadence()).companionSpoke((int) gameTime);
    }

    /** A task or plan result was just posted to the brain: no opening until that report has had a turn of its own. */
    public void workReported(UUID owner, long gameTime) {
        cadence.computeIfAbsent(owner, ignored -> new ConversationCadence()).workReported((int) gameTime);
    }

    public void tick(ServerRuntime runtime) {
        long ticks = runtime.server().getTickCount();
        if (ticks > 0 && ticks % REPORT_EVERY_TICKS == 0) {
            reportLoops(runtime);
        }
        if (!runtime.config().chat.ambientSpeech) {
            return;
        }
        if (ticks % LOOK_EVERY_TICKS != 0) {
            return;
        }
        if (ticks > 0 && ticks % REPORT_EVERY_TICKS == 0) {
            reportActivity(runtime);
        }
        tickOpenings(runtime, runtime.server().overworld().getGameTime());
    }

    /**
     * Runs one opening decision for every loaded companion at the supplied game time. Called by {@link #tick} on its
     * look cadence; exposed for deterministic fixtures that advance the social clock without waiting real ticks.
     */
    public void tickOpenings(ServerRuntime runtime, long now) {
        tickOpenings(runtime, now, null);
    }

    /**
     * Runs one opening decision for one owner's companions only, without touching any other owner's cadence, answer
     * witnesses or pending lines. Deterministic fixtures use it so a jumped social clock cannot leak across owners.
     */
    public void tickOpeningsFor(UUID owner, ServerRuntime runtime, long now) {
        if (owner == null) {
            return;
        }
        tickOpenings(runtime, now, owner);
    }

    private void tickOpenings(ServerRuntime runtime, long now, UUID onlyOwner) {
        if (!runtime.config().chat.ambientSpeech) {
            return;
        }
        expireAnswers(now, onlyOwner);
        runtime.activityOffers().expire(runtime, now);
        int hearing = runtime.config().chat.hearingRadius;
        var companions = onlyOwner == null
                ? runtime.companions().all()
                : runtime.companions().all().stream()
                        .filter(companion -> onlyOwner.equals(companion.ownerUuid()))
                        .toList();
        var workingOwners = new java.util.HashSet<UUID>();
        for (CompanionEntity companion : companions) {
            if (ownerJobActive(companion)) {
                workingOwners.add(companion.ownerUuid());
            }
        }
        List<CompanionEntity> speakers = new ArrayList<>(companions);
        speakers.sort(java.util.Comparator.comparingInt(this::speakerTurns)
                .thenComparingLong(companion ->
                        companion.companionId().map(Object::hashCode).orElse(0)));
        for (CompanionEntity companion : speakers) {
            UUID owner = companion.ownerUuid();
            if (owner == null) {
                continue;
            }
            boolean online = companion.owner().isPresent();
            ServerPlayer player = companion.owner().orElse(null);
            if (!online && !runtime.config().autonomy.whileOffline) {
                continue;
            }
            if (online && runtime.memory().book(owner).ownerLanguage(owner).isEmpty()) {
                continue;
            }
            boolean allowRoutine = allowsRoutineSpeech(owner);
            if (!online) {
                // During a permitted owner absence only a local exchange between safe, idle teammates is allowed.
                if (allowRoutine) {
                    postLocalExchange(runtime, owner, companion, companions, hearing, now);
                }
                continue;
            }
            Fact fact = nextFact(runtime, owner, companion, allowRoutine);
            if (fact == null && !allowRoutine) {
                continue;
            }
            ConversationCadence.Scene scene = scene(companion, player, hearing);
            boolean activeJob = workingOwners.contains(owner);
            boolean freeTimeOn = runtime.freeTime().state(owner).on();
            // The quiet window starts when work or free time begins or ends, not on every look: a long job or shift
            // must eventually leave room for one casual owner-facing line, while a fresh report still silences it.
            String activity = activeJob ? "job" : (freeTimeOn ? "free-time" : "");
            String previousActivity = seenActivity.put(owner, activity);
            if (!activity.equals(previousActivity) && (previousActivity != null || !activity.isEmpty())) {
                workReported(owner, now);
            }
            if (activeJob && fact != null && fact.deferDuringOwnerJob()) {
                hold(owner, fact, now);
                continue;
            }
            if (scene == ConversationCadence.Scene.AWAY || !free(player, companion)) {
                if (fact != null) {
                    hold(owner, fact, now);
                } else if (allowRoutine) {
                    postLocalExchange(runtime, owner, companion, companions, hearing, now);
                }
                continue;
            }
            ConversationCadence pace = cadence.computeIfAbsent(owner, ignored -> new ConversationCadence());
            if (!pace.maySpeak(scene, (int) now)
                    || (fact != null && fact.deferDuringOwnerJob() && !pace.mayOpenTopic((int) now))) {
                continue;
            }
            Held waiting = held.get(owner);
            if (waiting != null && fact != null && waiting.fact().key().equals(fact.key())) {
                held.remove(owner);
            }
            if (fact != null) {
                // The line is only now committed: a quiet window or a held line must not consume the fact.
                announced
                        .computeIfAbsent(owner, ignored -> new java.util.HashSet<>())
                        .add(fact.key());
                if (fact.combat()) {
                    combatOf(owner).record(fact.combatUrgency(), (int) now);
                }
                // A happening is news: it takes the line alone and a topic is not considered at all.
                runtime.sessions()
                        .post(
                                owner,
                                companion.companionId().orElse(null),
                                new BrainEvent.SocialOpening(fact.openingUrgency(), List.of(fact.text()), "", false));
                // A statement, not a question: nothing waits for an answer.
                pendingTopic.remove(owner);
                pace.recordLine(scene, (int) now, false, false);
                pace.speakerOpened(companion.companionId().orElse(null));
                activityOf(owner).line(true);
                continue;
            }
            if (allowRoutine
                    && !freeTimeOn
                    && runtime.companions().loadedForOwner(owner).size() >= 2
                    && runtime.memory()
                            .book(owner)
                            .facts(new Subject.Player(owner))
                            .isEmpty()
                    && runtime.memory().book(owner).facts(Subject.WORLD).isEmpty()
                    && maybeAskForWork(runtime, owner, companion, companions, hearing, pace, scene, now)) {
                continue;
            }
            if (activeJob || freeTimeOn) {
                // A work break or a free-time shift allows one casual owner-facing line and one local teammate
                // exchange, alternating on the shared cadence so the two audiences never double up.
                if (allowRoutine) {
                    if (pace.prefersTeammate()) {
                        if (!postLocalExchange(runtime, owner, companion, companions, hearing, now)) {
                            postOwnerChatter(runtime, owner, companion, scene, pace, activeJob, freeTimeOn, now);
                        }
                    } else if (!postOwnerChatter(runtime, owner, companion, scene, pace, activeJob, freeTimeOn, now)) {
                        postLocalExchange(runtime, owner, companion, companions, hearing, now);
                    }
                }
                continue;
            }
            // Small talk waits for the job's report to have a turn of its own. An opener posted beside the report, or
            // while a turn runs or events wait, is batched with them, and a batch that carries an opening has no
            // tools: the companion then talks about the job instead of finishing it. News above is not held back.
            if (!pace.mayOpenTopic((int) now)
                    || companion
                            .companionId()
                            .flatMap(runtime.sessions()::brainOf)
                            .map(dev.friendai.agent.turn.CompanionBrain::hasPendingWork)
                            .orElse(false)) {
                continue;
            }
            if (runtime.activityOffers().maybeOffer(runtime, owner, companion, player, pace, scene, now)) {
                pace.recordLine(scene, (int) now, false, false);
                pace.speakerOpened(companion.companionId().orElse(null));
                activityOf(owner).line(false);
                continue;
            }
            CompanionEntity listener = pace.prefersTeammate()
                    ? idleListener(pace, runtime, companion, player, companions, hearing, (int) now)
                    : null;
            boolean mayAsk = listener != null || pace.mayAskQuestion();
            TopicCandidate topic = nextTopic(runtime, owner, mayAsk, true, listener != null);
            if (topic == null) {
                tellStoryIfEligible(runtime, owner, companion, scene, pace, now);
                continue;
            }
            boolean asks = topic.asks() && mayAsk;
            // Commit the identity only now, when the event is actually posted: choosing alone remembers nothing.
            TopicRing ring = topicRing(owner);
            ring.remember(topic.id());
            persist(owner);
            BrainEvent opening = listener == null
                    ? new BrainEvent.SocialOpening(
                            BrainEvent.SocialOpening.Urgency.ORDINARY, List.of(), topic.text(), asks)
                    : new BrainEvent.TeammateOpening(
                            listener.companionId().orElseThrow(),
                            listener.getName().getString(),
                            topic.text());
            runtime.sessions().post(owner, companion.companionId().orElse(null), opening);
            // Only an owner-facing question waits for an owner answer; the taste window follows that subject.
            if (listener == null && asks) {
                pendingTopic.put(owner, new PendingTopic(topic.text(), now));
            } else {
                pendingTopic.remove(owner);
            }
            pace.recordTopic(scene, (int) now, listener == null && asks, listener != null);
            pace.speakerOpened(companion.companionId().orElse(null));
            if (listener != null) {
                pace.partnerSpoke(listener.companionId().orElse(null), (int) now);
            }
            activityOf(owner).line(false);
        }
    }

    /**
     * An idle companion with no runnable queue work or active free-time goal asks its leader for concrete work when
     * that leader can hear it, otherwise asks the owner directly. One shared cooldown per owner prevents duplicate
     * requests from several idle bodies; an unavailable or unsafe state asks nothing.
     */
    boolean maybeAskForWork(
            ServerRuntime runtime,
            UUID owner,
            CompanionEntity companion,
            Iterable<CompanionEntity> companions,
            int hearing,
            ConversationCadence pace,
            ConversationCadence.Scene scene,
            long now) {
        if (owner == null || companion == null || !bodySafeForChat(companion)) return false;
        if (!idleForWork(runtime, companion)) return false;
        if (!pace.mayOpenTopic((int) now)) return false;
        WorkRequest previous = workRequests.get(owner);
        if (previous != null) {
            if (now - previous.at() < WORK_REQUEST_COOLDOWN_TICKS) return false;
            workRequests.remove(owner);
        }
        CompanionId self = companion.companionId().orElse(null);
        if (self == null) return false;
        CompanionRoster roster = runtime.companions().roster().roster();
        CompanionId leaderId = roster.primaryId(owner).orElse(null);
        CompanionEntity leader = leaderId == null || leaderId.equals(self)
                ? null
                : runtime.companions().findById(leaderId).orElse(null);
        boolean leaderEligible = leader != null
                && leader != companion
                && leader.isAlive()
                && !leader.isRemoved()
                && leader.level() == companion.level()
                && CompanionSpeaker.canHearTeammate(companion, leader, hearing)
                && leader.getTarget() == null;
        if (leaderEligible) {
            String workerName = companion.getName().getString();
            // The request reaches the leader as a teammate opening addressed back to the idle worker; the leader
            // can assign one concrete task or say none is available, while the worker's body stays idle.
            runtime.sessions()
                    .post(
                            owner,
                            leaderId,
                            new BrainEvent.TeammateOpening(self, workerName, TopicBank.WORK_REQUEST_TOPIC));
            workRequests.put(owner, new WorkRequest(self, now));
            topicRing(owner).remember(TopicBank.WORK_REQUEST_ID);
            persist(owner);
            pace.recordTopic(ConversationCadence.Scene.FREE, (int) now, false, true);
            pace.speakerOpened(self);
            pace.partnerSpoke(leaderId, (int) now);
            activityOf(owner).line(false);
            return true;
        }
        if (companion.owner().isEmpty()) return false;
        runtime.sessions()
                .post(
                        owner,
                        self,
                        new BrainEvent.SocialOpening(
                                BrainEvent.SocialOpening.Urgency.ORDINARY,
                                List.of(),
                                TopicBank.WORK_REQUEST_OWNER_TOPIC,
                                true));
        workRequests.put(owner, new WorkRequest(self, now));
        topicRing(owner).remember(TopicBank.WORK_REQUEST_ID);
        persist(owner);
        pendingTopic.put(owner, new PendingTopic(TopicBank.WORK_REQUEST_OWNER_TOPIC, now));
        pace.recordTopic(scene, (int) now, true, false);
        pace.speakerOpened(self);
        activityOf(owner).line(false);
        return true;
    }

    private static boolean idleForWork(ServerRuntime runtime, CompanionEntity companion) {
        var runner = companion.executionCoordinator();
        if (runner.hasWork() || runner.paused() || runner.suspended()) return false;
        if (!runner.queue().jobs().isEmpty() || !runner.queue().plans().isEmpty()) return false;
        var free = runtime.freeTime().state(companion.ownerUuid());
        if (free.on()) return false;
        return companion.getTarget() == null;
    }

    /**
     * One short local exchange between two safe, idle teammates during a work break, free-time lull or permitted
     * owner absence. It uses the same cadence and topic ring as an owner-facing opening, so it never exceeds the
     * owner-wide rate and never repeats a subject; a working, hungry, hurt, held or threatened body is never picked.
     */
    private boolean postLocalExchange(
            ServerRuntime runtime,
            UUID owner,
            CompanionEntity speaker,
            Iterable<CompanionEntity> companions,
            int hearing,
            long now) {
        if (!bodySafeForChat(speaker)) {
            return false;
        }
        if (runtime.sessions()
                .brainOf(speaker.companionId().orElseThrow())
                .map(dev.friendai.agent.turn.CompanionBrain::hasPendingWork)
                .orElse(false)) {
            return false;
        }
        ConversationCadence pace = cadenceOf(owner);
        if (!pace.maySpeak(ConversationCadence.Scene.FREE, (int) now)) {
            return false;
        }
        if (!pace.prefersTeammate()) {
            // Local-only exchanges keep the teammate rhythm without nudging the owner-facing alternation.
        }
        CompanionEntity listener = idleListener(pace, runtime, speaker, null, companions, hearing, (int) now);
        if (listener == null) {
            return false;
        }
        TopicCandidate topic = nextTopic(runtime, owner, pace.mayAskQuestion(), true, true);
        if (topic == null) {
            return false;
        }
        TopicRing ring = topicRing(owner);
        ring.remember(topic.id());
        persist(owner);
        boolean asks = topic.asks() && pace.mayAskQuestion();
        runtime.sessions()
                .post(
                        owner,
                        speaker.companionId().orElse(null),
                        new BrainEvent.TeammateOpening(
                                listener.companionId().orElseThrow(),
                                listener.getName().getString(),
                                topic.text()));
        pace.recordTopic(ConversationCadence.Scene.FREE, (int) now, false, true);
        pendingTopic.remove(owner);
        pace.speakerOpened(speaker.companionId().orElse(null));
        pace.partnerSpoke(listener.companionId().orElse(null), (int) now);
        activityOf(owner).line(false);
        return true;
    }

    /**
     * One casual owner-facing line while the companion works or runs a free-time shift. The pure
     * {@link OwnerConversation} policy and the shared cadence decide whether the moment allows it; only verified
     * surroundings, task, carried item and neutral bank questions produce the model-phrased descriptor, which rides
     * the ordinary {@link BrainEvent.SocialOpening} event with no tools.
     */
    private boolean postOwnerChatter(
            ServerRuntime runtime,
            UUID owner,
            CompanionEntity companion,
            ConversationCadence.Scene scene,
            ConversationCadence pace,
            boolean activeJob,
            boolean freeTimeOn,
            long now) {
        if (companion == null || !companion.isAlive() || companion.isRemoved()) {
            return false;
        }
        boolean pendingWork = companion
                .companionId()
                .flatMap(runtime.sessions()::brainOf)
                .map(dev.friendai.agent.turn.CompanionBrain::hasPendingWork)
                .orElse(false);
        boolean fresh = !pace.mayOpenTopic((int) now);
        boolean engaged = runtime.conversationFocus().hasFocus(owner, Audience.PUBLIC)
                || runtime.conversationFocus().hasFocus(owner, Audience.PRIVATE);
        OwnerConversation.Context context = new OwnerConversation.Context(
                scene,
                true,
                true,
                activeJob,
                freeTimeOn,
                fresh,
                pendingWork,
                runtime.config().chat.ambientSpeech,
                allowsRoutineSpeech(owner),
                engaged,
                InteractionStyle.parse(runtime.config().companion.interactionStyle));
        OwnerConversation policy = ownerConversation.computeIfAbsent(owner, ignored -> new OwnerConversation());
        if (!policy.allowed(context) || !pace.maySpeak(scene, (int) now)) {
            return false;
        }
        boolean mayAsk = pace.mayAskQuestion();
        List<OwnerSmallTalk.Opener> openers =
                new ArrayList<>(OwnerSmallTalk.candidates(ownerFacts(companion, freeTimeOn)));
        if (mayAsk) {
            for (TopicBank.Intent intent : TopicBank.intents()) {
                openers.add(new OwnerSmallTalk.Opener(
                        OwnerConversation.Kind.QUESTION, new TopicCandidate(intent.id(), intent.prompt(), true)));
            }
        }
        TopicRing ring = topicRing(owner);
        String language = runtime.memory().book(owner).ownerLanguage(owner).orElse(null);
        for (OwnerConversation.Kind kind : OwnerConversation.preferredOrder(context.style(), mayAsk)) {
            if (!policy.mayOpen(kind, context, (int) now)) {
                continue;
            }
            for (OwnerSmallTalk.Opener opener : openers) {
                if (opener.kind() != kind) {
                    continue;
                }
                TopicCandidate candidate = opener.candidate();
                if (TopicCandidates.allowed(List.of(candidate), ring, language, mayAsk)
                        .isEmpty()) {
                    continue;
                }
                boolean asks = kind == OwnerConversation.Kind.QUESTION && mayAsk;
                ring.remember(candidate.id());
                persist(owner);
                policy.record(kind, (int) now);
                runtime.sessions()
                        .post(
                                owner,
                                companion.companionId().orElse(null),
                                new BrainEvent.SocialOpening(
                                        BrainEvent.SocialOpening.Urgency.ORDINARY,
                                        List.of(),
                                        candidate.text(),
                                        asks,
                                        kind));
                if (asks) {
                    pendingTopic.put(owner, new PendingTopic(candidate.text(), now));
                } else {
                    pendingTopic.remove(owner);
                }
                pace.recordTopic(scene, (int) now, asks, false);
                pace.speakerOpened(companion.companionId().orElse(null));
                activityOf(owner).line(false);
                return true;
            }
        }
        return false;
    }

    /** The verified facts a casual descriptor may name, read from the live body; nothing is guessed. */
    private static OwnerSmallTalk.Facts ownerFacts(CompanionEntity companion, boolean freeTimeOn) {
        String biome = "";
        boolean night = false;
        boolean raining = false;
        String dimension = "";
        if (companion.level() != null) {
            night = companion.level().isDarkOutside();
            raining = companion.level().isRainingAt(companion.blockPosition());
            dimension = companion.level().dimension().identifier().getPath();
            biome = companion
                    .level()
                    .getBiome(companion.blockPosition())
                    .unwrapKey()
                    .map(key -> key.identifier().getPath())
                    .orElse("");
        }
        String activity = companion.executionCoordinator().currentToolName();
        return new OwnerSmallTalk.Facts(biome, night, raining, dimension, activity, carriedItem(companion), freeTimeOn);
    }

    /** The first non-empty carried stack as a readable item name with its count, or empty for an empty bag. */
    private static String carriedItem(CompanionEntity companion) {
        var bag = companion.inventory();
        if (bag == null) {
            return "";
        }
        for (int slot = 0; slot < bag.getContainerSize(); slot++) {
            var stack = bag.getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .getKey(stack.getItem())
                    .getPath()
                    .replace('_', ' ');
            return stack.getCount() > 1 ? stack.getCount() + " " + id : id;
        }
        return "";
    }

    /** A body that is alive, not working, not in danger or hunger trouble, and free of held, paused or queued work. */
    private static boolean bodySafeForChat(CompanionEntity body) {
        if (body == null || !body.isAlive() || body.isRemoved() || !body.idle()) {
            return false;
        }
        var runner = body.executionCoordinator();
        return body.getTarget() == null
                && !body.isSleeping()
                && !body.isPassenger()
                && !runner.paused()
                && !runner.suspended()
                && !runner.stoppedByOrder()
                && !runner.autonomousActive()
                && runner.holdReason().isEmpty()
                && body.getHealth() >= body.getMaxHealth() * 0.5f
                && body.hunger().food() >= 6
                && runner.queue().jobs().stream()
                        .noneMatch(job -> !dev.friendai.execution.queue.JobQueue.terminal(job));
    }

    /**
     * The held line if it is still fresh, otherwise the newest unspoken fact: a journal entry, or a death. Selecting
     * a fact never marks it as spoken; the caller commits its identity only when the line is actually posted, so a
     * quiet window, a threat or a hold cannot swallow a happening silently.
     */
    private Fact nextFact(ServerRuntime runtime, UUID owner, CompanionEntity companion, boolean allowRoutine) {
        long now = runtime.server().overworld().getGameTime();
        java.util.Set<String> spoken = announced.computeIfAbsent(owner, ignored -> new java.util.HashSet<>());
        Held waiting = held.get(owner);
        if (waiting != null) {
            if (now - waiting.since() > WAIT_TICKS) {
                held.remove(owner);
                activityOf(owner).dropped();
                // A line nobody could hear is dropped once; keeping its key stops the same fact from returning later.
                spoken.add(waiting.fact().key());
                waiting = null;
            } else if (!waiting.fact().deferDuringOwnerJob()
                    && (allowRoutine || !waiting.fact().combat())) {
                return waiting.fact();
            }
        }
        Fact danger = allowRoutine ? dangerFact(runtime, owner, companion, spoken, now) : null;
        if (danger != null) {
            return danger;
        }
        Fact journalFact = nextJournalFact(runtime.memory().book(owner).journal(owner), spoken);
        if (journalFact != null && !journalFact.deferDuringOwnerJob()) {
            return journalFact;
        }
        // No journal yet (an older world, or the feed was not registered): fall back to the recorded death.
        Optional<DeathRecord> death = CompanionCarryData.get(runtime.server()).lastDeath(owner);
        if (death.isPresent()) {
            String key = "record:" + death.get().tick();
            boolean journalAlreadyHasDeath = runtime.memory()
                    .book(owner)
                    .journal(owner)
                    .contains("mydeath:" + death.get().tick());
            if (!journalAlreadyHasDeath && !spoken.contains(key)) {
                return new Fact("companion death record: died at " + death.get().describe(), key, FactKind.NEWS);
            }
        }
        if (allowRoutine && waiting != null) {
            return new Fact(waiting.fact().text(), waiting.fact().key(), FactKind.ROUTINE);
        }
        return allowRoutine ? journalFact : null;
    }

    /**
     * The newest unspoken happening that may be said now (news before routine), or the newest deferred routine
     * happening when only routine ones remain; null when every entry has been spoken.
     */
    static Fact nextJournalFact(dev.friendai.foundation.social.HappeningJournal journal, java.util.Set<String> spoken) {
        Fact routine = null;
        for (var happening : journal.recent(dev.friendai.foundation.social.HappeningJournal.MAX_ENTRIES)) {
            if (spoken.contains(happening.key())) {
                continue;
            }
            Fact candidate = new Fact(
                    happening.text(),
                    happening.key(),
                    happening.importance() == dev.friendai.foundation.social.Happening.Importance.LOW
                                    || happening.kind() == dev.friendai.foundation.social.Happening.Kind.ADVANCEMENT
                            ? FactKind.ROUTINE
                            : FactKind.NEWS);
            if (!candidate.deferDuringOwnerJob()) {
                return candidate;
            }
            if (routine == null) {
                routine = candidate;
            }
        }
        return routine;
    }

    /**
     * A group of verified hostile mobs close to the companion becomes one bounded fact: duplicates are counted and
     * the text is keyed by the group so it is not repeated per entity. Routine danger lines share the commentary
     * window; a real danger to the companion or owner (low health, owner hurt or targeted) is urgent and bypasses
     * the routine window.
     */
    private Fact dangerFact(
            ServerRuntime runtime, UUID owner, CompanionEntity companion, java.util.Set<String> spoken, long now) {
        if (companion == null || companion.getTarget() != null) return null;
        var dangers = Threats.dangersNear(
                (net.minecraft.server.level.ServerLevel) companion.level(), companion.position(), 12, companion);
        if (dangers.isEmpty()) return null;
        java.util.List<String> labels = new ArrayList<>();
        ServerPlayer ownerPlayer = companion.owner().orElse(null);
        boolean ownerTargeted = false;
        for (var danger : dangers) {
            labels.add(EntityTargets.label(danger).replace('_', ' '));
            if (danger instanceof net.minecraft.world.entity.Mob mob
                    && ownerPlayer != null
                    && mob.getTarget() == ownerPlayer) {
                ownerTargeted = true;
            }
        }
        String line = CombatCommentary.dangerFact(labels);
        if (line.isEmpty()) return null;
        boolean urgent = companion.getHealth() <= companion.getMaxHealth() * 0.5F
                || (ownerPlayer != null && ownerPlayer.hurtTime > 0)
                || ownerTargeted;
        String key = (urgent ? "danger-urgent:" : "danger:") + line;
        if (spoken.contains(key)) return null;
        CombatCommentary.Urgency urgency = urgent ? CombatCommentary.Urgency.URGENT : CombatCommentary.Urgency.ROUTINE;
        if (!combatOf(owner).allowed(urgency, (int) now)) return null;
        return new Fact(line, key, urgent ? FactKind.COMBAT_URGENT : FactKind.COMBAT_ROUTINE);
    }

    /** A raised subject nobody answered stops counting as liked once its window closes. */
    private void expireAnswers(long now, UUID onlyOwner) {
        for (var entry : new java.util.ArrayList<>(pendingTopic.entrySet())) {
            if (onlyOwner != null && !onlyOwner.equals(entry.getKey())) {
                continue;
            }
            if (now - entry.getValue().raisedAt() > ANSWER_WINDOW_TICKS) {
                pendingTopic.remove(entry.getKey());
                tasteOf(entry.getKey()).ignored(entry.getValue().topic());
                persist(entry.getKey());
            }
        }
    }

    private int speakerTurns(CompanionEntity companion) {
        if (companion.ownerUuid() == null || companion.companionId().isEmpty()) {
            return 0;
        }
        return cadenceOf(companion.ownerUuid())
                .speakerTurns(companion.companionId().orElse(null));
    }

    private ConversationCadence cadenceOf(UUID owner) {
        return cadence.computeIfAbsent(owner, ignored -> new ConversationCadence());
    }

    /**
     * The eligible partner to address next: nearby, available, with no pending turn, and chosen by least recent
     * participation, distance and stable identity. A reserved short exchange keeps its pair until it ends.
     */
    private CompanionEntity idleListener(
            ConversationCadence pace,
            ServerRuntime runtime,
            CompanionEntity speaker,
            ServerPlayer player,
            Iterable<CompanionEntity> companions,
            int hearing,
            int now) {
        List<CompanionEntity> available = new ArrayList<>();
        List<ConversationCadence.Partner> candidates = new ArrayList<>();
        for (CompanionEntity candidate : companions) {
            if (!speaker.ownerUuid().equals(candidate.ownerUuid())
                    || !CompanionSpeaker.canHearTeammate(speaker, candidate, hearing)
                    || (player != null && !free(player, candidate))
                    || !bodySafeForChat(candidate)
                    || candidate.companionId().isEmpty()
                    || runtime.sessions()
                            .brainOf(candidate.companionId().orElseThrow())
                            .map(dev.friendai.agent.turn.CompanionBrain::hasPendingWork)
                            .orElse(false)) {
                continue;
            }
            available.add(candidate);
            candidates.add(new ConversationCadence.Partner(
                    candidate.companionId().orElseThrow(), speaker.distanceToSqr(candidate)));
        }
        var chosen = pace.choosePartner(candidates, now).orElse(null);
        if (chosen == null) {
            return null;
        }
        for (CompanionEntity candidate : available) {
            if (candidate.companionId().filter(chosen::equals).isPresent()) {
                return candidate;
            }
        }
        return null;
    }

    /** Whether one raised-subject identity is still unused for this owner, for the condensation pass. */
    public boolean allowsTopic(UUID owner, String id) {
        return topicRing(owner).allows(id);
    }

    /**
     * Tells one bounded story during a quiet, free owner moment, through the same styled chat and positional speech
     * view as any companion line. Respects the existing chatter and quiet gates already checked by the caller.
     */
    private boolean tellStoryIfEligible(
            ServerRuntime runtime,
            UUID owner,
            CompanionEntity companion,
            ConversationCadence.Scene scene,
            ConversationCadence pace,
            long now) {
        if (!companion.isAlive() || companion.isRemoved()) return false;
        long nowMillis = Math.max(0L, now) * 50L;
        JokeBank.History history = jokeHistory.getOrDefault(owner, JokeBank.History.empty());
        JokeBank.Selection selection = runtime.jokes()
                .choose(history, storyContext(runtime, owner, companion), nowMillis, STORY_MIN_GAP_MILLIS, true)
                .orElse(null);
        if (selection == null) return false;
        jokeHistory.put(owner, selection.history());
        CompanionSpeaker.companionLine(companion, selection.entry().text(), runtime.config().chat.hearingRadius);
        pace.recordLine(scene, (int) now, false, false);
        pace.companionSpoke((int) now);
        pace.speakerOpened(companion.companionId().orElse(null));
        pendingTopic.remove(owner);
        activityOf(owner).line(false);
        runtime.sessions()
                .debug()
                .logOf(owner)
                .add(LogKind.MANUAL, "told story #" + selection.entry().id());
        return true;
    }

    /** Context themes for the story bank: recent happenings, biome, weather, dimension and current work. */
    private static String storyContext(ServerRuntime runtime, UUID owner, CompanionEntity companion) {
        StringBuilder context = new StringBuilder();
        for (var happening : runtime.memory().book(owner).journal(owner).recent(6)) {
            if (context.length() > 0) context.append(' ');
            context.append(happening.text());
        }
        if (companion.level() != null) {
            context.append(' ')
                    .append(companion.level().dimension().identifier().getPath())
                    .append(' ')
                    .append(companion.level().isDarkOutside() ? "night" : "day");
            if (companion.level().isRainingAt(companion.blockPosition())) context.append(" rain");
            companion
                    .level()
                    .getBiome(companion.blockPosition())
                    .unwrapKey()
                    .ifPresent(key -> context.append(' ')
                            .append(key.identifier().getPath().replace('_', ' ')));
        }
        String tool = companion.executionCoordinator().currentToolName();
        if (!tool.isEmpty()) context.append(' ').append(tool);
        return context.toString();
    }

    /**
     * The next subject to raise: a grounded fact the ring has not used, else a neutral question from the bank. The
     * identity is committed by the caller only when the event is actually posted; choosing alone changes nothing.
     */
    private TopicCandidate nextTopic(
            ServerRuntime runtime, UUID owner, boolean allowQuestion, boolean allowGrounded, boolean teammate) {
        String language = runtime.memory().book(owner).ownerLanguage(owner).orElse(null);
        TopicRing ring = topicRing(owner);
        TopicTaste learned = tasteOf(owner);
        if (allowGrounded) {
            List<TopicCandidate> grounded =
                    TopicCandidates.allowed(groundedTopics(runtime, owner, teammate), ring, language, allowQuestion);
            if (!grounded.isEmpty()) {
                return preferTaste(grounded, learned);
            }
        }
        if (teammate) {
            // A crew opener must stay answerable by the addressed teammate: no owner-bank question and no request to
            // relay work to the owner. With no eligible teammate subject the crew opening is skipped.
            List<TopicCandidate> crewFallback = new ArrayList<>();
            for (TopicBank.Intent intent : TopicBank.teammateIntents()) {
                crewFallback.add(new TopicCandidate(intent.id(), intent.prompt(), TopicBank.asks(intent.prompt())));
            }
            List<TopicCandidate> allowedCrew = TopicCandidates.allowed(crewFallback, ring, language, allowQuestion);
            return allowedCrew.isEmpty() ? null : preferTaste(allowedCrew, learned);
        }
        List<TopicCandidate> own = new ArrayList<>(
                dev.friendai.features.social.OwnTopics.candidates(dev.friendai.features.social.OwnTopics.fromFacts(
                        runtime.memory().book(owner).facts(new Subject.Player(owner)))));
        for (TopicBank.Intent intent : TopicBank.intents()) {
            own.add(new TopicCandidate(intent.id(), intent.prompt(), true));
        }
        // Own topics stay bounded and pass the same ring, safety and question filter as the shipped bank.
        List<TopicCandidate> neutral = TopicCandidates.allowed(
                dev.friendai.features.social.OwnTopics.allowed(
                                own.stream().map(TopicCandidate::text).toList(), ring, language)
                        .stream()
                        .map(text -> new TopicCandidate("own:" + text.toLowerCase(java.util.Locale.ROOT), text, true))
                        .toList(),
                ring,
                language,
                allowQuestion);
        if (neutral.isEmpty()) {
            List<TopicCandidate> bank = new ArrayList<>();
            for (TopicBank.Intent intent : TopicBank.intents()) {
                bank.add(new TopicCandidate(intent.id(), intent.prompt(), true));
            }
            neutral = TopicCandidates.allowed(bank, ring, language, allowQuestion);
        }
        return neutral.isEmpty() ? null : preferTaste(neutral, learned);
    }

    /**
     * Grounded topics for the addressee: an owner-facing line may refer to the owner's own statements, while a
     * teammate conversation is grounded only in the crew's verified shared results and completed goals.
     */
    private List<TopicCandidate> groundedTopics(ServerRuntime runtime, UUID owner, boolean teammate) {
        if (!teammate) {
            return SocialTopics.fromFacts(runtime.memory().book(owner).facts(new Subject.Player(owner)), owner);
        }
        List<TopicCandidate> crew = new ArrayList<>();
        crew.addAll(CrewTopics.fromTeamOutcomes(runtime.coordination().teamOutcomes(owner)));
        crew.addAll(CrewTopics.fromFinishedGoals(runtime.goals().board(owner).finished()));
        return List.copyOf(crew);
    }

    /** The candidate the owner answered before, if one is among the allowed ones; otherwise the first. */
    private static TopicCandidate preferTaste(List<TopicCandidate> allowed, TopicTaste learned) {
        List<String> texts = new ArrayList<>(allowed.size());
        for (TopicCandidate candidate : allowed) {
            texts.add(candidate.text());
        }
        String best = learned.best(texts);
        if (best != null) {
            for (TopicCandidate candidate : allowed) {
                if (candidate.text().equals(best)) {
                    return candidate;
                }
            }
        }
        return allowed.getFirst();
    }

    /** The owner's ring, loaded from their record the first time it is needed; the map stays the fast path. */
    private TopicRing topicRing(UUID owner) {
        TopicRing saved = topics.get(owner);
        if (saved == null) {
            saved = TopicRing.of(memory.state(owner).raised());
            topics.put(owner, saved);
        }
        return saved;
    }

    /** The owner's taste, loaded from their record the first time it is needed. */
    /** The learned answer weight of one owner subject, zero when it was never answered enough or was ignored. */
    public int learnedWeight(UUID owner, String topic) {
        return tasteOf(owner).weight(topic);
    }

    private TopicTaste tasteOf(UUID owner) {
        TopicTaste saved = taste.get(owner);
        if (saved == null) {
            saved = TopicTaste.of(memory.state(owner).taste());
            taste.put(owner, saved);
        }
        return saved;
    }

    /**
     * Credits one verified deed between two permanent teammate identities once per receipt identity. Repeated events
     * and unanswered promises are rejected by the ledger; the pair record is stored in the owner's social memory save.
     */
    public boolean creditTeammateDeed(
            UUID owner, CompanionId a, CompanionId b, String receipt, String reason, int points, int day) {
        if (owner == null) return false;
        SocialMemorySave current = memory.state(owner);
        TeammateBonds bonds = new TeammateBonds(current.teammates());
        if (!bonds.credit(a, b, receipt, reason, points, day)) {
            return false;
        }
        memory.save(
                owner,
                new SocialMemorySave(
                        topicRing(owner).entries(),
                        tasteOf(owner).weights(),
                        current.routineSpeech(),
                        bonds.snapshot()));
        return true;
    }

    /** The bounded score of one teammate pair at the current game day, zero for pairs with no verified deed. */
    public int teammateBondScore(UUID owner, CompanionId a, CompanionId b, int day) {
        if (owner == null) return 0;
        return teammateBonds(owner, day).score(a, b);
    }

    /** The familiarity line for one teammate pair at the current game day, empty while still neutral. */
    public String teammateBondLine(UUID owner, CompanionId self, CompanionId other, int day) {
        if (owner == null || self == null || other == null || self.equals(other)) return "";
        TeammateBonds bonds = teammateBonds(owner, day);
        return dev.friendai.features.social.BondPrompt.teammateLine(
                bonds.tier(self, other), bonds.reasons(self, other));
    }

    /** The stored teammate pairs advanced to the game day, saved back when decay moved any of them. */
    private TeammateBonds teammateBonds(UUID owner, int day) {
        SocialMemorySave current = memory.state(owner);
        TeammateBonds bonds = new TeammateBonds(current.teammates());
        if (bonds.advanceDay(day)) {
            memory.save(
                    owner,
                    new SocialMemorySave(
                            topicRing(owner).entries(),
                            tasteOf(owner).weights(),
                            current.routineSpeech(),
                            bonds.snapshot()));
        }
        return bonds;
    }

    /** Hands the current ring and taste to the owner record; the shared flush writes them on its next tick. */
    private void persist(UUID owner) {
        memory.save(
                owner,
                new SocialMemorySave(
                        topicRing(owner).entries(),
                        tasteOf(owner).weights(),
                        allowsRoutineSpeech(owner),
                        memory.state(owner).teammates()));
    }

    private void hold(UUID owner, Fact fact, long now) {
        if (held.containsKey(owner)) {
            return;
        }
        held.put(owner, new Held(fact, now));
        activityOf(owner).held();
    }

    /**
     * The counters of one owner's window; made on first use and kept for the session like the rest of the map. Also
     * the seam {@link HappeningFeed} writes its event count through, so one summary covers lines and happenings.
     */
    public SocialActivity activityOf(UUID owner) {
        return activity.computeIfAbsent(owner, ignored -> new SocialActivity());
    }

    /**
     * Writes each loaded body's structured effectiveness window into the durable log and starts a fresh window.
     * Shares {@link #reportActivity}'s twenty-minute cadence but runs whether or not ambient speech is on: the loop
     * works either way, and these counters are about work, waiting and interruptions, not about lines.
     */
    private void reportLoops(ServerRuntime runtime) {
        for (CompanionEntity companion : runtime.companions().all()) {
            flushLoops(runtime, companion, false, "window");
        }
    }

    /**
     * Emits one body's current effectiveness window. A periodic window, an unload and a shutdown all use this path, so
     * a short session or a partial window is retained as a bounded record instead of disappearing with the ring.
     */
    public void flushLoops(ServerRuntime runtime, CompanionEntity companion, boolean partial, String trigger) {
        if (companion == null) return;
        UUID owner = companion.ownerUuid();
        if (owner == null) return;
        LoopMetrics loops = companion.executionCoordinator().loopMetrics();
        Map<String, String> facts = loops.facts(System.currentTimeMillis());
        facts.put("partial", Boolean.toString(partial));
        facts.put("trigger", trigger == null ? "window" : trigger);
        companion.companionId().ifPresent(id -> facts.put("companionId", id.toString()));
        String session = runtime.sessions().logSession(companion);
        runtime.sessions()
                .debug()
                .pipeline()
                .emit(new LogRecord(
                        0L,
                        0L,
                        partial ? LogLevel.INFO : LogLevel.DEBUG,
                        LogCategory.TASK,
                        LogKind.TASK,
                        LogEvents.EFFECTIVENESS_WINDOW,
                        owner,
                        companion.getUUID(),
                        session == null ? "" : session,
                        0L,
                        0L,
                        0L,
                        0L,
                        "",
                        0L,
                        -1L,
                        "companion effectiveness: window " + facts.get("window") + ", verified "
                                + facts.get("goals.verified") + ", tasks succeeded "
                                + facts.get("tasks.success") + ", wait ms " + facts.get("waitMs"),
                        facts,
                        null));
        loops.reset();
    }

    /**
     * Writes one counter line into the debug log of each owner whose companion is loaded, then starts a fresh window.
     * Runs once per {@link #REPORT_EVERY_TICKS}, so the summary string is built twenty minutes apart, never per tick.
     */
    private void reportActivity(ServerRuntime runtime) {
        for (CompanionEntity companion : runtime.companions().all()) {
            UUID owner = companion.ownerUuid();
            if (owner == null) {
                continue;
            }
            SocialActivity record = activity.get(owner);
            if (record == null) {
                continue;
            }
            runtime.sessions().debug().logOf(owner).add(LogKind.MANUAL, record.summary());
            record.reset();
        }
    }

    private static ConversationCadence.Scene scene(CompanionEntity companion, ServerPlayer player, int hearingRadius) {
        if (companion.getTarget() != null) {
            return ConversationCadence.Scene.COMBAT;
        }
        if (player.level() != companion.level() || player.distanceTo(companion) > hearingRadius) {
            return ConversationCadence.Scene.AWAY;
        }
        return ownerJobActive(companion) ? ConversationCadence.Scene.BUSY : ConversationCadence.Scene.FREE;
    }

    private static boolean ownerJobActive(CompanionEntity companion) {
        String tool = companion.executionCoordinator().currentToolName();
        return !tool.isEmpty()
                && !tool.equals("follow")
                && !companion.executionCoordinator().autonomousActive();
    }

    private static boolean free(ServerPlayer player, CompanionEntity companion) {
        return companion.getTarget() == null && player.hurtTime == 0 && player.containerMenu == player.inventoryMenu;
    }
}
