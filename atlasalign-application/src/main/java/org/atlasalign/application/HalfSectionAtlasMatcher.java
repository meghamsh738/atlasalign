package org.atlasalign.application;

import static org.atlasalign.core.CoordinateSpace2D.ATLAS_PLANE_PIXEL;
import static org.atlasalign.core.CoordinateSpace2D.PREVIEW_PIXEL;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.IntFunction;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.PreviewMapping;
import org.atlasalign.core.SimilarityTransform2D;

/**
 * Compares complete and unilateral coronal atlas profiles on a bounded copy
 * of the review image. This finds a geometric draft and an image side only.
 */
public final class HalfSectionAtlasMatcher {
    private static final int SEARCH_DIMENSION = 104;
    private static final int RIM_DIMENSION = 156;
    private static final int FIRST_COARSE_LEVEL = 16;
    private static final int LAST_COARSE_LEVEL = 520;
    private static final int COARSE_STEP = 12;
    private static final int FINE_STEP = 4;
    private static final int INTERIOR_MARGIN = 3;
    private static final double MINIMUM_OVERLAP = 0.85;
    private static final double MINIMUM_ORIENTATION = 0.06;
    private static final double MINIMUM_PROFILE_MARGIN = 0.055;
    private static final double[] LOWER = {-45, -0.14, -0.14, -5, -5};
    private static final double[] UPPER = {45, 0.14, 0.14, 5, 5};
    private static final double[] PRECISION = {1.0, 0.015, 0.015, 0.5, 0.5};
    private static final double[] GAUSSIAN = gaussianKernel();

    /**
     * The atlas supplier returns a verified coronal annotation footprint and its
     * anatomical reference intensities in native atlas-plane pixels.
     */
    public Optional<Match> match(final float[] preview, final BinaryMask support,
            final IntFunction<AtlasProfile> atlasAtLevel) {
        return match(preview, support, atlasAtLevel, Optional.empty());
    }

    /**
     * The optional side is a geometric observation agreed on by the primary
     * stain mask and the independently measured fluorescence outline.
     */
    public Optional<Match> match(final float[] preview, final BinaryMask support,
            final IntFunction<AtlasProfile> atlasAtLevel, final Optional<SectionGeometry> concordantImageSide) {
        final Target target = Target.prepare(preview, support);
        if (target == null) {
            return Optional.empty();
        }

        final Evaluator evaluator = new Evaluator(target);
        final Map<Profile, List<Trial>> coarse = new EnumMap<>(Profile.class);
        for (final Profile profile : Profile.values()) {
            coarse.put(profile, new ArrayList<>());
        }
        // Coarse planes are consumed once. Keep only fitted parameters between
        // passes so hundreds of copied atlas planes do not accumulate.
        for (int level = FIRST_COARSE_LEVEL; level <= LAST_COARSE_LEVEL; level += COARSE_STEP) {
            final AtlasProfile atlas = atlasAtLevel.apply(level);
            for (final Profile profile : Profile.values()) {
                final Candidate candidate = Candidate.prepare(atlas, level, profile);
                if (candidate == null) {
                    continue;
                }
                Trial best = null;
                for (int angle = -30; angle <= 30; angle += 10) {
                    final double[] pose = {angle, 0, 0, 0, 0};
                    final Rating rating = evaluator.rate(candidate, pose);
                    if (better(rating, best)) {
                        best = new Trial(level, pose, rating);
                    }
                }
                if (best != null) {
                    coarse.get(profile).add(best);
                }
            }
        }

        final Map<Integer, List<Refinement>> refinements = new HashMap<>();
        final Map<Profile, Trial> bestByProfile = new EnumMap<>(Profile.class);
        for (final Profile profile : Profile.values()) {
            final List<Trial> ranked = coarse.get(profile);
            ranked.sort(Comparator.comparingDouble((Trial trial) -> trial.rating.score).reversed());
            final List<Trial> seeds = new ArrayList<>();
            for (final Trial trial : ranked) {
                if (seeds.stream().anyMatch(seed -> Math.abs(seed.level - trial.level) < 24)) {
                    continue;
                }
                seeds.add(trial);
                for (int level = Math.max(4, trial.level - COARSE_STEP);
                        level <= Math.min(524, trial.level + COARSE_STEP); level += FINE_STEP) {
                    refinements.computeIfAbsent(level, ignored -> new ArrayList<>())
                            .add(new Refinement(profile, trial.pose));
                }
                if (seeds.size() == 2) {
                    break;
                }
            }
            if (!ranked.isEmpty()) {
                bestByProfile.put(profile, ranked.get(0));
            }
        }

        for (final int level : refinements.keySet().stream().sorted().toList()) {
            final AtlasProfile atlas = atlasAtLevel.apply(level);
            for (final Refinement refinement : refinements.get(level)) {
                final Candidate candidate = Candidate.prepare(atlas, level, refinement.profile);
                if (candidate == null) {
                    continue;
                }
                final Trial fit = evaluator.refine(candidate, refinement.pose.clone());
                if (better(fit.rating, bestByProfile.get(refinement.profile))) {
                    bestByProfile.put(refinement.profile, fit);
                }
            }
        }

        if (bestByProfile.size() != Profile.values().length) {
            return Optional.empty();
        }
        final Profile winner = bestByProfile.get(Profile.LEFT).rating.score
                > bestByProfile.get(Profile.RIGHT).rating.score ? Profile.LEFT : Profile.RIGHT;
        final Profile opposite = winner == Profile.LEFT ? Profile.RIGHT : Profile.LEFT;
        final Trial best = bestByProfile.get(winner);
        if (!supportedHalfProfile(winner.geometry, concordantImageSide, best.rating,
                bestByProfile.get(opposite).rating, bestByProfile.get(Profile.FULL).rating)) {
            return Optional.empty();
        }

        final Candidate candidate = Candidate.prepare(atlasAtLevel.apply(best.level), best.level, winner);
        final Pose coarsePose = Pose.of(target.shape, candidate.shape, best.pose);
        final Target detailed = Math.max(support.width(), support.height()) > SEARCH_DIMENSION
                ? Target.prepare(preview, support, RIM_DIMENSION) : null;
        final Optional<Trial> adjusted = detailed == null ? Optional.empty()
                : refineVisibleRim(candidate, target.mapping, coarsePose, detailed);
        final Target selectedTarget = adjusted.isPresent() ? detailed : target;
        final Trial selected = adjusted.orElse(best);
        final Pose fitted = Pose.of(selectedTarget.shape, candidate.shape, selected.pose);
        final Pose uniform = Pose.of(selectedTarget.shape, candidate.shape,
                new double[] {selected.pose[0], (selected.pose[1] + selected.pose[2]) * 0.5,
                    (selected.pose[1] + selected.pose[2]) * 0.5, selected.pose[3], selected.pose[4]});
        final PreviewMapping mapping = selectedTarget.mapping;
        final AffineTransform2D affine = fitted.previewTransform(mapping);
        final double uniformScale = uniform.scaleX / Math.sqrt(mapping.scaleX() * mapping.scaleY());
        final Point2D uniformCenter = mapping.previewToSource(new Point2D(uniform.targetX, uniform.targetY));
        final SimilarityTransform2D similarity = new SimilarityTransform2D(
                ATLAS_PLANE_PIXEL, PREVIEW_PIXEL, uniformScale, uniform.angle,
                uniformCenter.x() - uniformScale * (uniform.cosine * uniform.atlasX - uniform.sine * uniform.atlasY),
                uniformCenter.y() - uniformScale * (uniform.sine * uniform.atlasX + uniform.cosine * uniform.atlasY));
        final double similarityDice = (adjusted.isPresent() ? new Evaluator(detailed) : evaluator)
                .rate(candidate, uniform.parameters).dice;
        return Optional.of(new Match(new AllenCoronalLevel(best.level), winner.geometry,
                similarity, affine, similarityDice, selected.rating.dice));
    }

