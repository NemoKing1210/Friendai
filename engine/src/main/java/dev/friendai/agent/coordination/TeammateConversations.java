package dev.friendai.agent.coordination;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded multi-turn conversations between same-owner teammates. One exchange is tied to one unordered pair of
 * permanent identities, keeps at most {@link #MAX_MESSAGES} addressed lines and {@link #MAX_LINES_KEPT} prior lines of
 * context, lasts at most {@link #MAX_SPAN_TICKS}, and has one pending addressed response at a time. A reply may ask
 * one clarification back, but a model that keeps asking runs out of turns; silence, natural completion, expiry, owner
 * interruption or a budget stop closes the exchange. Nothing here grants authority or moves work.
 */
public final class TeammateConversations {
    public static final int MAX_MESSAGES = 6;
    public static final int MAX_LINES_KEPT = 6;
    public static final int MAX_SPAN_TICKS = 1_200;
    public static final int MAX_PAIRS = 8;
    public static final int MAX_TEXT_CHARS = 200;
    public static final int MAX_CONTEXT_CHARS = 600;

    private record Key(CompanionId a, CompanionId b) {
        static Key of(CompanionId from, CompanionId to) {
            return from.compareTo(to) <= 0 ? new Key(from, to) : new Key(to, from);
        }
    }

    /** The outcome of one attempted line: allowed, the effective reply expectation, prior context and any refusal. */
    public record Decision(
            boolean allowed, boolean expectsReply, boolean inExchange, List<String> priorLines, String error) {
        public Decision {
            priorLines = priorLines == null ? List.of() : List.copyOf(priorLines);
            error = error == null ? "" : error;
        }

        static Decision refuse(String error) {
            return new Decision(false, false, false, List.of(), error);
        }
    }

    private static final class Exchange {
        final long started;
        long last;
        int messages;
        CompanionId pendingResponder;
        CompanionId pendingAsker;
        final List<String> lines = new ArrayList<>();

        Exchange(long tick) {
            this.started = tick;
            this.last = tick;
        }
    }

    private final Map<Key, Exchange> exchanges = new LinkedHashMap<>();

    /**
     * Attempts one message from {@code from} to {@code to}. Refuses a message that would exceed the turn or time
     * budget, or that speaks to anyone other than the teammate who owes an answer while one is pending. A question at
     * the final allowed turn is delivered as a closing statement ({@code expectsReply} false) instead of opening an
     * unanswerable request.
     */
    public Decision send(
            CompanionId from, CompanionId to, String speakerName, String text, boolean expectsReply, long tick) {
        if (from == null || to == null || from.equals(to)) {
            return Decision.refuse("that is this companion");
        }
        String line = (speakerName == null || speakerName.isBlank() ? "teammate" : speakerName.strip())
                + ": "
                + (text == null ? "" : text.strip());
        if (line.length() > MAX_TEXT_CHARS + 40) {
            line = line.substring(0, MAX_TEXT_CHARS + 40);
        }
        Key key = Key.of(from, to);
        Exchange exchange = exchanges.get(key);
        if (exchange != null && (tick - exchange.started > MAX_SPAN_TICKS || tick - exchange.last > MAX_SPAN_TICKS)) {
            exchanges.remove(key);
            exchange = null;
        }
        boolean continuing = exchange != null && exchange.pendingResponder != null;
        if (exchange != null) {
            if (exchange.messages >= MAX_MESSAGES) {
                exchanges.remove(key);
                return Decision.refuse(
                        "this teammate conversation has reached its limit; finish and wait for a new opening");
            }
        }
        if (exchange == null) {
            while (exchanges.size() >= MAX_PAIRS) {
                var oldest = exchanges.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
            exchange = new Exchange(tick);
            exchanges.put(key, exchange);
        }
        List<String> prior = List.copyOf(exchange.lines);
        int remainingAfter = MAX_MESSAGES - (exchange.messages + 1);
        boolean effectiveReply = expectsReply && remainingAfter > 0;
        exchange.messages++;
        exchange.last = tick;
        exchange.lines.add(line);
        while (exchange.lines.size() > MAX_LINES_KEPT) {
            exchange.lines.removeFirst();
        }
        boolean answering = exchange.pendingResponder != null && from.equals(exchange.pendingResponder);
        if (effectiveReply) {
            exchange.pendingResponder = to;
            exchange.pendingAsker = from;
        } else if (answering || exchange.pendingResponder == null) {
            exchange.pendingResponder = null;
            exchange.pendingAsker = null;
            exchanges.remove(key);
        }
        return new Decision(true, effectiveReply, continuing, boundedContext(prior), "");
    }

    /** Ends every exchange involving {@code companion}, for an owner interruption or a dismissed body. */
    public void close(CompanionId companion) {
        if (companion == null) return;
        exchanges.keySet().removeIf(key -> key.a().equals(companion) || key.b().equals(companion));
    }

    public void clear() {
        exchanges.clear();
    }

    public int activeExchanges() {
        return exchanges.size();
    }

    private static List<String> boundedContext(List<String> prior) {
        List<String> kept = new ArrayList<>();
        int chars = 0;
        for (int i = prior.size() - 1; i >= 0; i--) {
            String line = prior.get(i);
            if (chars + line.length() > MAX_CONTEXT_CHARS && !kept.isEmpty()) {
                break;
            }
            kept.add(0, line);
            chars += line.length();
        }
        return kept;
    }
}
