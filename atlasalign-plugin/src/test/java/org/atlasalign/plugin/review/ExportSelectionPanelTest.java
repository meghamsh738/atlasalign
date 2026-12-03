package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.StackPlaneLabel;
import org.junit.jupiter.api.Test;

class ExportSelectionPanelTest {

    @Test
    void channelHelpIsPlainAndSelectionKeepsThePinnedSourcePlane() {
        final SourceImageMetadata metadata = new SourceImageMetadata(
                20, 16, 2, 5, 3, 8, List.of("DAPI", "IBA1"),
                java.util.Collections.nCopies(2 * 5 * 3,
                        StackPlaneLabel.fromNullable("source plane")),
                new CalibrationMetadata(1, 1, 1, 0, "pixel", "s"));
        final ExportSelectionPanel panel = new ExportSelectionPanel(metadata,
                new ExportSelection(List.of(2), 3, 2));

        assertEquals("<html>Tick the channels to save.<br>View controls change the screen only.</html>",
                ((javax.swing.JLabel) require(panel,
                        "exportChannelInstruction")).getText());
        assertEquals(new ExportSelection(List.of(2), 3, 2), panel.selection());
        assertEquals("<html>Export uses the Z and T shown above.<br>Original pixel values are preserved.</html>",
                ((javax.swing.JLabel) require(panel,
                        "exportChannelOutputDescription")).getText());
    }

    @Test
    void channelChoicesCanBeRefreshedWithoutChangingPinnedSourcePlane() {
        final SourceImageMetadata metadata = new SourceImageMetadata(
                20, 16, 2, 5, 3, 8, List.of("DAPI", "IBA1"),
                java.util.Collections.nCopies(2 * 5 * 3,
                        StackPlaneLabel.fromNullable("source plane")),
                new CalibrationMetadata(1, 1, 1, 0, "pixel", "s"));
        final ExportSelectionPanel panel = new ExportSelectionPanel(metadata,
                new ExportSelection(List.of(1), 3, 2));

        panel.setSelection(new ExportSelection(List.of(2), 3, 2));

        assertEquals(new ExportSelection(List.of(2), 3, 2), panel.selection());
    }

    private static java.awt.Component require(
            final java.awt.Container parent,
            final String name) {
        final java.awt.Component found = find(parent, name);
        assertNotNull(found, "Missing component: " + name);
        return found;
    }

    private static java.awt.Component find(
            final java.awt.Container parent,
            final String name) {
        for (final java.awt.Component child : parent.getComponents()) {
            if (name.equals(child.getName())) {
                return child;
            }
            if (child instanceof java.awt.Container nested) {
                final java.awt.Component found = find(nested, name);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
