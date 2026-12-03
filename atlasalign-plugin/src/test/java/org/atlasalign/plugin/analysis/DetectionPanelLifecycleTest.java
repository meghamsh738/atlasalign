package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DetectionPanelLifecycleTest {
    @TempDir Path temporary;

    @Test void closingDuringTrainingPreparationNeverLaunchesTheCapturedApp() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "training-close", AnalysisSelection.Mode.PLANE_2D);
        final var entered = new CountDownLatch(1); final var release = new CountDownLatch(1);
        final var launches = new AtomicInteger(); final var holder = new AtomicReference<DetectionPanel>();
        final DetectionPanel.TrainingPreparer preparer = (captured, pixels, parent, cancelled) -> {
            entered.countDown(); release.await(5, TimeUnit.SECONDS); return prepared(parent);
        };
        SwingUtilities.invokeAndWait(() -> {
            holder.set(new DetectionPanel(() -> job, ignored -> true, source, ignored -> { }, preparer,
                    executable -> { launches.incrementAndGet(); return 17; }));
            holder.get().startTraining(job, temporary, "/captured/ilastik");
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> holder.get().close());
        release.countDown(); awaitIdle(holder.get());
        assertEquals(0, launches.get());
    }

    @Test void cancellationOrChangedInputSuppressesTrainingLaunch() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "training-cancel", AnalysisSelection.Mode.PLANE_2D);
        final var current = new AtomicReference<>(original);
        final var entered = new CountDownLatch(1); final var release = new CountDownLatch(1);
        final var launches = new AtomicInteger(); final var holder = new AtomicReference<DetectionPanel>();
        final DetectionPanel.TrainingPreparer preparer = (captured, pixels, parent, cancelled) -> {
            entered.countDown(); release.await(5, TimeUnit.SECONDS); return prepared(parent);
        };
        SwingUtilities.invokeAndWait(() -> {
            holder.set(new DetectionPanel(current::get, ignored -> true, source, ignored -> { }, preparer,
                    executable -> { launches.incrementAndGet(); return 19; }));
            holder.get().startTraining(original, temporary, "/captured/ilastik");
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> holder.get().cancel());
        release.countDown(); awaitIdle(holder.get());
        assertEquals(0, launches.get());
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(((javax.swing.JTextArea) CciWorkspaceTest.find(holder.get(), "detectionStatus")).getText().contains("ilastik was not launched"));
            holder.get().close();
        });

        final var enteredAgain = new CountDownLatch(1); final var releaseAgain = new CountDownLatch(1);
        final var staleLaunches = new AtomicInteger(); final var staleHolder = new AtomicReference<DetectionPanel>();
        final DetectionPanel.TrainingPreparer stalePreparer = (captured, pixels, parent, cancelled) -> {
            enteredAgain.countDown(); releaseAgain.await(5, TimeUnit.SECONDS); return prepared(parent);
        };
        SwingUtilities.invokeAndWait(() -> {
            current.set(original);
            staleHolder.set(new DetectionPanel(current::get, ignored -> true, source, ignored -> { }, stalePreparer,
                    executable -> { staleLaunches.incrementAndGet(); return 23; }));
            staleHolder.get().startTraining(original, temporary, "/captured/ilastik");
        });
        assertTrue(enteredAgain.await(5, TimeUnit.SECONDS));
        final var changedSelection = new AnalysisSelection(AnalysisSelection.Mode.PLANE_2D,
                original.selection().channels(), 4, 4, 1);
        current.set(copyWithSelection(original, changedSelection));
        releaseAgain.countDown(); awaitIdle(staleHolder.get());
        assertEquals(0, staleLaunches.get());
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(((javax.swing.JTextArea) CciWorkspaceTest.find(staleHolder.get(), "detectionStatus")).getText().contains("shared input changed"));
            staleHolder.get().close();
        });
    }

    @Test void trainingUsesCapturedExecutableAndRejectsMultiZProjectionBeforePreparing() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "training-captured-exec", AnalysisSelection.Mode.PLANE_2D);
        final var entered = new CountDownLatch(1); final var release = new CountDownLatch(1);
        final var launched = new AtomicReference<String>(); final var holder = new AtomicReference<DetectionPanel>();
        final DetectionPanel.TrainingPreparer preparer = (captured, pixels, parent, cancelled) -> {
            entered.countDown(); release.await(5, TimeUnit.SECONDS); return prepared(parent);
        };
        SwingUtilities.invokeAndWait(() -> {
            holder.set(new DetectionPanel(() -> job, ignored -> true, source, ignored -> { }, preparer,
                    executable -> { launched.set(executable); return 29; }));
            holder.get().startTraining(job, temporary, "/captured/ilastik");
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> ((javax.swing.JTextField) CciWorkspaceTest.find(holder.get(), "detectionExecutable")).setText("/edited/after-start"));
        release.countDown(); awaitIdle(holder.get());
        assertEquals("/captured/ilastik", launched.get());
        SwingUtilities.invokeAndWait(() -> holder.get().close());

        final var projection = AnalysisFixtures.job(source, "training-projection", AnalysisSelection.Mode.PROJECTION_2D);
        final var sharedJob = new AtomicReference<>(projection);
        final var prepareCount = new AtomicInteger(); final var projectionHolder = new AtomicReference<DetectionPanel>();
        SwingUtilities.invokeAndWait(() -> {
            projectionHolder.set(new DetectionPanel(sharedJob::get, ignored -> true, source, ignored -> { },
                    (captured, pixels, parent, cancelled) -> { prepareCount.incrementAndGet(); return prepared(parent); },
                    executable -> { fail("An invalid projection must not launch ilastik"); return 0; }));
            projectionHolder.get().startTraining(projection, temporary, "/captured/ilastik");
            assertFalse(projectionHolder.get().busy());
            assertTrue(((javax.swing.JTextArea) CciWorkspaceTest.find(projectionHolder.get(), "detectionStatus")).getText().contains("40 Z planes"));
            sharedJob.set(AnalysisFixtures.job(source, "training-valid-plane", AnalysisSelection.Mode.PLANE_2D));
            projectionHolder.get().refreshSharedInput();
            assertTrue(((javax.swing.JTextArea) CciWorkspaceTest.find(projectionHolder.get(), "detectionStatus")).getText().contains("previous mode warning is clear"));
            projectionHolder.get().close();
        });
        assertEquals(0, prepareCount.get());
    }

    private static DetectionTrainingHandoff.Prepared prepared(final Path parent) {
        final Path directory = parent.resolve("prepared-fixture");
        return new DetectionTrainingHandoff.Prepared(directory, directory.resolve("training-input.npy"),
                directory.resolve("training-manifest.json"), directory.resolve("README.txt"),
                new org.atlasalign.application.export.SourcePixelReader.Bounds(0, 0, 1, 1), 1);
    }

    private static AnalysisJob copyWithSelection(final AnalysisJob original, final AnalysisSelection selection) {
        return new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), original.sourceTitle(),
                original.source(), original.sourceContext(), original.alignmentRevision(), original.roiRevision(), original.alignmentAccepted(),
                selection, original.regions(), original.objectsProvided(), original.objects(), original.objectProvenance(),
                original.zSpacingEvidence(), original.planeContext());
    }

    private static void awaitIdle(final DetectionPanel panel) throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            final var idle = new java.util.concurrent.atomic.AtomicBoolean();
            SwingUtilities.invokeAndWait(() -> idle.set(!panel.busy()));
            if (idle.get()) return;
            if (System.nanoTime() > deadline) fail("Training worker did not finish");
            Thread.sleep(10);
        }
    }
}
