package dev.friendai.features.storage;

import java.util.List;

/** English wording for a container-index query, kept pure so it can be tested without a world. */
public final class StorageText {
    private StorageText() {}

    public static String noRecord(String label) {
        return "I have no record of " + label + "; I have not looked inside a container that had it";
    }

    public static String unknown(String label) {
        return "I don't know the item " + label;
    }

    /**
     * The two totals are not interchangeable: verified stock was re-read by this query, remembered stock is only the
     * last sighting. A caller that promises the remembered part as available would be guessing.
     */
    public static String found(String label, int verified, int remembered, List<StoredCandidate> rows) {
        StringBuilder text = new StringBuilder();
        if (remembered <= 0) {
            text.append(verified).append(' ').append(label).append(" verified: ");
        } else if (verified <= 0) {
            text.append(remembered).append(' ').append(label).append(" remembered: ");
        } else {
            text.append(verified)
                    .append(' ')
                    .append(label)
                    .append(" verified and ")
                    .append(remembered)
                    .append(" remembered: ");
        }
        for (int i = 0; i < rows.size(); i++) {
            if (i > 0) {
                text.append("; ");
            }
            text.append(row(rows.get(i)));
        }
        if (remembered > 0) {
            text.append(". Remembered containers may have changed; check_containers looks again");
        }
        return text.toString();
    }

    public static String foundFreshOnly(String label, List<StoredCandidate> staleRows) {
        return "every record of " + label + " is stale";
    }

    private static String row(StoredCandidate candidate) {
        ContainerRecord record = candidate.record();
        StringBuilder text = new StringBuilder()
                .append(candidate.count())
                .append(" in a ")
                .append(record.kind())
                .append(" at ")
                .append(record.key().x())
                .append(' ')
                .append(record.key().y())
                .append(' ')
                .append(record.key().z())
                .append(" (")
                .append(record.key().dimension())
                .append(", ")
                .append(age(candidate.ageTicks()));
        if (candidate.verified()) {
            text.append(", verified now");
        } else if (candidate.stale()) {
            text.append(", stale");
        } else {
            text.append(", remembered");
        }
        return text.append(')').toString();
    }

    /** "opened under a minute ago" or "opened 12 min ago": game minutes, never raw ticks. */
    static String age(long ticks) {
        long minutes = ticks / 1_200;
        return minutes < 1 ? "opened under a minute ago" : "opened " + minutes + " min ago";
    }
}
