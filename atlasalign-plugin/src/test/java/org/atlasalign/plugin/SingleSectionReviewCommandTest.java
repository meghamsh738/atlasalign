package org.atlasalign.plugin;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.scijava.plugin.Parameter;
import org.scijava.plugin.Plugin;
import org.scijava.service.Service;

class SingleSectionReviewCommandTest {
    @Test
    void menuEntryExposesOnlyInjectedServicesToTheLegacyHarvester() {
        assertEquals("", ReviewAlignmentCommand.class.getAnnotation(Plugin.class).menuPath());
        for (var field : SingleSectionReviewCommand.class.getDeclaredFields()) {
            if (field.isAnnotationPresent(Parameter.class)) {
                assertTrue(Service.class.isAssignableFrom(field.getType()), field.getName());
            }
        }
    }

    @Test
    void intakeHasNoEditableBatchMetadataAndSuppliesResolvedDefaults() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new SingleSectionReviewCommand.IntakePanel(new int[] {-999});
            var inputs = panel.inputs();
            assertEquals("Section 1", inputs.get("reviewSectionId"));
            assertEquals(new org.atlasalign.plugin.setup.RuntimeSettings().suggestInitialLevelByDefault(),
                    inputs.get("useLocalDeepSlice"));
            assertEquals(Boolean.FALSE, inputs.get("simpleManualRegionMode"));
            assertEquals("", inputs.get("manualRoiDraftPath"));
            assertEquals(0, inputs.get("sectionSourceOffsetX"));
            assertEquals(0, inputs.get("sectionSourceOffsetY"));
            // All programmatic inputs are supplied, so preprocessing cannot show a second form.
            for (var field : ReviewAlignmentCommand.class.getDeclaredFields()) {
                if (field.isAnnotationPresent(Parameter.class)
                        && !Service.class.isAssignableFrom(field.getType())) {
                    assertTrue(inputs.containsKey(field.getName()), field.getName());
                }
            }
            var labels = new ArrayList<String>();
            collectLabels(panel, labels);
            assertTrue(labels.stream().anyMatch(text -> text.contains("Batch / Whole-Slide Review")));
            assertFalse(labels.stream().anyMatch(text -> text.contains("parentSource") || text.contains("reviewSectionId")));
        });
    }

    @Test
    void intakeKeepsTheExistingWorkflowAsDefaultAndManualChoiceDisablesDeepSlice() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new SingleSectionReviewCommand.IntakePanel(new int[] {-999});
            assertFalse(panel.manualRegionSelected());
            findRadio(panel, "Place an atlas region manually").doClick();
            var inputs = panel.inputs();
            assertEquals(Boolean.TRUE, inputs.get("simpleManualRegionMode"));
            assertEquals(Boolean.FALSE, inputs.get("useLocalDeepSlice"));
            findRadio(panel, "Align the section to the atlas").doClick();
            inputs = panel.inputs();
            assertEquals(Boolean.FALSE, inputs.get("simpleManualRegionMode"));
            assertEquals(new org.atlasalign.plugin.setup.RuntimeSettings().suggestInitialLevelByDefault(),
                    inputs.get("useLocalDeepSlice"));
        });
    }

    @Test
    void commandDialogsUseTheCurrentTimingDecisionOnEachOpen() throws Exception {
        for (Class<?> command : List.of(ReviewAlignmentCommand.class, BatchReviewCommand.class,
                OpenBatchProjectCommand.class)) {
            Parameter toggle = command.getDeclaredField("useLocalDeepSlice").getAnnotation(Parameter.class);
            assertFalse(toggle.persist(), command.getSimpleName());
        }
    }

    private static void collectLabels(Container parent, List<String> labels) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JLabel label) labels.add(label.getText());
            if (child instanceof Container container) collectLabels(container, labels);
        }
    }

    private static JRadioButton findRadio(final Container parent, final String text) {
        final List<JRadioButton> buttons = new ArrayList<>();
        collectRadios(parent, buttons);
        return buttons.stream().filter(button -> text.equals(button.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Radio button not found: " + text));
    }

    private static void collectRadios(Container parent, List<JRadioButton> buttons) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JRadioButton radio) buttons.add(radio);
            else if (child instanceof Container container) collectRadios(container, buttons);
        }
    }
}
