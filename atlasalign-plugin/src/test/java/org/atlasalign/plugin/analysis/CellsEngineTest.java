package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.FloatProcessor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

class CellsEngineTest {
    @Test
    void proposesSeparatedCellsInTwoDimensionsWithoutChangingSource() {
        final FloatProcessor pixels = new FloatProcessor(48, 32);
        addGaussian2d(pixels, 12, 16, 100, 2.0, 2.0);
        addGaussian2d(pixels, 35, 16, 100, 2.0, 2.0);
        final ImagePlus image = calibrated("two cells", pixels, 1, 1, 1, 0.5, 0.5, 1.0);
        final float leftBefore = pixels.getf(12, 16);
        final float backgroundBefore = pixels.getf(0, 0);
        final Calibration before = image.getCalibration().copy();

        final List<CellsEngine.Candidate> result = CellsEngine.propose(image,
                settings(1, 0, 1, 1, 4.0, 8.0), () -> false);

        assertEquals(2, result.size());
        assertEquals(1, result.get(0).id());
        assertEquals(2, result.get(1).id());
        assertEquals(12.0, result.get(0).x());
        assertEquals(35.0, result.get(1).x());
        assertEquals(CellsEngine.Status.UNMARKED, result.get(0).status());
        assertEquals(-1.0, result.get(0).score());
        assertTrue(result.get(0).voxels().length > 1);
        assertEquals(leftBefore, pixels.getf(12, 16));
        assertEquals(backgroundBefore, pixels.getf(0, 0));
        assertEquals(before.pixelWidth, image.getCalibration().pixelWidth);
        assertEquals(before.pixelHeight, image.getCalibration().pixelHeight);
        assertEquals(1, image.getC());
        assertEquals(1, image.getZ());
        assertEquals(1, image.getT());
    }

    @Test
    void jointlySegmentsTouchingThreeDimensionalSeedsWithAnisotropicCalibration() {
        final int width = 32, height = 28, depth = 9;
        final ImageStack stack = new ImageStack(width, height);
        for (int z = 1; z <= depth; z++) {
            final FloatProcessor plane = new FloatProcessor(width, height);
            addGaussian3d(plane, 12, 14, z, 100, 0.5, 0.5, 1.5, 1.15);
            addGaussian3d(plane, 20, 14, z, 100, 0.5, 0.5, 1.5, 1.15);
            stack.addSlice(plane);
        }
        final ImagePlus image = calibrated("touching 3D cells", stack, 1, depth, 1, 0.5, 0.5, 1.5);
        final CellsEngine.Settings settings = settings(1, 0, 2, 8, 2.0, 6.0);
        final List<CellsEngine.Mark> marks = List.of(
                new CellsEngine.Mark(41, 12, 14, 5), new CellsEngine.Mark(7, 20, 14, 5));

        final List<CellsEngine.Candidate> result = CellsEngine.seededBodies(image, settings, marks, () -> false);

        assertEquals(List.of(41, 7), result.stream().map(CellsEngine.Candidate::id).toList());
        assertEquals(List.of(12.0, 20.0), result.stream().map(CellsEngine.Candidate::x).toList());
        assertTrue(result.get(0).features()[13] > 0.5);
        assertTrue(result.get(0).features()[0] > 0.0);
        assertEquals(5.0, result.get(0).centreZ(), 0.15);
        assertEquals(5.0, result.get(1).centreZ(), 0.15);
        assertTrue(distinctZOffsets(result.get(0).voxels(), width * height) >= 3,
                "the 3D body should occupy multiple calibrated Z planes");
        final Set<Integer> first = asSet(result.get(0).voxels());
        final Set<Integer> second = asSet(result.get(1).voxels());
        first.retainAll(second);
        assertTrue(first.isEmpty(), "touching candidates must not share voxels");
        final int expectedSeedVoxel = ((5 - settings.firstZ()) * height + 14) * width + 12;
        assertTrue(asSet(result.get(0).voxels()).contains(expectedSeedVoxel));
    }

