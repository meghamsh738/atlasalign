package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import ij.ImageStack;
import ij.measure.Calibration;
import ij.process.ImageProcessor;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Read-only, local cell-body proposal and classification engine.
 *
 * <p>XY coordinates are zero-based pixel centres. Z and C settings are one-based. Candidate voxel
 * indices are flattened over the selected Z range, with Z offset by {@code settings.firstZ()}:
 * {@code ((zOffset * height + y) * width + x)}. Detection uses the marker channel only; the
 * optional nuclear channel contributes features, not seeds. A score of {@code -1} means that no
 * model has been applied. Model scores are uncalibrated logistic probabilities: at least 0.65 is
 * predicted {@link Status#COUNTED}, at most 0.35 is predicted {@link Status#REJECTED}, and the
 * interval between them is {@link Status#REVIEW}. Only explicitly supplied training examples are
 * used by {@link #fit(List)}.
 */
public final class CellsEngine {
    private static final int MODEL_SCHEMA_VERSION = 1;
    private static final int HISTOGRAM_BINS = 512;
    private static final int MAX_THRESHOLD_SAMPLES = 65_536;
    private static final int MAX_LOCAL_BACKGROUND_SAMPLES = 512;
    private static final int MAX_BOUNDING_VOXELS = 20_000_000;
    private static final int MAX_BODY_VOXELS = 2_000_000;
    private static final int LOGISTIC_ITERATIONS = 2_000;
    private static final double LOGISTIC_RATE = 0.18;
    private static final double LOGISTIC_L2 = 0.015;
    private static final double COUNT_THRESHOLD = 0.65;
    private static final double REJECT_THRESHOLD = 0.35;
    private static final List<String> FEATURE_NAMES = List.of(
            "log_physical_size", "compactness", "shape_elongation", "bounding_box_fill",
            "central_signal_fraction", "marker_mean_relative", "marker_peak_relative",
            "marker_signal_to_noise_log1p", "marker_cv", "nuclear_positive_fraction",
            "nuclear_contrast_log_ratio", "nuclear_present", "clipped", "is_3d");

    private CellsEngine() { }

    /** Channels and Z/frame values are one-based; a nuclear channel of zero means none. */
    public record Settings(int markerChannel, int nuclearChannel, int firstZ, int lastZ, int frame,
            double minDiameterMicrons, double maxDiameterMicrons) {
        public Settings {
            if (markerChannel < 1) throw new IllegalArgumentException("Marker channel must be one-based and at least 1");
            if (nuclearChannel < 0) throw new IllegalArgumentException("Nuclear channel is zero when absent");
            if (nuclearChannel > 0 && nuclearChannel == markerChannel) throw new IllegalArgumentException("Marker and nuclear channels must be different");
            if (firstZ < 1 || lastZ < firstZ) throw new IllegalArgumentException("Choose a valid one-based Z range");
            if (frame < 1) throw new IllegalArgumentException("Frame must be one-based and at least 1");
            if (!Double.isFinite(minDiameterMicrons) || !Double.isFinite(maxDiameterMicrons)
                    || minDiameterMicrons <= 0.0 || maxDiameterMicrons < minDiameterMicrons) {
                throw new IllegalArgumentException("Cell diameter bounds must be finite, positive, and ordered");
            }
        }
    }

    /** A user supplied centre. Coordinates use pixel-centre XY and absolute one-based Z. */
    public record Mark(int id, double x, double y, int z) {
        public Mark {
            if (id < 1) throw new IllegalArgumentException("Mark ID must be positive");
            if (!Double.isFinite(x) || !Double.isFinite(y)) throw new IllegalArgumentException("Mark coordinates must be finite");
            if (z < 1) throw new IllegalArgumentException("Mark Z must be one-based and at least 1");
        }
    }

    /** A manually labelled feature vector. False means explicitly rejected, not merely unmarked. */
    public record TrainingExample(double[] features, boolean cellBody) {
        public TrainingExample {
            features = checkedFeatures(features);
        }
        @Override public double[] features() { return features.clone(); }
        public static TrainingExample from(final Candidate candidate, final boolean cellBody) {
            return new TrainingExample(Objects.requireNonNull(candidate).features(), cellBody);
        }
    }

    public enum Status { UNMARKED, COUNTED, REVIEW, REJECTED }

    /** One proposed object. Arrays are copied on construction and access. */
    public record Candidate(int id, double x, double y, int z, double score, Status status,
            boolean clipped, int[] voxels, double[] features, double centreZ, boolean bodyNeedsReview) {
        public Candidate(int id, double x, double y, int z, double score, Status status,
                boolean clipped, int[] voxels, double[] features, double centreZ) {
            this(id, x, y, z, score, status, clipped, voxels, features, centreZ, false);
        }
        public Candidate(final int id, final double x, final double y, final int z, final double score,
                final Status status, final boolean clipped, final int[] voxels, final double[] features) {
            this(id, x, y, z, score, status, clipped, voxels, features, z);
        }
        public Candidate {
            if (id < 1 || !Double.isFinite(x) || !Double.isFinite(y) || z < 1
                    || !Double.isFinite(centreZ) || centreZ < 1.0) {
                throw new IllegalArgumentException("Candidate coordinates must be finite and one-based in Z");
            }
            if (!Double.isFinite(score) || (score != -1.0 && (score < 0.0 || score > 1.0))) {
                throw new IllegalArgumentException("Candidate score must be -1 (unscored) or a probability from 0 to 1");
            }
            status = Objects.requireNonNull(status, "status");
            voxels = Objects.requireNonNull(voxels, "voxels").clone();
            features = checkedFeatures(features);
            if (voxels.length == 0) throw new IllegalArgumentException("Candidate body mask must contain at least one voxel");
        }
        @Override public int[] voxels() { return voxels.clone(); }
        @Override public double[] features() { return features.clone(); }
    }

    /** Serializable local classifier. Probabilities are scores for review, not calibrated confidence. */
    public record Model(int schemaVersion, List<String> featureNames, double[] means, double[] scales,
            double[] weights, double intercept, int positiveExamples, int negativeExamples,
            double countThreshold, double rejectThreshold) implements Serializable {
        private static final long serialVersionUID = 1L;
        public Model {
            if (schemaVersion != MODEL_SCHEMA_VERSION) throw new IllegalArgumentException("Unsupported cell-model schema");
            featureNames = List.copyOf(Objects.requireNonNull(featureNames, "featureNames"));
            means = checkedModelVector(means, "means");
            scales = checkedModelVector(scales, "scales");
            weights = checkedModelVector(weights, "weights");
            if (featureNames.size() != FEATURE_NAMES.size() || means.length != FEATURE_NAMES.size()
                    || scales.length != FEATURE_NAMES.size() || weights.length != FEATURE_NAMES.size()
                    || !featureNames.equals(FEATURE_NAMES)) {
                throw new IllegalArgumentException("Cell-model feature schema does not match this engine");
            }
            if (Arrays.stream(scales).anyMatch(v -> v <= 0.0)) throw new IllegalArgumentException("Model feature scales must be positive");
            if (!Double.isFinite(intercept) || positiveExamples < 1 || negativeExamples < 1
                    || !Double.isFinite(countThreshold) || !Double.isFinite(rejectThreshold)
                    || rejectThreshold < 0 || countThreshold > 1 || rejectThreshold >= countThreshold) {
                throw new IllegalArgumentException("Invalid cell-model training or decision thresholds");
            }
        }
        @Override public double[] means() { return means.clone(); }
        @Override public double[] scales() { return scales.clone(); }
        @Override public double[] weights() { return weights.clone(); }
        public int featureCount() { return featureNames.size(); }
    }

    public static List<String> featureNames() { return FEATURE_NAMES; }

    /** Propose marker-bright local maxima and segment each into an individual 2D or 3D body. */
    public static List<Candidate> propose(final ImagePlus image, final Settings settings,
            final BooleanSupplier cancelled) {
        final Volume volume = new Volume(image, settings);
        checkCancelled(cancelled);
        final IntensitySummary summary = summarize(volume, cancelled);
        if (!(summary.maximum > summary.minimum)) return List.of();
        final double threshold = Math.max(summary.otsuThreshold, summary.mean + 0.5 * summary.standardDeviation);
        if (!(threshold < summary.maximum)) return List.of();

        final ArrayList<Peak> peaks = findPeaks(volume, threshold, summary.standardDeviation, cancelled);
        final ArrayList<Peak> separated = suppressNearby(peaks, settings.minDiameterMicrons() * 0.75, volume);
        separated.sort(Comparator.comparingInt(Peak::z).thenComparingInt(Peak::y).thenComparingInt(Peak::x));
        if (separated.isEmpty()) return List.of();
        final ArrayList<Mark> marks = new ArrayList<>(separated.size());
        for (int i = 0; i < separated.size(); i++) {
            final Peak p = separated.get(i);
            marks.add(new Mark(i + 1, p.x(), p.y(), p.z()));
        }
        return segmentMarks(volume, marks, cancelled);
    }

    /** Build one manually seeded body mask without changing the image or its display state. */
    public static Candidate seededBody(final ImagePlus image, final Settings settings, final Mark mark,
            final BooleanSupplier cancelled) {
        return seededBodies(image, settings, List.of(Objects.requireNonNull(mark)), cancelled).get(0);
    }

    /**
     * Segment all provided centres together. Seeds claim the nearest eligible soma voxels, so
     * touching cells receive disjoint masks. Input order and mark IDs are preserved.
     */
    public static List<Candidate> seededBodies(final ImagePlus image, final Settings settings,
            final List<Mark> marks, final BooleanSupplier cancelled) {
        final Volume volume = new Volume(image, settings);
        return segmentMarks(volume, Objects.requireNonNull(marks, "marks"), cancelled);
    }

    /** Fit a deterministic, class-balanced logistic model from explicitly labelled examples. */
    public static Model fit(final List<TrainingExample> examples) {
        Objects.requireNonNull(examples, "examples");
        if (examples.isEmpty()) throw new IllegalArgumentException("Mark at least one cell body and one rejected example to train a detector");
        int positiveCount = 0;
        int negativeCount = 0;
        final double[] means = new double[FEATURE_NAMES.size()];
        final double[] m2 = new double[FEATURE_NAMES.size()];
        final double[][] trainingFeatures = new double[examples.size()][FEATURE_NAMES.size()];
        final boolean[] labels = new boolean[examples.size()];
        int seen = 0;
        for (final TrainingExample example : examples) {
            final TrainingExample checked = Objects.requireNonNull(example, "example");
            final double[] values = checked.features();
            trainingFeatures[seen] = values;
            labels[seen] = checked.cellBody();
            if (labels[seen]) positiveCount++; else negativeCount++;
            seen++;
            for (int j = 0; j < values.length; j++) {
                final double delta = values[j] - means[j];
                means[j] += delta / seen;
                m2[j] += delta * (values[j] - means[j]);
            }
        }
        if (positiveCount == 0 || negativeCount == 0) {
            throw new IllegalArgumentException("Training needs explicitly accepted and explicitly rejected examples; unsure or unmarked candidates are excluded");
        }
        final double[] scales = new double[means.length];
        for (int j = 0; j < scales.length; j++) {
            scales[j] = seen > 1 ? Math.sqrt(m2[j] / (seen - 1)) : 1.0;
            if (!Double.isFinite(scales[j]) || scales[j] < 1e-9) scales[j] = 1.0;
        }

        final double[] weights = new double[means.length];
        double intercept = 0.0;
        for (int iteration = 0; iteration < LOGISTIC_ITERATIONS; iteration++) {
            final double[] gradient = new double[weights.length];
            double interceptGradient = 0.0;
            for (int row = 0; row < trainingFeatures.length; row++) {
                final double[] values = trainingFeatures[row];
                double linear = intercept;
                for (int j = 0; j < weights.length; j++) linear += weights[j] * clamp((values[j] - means[j]) / scales[j], -4, 4);
                final double label = labels[row] ? 1.0 : 0.0;
                final double classWeight = 0.5 / (labels[row] ? positiveCount : negativeCount);
                final double error = (sigmoid(linear) - label) * classWeight;
                interceptGradient += error;
                for (int j = 0; j < weights.length; j++) {
                    gradient[j] += error * clamp((values[j] - means[j]) / scales[j], -4, 4);
                }
            }
            intercept -= LOGISTIC_RATE * interceptGradient;
            for (int j = 0; j < weights.length; j++) {
                weights[j] -= LOGISTIC_RATE * (gradient[j] + LOGISTIC_L2 * weights[j]);
            }
        }
        return new Model(MODEL_SCHEMA_VERSION, FEATURE_NAMES, means, scales, weights, intercept,
                positiveCount, negativeCount, COUNT_THRESHOLD, REJECT_THRESHOLD);
    }

    /** Apply a fitted model and assign its predicted count/review/reject status. */
    public static Candidate classify(final Candidate candidate, final Model model) {
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(model, "model");
        if (model.featureCount() != candidate.features().length) throw new IllegalArgumentException("Candidate feature schema does not match this model");
        final double[] features = candidate.features();
        final double[] means = model.means();
        final double[] scales = model.scales();
        final double[] weights = model.weights();
        double linear = model.intercept();
        for (int i = 0; i < features.length; i++) linear += weights[i] * clamp((features[i] - means[i]) / scales[i], -4, 4);
        final double probability = sigmoid(linear);
        final Status status = probability >= model.countThreshold() ? Status.COUNTED
                : probability <= model.rejectThreshold() ? Status.REJECTED : Status.REVIEW;
        return new Candidate(candidate.id(), candidate.x(), candidate.y(), candidate.z(), probability,
                status, candidate.clipped(), candidate.voxels(), features, candidate.centreZ(), candidate.bodyNeedsReview());
    }

    public static List<Candidate> classify(final List<Candidate> candidates, final Model model) {
        Objects.requireNonNull(candidates, "candidates");
        return candidates.stream().map(candidate -> classify(candidate, model)).toList();
    }

    private static List<Candidate> segmentMarks(final Volume volume, final List<Mark> inputMarks,
            final BooleanSupplier cancelled) {
        final ArrayList<Mark> marks = new ArrayList<>(inputMarks.size());
        final Map<Integer, Boolean> seenIds = new HashMap<>();
        final Map<Long, Boolean> seenCenters = new HashMap<>();
        for (final Mark mark : inputMarks) {
            final Mark checked = Objects.requireNonNull(mark, "mark");
            volume.checkMark(checked);
            if (seenIds.put(checked.id(), Boolean.TRUE) != null) throw new IllegalArgumentException("Mark IDs must be unique within one segmentation call");
            final int x = (int) Math.round(checked.x());
            final int y = (int) Math.round(checked.y());
            final long centerKey = ((long) checked.z() * volume.height + y) * volume.width + x;
            if (seenCenters.put(centerKey, Boolean.TRUE) != null) throw new IllegalArgumentException("Two marks cannot seed the same source voxel");
            marks.add(checked);
        }
        if (marks.isEmpty()) return List.of();
        final double bucketSize = Math.max(volume.maximumRadiusMicrons * 2.0,
                2.0 * Math.max(volume.pixelWidthMicrons,
                        Math.max(volume.pixelHeightMicrons, volume.pixelDepthMicrons)));
        final SeedGrid seedGrid = new SeedGrid(marks, volume, bucketSize);
        final ArrayList<Candidate> result = new ArrayList<>(marks.size());
        for (int i = 0; i < marks.size(); i++) {
            checkCancelled(cancelled);
            final Mark mark = marks.get(i);
            final Region region = segmentOne(volume, mark, i, seedGrid, cancelled);
            final FeatureResult extracted = extractFeatures(volume, mark, region, cancelled);
            result.add(new Candidate(mark.id(), mark.x(), mark.y(), mark.z(), -1.0, Status.UNMARKED,
                    region.clipped, region.voxels, extracted.features(), extracted.centreZ(), region.bodyNeedsReview));
        }
        return List.copyOf(result);
    }

    private static Region segmentOne(final Volume volume, final Mark mark, final int markOrder,
            final SeedGrid seeds, final BooleanSupplier cancelled) {
        final int cx = (int) Math.round(mark.x());
        final int cy = (int) Math.round(mark.y());
        final int cz = mark.z();
        final int radiusX = (int) Math.ceil(volume.maximumRadiusMicrons / volume.pixelWidthMicrons);
        final int radiusY = (int) Math.ceil(volume.maximumRadiusMicrons / volume.pixelHeightMicrons);
        final int radiusZ = volume.is3d ? (int) Math.ceil(volume.maximumRadiusMicrons / volume.pixelDepthMicrons) : 0;
        final Bounds bounds = new Bounds(Math.max(0, cx - radiusX), Math.min(volume.width - 1, cx + radiusX),
                Math.max(0, cy - radiusY), Math.min(volume.height - 1, cy + radiusY),
                Math.max(volume.settings.firstZ(), cz - radiusZ), Math.min(volume.settings.lastZ(), cz + radiusZ));
        final long boxCount = bounds.voxelCount();
        if (boxCount <= 0 || boxCount > MAX_BOUNDING_VOXELS) {
            throw new IllegalArgumentException("Maximum cell diameter creates an impractically large per-cell search region; reduce the upper size bound");
        }
        final int startX = Math.max(bounds.minX, Math.min(bounds.maxX, cx));
        final int startY = Math.max(bounds.minY, Math.min(bounds.maxY, cy));
        final int startZ = Math.max(bounds.minZ, Math.min(bounds.maxZ, cz));
        // Smooth a private native-resolution patch at a fraction of the minimum soma diameter.
        // Fine processes and shot noise then have less influence on the connected body.
        final float[][] bodySignal = bodySignal(volume, bounds, cancelled);
        final double seedValue = bodySignal[startZ - bounds.minZ][(startY - bounds.minY) * bounds.width + startX - bounds.minX];
        if (!Double.isFinite(seedValue)) throw new IllegalArgumentException("A mark must land on a finite marker-channel pixel");
        final LocalBackground background = sampleBackground(volume, mark, markOrder, seeds, bounds, cancelled);
        final double contrast = Math.max(0.0, seedValue - background.median);
        final double thresholdValue = contrast <= Math.max(1e-9, 1.5 * background.noise)
                ? seedValue + Math.max(1e-9, Math.abs(seedValue) * 1e-12)
                : Math.min(seedValue, background.median + Math.max(contrast * 0.32, 2.5 * background.noise));
        final int startLocal = bounds.toLocalIndex(startX, startY, startZ);
        final int boxSize = (int) boxCount;
        final java.util.BitSet visited = new java.util.BitSet(boxSize);
        int[] queue = new int[Math.min(1024, boxSize)];
        int head = 0;
        int tail = 1;
        queue[0] = startLocal;
        visited.set(startLocal);
        boolean clipped = false;
        while (head < tail) {
            if ((head & 0x0fff) == 0) checkCancelled(cancelled);
            final int local = queue[head++];
            final int x = bounds.xOf(local);
            final int y = bounds.yOf(local);
            final int z = bounds.zOf(local);
            if (x == 0 || x == volume.width - 1 || y == 0 || y == volume.height - 1
                    || (volume.is3d && (z == volume.settings.firstZ() || z == volume.settings.lastZ()))) clipped = true;
            for (int dz = volume.is3d ? -1 : 0; dz <= (volume.is3d ? 1 : 0); dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        final int nx = x + dx;
                        final int ny = y + dy;
                        final int nz = z + dz;
                        if (!volume.contains(nx, ny, nz)) continue;
                        final double distanceSquared = volume.distanceSquared(nx, ny, nz, cx, cy, cz);
                        if (distanceSquared > volume.radiusSquared) continue;
                        final int nextLocal = bounds.toLocalIndex(nx, ny, nz);
                        if (visited.get(nextLocal) || seeds.owner(nx, ny, nz) != markOrder) continue;
                        final double value = bodySignal[nz - bounds.minZ][(ny - bounds.minY) * bounds.width + nx - bounds.minX];
                        if (!Double.isFinite(value) || value < thresholdValue) continue;
                        if (tail >= MAX_BODY_VOXELS) throw new IllegalArgumentException("A seeded object exceeds the 2,000,000 voxel safety limit; narrow the size bounds");
                        if (tail == queue.length) queue = Arrays.copyOf(queue, Math.min(MAX_BODY_VOXELS, Math.max(queue.length + 1, queue.length * 2)));
                        queue[tail++] = nextLocal;
                        visited.set(nextLocal);
                    }
                }
            }
        }
        final int[] fullIndices = new int[tail];
        for (int i = 0; i < tail; i++) {
            final int local = queue[i];
            fullIndices[i] = volume.fullIndex(bounds.xOf(local), bounds.yOf(local), bounds.zOf(local));
        }
        Arrays.sort(fullIndices);
        Region region = new Region(bounds, visited, fullIndices, clipped, thresholdValue, background, cx, cy, cz);
        region.bodyNeedsReview = tail <= 1 || broadContactWithSearchLimit(volume, bounds, visited, cx, cy, cz);
        return region;
    }

    private static float[][] bodySignal(Volume volume, Bounds bounds, BooleanSupplier cancelled) {
        float[][] planes = new float[bounds.maxZ - bounds.minZ + 1][];
        double sigma = volume.settings.minDiameterMicrons() * 0.15;
        for (int z = bounds.minZ; z <= bounds.maxZ; z++) {
            checkCancelled(cancelled);
            float[] values = new float[bounds.width * bounds.height];
            for (int y = bounds.minY; y <= bounds.maxY; y++) {
                for (int x = bounds.minX; x <= bounds.maxX; x++) {
                    values[(y - bounds.minY) * bounds.width + x - bounds.minX] = (float) volume.marker.value(x, y, z);
                }
            }
            if (sigma >= 0.5 * Math.min(volume.pixelWidthMicrons, volume.pixelHeightMicrons)) {
                var plane = new ij.process.FloatProcessor(bounds.width, bounds.height, values);
                new ij.plugin.filter.GaussianBlur().blurFloat(plane, sigma / volume.pixelWidthMicrons, sigma / volume.pixelHeightMicrons, 0.01);
            }
            planes[z - bounds.minZ] = values;
        }
        return planes;
    }

    /** A thin process reaching the search radius does not by itself truncate the soma. */
    private static boolean broadContactWithSearchLimit(Volume volume, Bounds bounds, java.util.BitSet body,
            int x, int y, int z) {
        int tested = 0, occupied = 0;
        for (double elevation : volume.is3d ? new double[]{-0.7, 0, 0.7} : new double[]{0}) {
            double horizontal = Math.sqrt(1 - elevation * elevation);
            for (int direction = 0; direction < 24; direction++) {
                double angle = 2 * Math.PI * direction / 24;
                double radius = volume.maximumRadiusMicrons * 0.92;
                int sx = x + (int)Math.round(radius * horizontal * Math.cos(angle) / volume.pixelWidthMicrons);
                int sy = y + (int)Math.round(radius * horizontal * Math.sin(angle) / volume.pixelHeightMicrons);
                int sz = z + (int)Math.round(radius * elevation / volume.pixelDepthMicrons);
                if (!volume.contains(sx, sy, sz)) continue;
                tested++;
                if (body.get(bounds.toLocalIndex(sx, sy, sz))) occupied++;
            }
        }
        return tested > 0 && 4 * occupied >= tested;
    }

    private static LocalBackground sampleBackground(final Volume volume, final Mark mark, final int markOrder,
            final SeedGrid seeds, final Bounds bounds, final BooleanSupplier cancelled) {
        final double[] values = new double[MAX_LOCAL_BACKGROUND_SAMPLES];
        int count = 0;
        final int sampleCount = volume.is3d ? 256 : 160;
        final double radius = volume.maximumRadiusMicrons * 0.84;
        if (volume.is3d) {
            final double golden = Math.PI * (3.0 - Math.sqrt(5.0));
            for (int i = 0; i < sampleCount; i++) {
                final double nz = 1.0 - 2.0 * (i + 0.5) / sampleCount;
                final double radial = Math.sqrt(Math.max(0.0, 1.0 - nz * nz));
                final double angle = golden * i;
                final int x = (int) Math.round(mark.x() + radius * radial * Math.cos(angle) / volume.pixelWidthMicrons);
                final int y = (int) Math.round(mark.y() + radius * radial * Math.sin(angle) / volume.pixelHeightMicrons);
                final int z = mark.z() + (int) Math.round(radius * nz / volume.pixelDepthMicrons);
                if (!volume.contains(x, y, z) || seeds.owner(x, y, z) != markOrder) continue;
                final double value = volume.marker.value(x, y, z);
                if (Double.isFinite(value)) values[count++ % values.length] = value;
            }
        } else {
            for (int i = 0; i < sampleCount; i++) {
                final double angle = 2.0 * Math.PI * i / sampleCount;
                final int x = (int) Math.round(mark.x() + radius * Math.cos(angle) / volume.pixelWidthMicrons);
                final int y = (int) Math.round(mark.y() + radius * Math.sin(angle) / volume.pixelHeightMicrons);
                if (!volume.contains(x, y, mark.z()) || seeds.owner(x, y, mark.z()) != markOrder) continue;
                final double value = volume.marker.value(x, y, mark.z());
                if (Double.isFinite(value)) values[count++ % values.length] = value;
            }
        }
        if (count == 0) return new LocalBackground(0.0, 0.0);
        count = Math.min(count, values.length);
        Arrays.sort(values, 0, count);
        final double median = median(values, count);
        final double[] deviations = new double[count];
        for (int i = 0; i < count; i++) deviations[i] = Math.abs(values[i] - median);
        Arrays.sort(deviations);
        final double noise = 1.4826 * median(deviations, deviations.length);
        checkCancelled(cancelled);
        return new LocalBackground(median, noise);
    }

    private static FeatureResult extractFeatures(final Volume volume, final Mark mark, final Region region,
            final BooleanSupplier cancelled) {
        final int[] voxels = region.voxels;
        double markerMean = 0.0;
        double markerM2 = 0.0;
        double markerMaximum = Double.NEGATIVE_INFINITY;
        double nuclearMean = 0.0;
        double markerSignalTotal = 0.0;
        double maxRadiusSquared = 0.0;
        int minX = volume.width - 1, maxX = 0, minY = volume.height - 1, maxY = 0;
        int minZ = volume.settings.lastZ(), maxZ = volume.settings.firstZ();
        double meanX = 0.0, meanY = 0.0, meanZ = 0.0;
        double weightedZ = 0.0;
        for (int i = 0; i < voxels.length; i++) {
            if ((i & 0x3fff) == 0) checkCancelled(cancelled);
            final int flat = voxels[i];
            final int z = volume.zFromFullIndex(flat);
            final int withinPlane = volume.withinPlaneFromFullIndex(flat);
            final int y = withinPlane / volume.width;
            final int x = withinPlane - y * volume.width;
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
            final double dx = (x - region.centerX) * volume.pixelWidthMicrons;
            final double dy = (y - region.centerY) * volume.pixelHeightMicrons;
            final double dz = volume.is3d ? (z - region.centerZ) * volume.pixelDepthMicrons : 0.0;
            final double radiusSquared = dx * dx + dy * dy + dz * dz;
            maxRadiusSquared = Math.max(maxRadiusSquared, radiusSquared);
            meanX += dx; meanY += dy; meanZ += dz;
            final double markerValue = volume.marker.value(x, y, z);
            markerMaximum = Math.max(markerMaximum, markerValue);
            final double delta = markerValue - markerMean;
            markerMean += delta / (i + 1.0);
            markerM2 += delta * (markerValue - markerMean);
            final double signal = Math.max(0.0, markerValue - region.background.median);
            markerSignalTotal += signal;
            weightedZ += z * signal;
            if (volume.nuclear != null) {
                final double nuclearValue = volume.nuclear.value(x, y, z);
                nuclearMean += (nuclearValue - nuclearMean) / (i + 1.0);
            }
        }
        meanX /= voxels.length; meanY /= voxels.length; meanZ /= voxels.length;
        double cxx = 0.0, cyy = 0.0, czz = 0.0, cxy = 0.0, cxz = 0.0, cyz = 0.0;
        double xFaceArea = 0.0, yFaceArea = 0.0, zFaceArea = 0.0;
        for (final int flat : voxels) {
            final int z = volume.zFromFullIndex(flat);
            final int withinPlane = volume.withinPlaneFromFullIndex(flat);
            final int y = withinPlane / volume.width;
            final int x = withinPlane - y * volume.width;
            final double dx = (x - region.centerX) * volume.pixelWidthMicrons - meanX;
            final double dy = (y - region.centerY) * volume.pixelHeightMicrons - meanY;
            final double dz = volume.is3d ? (z - region.centerZ) * volume.pixelDepthMicrons - meanZ : 0.0;
            cxx += dx * dx; cyy += dy * dy; czz += dz * dz;
            cxy += dx * dy; cxz += dx * dz; cyz += dy * dz;
            final int local = region.bounds.toLocalIndex(x, y, z);
            if (!region.hasNeighbor(local, -1, 0, 0)) xFaceArea += volume.pixelHeightMicrons * (volume.is3d ? volume.pixelDepthMicrons : 1.0);
            if (!region.hasNeighbor(local, 1, 0, 0)) xFaceArea += volume.pixelHeightMicrons * (volume.is3d ? volume.pixelDepthMicrons : 1.0);
            if (!region.hasNeighbor(local, 0, -1, 0)) yFaceArea += volume.pixelWidthMicrons * (volume.is3d ? volume.pixelDepthMicrons : 1.0);
            if (!region.hasNeighbor(local, 0, 1, 0)) yFaceArea += volume.pixelWidthMicrons * (volume.is3d ? volume.pixelDepthMicrons : 1.0);
            if (volume.is3d) {
                if (!region.hasNeighbor(local, 0, 0, -1)) zFaceArea += volume.pixelWidthMicrons * volume.pixelHeightMicrons;
                if (!region.hasNeighbor(local, 0, 0, 1)) zFaceArea += volume.pixelWidthMicrons * volume.pixelHeightMicrons;
            }
        }
        final double physicalSize = voxels.length * volume.pixelWidthMicrons * volume.pixelHeightMicrons
                * (volume.is3d ? volume.pixelDepthMicrons : 1.0);
        final double boxSize = (double) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        final double compactness = volume.is3d
                ? (zFaceArea + xFaceArea + yFaceArea) == 0.0 ? 0.0
                    : Math.min(1.0, Math.cbrt(Math.PI) * Math.pow(6.0 * physicalSize, 2.0 / 3.0)
                            / (zFaceArea + xFaceArea + yFaceArea))
                : (xFaceArea + yFaceArea) == 0.0 ? 0.0
                    : Math.min(1.0, 4.0 * Math.PI * physicalSize / Math.pow(xFaceArea + yFaceArea, 2.0));
        final double[] eigenvalues = covarianceEigenvalues(cxx / voxels.length, cyy / voxels.length,
                czz / voxels.length, cxy / voxels.length, cxz / voxels.length, cyz / voxels.length, volume.is3d);
        final double maximumEigenvalue = Math.max(1e-12, eigenvalues[eigenvalues.length - 1]);
        final double minimumEigenvalue = Math.max(0.0, eigenvalues[0]);
        final double elongation = Math.max(0.0, Math.min(1.0, 1.0 - Math.sqrt(minimumEigenvalue / maximumEigenvalue)));
        final double seedValue = volume.marker.value(region.centerX, region.centerY, region.centerZ);
        final double contrast = Math.max(1e-9, seedValue - region.background.median);
        final double markerVariance = voxels.length > 1 ? markerM2 / (voxels.length - 1.0) : 0.0;
        final double markerStd = Math.sqrt(Math.max(0.0, markerVariance));
        final double markerMeanSignal = Math.max(1e-9, markerMean - region.background.median);
        final double markerSnr = contrast / Math.max(1e-9, region.background.noise);
        double markerCoreSignal = 0.0;
        for (final int flat : voxels) {
            final int z = volume.zFromFullIndex(flat);
            final int withinPlane = volume.withinPlaneFromFullIndex(flat);
            final int y = withinPlane / volume.width;
            final int x = withinPlane - y * volume.width;
            final double dx = (x - region.centerX) * volume.pixelWidthMicrons;
            final double dy = (y - region.centerY) * volume.pixelHeightMicrons;
            final double dz = volume.is3d ? (z - region.centerZ) * volume.pixelDepthMicrons : 0.0;
            if (dx * dx + dy * dy + dz * dz <= maxRadiusSquared * 0.25) {
                markerCoreSignal += Math.max(0.0, volume.marker.value(x, y, z) - region.background.median);
            }
        }
        final double[] features = new double[FEATURE_NAMES.size()];
        features[0] = Math.log1p(Math.max(0.0, physicalSize));
        features[1] = compactness;
        features[2] = elongation;
        features[3] = voxels.length / Math.max(1.0, boxSize);
        features[4] = markerSignalTotal <= 0 ? 0.0 : markerCoreSignal / markerSignalTotal;
        features[5] = clamp((markerMean - region.background.median) / contrast, 0.0, 2.0);
        features[6] = clamp((markerMaximum - region.background.median) / contrast, 0.0, 2.0);
        features[7] = Math.log1p(Math.min(1e9, markerSnr));
        features[8] = markerStd / markerMeanSignal;
        if (volume.nuclear == null) {
            features[9] = 0.0; features[10] = 0.0; features[11] = 0.0;
        } else {
            final LocalBackground nuclearBackground = sampleChannelBackground(volume.nuclear, volume, mark, region, cancelled);
            final double nuclearContrast = Math.max(0.0, nuclearMean - nuclearBackground.median);
            final double nuclearNoiseThreshold = nuclearBackground.median + Math.max(1.5 * nuclearBackground.noise, 0.25 * nuclearContrast);
            int positive = 0;
            for (final int flat : voxels) {
                final int z = volume.zFromFullIndex(flat);
                final int withinPlane = volume.withinPlaneFromFullIndex(flat);
                final int y = withinPlane / volume.width;
                final int x = withinPlane - y * volume.width;
                if (volume.nuclear.value(x, y, z) > nuclearNoiseThreshold) positive++;
            }
            features[9] = positive / (double) voxels.length;
            features[10] = Math.log1p(nuclearContrast / markerMeanSignal);
            features[11] = 1.0;
        }
        features[12] = region.clipped ? 1.0 : 0.0;
        features[13] = volume.is3d ? 1.0 : 0.0;
        for (int i = 0; i < features.length; i++) if (!Double.isFinite(features[i])) features[i] = 0.0;
        final double centreZ = markerSignalTotal > 1e-9 ? weightedZ / markerSignalTotal
                : Arrays.stream(voxels).mapToDouble(volume::zFromFullIndex).average().orElse(mark.z());
        return new FeatureResult(features, centreZ);
    }

    private static LocalBackground sampleChannelBackground(final PlaneReader channel, final Volume volume,
            final Mark mark, final Region region, final BooleanSupplier cancelled) {
        final double[] values = new double[MAX_LOCAL_BACKGROUND_SAMPLES];
        int count = 0;
        final double radius = volume.maximumRadiusMicrons * 0.84;
        final int samples = volume.is3d ? 256 : 160;
        if (volume.is3d) {
            final double golden = Math.PI * (3.0 - Math.sqrt(5.0));
            for (int i = 0; i < samples; i++) {
                final double nz = 1.0 - 2.0 * (i + 0.5) / samples;
                final double radial = Math.sqrt(Math.max(0.0, 1.0 - nz * nz));
                final double angle = golden * i;
                final int x = (int) Math.round(mark.x() + radius * radial * Math.cos(angle) / volume.pixelWidthMicrons);
                final int y = (int) Math.round(mark.y() + radius * radial * Math.sin(angle) / volume.pixelHeightMicrons);
                final int z = mark.z() + (int) Math.round(radius * nz / volume.pixelDepthMicrons);
                if (volume.contains(x, y, z) && !region.bodyContains(x, y, z)) {
                    final double value = channel.value(x, y, z);
                    if (Double.isFinite(value)) values[count++ % values.length] = value;
                }
            }
        } else {
            for (int i = 0; i < samples; i++) {
                final double angle = 2.0 * Math.PI * i / samples;
                final int x = (int) Math.round(mark.x() + radius * Math.cos(angle) / volume.pixelWidthMicrons);
                final int y = (int) Math.round(mark.y() + radius * Math.sin(angle) / volume.pixelHeightMicrons);
                if (volume.contains(x, y, mark.z()) && !region.bodyContains(x, y, mark.z())) {
                    final double value = channel.value(x, y, mark.z());
                    if (Double.isFinite(value)) values[count++ % values.length] = value;
                }
            }
        }
        if (count == 0) return new LocalBackground(0.0, 0.0);
        count = Math.min(count, values.length);
        Arrays.sort(values, 0, count);
        final double median = median(values, count);
        final double[] deviations = new double[count];
        for (int i = 0; i < count; i++) deviations[i] = Math.abs(values[i] - median);
        Arrays.sort(deviations);
        checkCancelled(cancelled);
        return new LocalBackground(median, 1.4826 * median(deviations, deviations.length));
    }

    private static ArrayList<Peak> findPeaks(final Volume volume, final double threshold, final double globalNoise,
            final BooleanSupplier cancelled) {
        final ArrayList<Peak> peaks = new ArrayList<>();
        final int width = volume.width;
        final int height = volume.height;
        final int zCount = volume.settings.lastZ() - volume.settings.firstZ() + 1;
        final int maxZ = volume.settings.lastZ();
        float[] previous = null;
        float[] current = blurredPlane(volume, volume.settings.firstZ(), cancelled);
        float[] next = zCount > 1 ? blurredPlane(volume, volume.settings.firstZ() + 1, cancelled) : null;
        for (int zi = 0; zi < zCount; zi++) {
            checkCancelled(cancelled);
            final int z = volume.settings.firstZ() + zi;
            final float[] plane = current;
            for (int y = 0; y < height; y++) {
                if ((y & 0x3f) == 0) checkCancelled(cancelled);
                for (int x = 0; x < width; x++) {
                    final int p = y * width + x;
                    final double value = plane[p];
                    if (!Double.isFinite(value) || value < threshold) continue;
                    boolean maximum = true;
                    for (int dz = volume.is3d ? -1 : 0; dz <= (volume.is3d ? 1 : 0) && maximum; dz++) {
                        final int otherZ = z + dz;
                        if (otherZ < volume.settings.firstZ() || otherZ > maxZ) continue;
                        final float[] other = dz < 0 ? previous : dz > 0 ? next : current;
                        if (other == null) continue;
                        for (int dy = -1; dy <= 1 && maximum; dy++) {
                            final int yy = y + dy;
                            if (yy < 0 || yy >= height) continue;
                            for (int dx = -1; dx <= 1; dx++) {
                                if (dx == 0 && dy == 0 && dz == 0) continue;
                                final int xx = x + dx;
                                if (xx < 0 || xx >= width) continue;
                                final double neighbor = other[yy * width + xx];
                                if (neighbor > value || (neighbor == value && earlier(xx, yy, otherZ, x, y, z, volume))) {
                                    maximum = false;
                                    break;
                                }
                            }
                        }
                    }
                    if (maximum && prominentPeak(volume, plane, x, y, value, globalNoise)) peaks.add(new Peak(x, y, z, value));
                }
            }
            previous = current;
            current = next;
            final int followingZ = z + 2;
            next = followingZ <= maxZ ? blurredPlane(volume, followingZ, cancelled) : null;
        }
        return peaks;
    }

    /** Compare a soma-scale peak with its surrounding tissue on the same native plane. */
    private static boolean prominentPeak(Volume volume, float[] plane, int x, int y, double peak, double globalNoise) {
        double[] surround = new double[32];
        int n = 0;
        double radius = Math.max(volume.settings.minDiameterMicrons(), volume.maximumRadiusMicrons);
        for (int i = 0; i < surround.length; i++) {
            double theta = 2 * Math.PI * i / surround.length;
            int sx = x + (int)Math.round(radius * Math.cos(theta) / volume.pixelWidthMicrons);
            int sy = y + (int)Math.round(radius * Math.sin(theta) / volume.pixelHeightMicrons);
            if (sx < 0 || sx >= volume.width || sy < 0 || sy >= volume.height) continue;
            float sample = plane[sy * volume.width + sx];
            if (Float.isFinite(sample)) surround[n++] = sample;
        }
        if (n < 4) return true;
        Arrays.sort(surround, 0, n);
        double background = median(surround, n);
        for (int i = 0; i < n; i++) surround[i] = Math.abs(surround[i] - background);
        Arrays.sort(surround, 0, n);
        double localNoise = 1.4826 * median(surround, n);
        return peak - background >= Math.max(3 * localNoise, globalNoise);
    }

    private static float[] blurredPlane(final Volume volume, final int z, final BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        final ImageProcessor source = volume.marker.processor(z);
        final float[] plane = new float[Math.multiplyExact(volume.width, volume.height)];
        for (int y = 0; y < volume.height; y++) {
            if ((y & 0x3f) == 0) checkCancelled(cancelled);
            for (int x = 0; x < volume.width; x++) plane[y * volume.width + x] = source.getf(x, y);
        }
        // A small XY blur on a detached buffer damps isolated pixel noise. The source processor is never modified.
        final ij.process.FloatProcessor scratch = new ij.process.FloatProcessor(volume.width, volume.height, plane);
        new ij.plugin.filter.GaussianBlur().blurFloat(scratch,
                volume.settings.minDiameterMicrons() * 0.28 / volume.pixelWidthMicrons,
                volume.settings.minDiameterMicrons() * 0.28 / volume.pixelHeightMicrons, 0.01);
        return (float[]) scratch.getPixels();
    }

    private static ArrayList<Peak> suppressNearby(final List<Peak> peaks, final double separationMicrons,
            final Volume volume) {
        final ArrayList<Peak> intensityOrder = new ArrayList<>(peaks);
        intensityOrder.sort(Comparator.comparingDouble(Peak::intensity).reversed()
                .thenComparingInt(Peak::z).thenComparingInt(Peak::y).thenComparingInt(Peak::x));
        final ArrayList<Peak> accepted = new ArrayList<>();
        final double bucketSize = Math.max(1e-9, separationMicrons * 2.0);
        final Map<GridKey, ArrayList<Peak>> grid = new HashMap<>();
        for (final Peak peak : intensityOrder) {
            final GridKey key = GridKey.of(peak.x(), peak.y(), peak.z(), volume.pixelWidthMicrons,
                    volume.pixelHeightMicrons, volume.pixelDepthMicrons, bucketSize);
            boolean tooClose = false;
            for (int dz = volume.is3d ? -1 : 0; dz <= (volume.is3d ? 1 : 0) && !tooClose; dz++) {
                for (int dy = -1; dy <= 1 && !tooClose; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        final List<Peak> nearby = grid.get(new GridKey(key.x() + dx, key.y() + dy, key.z() + dz));
                        if (nearby == null) continue;
                        for (final Peak other : nearby) {
                            final double x = (peak.x() - other.x()) * volume.pixelWidthMicrons;
                            final double y = (peak.y() - other.y()) * volume.pixelHeightMicrons;
                            final double z = volume.is3d ? (peak.z() - other.z()) * volume.pixelDepthMicrons : 0.0;
                            if (x * x + y * y + z * z < separationMicrons * separationMicrons) {
                                tooClose = true;
                                break;
                            }
                        }
                    }
                }
            }
            if (!tooClose) {
                accepted.add(peak);
                grid.computeIfAbsent(key, ignored -> new ArrayList<>()).add(peak);
            }
        }
        return accepted;
    }

    private static IntensitySummary summarize(final Volume volume, final BooleanSupplier cancelled) {
        final long total = (long) volume.width * volume.height * (volume.settings.lastZ() - volume.settings.firstZ() + 1);
        final long stride = Math.max(1L, (total + MAX_THRESHOLD_SAMPLES - 1) / MAX_THRESHOLD_SAMPLES);
        final double[] sample = new double[(int) Math.min(MAX_THRESHOLD_SAMPLES, total)];
        int count = 0;
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        double mean = 0.0;
        double m2 = 0.0;
        long ordinal = 0;
        for (int z = volume.settings.firstZ(); z <= volume.settings.lastZ(); z++) {
            checkCancelled(cancelled);
            final ImageProcessor processor = volume.marker.processor(z);
            for (int y = 0; y < volume.height; y++) {
                if ((y & 0x7f) == 0) checkCancelled(cancelled);
                for (int x = 0; x < volume.width; x++, ordinal++) {
                    if (ordinal % stride != 0) continue;
                    final double value = processor.getf(x, y);
                    if (!Double.isFinite(value)) continue;
                    sample[count++] = value;
                    min = Math.min(min, value); max = Math.max(max, value);
                    final double delta = value - mean;
                    mean += delta / count;
                    m2 += delta * (value - mean);
                }
            }
        }
        if (count == 0) return new IntensitySummary(0, 0, 0, 0, 0);
        final int[] histogram = new int[HISTOGRAM_BINS];
        if (max > min) {
            final double range = max - min;
            for (int i = 0; i < count; i++) {
                final int bin = Math.min(HISTOGRAM_BINS - 1, (int) ((sample[i] - min) / range * (HISTOGRAM_BINS - 1)));
                histogram[bin]++;
            }
        }
        final double otsu = max > min ? min + otsuBin(histogram, count) * (max - min) / (HISTOGRAM_BINS - 1.0) : max;
        return new IntensitySummary(min, max, mean, Math.sqrt(Math.max(0, m2 / Math.max(1, count - 1))), otsu);
    }

    private static int otsuBin(final int[] histogram, final int total) {
        double sum = 0.0;
        for (int i = 0; i < histogram.length; i++) sum += i * (double) histogram[i];
        double backgroundSum = 0.0;
        int backgroundCount = 0;
        double bestVariance = -1.0;
        int best = 0;
        for (int i = 0; i < histogram.length; i++) {
            backgroundCount += histogram[i];
            if (backgroundCount == 0) continue;
            final int foregroundCount = total - backgroundCount;
            if (foregroundCount == 0) break;
            backgroundSum += i * (double) histogram[i];
            final double meanBackground = backgroundSum / backgroundCount;
            final double meanForeground = (sum - backgroundSum) / foregroundCount;
            final double variance = (double) backgroundCount * foregroundCount
                    * (meanBackground - meanForeground) * (meanBackground - meanForeground);
            if (variance > bestVariance) { bestVariance = variance; best = i; }
        }
        return best;
    }

    private static boolean earlier(final int x1, final int y1, final int z1,
            final int x2, final int y2, final int z2, final Volume volume) {
        final long a = ((long) z1 * volume.height + y1) * volume.width + x1;
        final long b = ((long) z2 * volume.height + y2) * volume.width + x2;
        return a < b;
    }

    private static double[] covarianceEigenvalues(final double xx, final double yy, final double zz,
            final double xy, final double xz, final double yz, final boolean is3d) {
        if (!is3d) {
            final double trace = xx + yy;
            final double root = Math.sqrt(Math.max(0.0, (xx - yy) * (xx - yy) + 4.0 * xy * xy));
            return new double[]{Math.max(0.0, (trace - root) / 2.0), Math.max(0.0, (trace + root) / 2.0)};
        }
        final double[][] a = {{xx, xy, xz}, {xy, yy, yz}, {xz, yz, zz}};
        for (int iteration = 0; iteration < 16; iteration++) {
            int p = 0, q = 1;
            if (Math.abs(a[0][2]) > Math.abs(a[p][q])) { p = 0; q = 2; }
            if (Math.abs(a[1][2]) > Math.abs(a[p][q])) { p = 1; q = 2; }
            if (Math.abs(a[p][q]) < 1e-12) break;
            final double angle = 0.5 * Math.atan2(2.0 * a[p][q], a[q][q] - a[p][p]);
            final double c = Math.cos(angle), s = Math.sin(angle);
            final double app = c * c * a[p][p] - 2.0 * s * c * a[p][q] + s * s * a[q][q];
            final double aqq = s * s * a[p][p] + 2.0 * s * c * a[p][q] + c * c * a[q][q];
            for (int r = 0; r < 3; r++) {
                if (r == p || r == q) continue;
                final double arp = c * a[r][p] - s * a[r][q];
                final double arq = s * a[r][p] + c * a[r][q];
                a[r][p] = a[p][r] = arp;
                a[r][q] = a[q][r] = arq;
            }
            a[p][p] = app; a[q][q] = aqq; a[p][q] = a[q][p] = 0.0;
        }
        final double[] result = {Math.max(0.0, a[0][0]), Math.max(0.0, a[1][1]), Math.max(0.0, a[2][2])};
        Arrays.sort(result);
        return result;
    }

    private static double median(final double[] values, final int length) {
        if (length <= 0) return 0.0;
        final int middle = length / 2;
        return (length & 1) == 1 ? values[middle] : 0.5 * (values[middle - 1] + values[middle]);
    }

    private static double sigmoid(final double value) {
        if (value >= 0.0) {
            final double e = Math.exp(-Math.min(700.0, value));
            return 1.0 / (1.0 + e);
        }
        final double e = Math.exp(Math.max(-700.0, value));
        return e / (1.0 + e);
    }

    private static double clamp(final double value, final double minimum, final double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static double[] checkedFeatures(final double[] features) {
        Objects.requireNonNull(features, "features");
        if (features.length != FEATURE_NAMES.size()) throw new IllegalArgumentException("Expected " + FEATURE_NAMES.size() + " cell features");
        final double[] copy = features.clone();
        for (final double value : copy) if (!Double.isFinite(value)) throw new IllegalArgumentException("Cell features must be finite");
        return copy;
    }

    private static double[] checkedModelVector(final double[] vector, final String name) {
        Objects.requireNonNull(vector, name);
        final double[] copy = vector.clone();
        if (copy.length != FEATURE_NAMES.size()) throw new IllegalArgumentException("Invalid model " + name + " vector length");
        for (final double value : copy) if (!Double.isFinite(value)) throw new IllegalArgumentException("Model " + name + " must be finite");
        return copy;
    }

    private static void checkCancelled(final BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) throw new CancellationException("Cell analysis cancelled");
    }

    private static final class Volume {
        private final ImagePlus image;
        private final Settings settings;
        private final int width;
        private final int height;
        private final int depth;
        private final boolean is3d;
        private final double pixelWidthMicrons;
        private final double pixelHeightMicrons;
        private final double pixelDepthMicrons;
        private final double maximumRadiusMicrons;
        private final double radiusSquared;
        private final PlaneReader marker;
        private final PlaneReader nuclear;

        private Volume(final ImagePlus image, final Settings settings) {
            this.image = Objects.requireNonNull(image, "image");
            this.settings = Objects.requireNonNull(settings, "settings");
            width = image.getWidth(); height = image.getHeight(); depth = image.getNSlices();
            is3d = settings.lastZ() > settings.firstZ();
            if (settings.lastZ() > depth || settings.frame() > image.getNFrames()
                    || settings.markerChannel() > image.getNChannels()
                    || (settings.nuclearChannel() > image.getNChannels())) {
                throw new IllegalArgumentException("Selected channel, Z range, or frame is outside the image");
            }
            final long voxelCount = (long) width * height * (settings.lastZ() - settings.firstZ() + 1);
            if (voxelCount > Integer.MAX_VALUE) throw new IllegalArgumentException("Selected Z range is too large for full-XY integer voxel masks");
            final Calibration calibration = image.getCalibration();
            final double xFactor = micronsPerUnit(calibration.getXUnit());
            final double yFactor = micronsPerUnit(calibration.getYUnit());
            final double zFactor = micronsPerUnit(calibration.getZUnit());
            pixelWidthMicrons = positiveCalibration(calibration.pixelWidth, xFactor, "X pixel size");
            pixelHeightMicrons = positiveCalibration(calibration.pixelHeight, yFactor, "Y pixel size");
            pixelDepthMicrons = is3d ? positiveCalibration(calibration.pixelDepth, zFactor, "Z pixel size")
                    : Double.isFinite(zFactor) && calibration.pixelDepth > 0.0 ? calibration.pixelDepth * zFactor : 1.0;
            if (is3d && !unitFactorIsPhysical(calibration.getZUnit())) {
                throw new IllegalArgumentException("A calibrated physical Z unit is required for 3D cell-body sizing");
            }
            maximumRadiusMicrons = settings.maxDiameterMicrons() / 2.0;
            radiusSquared = maximumRadiusMicrons * maximumRadiusMicrons;
            marker = new PlaneReader(image, settings.markerChannel(), settings.frame(), Math.max(3, (int) Math.ceil(settings.maxDiameterMicrons() / pixelDepthMicrons) + 2));
            nuclear = settings.nuclearChannel() == 0 ? null
                    : new PlaneReader(image, settings.nuclearChannel(), settings.frame(), Math.max(3, (int) Math.ceil(settings.maxDiameterMicrons() / pixelDepthMicrons) + 2));
        }

        private boolean contains(final int x, final int y, final int z) {
            return x >= 0 && x < width && y >= 0 && y < height && z >= settings.firstZ() && z <= settings.lastZ();
        }

        private double distanceSquared(final int x, final int y, final int z, final int cx, final int cy, final int cz) {
            final double dx = (x - cx) * pixelWidthMicrons;
            final double dy = (y - cy) * pixelHeightMicrons;
            final double dz = is3d ? (z - cz) * pixelDepthMicrons : 0.0;
            return dx * dx + dy * dy + dz * dz;
        }

        private int fullIndex(final int x, final int y, final int z) {
            return Math.toIntExact(((long) (z - settings.firstZ()) * height + y) * width + x);
        }

        private int zFromFullIndex(final int flat) {
            return flat / (width * height) + settings.firstZ();
        }

        private int withinPlaneFromFullIndex(final int flat) { return flat % (width * height); }

        private void checkMark(final Mark mark) {
            if (mark.x() < 0 || mark.x() >= width || mark.y() < 0 || mark.y() >= height
                    || mark.z() < settings.firstZ() || mark.z() > settings.lastZ()) {
                throw new IllegalArgumentException("Mark falls outside the selected source image and Z range");
            }
        }
    }

    private static final class PlaneReader {
        private final ImagePlus image;
        private final ImageStack stack;
        private final int channel;
        private final int frame;
        private final int maxCachedPlanes;
        private final LinkedHashMap<Integer, ImageProcessor> processors = new LinkedHashMap<>(16, 0.75f, true);

        private PlaneReader(final ImagePlus image, final int channel, final int frame, final int requestedCache) {
            this.image = image; this.stack = image.getStack(); this.channel = channel; this.frame = frame;
            this.maxCachedPlanes = stack.isVirtual() ? 4 : Math.max(3, Math.min(64, requestedCache));
        }

        private ImageProcessor processor(final int z) {
            ImageProcessor processor = processors.get(z);
            if (processor != null) return processor;
            final int index = image.getStackIndex(channel, z, frame);
            processor = stack.getProcessor(index);
            processors.put(z, processor);
            while (processors.size() > maxCachedPlanes) processors.remove(processors.keySet().iterator().next());
            return processor;
        }

        private double value(final int x, final int y, final int z) { return processor(z).getf(x, y); }
    }

    private static final class SeedGrid {
        private final Volume volume;
        private final double bucketSize;
        private final Map<GridKey, ArrayList<Integer>> cells = new HashMap<>();
        private final List<Mark> marks;

        private SeedGrid(final List<Mark> marks, final Volume volume, final double bucketSize) {
            this.marks = marks; this.volume = volume; this.bucketSize = Math.max(1e-9, bucketSize);
            for (int i = 0; i < marks.size(); i++) {
                final Mark mark = marks.get(i);
                final GridKey key = GridKey.of(mark.x(), mark.y(), mark.z(), volume.pixelWidthMicrons,
                        volume.pixelHeightMicrons, volume.pixelDepthMicrons, this.bucketSize);
                cells.computeIfAbsent(key, ignored -> new ArrayList<>()).add(i);
            }
        }

        private int owner(final int x, final int y, final int z) {
            if (marks.size() == 1) return 0;
            final GridKey key = GridKey.of(x, y, z, volume.pixelWidthMicrons,
                    volume.pixelHeightMicrons, volume.pixelDepthMicrons, bucketSize);
            int nearest = -1;
            double best = Double.POSITIVE_INFINITY;
            for (int dz = volume.is3d ? -1 : 0; dz <= (volume.is3d ? 1 : 0); dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        final List<Integer> nearby = cells.get(new GridKey(key.x() + dx, key.y() + dy, key.z() + dz));
                        if (nearby == null) continue;
                        for (final int index : nearby) {
                            final Mark mark = marks.get(index);
                            final double distance = volume.distanceSquared(x, y, z,
                                    (int) Math.round(mark.x()), (int) Math.round(mark.y()), mark.z());
                            if (distance < best) { best = distance; nearest = index; }
                        }
                    }
                }
            }
            return nearest;
        }
    }

    private static final class Bounds {
        private final int minX, maxX, minY, maxY, minZ, maxZ, width, height;
        private Bounds(final int minX, final int maxX, final int minY, final int maxY, final int minZ, final int maxZ) {
            this.minX = minX; this.maxX = maxX; this.minY = minY; this.maxY = maxY; this.minZ = minZ; this.maxZ = maxZ;
            width = maxX - minX + 1; height = maxY - minY + 1;
        }
        private long voxelCount() { return (long) width * height * (maxZ - minZ + 1); }
        private int toLocalIndex(final int x, final int y, final int z) { return ((z - minZ) * height + (y - minY)) * width + (x - minX); }
        private int xOf(final int local) { return local % width + minX; }
        private int yOf(final int local) { return local / width % height + minY; }
        private int zOf(final int local) { return local / (width * height) + minZ; }
        private int neighborLocal(final int local, final int dx, final int dy, final int dz) {
            final int x = local % width + dx;
            final int y = local / width % height + dy;
            final int z = local / (width * height) + dz;
            if (x < 0 || x >= width || y < 0 || y >= height || z < 0 || z >= (maxZ - minZ + 1)) return -1;
            return (z * height + y) * width + x;
        }
    }

    private static final class Region {
        private final Bounds bounds;
        private final java.util.BitSet visited;
        private final int[] voxels;
        private final boolean clipped;
        private boolean bodyNeedsReview;
        @SuppressWarnings("unused") private final double threshold;
        private final LocalBackground background;
        private final int centerX, centerY, centerZ;
        private Region(final Bounds bounds, final java.util.BitSet visited, final int[] voxels,
                final boolean clipped, final double threshold, final LocalBackground background,
                final int centerX, final int centerY, final int centerZ) {
            this.bounds = bounds; this.visited = visited; this.voxels = voxels; this.clipped = clipped;
            this.threshold = threshold; this.background = background;
            this.centerX = centerX; this.centerY = centerY; this.centerZ = centerZ;
        }
        private boolean bodyContains(final int x, final int y, final int z) {
            if (x < bounds.minX || x > bounds.maxX || y < bounds.minY || y > bounds.maxY || z < bounds.minZ || z > bounds.maxZ) return false;
            return visited.get(bounds.toLocalIndex(x, y, z));
        }
        private boolean hasNeighbor(final int local, final int dx, final int dy, final int dz) {
            final int neighbor = bounds.neighborLocal(local, dx, dy, dz);
            return neighbor >= 0 && visited.get(neighbor);
        }
    }

    private record Peak(int x, int y, int z, double intensity) { }
    private record FeatureResult(double[] features, double centreZ) { }
    private record GridKey(long x, long y, long z) {
        private static GridKey of(final double x, final double y, final double z, final double pixelWidth,
                final double pixelHeight, final double pixelDepth, final double bucketSize) {
            return new GridKey((long) Math.floor(x * pixelWidth / bucketSize),
                    (long) Math.floor(y * pixelHeight / bucketSize),
                    (long) Math.floor(z * pixelDepth / bucketSize));
        }
    }
    private record LocalBackground(double median, double noise) { }
    private record IntensitySummary(double minimum, double maximum, double mean, double standardDeviation, double otsuThreshold) { }

    private static double micronsPerUnit(final String unit) {
        final String normalized = unit == null ? "" : unit.trim().toLowerCase(java.util.Locale.ROOT)
                .replace("μ", "µ");
        return switch (normalized) {
            case "µm", "um", "micron", "microns", "micrometer", "micrometers", "micrometre", "micrometres",
                    "µmeter", "µmeters", "µmetre", "µmetres", "µm²", "µm^2", "µm3", "µm³", "µm^3" -> 1.0;
            case "nm", "nanometer", "nanometers" -> 0.001;
            case "mm", "millimeter", "millimeters" -> 1_000.0;
            case "cm", "centimeter", "centimeters" -> 10_000.0;
            case "m", "meter", "meters" -> 1_000_000.0;
            default -> Double.NaN;
        };
    }

    private static boolean unitFactorIsPhysical(final String unit) { return Double.isFinite(micronsPerUnit(unit)); }

    private static double positiveCalibration(final double value, final double factor, final String label) {
        final double calibrated = value * factor;
        if (!Double.isFinite(calibrated) || calibrated <= 0.0) {
            throw new IllegalArgumentException(label + " must have a calibrated physical unit");
        }
        return calibrated;
    }
}
