package dev.friendai.features.construction.catalogue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Pure bounded catalogue filtering and stable row order for the build catalogue screen. */
public final class BuildCatalogue {
    public static final int MAX_ROWS = 64;

    private BuildCatalogue() {}

    public static List<CatalogueEntry> rows(List<CatalogueEntry> entries, String query) {
        String needle = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<CatalogueEntry> rows = new ArrayList<>();
        for (CatalogueEntry entry : entries) {
            if (entry == null) continue;
            if (needle.isEmpty()
                    || entry.name().toLowerCase(Locale.ROOT).contains(needle)
                    || entry.id().toLowerCase(Locale.ROOT).contains(needle)) {
                rows.add(entry);
            }
        }
        rows.sort(Comparator.comparing((CatalogueEntry entry) -> entry.source().ordinal())
                .thenComparing(CatalogueEntry::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(CatalogueEntry::id));
        return rows.size() > MAX_ROWS ? List.copyOf(rows.subList(0, MAX_ROWS)) : List.copyOf(rows);
    }
}
