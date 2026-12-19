package dev.friendai.features.construction.catalogue;

import java.util.List;
import java.util.Objects;

/** One row of the client build catalogue: source, name, footprint and material summary. */
public record CatalogueEntry(
        String id,
        String name,
        Source source,
        int width,
        int height,
        int depth,
        int blockCount,
        List<String> materials) {
    public enum Source {
        GENERATOR,
        SAVED,
        TEMPLATE
    }

    public CatalogueEntry {
        id = Objects.requireNonNull(id, "id").strip();
        name = Objects.requireNonNull(name, "name").strip();
        Objects.requireNonNull(source, "source");
        if (id.isEmpty() || name.isEmpty()) throw new IllegalArgumentException("catalogue id and name are required");
        if (width < 0 || height < 0 || depth < 0 || blockCount < 0) {
            throw new IllegalArgumentException("catalogue dimensions and block count must not be negative");
        }
        materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
    }
}