    @Test
    void usesNuclearChannelOnlyAsAnOptionalBodyFeature() {
        final int width = 24, height = 20;
        final ImageStack stack = new ImageStack(width, height);
        final FloatProcessor marker = new FloatProcessor(width, height);
        final FloatProcessor nucleus = new FloatProcessor(width, height);
        addGaussian2d(marker, 12, 10, 100, 3, 3);
        addGaussian2d(nucleus, 12, 10, 150, 1, 1);
        stack.addSlice(marker); stack.addSlice(nucleus);
        final ImagePlus image = calibrated("two channels", stack, 2, 1, 1, 0.25, 0.25, 1.0);
        image.setDimensions(2, 1, 1);

        final CellsEngine.Candidate withNucleus = CellsEngine.seededBody(image,
                settings(1, 2, 1, 1, 1.0, 5.0), new CellsEngine.Mark(3, 12, 10, 1), () -> false);
        final CellsEngine.Candidate withoutNucleus = CellsEngine.seededBody(image,
                settings(1, 0, 1, 1, 1.0, 5.0), new CellsEngine.Mark(3, 12, 10, 1), () -> false);

        assertEquals(1.0, withNucleus.features()[11]);
        assertEquals(0.0, withoutNucleus.features()[11]);
        assertTrue(withNucleus.features()[9] > withoutNucleus.features()[9]);
    }

    @Test
    void fitUsesOnlyExplicitPositiveAndNegativeLabelsAndPersistsAsJson() throws Exception {
        final ArrayList<CellsEngine.TrainingExample> examples = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            examples.add(new CellsEngine.TrainingExample(cellFeatures(0.90 - i * 0.01, 0.08 + i * 0.01, 0.75), true));
            examples.add(new CellsEngine.TrainingExample(cellFeatures(0.12 + i * 0.01, 0.88 - i * 0.01, 0.32), false));
        }
        assertThrows(IllegalArgumentException.class,
                () -> CellsEngine.fit(examples.stream().filter(CellsEngine.TrainingExample::cellBody).toList()));

        final CellsEngine.Model model = CellsEngine.fit(examples);
        final CellsEngine.Candidate positive = candidate(50, cellFeatures(0.9, 0.1, 0.75));
        final CellsEngine.Candidate negative = candidate(51, cellFeatures(0.1, 0.9, 0.32));
        final CellsEngine.Candidate uncertain = candidate(52, cellFeatures(0.5, 0.5, 0.535));
        final CellsEngine.Candidate positivePrediction = CellsEngine.classify(positive, model);
        final CellsEngine.Candidate negativePrediction = CellsEngine.classify(negative, model);
        final CellsEngine.Candidate reviewPrediction = CellsEngine.classify(uncertain, model);

        assertEquals(CellsEngine.Status.COUNTED, positivePrediction.status());
        assertEquals(CellsEngine.Status.REJECTED, negativePrediction.status());
        assertEquals(CellsEngine.Status.REVIEW, reviewPrediction.status());
        assertTrue(positivePrediction.score() >= model.countThreshold());
        assertTrue(negativePrediction.score() <= model.rejectThreshold());
        assertNotEquals(CellsEngine.Status.COUNTED, positive.status(), "classification must not mutate the source candidate");
        final int[] copied = positive.voxels();
        copied[0] = 999;
        assertEquals(0, positive.voxels()[0], "candidate voxel arrays are defensive copies");

