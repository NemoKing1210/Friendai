package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.conversation.*;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.agent.perception.OwnerFocusBuilder;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/** Minecraft glue for {@link CompanionPicker}: collects candidates and delivers the message. */
public final class CompanionRouting {
    /** Words a player may put before a companion name; the name after one is still the address. */
    private static final Set<String> VOCATIVES = Set.of("hey", "hi", "ok", "okay", "эй", "окей", "привет");

    private CompanionRouting() {}

    /** The loaded bodies the picker may choose from, each with its logical identity and owner; a null sender reads names. */
    public static List<Candidate> candidates(ServerRuntime runtime, ServerPlayer sender) {
        List<Candidate> candidates = new ArrayList<>();
        for (CompanionEntity companion : runtime.companions().all()) {
            UUID owner = companion.ownerUuid();
            CompanionId id = companion.companionId().orElse(null);
            if (owner == null || id == null) {
                continue;
            }
            boolean sameDimension = sender == null || companion.level() == sender.level();
            double distance = sender == null ? 0.0 : companion.position().distanceTo(sender.position());
            boolean ownerOnline = runtime.server().getPlayerList().getPlayer(owner) != null;
            candidates.add(new Candidate(
                    companion, id, owner, addressOf(runtime, id, companion), sameDimension, distance, ownerOnline));
        }
        return candidates;
    }

    /**
     * The address a line may use for this companion: the roster name, which is the authority chat and commands
     * match, falling back to the body's tag for a world the roster does not know yet. A rename applied while the
     * body was unloaded lives in the roster only, so reading the tag alone would miss the new name.
     */
    private static String addressOf(ServerRuntime runtime, CompanionId id, CompanionEntity companion) {
        return runtime.companions()
                .roster()
                .roster()
                .entry(id)
                .map(dev.friendai.foundation.companion.CompanionRoster.Entry::name)
                .filter(name -> !name.isBlank())
                .orElseGet(() -> companion.getName().getString());
    }

    /** One candidate body, so a caller can deliver to the exact body that was picked. */
    public record Candidate(
            CompanionEntity companion,
            CompanionId id,
            UUID owner,
            String name,
            boolean sameDimension,
            double distance,
            boolean ownerOnline) {
        CompanionPicker.Candidate pure() {
            return new CompanionPicker.Candidate(id, owner, name, sameDimension, distance, ownerOnline);
        }
    }

    /** The body that should hear the sender, if any, with the reason when none can. */
    public static Picked pick(ServerRuntime runtime, ServerPlayer sender, String addressedName) {
        ServerConfig cfg = runtime.config();
        List<Candidate> candidates = candidates(runtime, sender);
        CompanionPicker.Pick pick = CompanionPicker.pick(
                sender.getUUID(),
                candidates.stream().map(Candidate::pure).toList(),
                cfg.chat.hearingRadius,
                cfg.chat.guestsEnabled,
                addressedName,
                watched(sender, candidates));
        Optional<Candidate> body = pick.id()
                .flatMap(
                        id -> candidates.stream().filter(c -> c.id().equals(id)).findFirst());
        return new Picked(body, pick.reason());
    }

    /** One pick: the body to talk to, and why when there is none. */
    public record Picked(Optional<Candidate> candidate, CompanionPicker.Reason reason) {
        public Optional<CompanionId> id() {
            return candidate.map(Candidate::id);
        }

        public Optional<UUID> owner() {
            return candidate.map(Candidate::owner);
        }

        public boolean picked() {
            return candidate.isPresent();
        }
    }

    /** The owner of the companion that should hear the sender, if any. */
    public static Optional<UUID> route(ServerRuntime runtime, ServerPlayer sender) {
        return route(runtime, sender, null);
    }

    /** The owner of the companion an explicitly named line reaches; empty when nobody does. */
    public static Optional<UUID> route(ServerRuntime runtime, ServerPlayer sender, String addressedName) {
        return pick(runtime, sender, addressedName).owner();
    }

