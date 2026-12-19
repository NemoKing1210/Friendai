package dev.friendai.features.social;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pair-specific relationships between same-owner teammates. A bond exists only between two permanent companion
 * identities and grows from verified shared deeds — a completed handoff, a verified team assignment or a defensive
 * assist — never from promises, chatter or the owner's own interactions. Every deed carries a receipt identity so a
 * replay of the same event credits once; a small daily cap and one-point decay keep it bounded. It changes tone only,
 * never task admission, safety or permissions.
 */
public final class TeammateBonds {
    /** How many distinct teammate pairs one owner keeps. */
    public static final int MAX_PAIRS = 16;
    /** How many recent receipt identities one pair remembers for deduplication. */
    public static final int MAX_RECEIPTS = 16;
    /** Points a pair may gain in one game day. */
    public static final int DAILY_CAP = 6;

    public static final int MAX_REASON_CHARS = 80;
    public static final int MAX_RECEIPT_CHARS = 96;

    /** One pair's bounded state: score, day bookkeeping, newest reasons and consumed receipt identities. */
    public record PairState(int points, int lastDay, int awardedToday, List<String> reasons, List<String> receipts) {
        public static final PairState EMPTY = new PairState(0, 0, 0, List.of(), List.of());

        public PairState {
            points = Math.max(0, points);
            awardedToday = Math.max(0, awardedToday);
            reasons = reasons == null
                    ? List.of()
                    : List.copyOf(reasons.subList(Math.max(0, reasons.size() - 3), reasons.size()));
            receipts = receipts == null
                    ? List.of()
                    : List.copyOf(receipts.subList(Math.max(0, receipts.size() - MAX_RECEIPTS), receipts.size()));
        }
    }

    private final Map<String, PairState> pairs;

    public TeammateBonds() {
        this(Map.of());
    }

    public TeammateBonds(Map<String, PairState> saved) {
        this.pairs = new LinkedHashMap<>();
        if (saved != null) {
            for (var entry : saved.entrySet()) {
                if (pairs.size() >= MAX_PAIRS) break;
                if (entry.getKey() != null && entry.getValue() != null) {
                    pairs.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    /**
     * One point of decay per elapsed game day for every stored pair, resetting the pair's daily counter on the new
     * day. Returns whether any pair moved; the same or an earlier day changes nothing.
     */
    public boolean advanceDay(int day) {
        boolean changed = false;
        for (var entry : pairs.entrySet()) {
            PairState previous = entry.getValue();
            if (day <= previous.lastDay()) {
                continue;
            }
            long elapsed = (long) day - previous.lastDay();
            int points = (int) Math.max(0L, (long) previous.points() - elapsed);
            entry.setValue(new PairState(points, day, 0, previous.reasons(), previous.receipts()));
            changed = true;
        }
        return changed;
    }

    /**
     * Records one verified deed between two teammates. Returns true only when it was a new receipt identity, the
     * pair is distinct and the daily cap allowed the points; a repeated receipt, a blank reason or a self-pair is
     * ignored and changes nothing.
     */
    public boolean credit(CompanionId a, CompanionId b, String receipt, String reason, int points, int day) {
        if (a == null || b == null || a.equals(b) || receipt == null || receipt.isBlank() || points <= 0) {
            return false;
        }
        String key = key(a, b);
        String receiptKey = bounded(receipt.strip(), MAX_RECEIPT_CHARS);
        String reasonKey = bounded(reason == null ? "" : reason.strip(), MAX_REASON_CHARS);
        if (reasonKey.isEmpty()) {
            return false;
        }
        PairState previous = pairs.getOrDefault(key, PairState.EMPTY);
        if (previous.receipts().contains(receiptKey)) {
            return false;
        }
        int lastDay = previous.lastDay();
        int awardedToday = previous.awardedToday();
        int score = previous.points();
        if (day > lastDay) {
            score = Math.max(0, score - (day - lastDay));
            awardedToday = 0;
            lastDay = day;
        }
        if (awardedToday + points > DAILY_CAP) {
            return false;
        }
        List<String> reasons = new ArrayList<>(previous.reasons());
        reasons.add(reasonKey);
        List<String> receipts = new ArrayList<>(previous.receipts());
        receipts.add(receiptKey);
        pairs.put(key, new PairState(score + points, lastDay, awardedToday + points, reasons, receipts));
        trimPairs();
        return true;
    }

    public int score(CompanionId a, CompanionId b) {
        PairState state = state(a, b);
        return state == null ? 0 : state.points();
    }

    public BondLedger.Tier tier(CompanionId a, CompanionId b) {
        int score = score(a, b);
        if (score >= BondLedger.CLOSE) return BondLedger.Tier.CLOSE;
        if (score >= BondLedger.FRIEND) return BondLedger.Tier.FRIEND;
        if (score >= BondLedger.ACQUAINTANCE) return BondLedger.Tier.ACQUAINTANCE;
        return BondLedger.Tier.STRANGER;
    }

    public List<String> reasons(CompanionId a, CompanionId b) {
        PairState state = state(a, b);
        return state == null ? List.of() : state.reasons();
    }

    /** A bounded copy of every stored pair, newest pairs retained when the bound is reached. */
    public Map<String, PairState> snapshot() {
        return Map.copyOf(pairs);
    }

    /** The canonical key for one unordered pair, so both directions share one relationship. */
    public static String key(CompanionId a, CompanionId b) {
        String left = a.value().toString();
        String right = b.value().toString();
        return left.compareTo(right) <= 0 ? left + "|" + right : right + "|" + left;
    }

    private PairState state(CompanionId a, CompanionId b) {
        if (a == null || b == null || a.equals(b)) return null;
        return pairs.get(key(a, b));
    }

    private void trimPairs() {
        while (pairs.size() > MAX_PAIRS) {
            var oldest = pairs.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    private static String bounded(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