    private static Optional<Trial> refineVisibleRim(final Candidate candidate, final PreviewMapping previousMapping,
            final Pose coarse, final Target detailed) {
        final PreviewMapping mapping = detailed.mapping;
        final Point2D placedCenter = mapping.sourceToPreview(previousMapping.previewToSource(
                new Point2D(coarse.targetX, coarse.targetY)));
        final double expectedScale = Math.sqrt(detailed.shape.count / (double) candidate.shape.count);
        final double[] start = {
            Math.toDegrees(coarse.angle),
            Math.log(coarse.scaleX * mapping.scaleX() / previousMapping.scaleX() / expectedScale),
            Math.log(coarse.scaleY * mapping.scaleY() / previousMapping.scaleY() / expectedScale),
            placedCenter.x() - detailed.shape.centerX,
            placedCenter.y() - detailed.shape.centerY
        };
        final RimEvidence rim = RimEvidence.prepare(candidate, detailed, start);
        if (rim == null) {
            return Optional.empty();
        }
        final var image = new Evaluator(detailed);
        final Rating baseline = image.rate(candidate, start);
        if (baseline == Rating.NONE) {
            return Optional.empty();
        }
        // Compare the same interior pixels throughout; a trim or displacement
        // cannot gain edge agreement by hiding an inconvenient image feature.
        image.fixInteriorDomain();
        final double[] amount = {3, .048, .048, 3.5, 3.5};
        final double[] pose = start.clone();
        final var startingScore = rim.score(Pose.of(detailed.shape, candidate.shape, start));
        final double startScore = startingScore.agreement;
        final var bounds = new RimBounds(rim, image, detailed, candidate, start, amount, baseline,
                startingScore.visible, startingScore.upperTail);
        double bestScore = startScore;
        double bestAgreement = startScore;
        Rating bestImage = baseline;
        double[] chosen = start;
        for (int pass = 0; pass < 3; pass++) {
            for (int axis = 0; axis < pose.length; axis++) {
                final double original = pose[axis];
                double preferred = original;
                // Explore smaller moves around the current pose, including the
                // original baseline. Adjacent axis adjustments may cooperate.
                for (int step : new int[] {-2, -1, 1, 2}) {
                    pose[axis] = Math.max(start[axis] - amount[axis], Math.min(start[axis] + amount[axis],
                            original + step * amount[axis] * Math.scalb(0.5, -pass)));
                    final RimTrial trial = bounds.evaluate(pose);
                    if (trial != null && trial.score > bestScore) {
                        bestScore = trial.score;
                        bestImage = trial.image;
                        bestAgreement = trial.agreement;
                        preferred = pose[axis];
                        chosen = pose.clone();
                    }
                }
                pose[axis] = preferred;
            }
        }
        return bestAgreement >= startScore + 0.018
                ? Optional.of(new Trial(candidate.level, chosen, bestImage)) : Optional.empty();
    }