    /**
     * Whether {@code name} is the configured default name, which addresses the speaker's crew rather than one body.
     *
     * <p>A player who says "Friendai, follow me" addresses their crew, not a companion called Friendai, and the line
     * routes by proximity exactly like an unaddressed one. That must hold even when a body literally carries the
     * configured name, because every default summon does: two owners on one server then always share the tag, and an
     * explicit-address reading would make it ambiguous for both of them and drop every line either one addresses to
     * their companion. Naming one body's own address therefore means renaming it to a roster name.
     */
    public static boolean isConfiguredName(ServerRuntime runtime, String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        ServerConfig cfg = runtime.config();
        String configured = cfg == null || cfg.companion == null ? "" : cfg.companion.name;
        return configured != null && !configured.isBlank() && configured.strip().equalsIgnoreCase(name.strip());
    }

    /**
     * The sender's own nearest loaded companion that can hear them, for a line addressed to the owner's companion
     * rather than to a name. Multiple bodies of one owner must not be conflated with the owner: the line reaches the
     * nearest body, which is the one the player is talking to.
     */
    public static Optional<Candidate> ownBody(ServerRuntime runtime, ServerPlayer sender) {
        ServerConfig cfg = runtime.config();
        return candidates(runtime, sender).stream()
                .filter(candidate -> candidate.owner().equals(sender.getUUID()))
                .filter(candidate -> candidate.sameDimension() && candidate.distance() <= cfg.chat.hearingRadius)
                .min(java.util.Comparator.comparingDouble(Candidate::distance));
    }

    /**
     * Every one of the sender's own loaded bodies that can hear the line now: same dimension, inside the hearing
     * radius. Nearest first, so a caller bounded to one receiver (a single body, the primary) and a caller that
     * addresses the crew read the same order of candidates.
     */
    public static List<Candidate> ownCrewInHearing(ServerRuntime runtime, ServerPlayer sender) {
        ServerConfig cfg = runtime.config();
        return candidates(runtime, sender).stream()
                .filter(candidate -> candidate.owner().equals(sender.getUUID()))
                .filter(candidate -> candidate.sameDimension() && candidate.distance() <= cfg.chat.hearingRadius)
                .sorted(java.util.Comparator.comparingDouble(Candidate::distance))
                .toList();
    }

    /**
     * The companion the sender's crosshair is on, if any. An unaddressed line then reaches the body the player is
     * looking at, which is how a player talks to one of several companions without saying its name.
     */
    private static CompanionId watched(ServerPlayer sender, List<Candidate> candidates) {
        if (sender == null || candidates.isEmpty()) {
            return null;
        }
        List<CompanionEntity> bodies =
                candidates.stream().map(Candidate::companion).toList();
        return OwnerFocusBuilder.watchedCompanion(sender, bodies).orElse(null);
    }

    /** The logical companion the sender's crosshair is on, for the pure conversation policy. */
    public static CompanionId watchedId(ServerPlayer sender, List<Candidate> candidates) {
        return watched(sender, candidates);
    }

    /** True when the sender's own companion is loaded, in the same dimension and within hearing. */
    public static boolean ownWithinHearing(ServerRuntime runtime, ServerPlayer sender) {
        return ownBody(runtime, sender).isPresent();
    }

    /** Remembers that the sender spoke and posts the line to the owner's brain. */
    public static void deliver(
            ServerRuntime runtime, ServerPlayer sender, UUID owner, String text, BrainEvent.Source source) {
        deliver(runtime, sender, owner, text, source, AudienceOrigin.of(source == BrainEvent.Source.VOICE));
    }

    /** Remembers the sender's line and posts it with the audience its input channel asks for. */
    public static void deliver(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            String text,
            BrainEvent.Source source,
            Audience audience) {
        deliver(runtime, sender, owner, null, text, source, audience);
    }

    /**
     * Delivers to one explicitly named companion, or to the owner's primary when {@code target} is null.
     *
     * <p>Owner-wide bookkeeping happens once per line; only the brain that hears it is narrowed, so a line naming a
     * sibling reaches that sibling alone and never the primary by default.
     */
    public static void deliver(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            CompanionId target,
            String text,
            BrainEvent.Source source,
            Audience audience) {
        deliver(runtime, sender, owner, target, text, source, audience, false);
    }

    /**
     * Delivers a group greeting or status question to one crew member as conversation only: the brain answers in
     * words without offering a tool schema, so it can neither start work nor broadcast a tool call.
     */
    public static void deliverConversation(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            CompanionId target,
            String text,
            BrainEvent.Source source,
            Audience audience) {
        deliver(runtime, sender, owner, target, text, source, audience, true);
    }

