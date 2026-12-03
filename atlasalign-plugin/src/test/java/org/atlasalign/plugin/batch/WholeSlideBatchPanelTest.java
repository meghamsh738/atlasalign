package org.atlasalign.plugin.batch;

import static org.junit.jupiter.api.Assertions.*;
import ij.ImagePlus;
import ij.gui.Roi;
import ij.process.ByteProcessor;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.*;
import org.atlasalign.application.SlideSectionSuggester;
import org.atlasalign.io.imagej.ImagePlusSourceImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scijava.command.CommandService;

class WholeSlideBatchPanelTest {
    @TempDir Path directory;

    @Test
    void nineSectionQueueHasCompactFieldsAndAccessibleControlsAtLaptopSizes() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var panel = panel();
            // The minimum 720 x 640 native frame leaves 618px below its title bar.
            for (var size : new Dimension[] {new Dimension(960, 658), new Dimension(720, 618), new Dimension(1440, 900)}) {
                panel.setSize(size);
                for (int pass = 0; pass < 3; pass++) layout(panel);
                final var name = (JTextField) find(panel, "batchSectionName");
                final var level = (JSpinner) find(panel, "batchSectionCoronalLevel");
                assertTrue(name.getHeight() > 0 && name.getHeight() <= 32,
                        "Name must remain one line: " + name.getBounds());
                assertTrue(level.getHeight() > 0 && level.getHeight() <= 32);
                final var summary = (JLabel) find(panel, "batchQueueSummary");
                assertTrue(summary.getText().startsWith("9 accepted sections"));
                final var queue = (JList<?>) find(panel, "batchSectionQueue");
                assertEquals(9, queue.getModel().getSize());
                final var scroll = (JScrollPane) find(panel, "batchInspectorScroll");
                final var view = scroll.getViewport().getView();
                assertTrue(view.getWidth() <= scroll.getViewport().getExtentSize().width,
                        "Inspector must not clip horizontally");
                for (String buttonName : new String[] {"batchOpenSelected", "batchOpenNext",
                        "batchMarkComplete", "batchExportAllManualRois", "batchAcceptSelectedProposals",
                        "batchRemoveSelectedMarkers", "batchSavePreset", "batchApplyPreset",
                        "batchUndoMarkerEdit", "batchRedoMarkerEdit", "batchPrepareRegionalCounts", "batchManualAtlasRegion"}) {
                    final var button = (JButton) find(panel, buttonName);
                    assertTrue(button.getWidth() >= button.getPreferredSize().width,
                            buttonName + " must retain its full label");
                    assertTrue(new java.awt.Rectangle(0, 0,
                                    button.getParent().getWidth(), button.getParent().getHeight())
                                    .contains(button.getBounds()),
                            buttonName + " must not wrap outside its inspector row");
                }
                for (String primary : new String[] {"batchOpenSelected", "batchOpenNext"}) {
                    final Component button = find(panel, primary);
                    final var visibleBounds = SwingUtilities.convertRectangle(
                            button.getParent(), button.getBounds(), view);
                    assertTrue(scroll.getViewport().getViewRect().contains(visibleBounds),
                            primary + " must be visible without scrolling at " + size);
                }
                final var overview = find(panel, "batchWholeSlideOverview");
                final var canvas = find(panel, "batchWholeSlideCanvas");
                assertTrue(overview.getWidth() > 0 && overview.getHeight() >= 140);
                assertTrue(canvas.getWidth() > 0 && canvas.getHeight() >= 80,
                        "Canvas must stay visible at " + size + ": " + canvas.getBounds());
                assertTrue(canvas.getWidth() >= overview.getWidth() - 12,
                        "Canvas should use nearly the full overview width at " + size);
                final var lists = find(panel, "batchSectionProposalSplit");
                assertTrue(lists.getHeight() <= panel.getHeight() / 2,
                        "Section queues must stay bounded above the flexible canvas/details area");
                for (String controlName : new String[] {
                        "batchWorkflowMark", "batchWorkflowReview", "batchWorkflowExport",
                        "batchSuggestionChannel", "batchSuggestionPolarity", "batchSuggestionMinimumArea",
                        "batchSuggestSections", "batchCancelSuggestions", "batchMarkRectangle",
                        "batchMarkPolygon", "batchFinishPolygon", "batchCancelMarker",
                        "batchEditMarker", "batchSplitMarker"}) {
                    final Component control = find(panel, controlName);
                    assertTrue(control.getWidth() >= control.getPreferredSize().width,
                            controlName + " must retain its full label at " + size);
                    // Check every ancestor: a button can have a valid-looking
                    // rectangle while its one-row toolbar clips wrapped rows.
                    for (Component child = control; child != panel; child = child.getParent()) {
                        final Container parent = child.getParent();
                        assertTrue(new java.awt.Rectangle(0, 0, parent.getWidth(), parent.getHeight())
                                        .contains(child.getBounds()),
                                controlName + " is clipped by " + parent.getClass().getSimpleName()
                                        + " at " + size + ": " + child.getBounds()
                                        + " inside " + parent.getSize());
                    }
                }
                for (String actionName : new String[] {
                        "batchAcceptSelectedProposals", "batchRemoveSelectedMarkers",
                        "batchCommitSplit", "batchUndoMarkerEdit", "batchRedoMarkerEdit"}) {
                    assertTrue(SwingUtilities.isDescendingFrom(
                                    find(panel, actionName), overview),
                            actionName + " must remain in the fixed slide action bar");
                    assertFalse(SwingUtilities.isDescendingFrom(
                                    find(panel, actionName), scroll),
                            actionName + " must not be hidden in the details scroller");
                }
                final var credit = find(panel, "atlasalignAuthorCredit");
                assertNotNull(credit);
                final var creditBounds = SwingUtilities.convertRectangle(credit.getParent(), credit.getBounds(), panel);
                assertTrue(new java.awt.Rectangle(0, 0, panel.getWidth(), panel.getHeight()).contains(creditBounds));
                final var status = find(panel, "batchQueueStatus");
                assertTrue(SwingUtilities.isDescendingFrom(status, panel));
                assertTrue(status.getY() + status.getHeight() <= panel.getHeight());
                assertTrue(status.getHeight() > 0);
            }
        });
    }

    @Test
    void selectingAnotherSectionReturnsInspectorToPreviewWithoutResettingSameSectionEdits() throws Exception {
        final var holder = new java.util.concurrent.atomic.AtomicReference<WholeSlideBatchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = panel();
            holder.set(panel);
            panel.setSize(new Dimension(720, 480));
            for (int pass = 0; pass < 3; pass++) layout(panel);
        });
        // Flush the initial deferred scroll reset before simulating user scrolling.
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get();
            final var scroll = (JScrollPane) find(panel, "batchInspectorScroll");
            scroll.getViewport().setViewPosition(new java.awt.Point(0, 200));
            ((JList<?>) find(panel, "batchSectionQueue")).setSelectedIndex(2);
        });
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get();
            final var scroll = (JScrollPane) find(panel, "batchInspectorScroll");
            assertEquals(0, scroll.getViewport().getViewPosition().y);
            for (String name : new String[] {"batchOpenSelected", "batchOpenNext", "batchSectionPreview"}) {
                final var component = find(panel, name);
                final var bounds = SwingUtilities.convertRectangle(component.getParent(),
                        component.getBounds(), scroll.getViewport().getView());
                assertTrue(scroll.getViewport().getViewRect().contains(bounds), name);
            }
            scroll.getViewport().setViewPosition(new java.awt.Point(0, 100));
            ((JTextField) find(panel, "batchSectionName")).setText("Renamed preview");
            ((JButton) find(panel, "batchSaveSectionSettings")).doClick();
        });
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get();
            assertNotEquals(0, ((JScrollPane) find(panel, "batchInspectorScroll"))
                    .getViewport().getViewPosition().y);
            final var preview = (JPanel) find(panel, "batchSectionPreview");
            assertTrue(preview.getToolTipText().startsWith("Renamed preview"));
            assertTrue(preview.getAccessibleContext().getAccessibleName().contains("Renamed preview"));
        });
    }

    @Test
    void savesTypedLevelAlongsideNameWithoutRefreshOverwritingIt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var panel = panel();
            ((JTextField) find(panel, "batchSectionName")).setText("Renamed section");
            final var level = (JSpinner) find(panel, "batchSectionCoronalLevel");
            ((JSpinner.DefaultEditor) level.getEditor()).getTextField().setText("321");
            ((JButton) find(panel, "batchSaveSectionSettings")).doClick();
            assertEquals("Renamed section", ((JTextField) find(panel, "batchSectionName")).getText());
            assertEquals(321, level.getValue());
        });
    }

    @Test
    void suggestionControlsRestoreRulesForTheSelectedSlide() throws Exception {
        final ImagePlus first = new ImagePlus("first-slide.tif",
                new ByteProcessor(100, 100));
        final ImagePlus second = new ImagePlus("second-slide.tif",
                new ByteProcessor(100, 100));
        final BatchInputFactory factory = new BatchInputFactory();
        final List<BatchReviewItem> items = factory.openImages(
                java.util.List.of(first, second), 264, 0);
        final List<BatchSourceContext> sources = java.util.List.of(
                factory.wholeSlideSource(first),
                factory.wholeSlideSource(second));
        final BatchProjectSession project = new BatchProjectSession(
                "slide rules", directory.resolve("slide-rules"), items, sources);
        project.setSuggestionRules(sources.get(0).id(), new SlideSuggestionRules(1,
                SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND, 12_000));
        project.setSuggestionRules(sources.get(1).id(), new SlideSuggestionRules(1,
                SlideSectionSuggester.Polarity.DARK_FOREGROUND, 48_000));
        final var settings = new BatchLaunchSettings(1, 2048, false,
                directory.toFile(), directory.toFile(), directory.toFile());
        final var commands = (CommandService) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {CommandService.class},
                (proxy, method, arguments) -> null);
        final var holder = new java.util.concurrent.atomic.AtomicReference<WholeSlideBatchPanel>();

        SwingUtilities.invokeAndWait(() -> holder.set(
                new WholeSlideBatchPanel(project, settings, commands)));
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get();
            assertEquals(SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND,
                    ((JComboBox<?>) find(panel, "batchSuggestionPolarity")).getSelectedItem());
            assertEquals(12_000L,
                    ((JSpinner) find(panel, "batchSuggestionMinimumArea")).getValue());
            ((JList<?>) find(panel, "batchSectionQueue")).setSelectedIndex(1);
        });
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get();
            assertEquals(SlideSectionSuggester.Polarity.DARK_FOREGROUND,
                    ((JComboBox<?>) find(panel, "batchSuggestionPolarity")).getSelectedItem());
            assertEquals(48_000L,
                    ((JSpinner) find(panel, "batchSuggestionMinimumArea")).getValue());
        });
    }

    @Test
    void proposalMultiSelectionSurvivesAnchorRefreshAndAcceptsEverySelectedProposal()
            throws Exception {
        final BatchProjectSession project = projectWithNineSections("multi-accept");
        final List<SlideSectionProposal> proposals = addThreeProposals(project);
        final WholeSlideBatchPanel panel = createPanel(project);
        SwingUtilities.invokeAndWait(() -> {
            final var queue = (JList<?>) find(panel, "batchPendingProposalQueue");
            queue.setSelectedIndices(new int[] {0, 2});
        });

        SwingUtilities.invokeAndWait(() -> {
            final var queue = (JList<?>) find(panel, "batchPendingProposalQueue");
            assertArrayEquals(new int[] {0, 2}, queue.getSelectedIndices());
            assertEquals(2, queue.getAnchorSelectionIndex());
            assertEquals(proposals.get(2).id(), project.selectedProposal()
                    .orElseThrow().id());

            ((JButton) find(panel, "batchAcceptSelectedProposals")).doClick();

            assertEquals(11, project.items().size());
            assertEquals(1, project.proposals().size());
            assertEquals(proposals.get(1).id(), project.proposals().get(0).id());
            assertNull(project.selectedProposal().orElse(null));
        });
    }

    @Test
    void directAlignmentRequiresExactlyOneSelectedCrop() throws Exception {
        final var project = projectWithNineSections("align-one-crop");
        addThreeProposals(project);
        final var panel = createPanel(project);
        SwingUtilities.invokeAndWait(() -> {
            final var list = (JList<?>) find(panel, "batchPendingProposalQueue");
            final var open = (JButton) find(panel, "batchOpenSelected");
            list.setSelectedIndex(1);
            assertEquals("Use this crop and align", open.getText());
            assertTrue(open.isEnabled());
            list.setSelectedIndices(new int[]{0, 1});
            assertFalse(open.isEnabled());
            list.clearSelection();
            assertFalse(open.isEnabled());
            assertEquals(3, project.proposals().size());
        });
    }

    @Test
    void proposalMultiSelectionRemovesAllSelectedPendingMarkers() throws Exception {
        final BatchProjectSession project = projectWithNineSections("multi-remove");
        final List<SlideSectionProposal> proposals = addThreeProposals(project);
        final WholeSlideBatchPanel panel = createPanel(project);
        SwingUtilities.invokeAndWait(() -> {
            final var queue = (JList<?>) find(panel, "batchPendingProposalQueue");
            queue.setSelectedIndices(new int[] {0, 2});
            ((JButton) find(panel, "batchRemoveSelectedMarkers")).doClick();

            assertEquals(1, project.proposals().size());
            assertEquals(proposals.get(1).id(), project.proposals().get(0).id());
            assertEquals(9, project.items().size());
            ((JButton) find(panel, "batchUndoMarkerEdit")).doClick();
            assertEquals(2, project.proposals().size());
            assertEquals("Undid the last marker change.",
                    ((JTextArea) find(panel, "batchQueueStatus")).getText());
            ((JButton) find(panel, "batchRedoMarkerEdit")).doClick();
            assertEquals(1, project.proposals().size());
            assertEquals("Redid the marker change.",
                    ((JTextArea) find(panel, "batchQueueStatus")).getText());
        });
    }

    @Test
    void explicitProposalDeselectionStaysAuthoritativeDuringRemoval()
            throws Exception {
        final BatchProjectSession project = projectWithNineSections(
                "explicit-proposal-deselect");
        final List<SlideSectionProposal> proposals = addThreeProposals(project);
        final WholeSlideBatchPanel panel = createPanel(project);

        SwingUtilities.invokeAndWait(() -> {
            final var queue = (JList<?>) find(panel, "batchPendingProposalQueue");
            queue.setSelectedIndices(new int[] {0, 2});
            queue.removeSelectionInterval(2, 2);
            assertArrayEquals(new int[] {0}, queue.getSelectedIndices());
            assertEquals(proposals.get(2).id(), project.selectedProposal()
                    .orElseThrow().id());

            ((JButton) find(panel, "batchRemoveSelectedMarkers")).doClick();

            assertEquals(List.of(proposals.get(1).id(), proposals.get(2).id()),
                    project.proposals().stream()
                            .map(SlideSectionProposal::id).toList());
            assertEquals(0, queue.getSelectedIndices().length,
                    "The inspector's active proposal must not be reselected in the list");
            assertEquals(proposals.get(2).id(), project.selectedProposal()
                    .orElseThrow().id(),
                    "The inspector may continue to show its active proposal separately");
        });
    }

    @Test
    void removingMixedPendingAndProtectedSectionsIsAtomic() throws Exception {
        final BatchProjectSession project = projectWithNineSections("atomic-remove");
        final List<BatchReviewItem> original = project.items();
        project.setStatus(original.get(1).section().id(),
                BatchReviewStatus.COMPLETE, "Completed before marker removal");
        final WholeSlideBatchPanel panel = createPanel(project);

        SwingUtilities.invokeAndWait(() -> {
            final var queue = (JList<?>) find(panel, "batchSectionQueue");
            queue.setSelectedIndices(new int[] {0, 1});
            ((JButton) find(panel, "batchRemoveSelectedMarkers")).doClick();

            assertEquals(9, project.items().size());
            assertEquals(original.get(0).section().id(),
                    project.items().get(0).section().id());
            assertEquals(original.get(1).section().id(),
                    project.items().get(1).section().id());
            assertEquals(BatchReviewStatus.COMPLETE,
                    project.items().get(1).section().status());
            assertTrue(((JTextArea) find(panel, "batchQueueStatus"))
                    .getText().contains("no sections were removed"));
        });
    }

    @Test
    void geometryEditInvalidatesSplitPreviewBeforeCommit() throws Exception {
        final BatchProjectSession project = projectWithNineSections("stale-split");
        final String sourceId = BatchSourceContext.stableId(
                project.items().get(0).section().sourceName(),
                project.items().get(0).verifiedSource());
        final SlideSectionProposal proposal = project.addManualProposal(
                sourceId, "Split target", rectangle(10, 10, 80, 80), null);
        final WholeSlideBatchPanel panel = createPanel(project);
        SwingUtilities.invokeAndWait(() -> invokePrepareSplit(panel,
                proposal.id(), List.of(new org.atlasalign.core.Point2D(45, 0),
                        new org.atlasalign.core.Point2D(45, 99))));
        assertTrue(((JButton) find(panel, "batchCommitSplit")).isEnabled());

        final List<org.atlasalign.core.Point2D> edited = rectangle(11, 10, 81, 80);
        SwingUtilities.invokeAndWait(() -> project.editProposal(proposal.id(), edited));

        SwingUtilities.invokeAndWait(() -> {
            final JButton commit = (JButton) find(panel, "batchCommitSplit");
            assertFalse(commit.isEnabled());
            commit.doClick();
            assertEquals(1, project.proposals().size());
            assertEquals(edited, project.proposals().get(0).markerVertices());
            assertTrue(((JTextArea) find(panel, "batchQueueStatus"))
                    .getText().contains("Split preview cleared"));
        });
    }

    @Test
    void queueMultiSelectionRemainsSeparateFromExplicitExportChecks() throws Exception {
        final var holder = new java.util.concurrent.atomic.AtomicReference<WholeSlideBatchPanel>();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = panel();
            holder.set(panel);
            ((JList<?>) find(panel, "batchSectionQueue"))
                    .setSelectedIndices(new int[] {1, 3, 5});
        });
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get();
            final var queue = (JList<?>) find(panel, "batchSectionQueue");
            final var summary = (JLabel) find(panel, "batchQueueSummary");
            final var export = (JButton) find(panel, "batchExportAllManualRois");
            assertArrayEquals(new int[] {1, 3, 5}, queue.getSelectedIndices());
            assertTrue(summary.getText().contains("Active: S"
                    + (queue.getLeadSelectionIndex() + 1)));
            assertTrue(summary.getText().contains("1 checked for export"));
            assertEquals("Export checked sections (1)…", export.getText());
            assertEquals(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION,
                    queue.getSelectionMode());
            assertEquals(1, panel.checkedExportSectionIdsInReadingOrder().size(),
                    "Queue multi-selection is the independent preset target, not export selection");
            final var checks = (JPanel) find(panel,
                    "batchExportSectionChecks");
            final var firstExportCheck = (JCheckBox) checks.getComponent(0);
            assertTrue(firstExportCheck.isSelected(),
                    "The pre-existing initial export choice remains explicit in the checkbox list");
            assertNotNull(find(panel, "batchWorkflowMark"));
            assertNotNull(find(panel, "batchWorkflowReview"));
            assertNotNull(find(panel, "batchWorkflowExport"));
            assertNotNull(find(panel, "firstUse-slide-marking"));
        });
    }

    @Test
    void checkedExportIdsSurviveOverviewSelectionProposalInspectionRenameAndReorder()
            throws Exception {
        final BatchProjectSession project = projectWithNineSections(
                "independent-export-identity");
        final List<BatchReviewItem> originalItems = project.items();
        final List<String> checkedIds = List.of(
                originalItems.get(0).section().id(),
                originalItems.get(1).section().id());
        final List<SlideSectionProposal> proposals = addThreeProposals(project);
        final WholeSlideBatchPanel panel = createPanel(project);

        SwingUtilities.invokeAndWait(() -> {
            final JCheckBox first = (JCheckBox) find(panel,
                    "batchExportSection-" + checkedIds.get(0));
            final JCheckBox second = (JCheckBox) find(panel,
                    "batchExportSection-" + checkedIds.get(1));
            assertTrue(first.isSelected());
            second.doClick();
            assertEquals(originalItems.get(0).section().id(),
                    project.selected().section().id(),
                    "Changing an export checkbox must not change the active section");
            invokeSelectFromOverview(panel, 2);
            assertEquals(checkedIds, panel.checkedExportSectionIdsInReadingOrder());
            assertEquals(originalItems.get(2).section().id(),
                    project.selected().section().id(),
                    "The active section can differ from checked export sections");

            project.renameSelected("Renamed active C");
            project.moveSelected(-2);
            assertEquals(checkedIds, panel.checkedExportSectionIdsInReadingOrder(),
                    "Stable section IDs keep export targets through rename and reorder");
            assertTrue(((JLabel) find(panel, "batchQueueSummary")).getText()
                    .contains("Active: S1 Renamed active C"));

            ((JList<?>) find(panel, "batchPendingProposalQueue")).setSelectedIndex(1);
            assertEquals(proposals.get(1).id(), project.selectedProposal()
                    .orElseThrow().id());
            assertEquals(checkedIds, panel.checkedExportSectionIdsInReadingOrder(),
                    "Inspecting a pending proposal must not alter checked exports");
            assertFalse(panel.checkedExportSectionIdsInReadingOrder().contains(
                    proposals.get(1).id()), "Pending proposals are never export targets");
            assertEquals("Export checked sections (2)…",
                    ((JButton) find(panel, "batchExportAllManualRois")).getText());
        });
    }

    @Test
    void compactAndFullLayoutKeepsTheSlideCanvasAndDoesNotMutateSessionState()
            throws Exception {
        final BatchProjectSession project = projectWithNineSections(
                "non-mutating-layout");
        final List<String> sectionIds = project.items().stream()
                .map(item -> item.section().id()).toList();
        final List<List<org.atlasalign.core.Point2D>> markers = project.items()
                .stream().map(item -> item.section().markerVertices()).toList();
        final var sourceSnapshot = new ImagePlusSourceImage(
                project.items().get(0).source()).snapshot();
        final boolean canUndo = project.canUndo();
        final boolean canRedo = project.canRedo();
        final WholeSlideBatchPanel panel = createPanel(project);

        SwingUtilities.invokeAndWait(() -> {
            for (final Dimension size : new Dimension[] {
                    new Dimension(720, 618), new Dimension(1440, 900)}) {
                panel.setSize(size);
                for (int pass = 0; pass < 3; pass++) layout(panel);
                final Component overview = find(panel, "batchWholeSlideOverview");
                final Component canvas = find(panel, "batchWholeSlideCanvas");
                assertTrue(overview.getWidth() >= size.width * 0.56,
                        "The slide overview should be the large main pane at " + size);
                assertTrue(canvas.getHeight() >= 100,
                        "The bounded queues should leave useful canvas height at " + size);
                assertEquals(sectionIds, project.items().stream()
                        .map(item -> item.section().id()).toList());
                assertEquals(markers, project.items().stream()
                        .map(item -> item.section().markerVertices()).toList());
                assertEquals(sourceSnapshot, new ImagePlusSourceImage(
                        project.items().get(0).source()).snapshot());
                assertEquals(canUndo, project.canUndo());
                assertEquals(canRedo, project.canRedo());
                assertEquals(List.of(sectionIds.get(0)),
                        panel.checkedExportSectionIdsInReadingOrder());
            }
        });
    }

    private WholeSlideBatchPanel panel() {
        return createPanel(projectWithNineSections("panel"));
    }

    private BatchProjectSession projectWithNineSections(final String name) {
        final ImagePlus image = new ImagePlus("slide-with-a-long-readable-source-name.tif",
                new ByteProcessor(100, 100));
        final var markers = new ArrayList<Roi>();
        for (int i = 0; i < 9; i++) {
            final var roi = new Roi((i % 3) * 30, (i / 3) * 30, 20, 20);
            roi.setName("Section " + (i + 1));
            markers.add(roi);
        }
        return new BatchProjectSession(name, directory.resolve(name),
                new BatchInputFactory().markedSections(image, markers, 264, 0));
    }

    @Test
    void countsAcceptMultipleSectionsAndManualPlacementTargetsJustOne() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var project = projectWithNineSections("regional-targets");
            var panel = createPanel(project);
            var list = (JList<?>) find(panel, "batchSectionQueue");
            var counts = (JButton) find(panel, "batchPrepareRegionalCounts");
            var manual = (JButton) find(panel, "batchManualAtlasRegion");
            list.setSelectedIndex(1);
            assertTrue(counts.isEnabled());
            assertTrue(manual.isEnabled());
            list.addSelectionInterval(2, 3);
            assertTrue(counts.isEnabled());
            assertFalse(manual.isEnabled());
        });
    }

    @Test
    void concurrentRegionalWritersCannotReplaceAnotherReview() throws Exception {
        try (var first = BatchRegionalCounts.lock(directory)) {
            assertTrue(first.isOpen());
            assertThrows(java.io.IOException.class, () -> BatchRegionalCounts.lock(directory));
        }
        try (var reopened = BatchRegionalCounts.lock(directory)) { assertTrue(reopened.isOpen()); }
    }

    private List<SlideSectionProposal> addThreeProposals(
            final BatchProjectSession project) {
        final BatchReviewItem sourceItem = project.items().get(0);
        final String sourceId = BatchSourceContext.stableId(
                sourceItem.section().sourceName(), sourceItem.verifiedSource());
        return List.of(
                project.addManualProposal(sourceId, "Pending A",
                        rectangle(2, 2, 18, 18), null),
                project.addManualProposal(sourceId, "Pending B",
                        rectangle(20, 2, 36, 18), null),
                project.addManualProposal(sourceId, "Pending C",
                        rectangle(38, 2, 54, 18), null));
    }

    private WholeSlideBatchPanel createPanel(final BatchProjectSession project) {
        final var settings = new BatchLaunchSettings(1, 2048, false,
                directory.toFile(), directory.toFile(), directory.toFile());
        final var commands = (CommandService) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {CommandService.class},
                (proxy, method, arguments) -> null);
        return new WholeSlideBatchPanel(project, settings, commands);
    }

    private static List<org.atlasalign.core.Point2D> rectangle(
            final double left, final double top,
            final double right, final double bottom) {
        return List.of(new org.atlasalign.core.Point2D(left, top),
                new org.atlasalign.core.Point2D(right, top),
                new org.atlasalign.core.Point2D(right, bottom),
                new org.atlasalign.core.Point2D(left, bottom));
    }

    private static void invokePrepareSplit(
            final WholeSlideBatchPanel panel,
            final String markerId,
            final List<org.atlasalign.core.Point2D> line) {
        try {
            final Method method = WholeSlideBatchPanel.class.getDeclaredMethod(
                    "prepareSplitPreview", String.class, List.class);
            method.setAccessible(true);
            method.invoke(panel, markerId, line);
        } catch (final ReflectiveOperationException failure) {
            throw new AssertionError("Could not prepare split preview", failure);
        }
    }

    private static void invokeSelectFromOverview(
            final WholeSlideBatchPanel panel,
            final int index) {
        try {
            final Method method = WholeSlideBatchPanel.class.getDeclaredMethod(
                    "selectFromOverview", int.class);
            method.setAccessible(true);
            method.invoke(panel, index);
        } catch (final ReflectiveOperationException failure) {
            throw new AssertionError("Could not select the overview section", failure);
        }
    }

    private static Component find(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container container) {
                final Component result = find(container, name);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void layout(Container root) {
        root.doLayout();
        for (Component child : root.getComponents()) {
            if (child instanceof Container container) layout(container);
        }
    }
}