    private record RimTrial(double score, double agreement, Rating image) {}

    private record RimBounds(RimEvidence rim, Evaluator image, Target target, Candidate candidate,
            double[] start, double[] amount, Rating baseline, double visibleBefore, double tailBefore) {
        RimTrial evaluate(final double[] pose) {
            final var fit = Pose.of(target.shape, candidate.shape, pose);
            final var evidence = rim.score(fit);
            if (evidence.visible < visibleBefore - 0.015) {
                return null;
            }
            final Rating checked = image.rate(candidate, pose);
            if (checked.dice < Math.max(MINIMUM_OVERLAP, baseline.dice - 0.006)
                    || checked.orientation < Math.max(MINIMUM_ORIENTATION, baseline.orientation - 0.012)) {
                return null;
            }
            double correctionCost = 0;
            for (int i = 0; i < pose.length; i++) {
                final double relative = (pose[i] - start[i]) / amount[i];
                correctionCost += relative * relative;
            }
            final double tailPenalty = 0.08 * Math.max(0, evidence.upperTail - tailBefore - 0.10);
            return new RimTrial(evidence.agreement - 0.01 * correctionCost - tailPenalty, evidence.agreement, checked);
        }
    }

    private record RimEvidence(List<Point2D> atlas, List<Point2D> tissue, boolean[] supportedAtlas,
            float[] tissueDistance, int width, int height) {
        private static final int FRAME_MARGIN = 3;
        private static final double NEARBY_RIM_DISTANCE = 11;

        static RimEvidence prepare(final Candidate candidate, final Target target, final double[] start) {
            final int width = target.mapping.previewWidth();
            final int height = target.mapping.previewHeight();
            final BinaryMask atlas = new TissueMaskEnvelope().fillInteriorHoles(candidate.atlas.tissue);
            final var atlasPoints = new ArrayList<Point2D>();
            for (int y = 0; y < atlas.height(); y++) {
                for (int x = 0; x < atlas.width(); x++) {
                    if (candidate.profile.includes(x, atlas.width()) && atlas.contains(x, y)
                            && (!atlas.contains(x - 1, y) || !atlas.contains(x + 1, y)
                            || !atlas.contains(x, y - 1) || !atlas.contains(x, y + 1))) {
                        atlasPoints.add(new Point2D(x, y));
                    }
                }
            }

            final var observed = new ArrayList<Point2D>();
            final boolean[] detectedRim = new boolean[target.mask.length];
            for (int y = FRAME_MARGIN; y < height - FRAME_MARGIN; y++) {
                for (int x = FRAME_MARGIN; x < width - FRAME_MARGIN; x++) {
                    final int index = y * width + x;
                    if (target.mask[index] && !enclosed(target.mask, width, height, x, y)) {
                        observed.add(new Point2D(x, y));
                        detectedRim[index] = true;
                    }
                }
            }
            final Pose baseline = Pose.of(target.shape, candidate.shape, start);
            final var initial = atlasPoints.stream().map(baseline::map).toList();
            final float[] distance = distancesFromEdges(detectedRim, width, height);
            final boolean[] supported = new boolean[initial.size()];
            final var visible = new ArrayList<Point2D>();
            int supportedCount = 0;
            for (int i = 0; i < initial.size(); i++) {
                final Point2D point = initial.get(i);
                if (!insideFrame(point, width, height)) {
                    continue;
                }
                visible.add(point);
                if (interpolatedDistance(distance, width, point) < NEARBY_RIM_DISTANCE) {
                    supported[i] = true;
                    supportedCount++;
                }
            }
            if (visible.size() < 36 || supportedCount < Math.max(32, atlasPoints.size() * .25)) {
                return null;
            }
            final List<Point2D> supportedTissue = observed.stream()
                    .filter(point -> nearestSquared(visible, point) < 81).toList();
            return supportedTissue.size() < 32 ? null
                    : new RimEvidence(atlasPoints, supportedTissue, supported, distance, width, height);
        }

        RimScore score(final Pose pose) {
            final var comparable = new ArrayList<Point2D>();
            int visible = 0;
            int forwardCount = 0;
            double forward = 0;
            final double[] fixedResiduals = new double[supportedAtlas.length];
            for (int i = 0; i < atlas.size(); i++) {
                final Point2D point = pose.map(atlas.get(i));
                final boolean inFrame = insideFrame(point, width, height);
                if (supportedAtlas[i]) {
                    final double residual = inFrame ? interpolatedDistance(tissueDistance, width, point) : 12;
                    fixedResiduals[forwardCount++] = residual;
                    if (inFrame) {
                        comparable.add(point);
                        forward += kernel(residual * residual);
                    }
                }
                if (inFrame) {
                    visible++;
                }
            }
            double reverse = 0;
            for (final Point2D point : tissue) {
                reverse += kernel(nearestSquared(comparable, point));
            }
            Arrays.sort(fixedResiduals, 0, forwardCount);
            final int firstTailIndex = (int) Math.floor(0.8 * forwardCount);
            double upperTail = 0;
            for (int i = firstTailIndex; i < forwardCount; i++) {
                upperTail += fixedResiduals[i];
            }
            return new RimScore(0.7 * forward / forwardCount + 0.3 * reverse / tissue.size(),
                    visible / (double) atlas.size(), upperTail / (forwardCount - firstTailIndex));
        }

        private static double kernel(final double squaredDistance) {
            return Math.exp(-squaredDistance / (2 * 2.8 * 2.8));
        }

        private static double nearestSquared(final List<Point2D> points, final Point2D query) {
            double nearest = Double.POSITIVE_INFINITY;
            for (final Point2D target : points) {
                final double dx = target.x() - query.x();
                final double dy = target.y() - query.y();
                nearest = Math.min(nearest, dx * dx + dy * dy);
            }
            return nearest;
        }

        private static boolean insideFrame(final Point2D point, final int width, final int height) {
            return point.x() >= FRAME_MARGIN - 1 && point.x() <= width - FRAME_MARGIN
                    && point.y() >= FRAME_MARGIN - 1 && point.y() <= height - FRAME_MARGIN;
        }

        private static double interpolatedDistance(final float[] distance, final int width, final Point2D point) {
            final int x = (int) point.x();
            final int y = (int) point.y();
            final double fx = point.x() - x;
            final double fy = point.y() - y;
            final int i = y * width + x;
            return (1 - fy) * ((1 - fx) * distance[i] + fx * distance[i + 1])
                    + fy * ((1 - fx) * distance[i + width] + fx * distance[i + width + 1]);
        }
    }