    /** The shared delivery path with the conversation-only option used by natural group dialogue. */
    public static void deliver(
            ServerRuntime runtime,
            ServerPlayer sender,
            UUID owner,
            CompanionId target,
            String text,
            BrainEvent.Source source,
            Audience audience,
            boolean conversationOnly) {
        String name = sender.getName().getString();
        runtime.memory().book(owner).touch(sender.getUUID(), name, System.currentTimeMillis());
        if (sender.getUUID().equals(owner)) {
            runtime.socialDirector()
                    .ownerSpoke(owner, runtime.server().overworld().getGameTime(), text);
            runtime.activityOffers().onOwnerSpoke(owner);
            // The owner's own words may move the face; a guest line never does. They move the body that hears them.
            bodyOf(runtime, owner, target).ifPresent(companion -> companion.moodCue(text));
        } else {
            runtime.socialDirector().guestSpoke(owner);
        }
        runtime.sessions()
                .post(
                        owner,
                        target,
                        new BrainEvent.PlayerSaid(
                                sender.getUUID(),
                                name,
                                text,
                                source,
                                audience,
                                OwnerFocusBuilder.capture(sender).orElse(null),
                                conversationOnly));
    }

    private static Optional<CompanionEntity> bodyOf(ServerRuntime runtime, UUID owner, CompanionId target) {
        return target == null
                ? runtime.companions().find(owner)
                : runtime.companions().findById(target);
    }

    /**
     * The leading word of the line when it names a loaded companion, optionally including the configured default name,
     * otherwise empty. A vocative may open the line — "hey Ada, come here" — and the name after it is the address.
     */
    public static String leadingName(
            ServerRuntime runtime, ServerPlayer player, String text, boolean includeConfiguredName) {
        String stripped = text == null ? "" : text.strip();
        int start = skipSeparators(stripped, 0);
        int end = wordEnd(stripped, start);
        if (end == start) {
            return "";
        }
        String first = stripped.substring(start, end);
        if (VOCATIVES.contains(first.toLowerCase(java.util.Locale.ROOT))) {
            int after = skipSeparators(stripped, end);
            int nextEnd = wordEnd(stripped, after);
            if (nextEnd > after) {
                String next = stripped.substring(after, nextEnd);
                if (namesCompanion(runtime, player, next, includeConfiguredName)) {
                    return next;
                }
            }
            return "";
        }
        return namesCompanion(runtime, player, first, includeConfiguredName) ? first : "";
    }

    /** The line without the companion name it opens with (and any vocative before it). */
    public static String stripLeadingName(String name, String text) {
        if (name == null || name.isBlank() || text == null) {
            return text;
        }
        String stripped = text.strip();
        int start = skipSeparators(stripped, 0);
        int end = wordEnd(stripped, start);
        if (end > start && VOCATIVES.contains(stripped.substring(start, end).toLowerCase(java.util.Locale.ROOT))) {
            start = skipSeparators(stripped, end);
        }
        if (!stripped.regionMatches(true, start, name, 0, name.length())) {
            return text;
        }
        int nameEnd = start + name.length();
        if (nameEnd < stripped.length() && Character.isLetterOrDigit(stripped.charAt(nameEnd))) {
            // "Adaline" is not the address "Ada": only a whole word names a companion.
            return text;
        }
        String rest = stripped.substring(nameEnd).stripLeading();
        if (!rest.isEmpty() && ",:!".indexOf(rest.charAt(0)) >= 0) {
            rest = rest.substring(1).stripLeading();
        }
        return rest.isBlank() ? text : rest;
    }

    private static boolean namesCompanion(
            ServerRuntime runtime, ServerPlayer player, String word, boolean includeConfiguredName) {
        return candidates(runtime, player).stream()
                        .anyMatch(candidate -> candidate.name().equalsIgnoreCase(word))
                || (includeConfiguredName && isConfiguredName(runtime, word));
    }

    private static int wordEnd(String text, int start) {
        int end = start;
        while (end < text.length()) {
            char c = text.charAt(end);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) {
                break;
            }
            end++;
        }
        return end;
    }

    private static int skipSeparators(String text, int start) {
        int index = start;
        while (index < text.length()) {
            char c = text.charAt(index);
            if (!Character.isWhitespace(c) && ",:!".indexOf(c) < 0) {
                break;
            }
            index++;
        }
        return index;
    }
}