        final ObjectMapper mapper = new ObjectMapper();
        final String json = mapper.writeValueAsString(model);
        final CellsEngine.Model restored = mapper.readValue(json, CellsEngine.Model.class);
        assertEquals(model.featureNames(), restored.featureNames());
        assertArrayEquals(model.weights(), restored.weights(), 1e-12);
        assertEquals(model.intercept(), restored.intercept(), 1e-12);
        assertEquals(model.positiveExamples(), restored.positiveExamples());
        assertEquals(model.negativeExamples(), restored.negativeExamples());
        final CellsEngine.Candidate restoredCandidate = mapper.readValue(
                mapper.writeValueAsString(positivePrediction), CellsEngine.Candidate.class);
        assertEquals(positivePrediction.centreZ(), restoredCandidate.centreZ(), 1e-12);
        assertArrayEquals(positivePrediction.voxels(), restoredCandidate.voxels());
    }

    @Test
    void checksCancellationBeforeStartingAProposal() {
        final ImagePlus image = calibrated("cancel", new FloatProcessor(16, 16), 1, 1, 1, 0.5, 0.5, 1);
        assertThrows(CancellationException.class,
                () -> CellsEngine.propose(image, settings(1, 0, 1, 1, 1, 4), () -> true));
    }

    @Test
    void validatesAnisotropicPhysicalCalibrationForThreeDimensionalRuns() {
        final ImageStack stack = new ImageStack(8, 8);
        stack.addSlice(new FloatProcessor(8, 8));
        stack.addSlice(new FloatProcessor(8, 8));
        final ImagePlus image = new ImagePlus("uncalibrated Z", stack);
        final Calibration calibration = image.getCalibration();
        calibration.setUnit("micron");
        calibration.pixelWidth = 0.25;
        calibration.pixelHeight = 0.5;
        calibration.pixelDepth = 1.0;
        calibration.setZUnit("pixel");
        assertThrows(IllegalArgumentException.class,
                () -> CellsEngine.propose(image, settings(1, 0, 1, 2, 1, 4), () -> false));
    }

    private static CellsEngine.Candidate candidate(final int id, final double[] features) {
        return new CellsEngine.Candidate(id, 4.0, 5.0, 1, -1.0, CellsEngine.Status.UNMARKED,
                false, new int[]{0}, features);
    }

    private static double[] cellFeatures(final double compactness, final double elongation, final double fill) {
        final double[] values = new double[CellsEngine.featureNames().size()];
        values[0] = 2.0;
        values[1] = compactness;
        values[2] = elongation;
        values[3] = fill;
        values[4] = compactness;
        values[5] = 0.65;
        values[6] = 1.0;
        values[7] = 2.0;
        values[8] = 0.2;
        return values;
    }

    private static CellsEngine.Settings settings(final int marker, final int nuclear, final int firstZ,
            final int lastZ, final double minimum, final double maximum) {
        return new CellsEngine.Settings(marker, nuclear, firstZ, lastZ, 1, minimum, maximum);
    }

    private static ImagePlus calibrated(final String title, final FloatProcessor plane,
            final int channels, final int slices, final int frames,
            final double pixelWidth, final double pixelHeight, final double pixelDepth) {
        final ImagePlus image = new ImagePlus(title, plane);
        image.setDimensions(channels, slices, frames);
        setCalibration(image, pixelWidth, pixelHeight, pixelDepth);
        return image;
    }

    private static ImagePlus calibrated(final String title, final ImageStack stack,
            final int channels, final int slices, final int frames,
            final double pixelWidth, final double pixelHeight, final double pixelDepth) {
        final ImagePlus image = new ImagePlus(title, stack);
        image.setDimensions(channels, slices, frames);
        setCalibration(image, pixelWidth, pixelHeight, pixelDepth);
        return image;
    }

    private static void setCalibration(final ImagePlus image, final double pixelWidth,
            final double pixelHeight, final double pixelDepth) {
        final Calibration calibration = image.getCalibration();
        calibration.setUnit("micron");
        calibration.setXUnit("micron");
        calibration.setYUnit("micron");
        calibration.setZUnit("micron");
        calibration.pixelWidth = pixelWidth;
        calibration.pixelHeight = pixelHeight;
        calibration.pixelDepth = pixelDepth;
    }

    private static void addGaussian2d(final FloatProcessor plane, final int cx, final int cy,
            final double amplitude, final double sigmaX, final double sigmaY) {
        for (int y = 0; y < plane.getHeight(); y++) {
            for (int x = 0; x < plane.getWidth(); x++) {
                final double dx = (x - cx) / sigmaX;
                final double dy = (y - cy) / sigmaY;
                plane.setf(x, y, (float) (plane.getf(x, y) + amplitude * Math.exp(-0.5 * (dx * dx + dy * dy))));
            }
        }
    }

    private static void addGaussian3d(final FloatProcessor plane, final int cx, final int cy, final int z,
            final double amplitude, final double pixelWidth, final double pixelHeight,
            final double pixelDepth, final double sigmaMicrons) {
        for (int y = 0; y < plane.getHeight(); y++) {
            for (int x = 0; x < plane.getWidth(); x++) {
                final double dx = (x - cx) * pixelWidth / sigmaMicrons;
                final double dy = (y - cy) * pixelHeight / sigmaMicrons;
                final double dz = (z - 5) * pixelDepth / sigmaMicrons;
                final double value = amplitude * Math.exp(-0.5 * (dx * dx + dy * dy + dz * dz));
                plane.setf(x, y, (float) (plane.getf(x, y) + value));
            }
        }
    }

    private static int distinctZOffsets(final int[] voxels, final int planeSize) {
        final Set<Integer> z = new HashSet<>();
        for (final int voxel : voxels) z.add(voxel / planeSize);
        return z.size();
    }

    private static Set<Integer> asSet(final int[] values) {
        final Set<Integer> set = new HashSet<>();
        for (final int value : values) assertTrue(set.add(value), "each mask must contain unique voxel indices");
        return set;
    }
}