    private record RimScore(double agreement, double visible, double upperTail) {}

    static boolean supportedHalfProfile(final SectionGeometry winningSide,
            final Optional<SectionGeometry> concordantImageSide, final Rating winner,
            final Rating opposite, final Rating full) {
        if (winner.dice < MINIMUM_OVERLAP || winner.orientation < MINIMUM_ORIENTATION) {
            return false;
        }
        if (winner.score - Math.max(opposite.score, full.score) >= MINIMUM_PROFILE_MARGIN) {
            return true;
        }
        // With independent visible-side evidence, a small difference in the
        // blended score is resolved only by a win in both observed features
        // against both alternatives. A side cue cannot excuse a poor fit.
        return concordantImageSide.filter(side -> side == winningSide).isPresent()
                && winner.score > Math.max(opposite.score, full.score)
                && winner.dice > Math.max(opposite.dice, full.dice)
                && winner.orientation > Math.max(opposite.orientation, full.orientation);
    }

    private static boolean better(final Rating rating, final Trial current) {
        return rating.score > (current == null ? Rating.NONE.score : current.rating.score);
    }

    /** A copied coronal footprint and anatomical reference intensity. */
    public record AtlasProfile(BinaryMask tissue, int[] intensity) {
        public AtlasProfile {
            if (intensity.length != tissue.width() * tissue.height()) {
                throw new IllegalArgumentException("Atlas intensity buffer must match the profile");
            }
            intensity = intensity.clone();
        }

        @Override
        public int[] intensity() {
            return intensity.clone();
        }
    }

    /** Atlas coordinates map directly to the copied registration-preview coordinates. */
    public record Match(AllenCoronalLevel level, SectionGeometry geometry,
            SimilarityTransform2D similarity, AffineTransform2D affine,
            double similarityDice, double affineDice) {
        public BaselineRegistrationProposal baseline(final TissueGeometryResult measuredSupport) {
            final TissueGeometryResult classified = new TissueGeometryResult(geometry, measuredSupport.bounds(),
                    measuredSupport.widthToHeightRatio(), measuredSupport.foregroundToBoundsFraction(),
                    measuredSupport.imageLeftEdgeDispersion(), measuredSupport.imageRightEdgeDispersion(),
                    measuredSupport.bilateralMirroredOverlap(), measuredSupport.hemisphereBalance(),
                    measuredSupport.connectedComponentCount(), measuredSupport.substantialComponentCount(),
                    OptionalDouble.empty());
            return new BaselineRegistrationProposal(level, classified, similarity, affine,
                    RegistrationObjectiveMode.HALF_SECTION_ATLAS_MATCH, similarityDice, affineDice);
        }
    }

