package dev.friendai.presentation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.construction.catalogue.CatalogueEntry;
import dev.friendai.protocol.build.BuildCatalogueView;
import java.util.List;
import org.junit.jupiter.api.Test;

final class BuildTabModelTest {
    private static CatalogueEntry row(String id) {
        return new CatalogueEntry(id, id, CatalogueEntry.Source.GENERATOR, 5, 1, 5, 25, List.of());
    }

    @Test
    void selectionStaysWhileTheRowExistsAndDropsWhenItVanishes() {
        BuildTabModel model = new BuildTabModel();
        model.onView(new BuildCatalogueView(List.of(row("generator:house"), row("generator:tower"))));

        model.select("generator:tower");
        assertEquals("generator:tower", model.selected().orElseThrow().id());

        model.onView(new BuildCatalogueView(List.of(row("generator:tower"))));
        assertEquals("generator:tower", model.selected().orElseThrow().id());

        model.onView(new BuildCatalogueView(List.of(row("generator:house"))));
        assertTrue(model.selected().isEmpty());
    }

    @Test
    void selectingAnUnknownRowDoesNotReplaceTheCurrentSelectionAndResetClearsIt() {
        BuildTabModel model = new BuildTabModel();
        model.onView(new BuildCatalogueView(List.of(row("generator:house"))));
        model.select("generator:house");
        model.select("missing");
        assertEquals("generator:house", model.selected().orElseThrow().id());

        model.reset();
        assertTrue(model.view().isEmpty());
        assertTrue(model.selected().isEmpty());
    }
}
