package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.StackPlaneLabel;
import org.junit.jupiter.api.Test;

class ReviewDefaultsPreferencesTest {

    @Test
    void defaultsSurviveReloadAndChannelsOnlyApplyToMatchingSchema()
            throws BackingStoreException {
        final Preferences isolated = Preferences.userRoot().node(
                "atlasalign-tests-review-defaults-" + UUID.randomUUID());
        try {
            final SourceImageMetadata source = metadata(
                    List.of("DAPI", "IBA1"));
            final ReviewDefaultsPreferences firstProcess =
                    new ReviewDefaultsPreferences(isolated);
            firstProcess.save(source, List.of(1), List.of("DG", "HPF"),
                    true, true, false);
            isolated.flush();

            final ReviewDefaultsPreferences.Snapshot afterRestart =
                    new ReviewDefaultsPreferences(isolated).load();
            assertTrue(afterRestart.saved());
            assertEquals(List.of("DG", "HPF"),
                    afterRestart.regionAcronyms());
            assertEquals(List.of(1), afterRestart.compatibleChannels(source)
                    .orElseThrow());
            assertTrue(afterRestart.combinedUnion());
            assertTrue(afterRestart.fullSourceMask());
            assertFalse(afterRestart.maskedImage());
            assertTrue(afterRestart.automaticRoiNames());

            final ExportSelection current = new ExportSelection(
                    List.of(1, 2), 3, 2);
            assertEquals(new ExportSelection(List.of(1), 3, 2),
                    afterRestart.selectionFor(source, current));
            assertEquals(current, afterRestart.selectionForNewReview(source,
                    current, true),
                    "explicit project or user channels take precedence");
            assertEquals(new ExportSelection(List.of(1), 3, 2),
                    afterRestart.selectionForNewReview(source, current, false),
                    "ordinary ROI export receives compatible saved channels");
            assertTrue(afterRestart.compatibleChannels(metadata(
                    List.of("DAPI", "GFAP"))).isEmpty());
            assertTrue(afterRestart.compatibleChannels(metadata(
                    List.of("DAPI"))).isEmpty());

            firstProcess.saveRoiEditorDefaults(source, List.of(2),
                    List.of("CTX", "ctx"), false, false);
            final ReviewDefaultsPreferences.Snapshot roiEditorRestart =
                    new ReviewDefaultsPreferences(isolated).load();
            assertEquals(List.of("CTX"), roiEditorRestart.regionAcronyms());
            assertEquals(List.of(2), roiEditorRestart.compatibleChannels(source)
                    .orElseThrow());
            assertFalse(roiEditorRestart.combinedUnion());
            assertTrue(roiEditorRestart.fullSourceMask(),
                    "normal ROI defaults preserve advanced output flags");
            assertFalse(roiEditorRestart.maskedImage());
            assertFalse(roiEditorRestart.automaticRoiNames());

            firstProcess.saveRoiEditorDefaults(source, List.of(1),
                    List.of(), true, true);
            assertEquals(List.of("CTX"),
                    new ReviewDefaultsPreferences(isolated).load()
                            .regionAcronyms(),
                    "saving editor settings with no guide links keeps saved shortcuts");

            firstProcess.reset();
            assertFalse(new ReviewDefaultsPreferences(isolated).load().saved());
        } finally {
            isolated.removeNode();
            Preferences.userRoot().flush();
        }
    }

    @Test
    void laterOrdinaryRoiChannelChoiceWinsWhenAdvancedPanelIsReentered() {
        final SourceImageMetadata source = metadata(
                List.of("DAPI", "IBA1"));
        final java.util.prefs.Preferences isolated = Preferences.userRoot()
                .node("atlasalign-tests-review-entry-" + UUID.randomUUID());
        try {
            final ReviewDefaultsPreferences preferences =
                    new ReviewDefaultsPreferences(isolated);
            preferences.save(source, List.of(1), List.of("DG"), false,
                    false, false);
            final var saved = preferences.load();
            final ExportSelection controllerAtConstruction =
                    new ExportSelection(List.of(1, 2), 3, 2);
            final ExportSelection panelAtConstruction =
                    saved.selectionFor(source, controllerAtConstruction);
            final ExportSelection ordinaryRoiChoice =
                    new ExportSelection(List.of(2), 3, 2);

            assertEquals(new ExportSelection(List.of(2), 3, 2),
                    SourceSpaceExportPanel.selectionForEntry(
                            panelAtConstruction, panelAtConstruction,
                            ordinaryRoiChoice, controllerAtConstruction,
                            true, false, 1L, 0L, source, saved),
                    "a later ordinary ROI choice must replace stale saved channels");
            final ExportSelection localAdvancedEdit =
                    new ExportSelection(List.of(2), 3, 2);
            assertEquals(localAdvancedEdit,
                    SourceSpaceExportPanel.selectionForEntry(
                            localAdvancedEdit, panelAtConstruction,
                            controllerAtConstruction,
                            controllerAtConstruction, false, false, 0L, 0L,
                            source, saved),
                    "uncommitted channel edits in the advanced panel stay local");

            final ExportSelection explicitControllerChoice =
                    new ExportSelection(List.of(1, 2), 3, 2);
            assertEquals(explicitControllerChoice,
                    SourceSpaceExportPanel.selectionForEntry(
                            localAdvancedEdit, panelAtConstruction,
                            explicitControllerChoice,
                            explicitControllerChoice, true, true, 2L, 1L,
                            source, saved),
                    "reasserting the same ordinary ROI channels must supersede stale advanced-panel edits");
        } finally {
            try {
                isolated.removeNode();
                Preferences.userRoot().flush();
            } catch (final BackingStoreException error) {
                throw new AssertionError(error);
            }
        }
    }

    private static SourceImageMetadata metadata(
            final List<String> channelLabels) {
        return new SourceImageMetadata(20, 16, channelLabels.size(), 5, 3,
                8, channelLabels,
                java.util.Collections.nCopies(
                        channelLabels.size() * 5 * 3,
                        StackPlaneLabel.fromNullable("source plane")),
                new CalibrationMetadata(1, 1, 1, 0, "pixel", "s"));
    }
}