    private enum Profile {
        LEFT(SectionGeometry.IMAGE_LEFT_HALF),
        RIGHT(SectionGeometry.IMAGE_RIGHT_HALF),
        FULL(SectionGeometry.FULL);

        private final SectionGeometry geometry;

        Profile(final SectionGeometry geometry) {
            this.geometry = geometry;
        }

        boolean includes(final int x, final int width) {
            return this == FULL || (this == LEFT) == (x < width / 2);
        }
    }

    private record Trial(int level, double[] pose, Rating rating) {}
    private record Refinement(Profile profile, double[] pose) {}
    record Rating(double score, double dice, double orientation) {
        private static final Rating NONE = new Rating(-2, 0, 0);
    }

    private record Shape(int count, double centerX, double centerY) {
        static Shape of(final boolean[] mask, final int width) {
            int count = 0;
            int sumX = 0;
            int sumY = 0;
            for (int index = 0; index < mask.length; index++) {
                if (mask[index]) {
                    count++;
                    sumX += index % width;
                    sumY += index / width;
                }
            }
            return count == 0 ? new Shape(0, 0, 0)
                    : new Shape(count, sumX / (double) count, sumY / (double) count);
        }
    }

    private record Candidate(AtlasProfile atlas, Profile profile, int level, Shape shape) {
        static Candidate prepare(final AtlasProfile atlas, final int level, final Profile profile) {
            final BinaryMask tissue = atlas.tissue;
            final var bits = tissue.copyBits();
            int sumX = 0;
            int sumY = 0;
            int count = 0;
            for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
                final int x = i % tissue.width();
                if (profile.includes(x, tissue.width())) {
                    count++;
                    sumX += x;
                    sumY += i / tissue.width();
                }
            }
            return count < 100 ? null : new Candidate(atlas, profile, level,
                    new Shape(count, sumX / (double) count, sumY / (double) count));
        }
    }

    private record Pose(double[] parameters, double angle, double cosine, double sine,
            double scaleX, double scaleY, double atlasX, double atlasY, double targetX, double targetY) {
        static Pose of(final Shape target, final Shape candidate, final double[] parameters) {
            final double scale = Math.sqrt(target.count / (double) candidate.count);
            final double angle = Math.toRadians(parameters[0]);
            return new Pose(parameters, angle, Math.cos(angle), Math.sin(angle),
                    scale * Math.exp(parameters[1]), scale * Math.exp(parameters[2]),
                    candidate.centerX, candidate.centerY,
                    target.centerX + parameters[3], target.centerY + parameters[4]);
        }

        Point2D map(final Point2D atlasPoint) {
            final double dx = scaleX * (atlasPoint.x() - atlasX);
            final double dy = scaleY * (atlasPoint.y() - atlasY);
            return new Point2D(targetX + cosine * dx - sine * dy, targetY + sine * dx + cosine * dy);
        }

        AffineTransform2D previewTransform(final PreviewMapping mapping) {
            final double a = cosine * scaleX;
            final double b = -sine * scaleY;
            final double d = sine * scaleX;
            final double e = cosine * scaleY;
            final double c = targetX - a * atlasX - b * atlasY;
            final double f = targetY - d * atlasX - e * atlasY;
            return new AffineTransform2D(ATLAS_PLANE_PIXEL, PREVIEW_PIXEL,
                    a / mapping.scaleX(), b / mapping.scaleX(), (c + 0.5) / mapping.scaleX() - 0.5,
                    d / mapping.scaleY(), e / mapping.scaleY(), (f + 0.5) / mapping.scaleY() - 0.5);
        }
    }

    private record Target(PreviewMapping mapping, boolean[] mask, Shape shape,
            float[] gradientX, float[] gradientY, float[] gradientMagnitude, float[] edgeDistance) {
        static Target prepare(final float[] preview, final BinaryMask support) {
            return prepare(preview, support, SEARCH_DIMENSION);
        }

        static Target prepare(final float[] preview, final BinaryMask support, final int dimension) {
            final int sourceWidth = support.width();
            final int sourceHeight = support.height();
            if (preview.length != sourceWidth * sourceHeight) {
                throw new IllegalArgumentException("Review pixels must match the tissue support");
            }
            final PreviewMapping mapping = PreviewMapping.bounded(sourceWidth, sourceHeight, dimension);
            final int width = mapping.previewWidth();
            final int height = mapping.previewHeight();
            if (Math.min(width, height) < 24) {
                return null;
            }
            final float[] lowResolution = new float[width * height];
            final boolean[] mask = new boolean[width * height];
            for (int y = 0; y < height; y++) {
                final int y0 = y * sourceHeight / height;
                final int y1 = (y + 1) * sourceHeight / height;
                for (int x = 0; x < width; x++) {
                    final int x0 = x * sourceWidth / width;
                    final int x1 = (x + 1) * sourceWidth / width;
                    final int cells = (x1 - x0) * (y1 - y0);
                    int foreground = 0;
                    double intensity = 0;
                    for (int sourceY = y0; sourceY < y1; sourceY++) {
                        for (int sourceX = x0; sourceX < x1; sourceX++) {
                            intensity += preview[sourceY * sourceWidth + sourceX];
                            if (support.contains(sourceX, sourceY)) {
                                foreground++;
                            }
                        }
                    }
                    final int index = y * width + x;
                    lowResolution[index] = (float) (intensity / cells);
                    mask[index] = foreground / (double) cells >= 0.25;
                }
            }

            // Close small breaks and fill enclosed holes at match scale; the
            // editable support and its disconnected arcs are never replaced.
            final boolean[] cleaned = dominantOutline(mask, width, height);
            final Shape shape = Shape.of(cleaned, width);
            final Shape observed = Shape.of(mask, width);
            if (shape.count < 240 || shape.count > 0.88 * cleaned.length
                    || shape.count < 0.78 * observed.count) {
                return null;
            }
            final float[] gradientX = new float[cleaned.length];
            final float[] gradientY = new float[cleaned.length];
            final float[] magnitude = new float[cleaned.length];
            smooth(lowResolution, new float[cleaned.length], width, height);
            gradients(lowResolution, width, height, gradientX, gradientY, magnitude);
            return new Target(mapping, cleaned, shape, gradientX, gradientY, magnitude,
                    outlineDistance(cleaned, width, height));
        }
    }

    private static final class Evaluator {
        private final Target target;
        private final int width;
        private final int height;
        private final boolean[] placed;
        private final boolean[] common;
        private final boolean[] eroded;
        private final float[] image;
        private final float[] temporary;
        private final float[] gradientX;
        private final float[] gradientY;
        private final float[] magnitude;
        private final float[] sampleAtlas;
        private final float[] sampleTissue;
        private boolean[] fixedInterior;

        Evaluator(final Target target) {
            this.target = target;
            width = target.mapping.previewWidth();
            height = target.mapping.previewHeight();
            final int size = width * height;
            placed = new boolean[size];
            common = new boolean[size];
            eroded = new boolean[size];
            image = new float[size];
            temporary = new float[size];
            gradientX = new float[size];
            gradientY = new float[size];
            magnitude = new float[size];
            sampleAtlas = new float[size / 3 + 1];
            sampleTissue = new float[sampleAtlas.length];
        }

        void fixInteriorDomain() {
            fixedInterior = eroded.clone();
        }

        Trial refine(final Candidate candidate, final double[] pose) {
            Rating best = rate(candidate, pose);
            // Two bounded coordinate passes are adequate at this draft scale.
            // Retain the best tested pose and always allow the original seed.
            for (int pass = 0; pass < 2; pass++) {
                for (int axis = 0; axis < pose.length; axis++) {
                    double low = LOWER[axis];
                    double high = UPPER[axis];
                    double bestValue = pose[axis];
                    while (high - low > PRECISION[axis]) {
                        final double first = low + 0.382 * (high - low);
                        final double second = high - 0.382 * (high - low);
                        pose[axis] = first;
                        final Rating left = rate(candidate, pose);
                        pose[axis] = second;
                        final Rating right = rate(candidate, pose);
                        if (left.score > best.score) {
                            best = left;
                            bestValue = first;
                        }
                        if (right.score > best.score) {
                            best = right;
                            bestValue = second;
                        }
                        if (left.score < right.score) {
                            low = first;
                        } else {
                            high = second;
                        }
                    }
                    pose[axis] = bestValue;
                }
            }
            return new Trial(candidate.level, pose, best);
        }

        Rating rate(final Candidate candidate, final double[] pose) {
            final Pose fit = Pose.of(target.shape, candidate.shape, pose);
            final BinaryMask atlas = candidate.atlas.tissue;
            final double dx = fit.cosine / fit.scaleX;
            final double dy = -fit.sine / fit.scaleY;
            int intersection = 0;
            int foreground = 0;
            for (int y = 0; y < height; y++) {
                double atlasX = fit.atlasX - dx * fit.targetX
                        + fit.sine * (y - fit.targetY) / fit.scaleX;
                double atlasY = fit.atlasY - dy * fit.targetX
                        + fit.cosine * (y - fit.targetY) / fit.scaleY;
                for (int x = 0; x < width; x++, atlasX += dx, atlasY += dy) {
                    final int index = y * width + x;
                    final int ax = (int) Math.floor(atlasX + 0.5);
                    final int ay = (int) Math.floor(atlasY + 0.5);
                    placed[index] = candidate.profile.includes(ax, atlas.width()) && atlas.contains(ax, ay);
                    common[index] = placed[index] && target.mask[index];
                    if (placed[index]) {
                        foreground++;
                    }
                    if (common[index]) {
                        intersection++;
                    }
                    image[index] = sample(candidate.atlas, atlasX, atlasY);
                }
            }
            if (intersection < 60) {
                return Rating.NONE;
            }
            final double dice = 2.0 * intersection / (foreground + target.shape.count);
            double distance = 0;
            int edge = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    final int index = y * width + x;
                    if (placed[index] && !enclosed(placed, width, height, x, y)) {
                        edge++;
                        distance += Math.min(12, target.edgeDistance[index]);
                    }
                }
            }
            if (edge == 0) {
                return Rating.NONE;
            }
            for (int pass = 0; pass < INTERIOR_MARGIN; pass++) {
                final boolean[] input = pass % 2 == 0 ? common : eroded;
                final boolean[] output = pass % 2 == 0 ? eroded : common;
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        final int index = y * width + x;
                        output[index] = input[index] && enclosed(input, width, height, x, y);
                    }
                }
            }
            smooth(image, temporary, width, height);
            gradients(image, width, height, gradientX, gradientY, magnitude);
            final boolean[] interior = fixedInterior == null ? eroded : fixedInterior;
            int valid = 0;
            int sampled = 0;
            for (int i = 0; i < interior.length; i++) {
                if (interior[i] && valid++ % 3 == 0) {
                    sampleAtlas[sampled] = magnitude[i];
                    sampleTissue[sampled++] = target.gradientMagnitude[i];
                }
            }
            if (valid < 35) {
                return Rating.NONE;
            }
            Arrays.sort(sampleAtlas, 0, sampled);
            Arrays.sort(sampleTissue, 0, sampled);
            final float atlasCap = sampleAtlas[(int) Math.floor(0.83 * (sampled - 1))];
            final float tissueCap = sampleTissue[(int) Math.floor(0.83 * (sampled - 1))];
            if (!(atlasCap > 0) || !(tissueCap > 0)) {
                return Rating.NONE;
            }
            double agreement = 0;
            double totalWeight = 0;
            for (int i = 0; i < interior.length; i++) {
                if (interior[i] && magnitude[i] > 0 && target.gradientMagnitude[i] > 0) {
                    final double weight = Math.min(1, magnitude[i] / atlasCap)
                            * Math.min(1, target.gradientMagnitude[i] / tissueCap);
                    final double dot = gradientX[i] * target.gradientX[i] + gradientY[i] * target.gradientY[i];
                    // Fluorescent features may be light or dark relative to
                    // the atlas. Parallel edges agree in either polarity.
                    agreement += weight * (2 * dot * dot - 1);
                    totalWeight += weight;
                }
            }
            if (totalWeight < 8) {
                return Rating.NONE;
            }
            final double orientation = agreement / totalWeight;
            final double score = dice - 1.6 * distance / (edge * Math.max(width, height))
                    + 0.43 * orientation - 0.22 * Math.abs(pose[1] - pose[2]);
            return new Rating(score, dice, orientation);
        }
    }

    private static float sample(final AtlasProfile atlas, final double x, final double y) {
        final int width = atlas.tissue.width();
        final int height = atlas.tissue.height();
        if (x < 0 || x >= width - 1 || y < 0 || y >= height - 1) {
            return 0;
        }
        final int x0 = (int) x;
        final int y0 = (int) y;
        final int i = y0 * width + x0;
        final double fx = x - x0;
        final double fy = y - y0;
        return (float) ((1 - fy) * ((1 - fx) * atlas.intensity[i] + fx * atlas.intensity[i + 1])
                + fy * ((1 - fx) * atlas.intensity[i + width] + fx * atlas.intensity[i + width + 1]));
    }

    private static boolean enclosed(final boolean[] mask, final int width, final int height,
            final int x, final int y) {
        final int i = y * width + x;
        return x > 0 && x + 1 < width && y > 0 && y + 1 < height
                && mask[i - 1] && mask[i + 1] && mask[i - width] && mask[i + width];
    }

    private static boolean[] dominantOutline(final boolean[] mask, final int width, final int height) {
        // Padding keeps a tissue contour which touches a crop edge during closing.
        final int stride = width + 6;
        final int rows = height + 6;
        boolean[] a = new boolean[stride * rows];
        boolean[] b = new boolean[a.length];
        for (int y = 0; y < height; y++) {
            System.arraycopy(mask, y * width, a, (y + 3) * stride + 3, width);
        }
        for (int pass = 0; pass < 4; pass++) {
            for (int y = 1; y < rows - 1; y++) {
                for (int x = 1; x < stride - 1; x++) {
                    final int i = y * stride + x;
                    b[i] = pass < 2
                            ? a[i] || a[i - 1] || a[i + 1] || a[i - stride] || a[i + stride]
                            : a[i] && enclosed(a, stride, rows, x, y);
                }
            }
            final boolean[] swap = a;
            a = b;
            b = swap;
        }
        final int[] queue = new int[a.length];
        int[] largest = new int[0];
        int totalForeground = 0;
        for (int i = 0; i < a.length; i++) {
            if (a[i]) {
                final int size = flood(a, queue, stride, i);
                totalForeground += size;
                if (size > largest.length) {
                    largest = Arrays.copyOf(queue, size);
                }
            }
        }
        if (largest.length < 0.78 * totalForeground) {
            return new boolean[mask.length];
        }
        Arrays.fill(b, true);
        for (final int i : largest) {
            b[i] = false;
        }
        flood(b, queue, stride, 0);
        final boolean[] result = new boolean[mask.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int i = (y + 3) * stride + x + 3;
                // The flood consumed the outside. Pixels left true are holes.
                result[y * width + x] = b[i];
            }
        }
        for (final int i : largest) {
            final int x = i % stride - 3;
            final int y = i / stride - 3;
            if (x >= 0 && x < width && y >= 0 && y < height) {
                result[y * width + x] = true;
            }
        }
        return result;
    }

    private static int flood(final boolean[] unvisited, final int[] queue, final int stride, final int start) {
        int size = 1;
        queue[0] = start;
        unvisited[start] = false;
        for (int head = 0; head < size; head++) {
            final int i = queue[head];
            final int x = i % stride;
            if (x > 0) {
                size = enqueue(unvisited, queue, size, i - 1);
            }
            if (x + 1 < stride) {
                size = enqueue(unvisited, queue, size, i + 1);
            }
            if (i >= stride) {
                size = enqueue(unvisited, queue, size, i - stride);
            }
            if (i < unvisited.length - stride) {
                size = enqueue(unvisited, queue, size, i + stride);
            }
        }
        return size;
    }

    private static int enqueue(final boolean[] unvisited, final int[] queue, final int size, final int index) {
        if (!unvisited[index]) {
            return size;
        }
        unvisited[index] = false;
        queue[size] = index;
        return size + 1;
    }

    private static float[] outlineDistance(final boolean[] mask, final int width, final int height) {
        final boolean[] edge = new boolean[mask.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int i = y * width + x;
                edge[i] = mask[i] && !enclosed(mask, width, height, x, y);
            }
        }
        return distancesFromEdges(edge, width, height);
    }

    private static float[] distancesFromEdges(final boolean[] edge, final int width, final int height) {
        final float[] distance = new float[edge.length];
        for (int i = 0; i < edge.length; i++) {
            distance[i] = edge[i] ? 0 : 12;
        }
        for (final int direction : new int[] {1, -1}) {
            for (int j = 0; j < edge.length; j++) {
                final int i = direction == 1 ? j : edge.length - 1 - j;
                final int x = i % width;
                final int fromX = x - direction;
                final int previousRow = i - direction * width;
                if (fromX >= 0 && fromX < width) {
                    distance[i] = Math.min(distance[i], 1 + distance[i - direction]);
                }
                if (previousRow >= 0 && previousRow < edge.length) {
                    distance[i] = Math.min(distance[i], 1 + distance[previousRow]);
                    if (x > 0) {
                        distance[i] = Math.min(distance[i], 1.414214f + distance[previousRow - 1]);
                    }
                    if (x + 1 < width) {
                        distance[i] = Math.min(distance[i], 1.414214f + distance[previousRow + 1]);
                    }
                }
            }
        }
        return distance;
    }

    private static double[] gaussianKernel() {
        final double[] weights = new double[4];
        double sum = 0;
        for (int i = 0; i < weights.length; i++) {
            weights[i] = Math.exp(-0.5 * (i / 1.1) * (i / 1.1));
            sum += weights[i] * (i == 0 ? 1 : 2);
        }
        for (int i = 0; i < weights.length; i++) {
            weights[i] /= sum;
        }
        return weights;
    }

    private static void smooth(final float[] image, final float[] temporary, final int width, final int height) {
        for (int y = 0; y < height; y++) {
            final int row = y * width;
            for (int x = 0; x < width; x++) {
                double p = image[row + x] * GAUSSIAN[0];
                for (int d = 1; d < GAUSSIAN.length; d++) {
                    p += GAUSSIAN[d] * (image[row + Math.max(0, x - d)]
                            + image[row + Math.min(width - 1, x + d)]);
                }
                temporary[row + x] = (float) p;
            }
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double p = temporary[y * width + x] * GAUSSIAN[0];
                for (int d = 1; d < GAUSSIAN.length; d++) {
                    p += GAUSSIAN[d] * (temporary[Math.max(0, y - d) * width + x]
                            + temporary[Math.min(height - 1, y + d) * width + x]);
                }
                image[y * width + x] = (float) p;
            }
        }
    }

    private static void gradients(final float[] image, final int width, final int height,
            final float[] xGradient, final float[] yGradient, final float[] magnitudes) {
        Arrays.fill(magnitudes, 0);
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                final int i = y * width + x;
                final float gx = image[i + 1] - image[i - 1];
                final float gy = image[i + width] - image[i - width];
                final float m = (float) Math.sqrt((double) gx * gx + (double) gy * gy);
                magnitudes[i] = m;
                xGradient[i] = m == 0 ? 0 : gx / m;
                yGradient[i] = m == 0 ? 0 : gy / m;
            }
        }
    }
}
