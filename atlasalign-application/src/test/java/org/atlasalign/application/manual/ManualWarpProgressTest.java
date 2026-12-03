package org.atlasalign.application.manual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ManualWarpProgressTest {

    @Test
    void childRangesAndResumedParentShareMonotoneRootProgress() {
        final List<Integer> primary = new ArrayList<>();
        final List<String> primaryPhases = new ArrayList<>();
        try (var root = ManualWarpProgress.open((percent, phase) -> {
            primary.add(percent);
            primaryPhases.add(phase);
        })) {
            ManualWarpProgress.report(10, "Preparing");
            try (var child = ManualWarpProgress.childRange(20, 80)) {
                child.report(0, "Child started");
                child.report(50, "Child halfway");
                child.report(100, "Child complete");
            }
            ManualWarpProgress.report(40, "Parent resumed");
            ManualWarpProgress.report(30, "Stale parent update");
        }

        assertEquals(List.of(10, 20, 50, 80, 80), primary);
        assertEquals(List.of("Preparing", "Child started", "Child halfway",
                "Child complete", "Parent resumed"), primaryPhases);
    }

    @Test
    void nestedRootRestoresItsEnclosingListener() {
        final List<Integer> outer = new ArrayList<>();
        final List<Integer> inner = new ArrayList<>();
        try (var outerScope = ManualWarpProgress.open((percent, phase) -> outer.add(percent))) {
            ManualWarpProgress.report(20, "Outer");
            try (var innerScope = ManualWarpProgress.open((percent, phase) -> inner.add(percent))) {
                ManualWarpProgress.report(7, "Inner");
            }
            ManualWarpProgress.report(30, "Outer resumed");
        }

        assertEquals(List.of(20, 30), outer);
        assertEquals(List.of(7), inner);
    }

    @Test
    void reportsWithoutScopeAreIgnoredAndInvalidRangesAreRejected() {
        ManualWarpProgress.report(50, "No listener");
        try (var scope = ManualWarpProgress.open((percent, phase) -> {})) {
            assertThrows(IllegalArgumentException.class, () -> scope.childRange(-1, 50));
            assertThrows(IllegalArgumentException.class, () -> scope.childRange(80, 101));
            try (var child = ManualWarpProgress.childRange(25, 75)) {
                assertTrue(child != null);
            }
        }
    }

    @Test
    void listenerFailureDoesNotEscapeIntoSolver() {
        try (var scope = ManualWarpProgress.open((percent, phase) -> {
            throw new IllegalStateException("observer failure");
        })) {
            ManualWarpProgress.report(50, "Still calculating");
        }
    }
}
