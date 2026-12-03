package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.atlasalign.application.*;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.core.Point2D;
import org.atlasalign.plugin.project.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SectionOutlineWorkflowTest {
    @TempDir Path directory;

    @Test void cancelledOrEditedOutlineCannotInstallLateBackgroundResult() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
            final var session = new AlignmentReviewSession(basis);
            final var queued = new java.util.ArrayDeque<Runnable>();
            final var controller = new ReviewController(session, ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                    Runnable::run, queued::addLast, Runnable::run, () -> {});
            try {
                final var panel = new SwingReviewPanel(controller); controller.attach(panel);
                while (!queued.isEmpty()) queued.removeFirst().run();
                final var before = session.state();
                final var points = List.of(new Point2D(20, 20), new Point2D(60, 20), new Point2D(60, 60), new Point2D(20, 60));
                panel.canvas().restoreSectionOutlineDraft(new SectionOutlineDraft(points, List.of(0, 1, 2, 3), false, true));
                final var installed = new java.util.concurrent.atomic.AtomicBoolean();
                controller.replaceTissueSupportWithTrace(points, () -> installed.set(true));
                assertFalse(queued.isEmpty());
                panel.canvas().cancelTissueSupportTrace();
                while (!queued.isEmpty()) queued.removeFirst().run();
                assertEquals(before, session.state()); assertFalse(installed.get());
                panel.canvas().restoreSectionOutlineDraft(new SectionOutlineDraft(points, List.of(0), true, true));
                controller.replaceTissueSupportWithTrace(points, () -> installed.set(true));
                panel.canvas().undoSectionOutlineStroke();
                while (!queued.isEmpty()) queued.removeFirst().run();
                assertEquals(before, session.state()); assertFalse(installed.get());
            } finally { controller.close(); }
        });
    }

    @Test void outlineDraftSurvivesEveryStageAndSavedProject() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var fixture = fixture()) {
                final var panel = fixture.panel(); final var canvas = panel.canvas();
                canvas.setSize(900, 620); canvas.fitTissueView();
                canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
                canvas.startTissueSupportTrace(false);
                for (var point : List.of(new Point2D(20, 20), new Point2D(65, 15),
                        new Point2D(80, 55), new Point2D(20, 60))) click(canvas, point);
                final var draft = canvas.sectionOutlineDraft();
                assertEquals(4, draft.points().size());
                for (int stage : new int[]{2, 3, 4, 5, 0, 4, 0}) {
                    named(panel, "workflowStep" + stage).doClick();
                    assertEquals(draft, canvas.sectionOutlineDraft(), "Navigation must retain the stroke");
                }
                final var project = project(fixture, panel.captureProjectUi());
                final var decoded = new ReviewProjectCodec().decode(new ReviewProjectCodec().encode(project));
                assertEquals(draft, decoded.ui().sectionOutlineDraft());
                assertFalse(decoded.ui().outerBoundariesOnly(), "New projects show internal boundaries");
                assertEquals(project.alignment().basis().sourceSnapshot(), decoded.alignment().basis().sourceSnapshot());
                canvas.cancelTissueSupportTrace(); panel.restoreProjectUi(decoded.ui());
                assertEquals(draft, canvas.sectionOutlineDraft());
                canvas.undoSectionOutlineStroke(); assertEquals(3, canvas.tissueSupportTracePoints().size());
            }
        });
    }

    @Test void freehandUndoRemovesOneStrokeAndHiddenEscapeKeepsOutline() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var fixture = fixture()) {
                final var canvas = fixture.panel().canvas(); canvas.setSize(900, 620); canvas.fitTissueView();
                canvas.setInteractionTool(ReviewCanvas.InteractionTool.POINTS);
                canvas.startTissueSupportTrace(true);
                event(canvas, MouseEvent.MOUSE_PRESSED, new Point2D(20, 20));
                event(canvas, MouseEvent.MOUSE_DRAGGED, new Point2D(25, 25));
                event(canvas, MouseEvent.MOUSE_RELEASED, new Point2D(30, 30));
                final var first = canvas.sectionOutlineDraft(); assertTrue(first.points().size() >= 3);
                // A second stroke can start exactly where the previous one ended.
                event(canvas, MouseEvent.MOUSE_PRESSED, new Point2D(30, 30));
                event(canvas, MouseEvent.MOUSE_DRAGGED, new Point2D(35, 25));
                event(canvas, MouseEvent.MOUSE_RELEASED, new Point2D(40, 20));
                assertEquals(2, canvas.sectionOutlineDraft().strokeStarts().size());
                canvas.undoSectionOutlineStroke(); assertEquals(first, canvas.sectionOutlineDraft());
                canvas.setSectionOutlineDraftVisible(false); canvas.cancelCurrentInteraction();
                assertEquals(first, canvas.sectionOutlineDraft());
            }
        });
    }

    @Test void denseManualTraceKeepsEveryPointAndRequiresExplicitReplacement() throws Exception {
        final var points = java.util.stream.IntStream.range(0, 120).mapToObj(i -> {
            double angle = 2 * Math.PI * i / 120; return new Point2D(45 + 25 * Math.cos(angle), 35 + 22 * Math.sin(angle));
        }).toList();
        final var support = ReviewedTissueSupport.fromTrace(100, 80, points);
        assertEquals(points, support.polygons().get(0)); assertEquals(48, support.controls().size());
        assertTrue(support.manuallyEdited()); assertTrue(support.contains(new Point2D(45, 35)));
        assertFalse(support.contains(new Point2D(90, 75)), "Debris outside the trace is not included");
        SwingUtilities.invokeAndWait(() -> {
            try (var fixture = fixture()) {
                final var source = fixture.session().state().basis().sourceSnapshot();
                fixture.controller().replaceTissueSupportWithTrace(points, () -> {});
                final var authored = fixture.session().state();
                assertTrue(authored.content().reviewedTissueSupport().orElseThrow().manuallyEdited());
                assertThrows(IllegalStateException.class, () -> fixture.controller().resuggestTissueSupport());
                assertEquals(authored, fixture.session().state());
                fixture.controller().resuggestTissueSupport(true);
                assertEquals(source, fixture.session().state().basis().sourceSnapshot());
                fixture.controller().undo();
                assertEquals(authored.content().reviewedTissueSupport(), fixture.session().state().content().reviewedTissueSupport());
            }
        });
    }

    @Test void oldProjectMigratesPreferencesAndKeepsAuthenticatedRecoveryCopy() throws Exception {
        try (var fixture = fixture()) {
            final var codec = new ReviewProjectCodec();
            final var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            final var root = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(codec.encode(project(fixture, ReviewUiState.defaults())));
            root.put("schema", ReviewProjectCodec.V3_SCHEMA);
            final var ui = (com.fasterxml.jackson.databind.node.ObjectNode) root.path("payload").path("ui");
            ui.put("outerBoundariesOnly", true); ui.remove("sectionOutlineDraft"); ui.remove("workspace");
            root.put("payloadSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(root.get("payload")))));
            final byte[] previous = mapper.writeValueAsBytes(root);
            final Path destination = directory.resolve("review.atlasalign.json"); Files.write(destination, previous);
            final var restored = codec.decode(previous);
            assertTrue(restored.ui().outerBoundariesOnly(), "An existing project's preference wins over new defaults");
            assertEquals(SectionOutlineDraft.empty(), restored.ui().sectionOutlineDraft());
            new ReviewProjectStore().save(destination, restored);
            try (var files = Files.list(directory)) {
                final var recovery = files.filter(p -> p.getFileName().toString().contains("before-v4-")).findFirst().orElseThrow();
                assertArrayEquals(previous, Files.readAllBytes(recovery));
            }
            assertFalse(codec.needsMigration(Files.readAllBytes(destination)));
        }
    }

    private static ReviewProject project(Fixture f, ReviewUiState ui) {
        final var metadata = f.session().state().basis().sourceSnapshot().metadata();
        final var input = new RegistrationInput(1, 1, 1);
        return new ReviewProject(new ReviewProject.SourceReference("fixture.tif", Optional.empty()), "/verified/atlas",
                f.session().checkpoint(), input, DisplaySettings.defaults(metadata, input), ExportSelection.allChannels(metadata, 1, 1),
                new ReviewerRoiSession("Section", metadata.width(), metadata.height()).snapshot(), ui, Optional.empty(), f.controller().snapshotBoundaryWarpDraft());
    }
    private static Fixture fixture() {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        final var panel = new SwingReviewPanel(controller); controller.attach(panel);
        return new Fixture(session, controller, panel);
    }
    private record Fixture(AlignmentReviewSession session, ReviewController controller, SwingReviewPanel panel) implements AutoCloseable {
        public void close() { controller.close(); }
    }
    private static void click(ReviewCanvas canvas, Point2D point) { event(canvas, MouseEvent.MOUSE_PRESSED, point); event(canvas, MouseEvent.MOUSE_RELEASED, point); }
    private static void event(ReviewCanvas canvas, int kind, Point2D point) {
        final var screen = canvas.sourceScreenMapping().previewToScreen(point);
        canvas.dispatchEvent(new MouseEvent(canvas, kind, System.currentTimeMillis(),
                kind == MouseEvent.MOUSE_RELEASED ? 0 : MouseEvent.BUTTON1_DOWN_MASK,
                (int) Math.round(screen.x()), (int) Math.round(screen.y()), 1, false, MouseEvent.BUTTON1));
    }
    private static JButton named(Component component, String name) {
        if (component instanceof JButton button && name.equals(button.getName())) return button;
        if (component instanceof Container container) for (Component child : container.getComponents()) {
            final var match = find(child, name); if (match != null) return match;
        }
        throw new AssertionError("Missing button: " + name);
    }
    private static JButton find(Component component, String name) {
        if (component instanceof JButton button && name.equals(button.getName())) return button;
        if (component instanceof Container container) for (Component child : container.getComponents()) {
            var found = find(child, name); if (found != null) return found;
        }
        return null;
    }
}
