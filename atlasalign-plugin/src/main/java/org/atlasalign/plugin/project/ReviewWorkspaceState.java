package org.atlasalign.plugin.project;

import java.util.Map;
import org.atlasalign.application.roi.ReviewerRoiSide;
import java.util.Set;
import java.util.stream.Collectors;
import org.atlasalign.plugin.review.AtlasGuideBrowser;
import org.atlasalign.plugin.review.ManualRoiTrimWorkspaceSnapshot;
import org.atlasalign.plugin.review.ReviewWorkflowStage;

/** Section-local editing state; none of these preferences alters source pixels. */
public record ReviewWorkspaceState(AtlasGuideBrowser.PreferenceSnapshot regions,
        ManualRoiTrimWorkspaceSnapshot trim,
        Map<ReviewWorkflowStage, Set<String>> selectedDots,
        Map<ReviewWorkflowStage, Boolean> selectionModes,
        boolean manualRegionMode, ReviewerRoiSide manualRegionSide) {
    public ReviewWorkspaceState(AtlasGuideBrowser.PreferenceSnapshot regions,
            ManualRoiTrimWorkspaceSnapshot trim, Map<ReviewWorkflowStage, Set<String>> selectedDots,
            Map<ReviewWorkflowStage, Boolean> selectionModes) {
        this(regions, trim, selectedDots, selectionModes, false, ReviewerRoiSide.LEFT);
    }
    public ReviewWorkspaceState {
        manualRegionSide = manualRegionSide == null ? ReviewerRoiSide.LEFT : manualRegionSide;
        regions = regions == null ? AtlasGuideBrowser.PreferenceSnapshot.empty() : regions;
        trim = trim == null ? ManualRoiTrimWorkspaceSnapshot.empty() : trim;
        selectedDots = selectedDots == null ? Map.of() : selectedDots.entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> Set.copyOf(e.getValue())));
        selectionModes = selectionModes == null ? Map.of() : selectionModes.entrySet().stream()
                .filter(e -> Boolean.TRUE.equals(e.getValue()))
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }
    public static ReviewWorkspaceState empty() {
        return new ReviewWorkspaceState(null, null, Map.of(), Map.of());
    }
}
