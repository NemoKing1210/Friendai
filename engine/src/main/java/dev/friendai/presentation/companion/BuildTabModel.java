package dev.friendai.presentation.companion;

import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.protocol.build.BuildCatalogueView;
import java.util.List;
import java.util.Optional;

/** The build tab's catalogue rows and selected entry; pure state, so selection drops when a row disappears. */
public final class BuildTabModel {
    private BuildCatalogueView view;
    private String selectedId;

    public void onView(BuildCatalogueView next) {
        view = next;
        if (selectedId != null && rows().stream().noneMatch(row -> row.id().equals(selectedId))) {
            selectedId = null;
        }
    }

    public Optional<BuildCatalogueView> view() {
        return Optional.ofNullable(view);
    }

    public List<CatalogueEntry> rows() {
        return view == null ? List.of() : view.rows();
    }

    public void select(String id) {
        if (id != null && rows().stream().anyMatch(row -> row.id().equals(id))) {
            selectedId = id;
        }
    }

    public Optional<CatalogueEntry> selected() {
        return selectedId == null
                ? Optional.empty()
                : rows().stream().filter(row -> row.id().equals(selectedId)).findFirst();
    }

    public void reset() {
        view = null;
        selectedId = null;
    }
}
