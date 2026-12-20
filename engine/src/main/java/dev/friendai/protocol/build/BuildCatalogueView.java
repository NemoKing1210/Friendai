package dev.friendai.protocol.build;

import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.features.memory.MenuStatus;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Bounded server-to-client build catalogue rows, ordered and filtered by the server. */
public record BuildCatalogueView(List<CatalogueEntry> rows, Optional<MenuStatus> status) {
    public BuildCatalogueView {
        rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
        status = status == null ? Optional.empty() : status;
    }

    public BuildCatalogueView(List<CatalogueEntry> rows) {
        this(rows, Optional.empty());
    }
}
