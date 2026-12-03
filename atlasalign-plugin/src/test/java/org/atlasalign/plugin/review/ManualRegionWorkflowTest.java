package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.atlas.AtlasRegion;
import org.junit.jupiter.api.Test;

class ManualRegionWorkflowTest {
    private static final class Catalog implements AtlasPlaneSource, AtlasRegionCatalog {
        private static final List<AtlasRegion> regions = List.of(
                new AtlasRegion(1, "A", "Region A", null, 3, List.of(), "ddaa66"),
                new AtlasRegion(2, "B", "Region B", null, 3, List.of(), "9988dd"));

        public List<AtlasRegion> hierarchy() { return regions; }

        public AtlasCoronalPlane load(int level) { return ReviewPluginFixtures.plane(level); }

        public Optional<SelectedAtlasRegion> resolveExactAcronym(String query) {
            return regions.stream().filter(r -> r.acronym().equalsIgnoreCase(query))
                    .map(r -> new SelectedAtlasRegion(r.id(), r.acronym(), r.name(), Set.of(r.id()))).findFirst();
        }
    }

    @Test void choosingOnTheMapOrByNameAndRestoringKeepsTheManualWorkspace() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var basis = ReviewPluginFixtures.scaledAtlasBasis();
            final var controller = new ReviewController(new AlignmentReviewSession(basis),
                    ReviewPluginFixtures.preview(), new Catalog(),
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                    Runnable::run, Runnable::run);
            try {
                var panel = new SwingReviewPanel(controller);
                controller.attach(panel);
                assertFalse(panel.captureProjectUi().workspace().manualRegionMode());
                panel.setManualRegionMode(true);
                final var map = (JComponent) named(panel, "manualRegionAtlas");
                map.setSize(456, 320);
                map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, 0,
                        350, 80, 1, false, MouseEvent.BUTTON1));
                assertEquals(Optional.of(2), controller.selectedRegionId());
                assertEquals(ReviewerRoiSide.RIGHT, panel.captureProjectUi().workspace().manualRegionSide());
                final var place = (JButton) named(panel, "simplePlaceAtlasRegion");
                assertTrue(place.isEnabled());
                place.doClick();
                final var placed = (JList<?>) named(panel, "simpleManualRoiList");
                assertEquals(1, placed.getModel().getSize());
                final var originalShape = placed.getModel().getElementAt(0);
                ((JButton) named(panel, "simpleRotateClockwise")).doClick();
                assertNotEquals(originalShape, placed.getModel().getElementAt(0));
                assertTrue(panel.undoForShortcut(null));
                assertEquals(originalShape, placed.getModel().getElementAt(0));
                var search = (JTextField) named(panel, "manualRegionSearch");
                search.setText("A");
                search.postActionEvent();
                assertEquals(Optional.of(1), controller.selectedRegionId());
                ((JComboBox<?>) named(panel, "manualRegionSide")).setSelectedIndex(2);
                final var saved = panel.captureProjectUi();
                assertEquals(ReviewWorkflowStage.STRUCTURE, saved.stage());
                assertTrue(panel.canvas().manualRoiEditingEnabled());
                assertEquals(0, controller.state().contentRevision());
                panel.setDisplayGeometryBlocked(true);
                map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, 0,
                        350, 80, 1, false, MouseEvent.BUTTON1));
                assertEquals(Optional.of(1), controller.selectedRegionId());
                panel.setDisplayGeometryBlocked(false);
                panel.setManualRegionMode(false);
                panel.restoreProjectUi(saved);
                assertTrue(panel.captureProjectUi().workspace().manualRegionMode());
                assertEquals(ReviewerRoiSide.BILATERAL, panel.captureProjectUi().workspace().manualRegionSide());
                assertTrue(named(panel, "manualRegionToolbar").isVisible());
                assertFalse(named(panel, "compactToolbarStack").isVisible());
            } finally {
                controller.close();
            }
        });
    }

    private static Component named(Container parent, String name) {
        for (Component child : parent.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container children) {
                final Component match = named(children, name);
                if (match != null) return match;
            }
        }
        return null;
    }
}
