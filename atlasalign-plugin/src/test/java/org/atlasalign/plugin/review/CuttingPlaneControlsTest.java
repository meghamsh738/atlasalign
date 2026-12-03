package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.*;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.junit.jupiter.api.Test;

class CuttingPlaneControlsTest {
    static Component find(Container container, String name) {
        for (var child : container.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) { var found = find(nested, name); if (found != null) return found; }
        }
        return null;
    }
    static ReviewController controller() {
        var basis = ReviewPluginFixtures.basis();
        return new ReviewController(new AlignmentReviewSession(basis), ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
    }
    @Test void fractionalAnglesSurviveLevelChangeAndNavigationDoesNotRecalculate() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var controller = controller(); var panel = new SwingReviewPanel(controller); controller.attach(panel);
            assertTrue(find(panel, "leftRightCuttingTiltLabel").getPreferredSize().width > 100);
            assertTrue(find(panel, "topBottomCuttingTiltLabel").getPreferredSize().width > 100);
            ((JSpinner) find(panel, "leftRightCuttingTilt")).setValue(-4.2);
            ((JSpinner) find(panel, "topBottomCuttingTilt")).setValue(.3);
            panel.nudgeCoronalLevel(1);
            assertEquals(-4.2, controller.state().content().atlasPlaneTilt().sagittalDegrees());
            assertEquals(.3, controller.state().content().atlasPlaneTilt().horizontalDegrees());
            var before = panel.captureProjectUi(); long revision = controller.state().contentRevision();
            AtomicInteger returns = new AtomicInteger(); panel.openCuttingPlaneReview(returns::incrementAndGet);
            ((JButton) find(panel, "returnToCci")).doClick();
            assertEquals(1, returns.get()); assertEquals(before.stage(), panel.captureProjectUi().stage());
            assertEquals(before.sectionOutlineDraft(), panel.captureProjectUi().sectionOutlineDraft());
            assertEquals(revision, controller.state().contentRevision(), "Opening and returning must not edit or recalculate alignment");
        });
    }
}
