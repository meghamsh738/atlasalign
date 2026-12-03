package org.atlasalign.application;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.CoordinateSpace2D;
import org.atlasalign.core.MaskBounds;
import org.atlasalign.core.Point2D;
import org.atlasalign.core.SimilarityTransform2D;

/**
 * Reproducible moment-seeded similarity and affine mask registration.
 */
public final class MaskRegistrationEngine {

    private static final double MINIMUM_SCALE = 0.1;
    private static final double MAXIMUM_SCALE = 8.0;
    private static final double MAXIMUM_ROTATION = Math.toRadians(30);
    private static final int MAXIMUM_COMPLETE_BOUNDARY_POINTS =
            4_096;

    /**
     * Fits only the visible exterior of the atlas and the reviewed preview
     * support, preserving the confirmed reflection state of the current pose.
     *
     * <p>This manual Setup operation is intentionally separate from
     * {@link #register(BinaryMask, BinaryMask, AllenCoronalLevel,
     * TissueGeometryResult)}. It has no 30-degree or anisotropy cap, and its
     * symmetric boundary residual is measured entirely in preview pixels.</p>
     */
    public ManualSetupFit fitManualExterior(
            final BinaryMask sourceAtlasMask,
            final BinaryMask destinationReviewedMask,
            final AffineTransform2D currentAtlasToPreview,
            final BooleanSupplier cancelled) {
        return new ManualExteriorAffineFitter().fit(
                sourceAtlasMask,
                destinationReviewedMask,
                currentAtlasToPreview,
                cancelled);
    }

    public BaselineRegistrationProposal register(
            final BinaryMask atlasPlaneMask,
            final BinaryMask previewMask,
            final AllenCoronalLevel coronalLevel,
            final TissueGeometryResult geometry) {
        requireNonEmpty(atlasPlaneMask, "atlasPlaneMask");
        requireNonEmpty(previewMask, "previewMask");
        Objects.requireNonNull(coronalLevel, "coronalLevel");
        Objects.requireNonNull(geometry, "geometry");

        final Moments source = moments(atlasPlaneMask);
        final Moments destination = moments(previewMask);
        final RegistrationObjective objective =
                RegistrationObjective.create(
                        atlasPlaneMask, previewMask);
        final SimilarityTransform2D seed = initialSimilarity(
                source, destination);
        final SimilarityTransform2D optimizedSimilarity =
                optimizeSimilarity(objective, seed);
        final double optimizedSimilarityDice = score(
                atlasPlaneMask,
                previewMask,
                optimizedSimilarity.asAffine());
        final SimilarityTransform2D similarity =
                optimizedSimilarity;
        final double similarityDice =
                optimizedSimilarityDice;
        final AffineTransform2D affineCandidate = optimizeAffine(
                objective, similarity.asAffine());
        final double candidateDice =
                score(atlasPlaneMask, previewMask, affineCandidate);
        final AffineTransform2D affine = candidateDice >= similarityDice
                ? affineCandidate : similarity.asAffine();
        final double affineDice = Math.max(
                candidateDice, similarityDice);
        return new BaselineRegistrationProposal(
                coronalLevel,
                geometry,
                similarity,
                affine,
                objective.mode(),
                similarityDice,
                affineDice);
    }

    /**
     * For a new complete section, also consider an upright placement based on
     * the central 98% of foreground along each axis. Small fragments can pull
     * the boundary fit away from an otherwise intact section. Compare the two
     * proposals on the full masks, including the omitted tails.
     */
    public BaselineRegistrationProposal registerInitialSection(
            final BinaryMask atlasMask, final BinaryMask tissueMask,
            final AllenCoronalLevel level, final TissueGeometryResult geometry) {
        return registerInitialSection(atlasMask, tissueMask, level, geometry, Optional.empty());
    }

    /** A separately supported full outline can guide placement on a fragmented stain.
     * All reported registration scores and the recorded geometry still use the primary stain mask. */
    public BaselineRegistrationProposal registerInitialSection(
            final BinaryMask atlasMask, final BinaryMask tissueMask,
            final AllenCoronalLevel level, final TissueGeometryResult geometry,
            final Optional<BinaryMask> provisionalFullOutline) {
        final boolean useOutline = provisionalFullOutline.isPresent()
                && geometry.geometry() == SectionGeometry.PARTIAL_OR_DAMAGED;
        if (!useOutline && geometry.geometry() != SectionGeometry.FULL) {
            return register(atlasMask, tissueMask, level, geometry);
        }
        final BinaryMask outline = useOutline ? provisionalFullOutline.orElseThrow() : tissueMask;
        if (outline.width() != tissueMask.width() || outline.height() != tissueMask.height() || outline.isEmpty()) {
            throw new IllegalArgumentException("A full-section outline must share the primary mask grid and contain tissue");
        }
        final BaselineRegistrationProposal guide = fitFullOutline(atlasMask, outline, level, geometry);
        if (!useOutline) {
            return guide;
        }
        // Keep the measured signal overlap separate from the outline used to locate the section.
        return new BaselineRegistrationProposal(level, geometry, guide.similarity(), guide.affine(),
                RegistrationObjectiveMode.PROVISIONAL_TISSUE_OUTLINE,
                score(atlasMask, tissueMask, guide.similarity().asAffine()),
                score(atlasMask, tissueMask, guide.affine()));
    }

    /**
     * Places one atlas half against the photographed medial edge at the
     * supplied level. The single global transform is a manual review start.
     */
    public BaselineRegistrationProposal registerProvisionalHalfOutline(
            final BinaryMask atlasMask, final BinaryMask support, final AllenCoronalLevel level,
            final PhotographedHalfOutline photographed) {
        requireNonEmpty(atlasMask, "atlasMask");
        requireNonEmpty(support, "support");
        final boolean left = photographed.geometry().geometry() == SectionGeometry.IMAGE_LEFT_HALF;
        final double angle = Math.atan(-photographed.slope());
        final double cosine = Math.cos(angle);
        final double sine = Math.sin(angle);
        final int offset = support.width() + support.height();
        final int[] normal = new int[2 * offset + 1];
        final int[] along = new int[normal.length];
        final BitSet observed = support.copyBits();
        for (int index = observed.nextSetBit(0); index >= 0; index = observed.nextSetBit(index + 1)) {
            final int x = index % support.width();
            final int y = index / support.width();
            normal[offset + (int) Math.round(cosine * x + sine * y)]++;
            along[offset + (int) Math.round(-sine * x + cosine * y)]++;
        }
        final int tail = (observed.cardinality() - 1) / 100;
        final int upper = observed.cardinality() - 1 - tail;
        final double outer = coordinateAtRank(normal, left ? tail : upper) - offset;
        final double top = coordinateAtRank(along, tail) - offset;
        final double bottom = coordinateAtRank(along, upper) - offset;
        final double tissueMedial = cosine * photographed.intercept();
        final double atlasMedial = (atlasMask.width() - 1.0) / 2.0;
        final MaskBounds atlas = centralBounds(atlasMask);
        final double atlasOuter = left ? atlas.minimumX() : atlas.maximumX();
        final double scaleX = (tissueMedial - outer) / (atlasMedial - atlasOuter);
        final double scaleY = (bottom - top) / (atlas.maximumY() - atlas.minimumY());
        final TissueGeometryResult geometry = photographed.geometry();
        if (!Double.isFinite(scaleX) || !Double.isFinite(scaleY)
                || Math.min(scaleX, scaleY) < 0.02 || Math.max(scaleX, scaleY) > 50
                || Math.max(scaleX, scaleY) / Math.min(scaleX, scaleY) > 2) {
            final BaselineRegistrationProposal outline = register(atlasMask, support, level, geometry);
            return new BaselineRegistrationProposal(level, geometry, outline.similarity(), outline.affine(),
                    RegistrationObjectiveMode.PROVISIONAL_HALF_OUTLINE, outline.similarityDice(), outline.affineDice());
        }
        final double translationNormal = tissueMedial - scaleX * atlasMedial;
        final double translationAlong = top - scaleY * atlas.minimumY();
        final AffineTransform2D placed = new AffineTransform2D(CoordinateSpace2D.ATLAS_PLANE_PIXEL,
                CoordinateSpace2D.PREVIEW_PIXEL,
                cosine * scaleX, -sine * scaleY, cosine * translationNormal - sine * translationAlong,
                sine * scaleX, cosine * scaleY, sine * translationNormal + cosine * translationAlong);
        final double uniformScale = Math.sqrt(scaleX * scaleY);
        final double atlasMidY = (atlas.minimumY() + atlas.maximumY()) / 2.0;
        final double uniformNormal = tissueMedial - uniformScale * atlasMedial;
        final double uniformAlong = (top + bottom) / 2.0 - uniformScale * atlasMidY;
        final SimilarityTransform2D similarity = new SimilarityTransform2D(CoordinateSpace2D.ATLAS_PLANE_PIXEL,
                CoordinateSpace2D.PREVIEW_PIXEL, uniformScale, angle,
                cosine * uniformNormal - sine * uniformAlong, sine * uniformNormal + cosine * uniformAlong);
        return new BaselineRegistrationProposal(level, geometry, similarity, placed,
                RegistrationObjectiveMode.PROVISIONAL_HALF_OUTLINE,
                score(atlasMask, support, similarity.asAffine()), score(atlasMask, support, placed));
    }

    private BaselineRegistrationProposal fitFullOutline(final BinaryMask atlasMask, final BinaryMask outline,
            final AllenCoronalLevel level, final TissueGeometryResult geometry) {
        final BaselineRegistrationProposal baseline = register(atlasMask, outline, level, geometry);
        if (baseline.affineDice() == 1.0) {
            return baseline;
        }
        final MaskBounds atlas = centralBounds(atlasMask);
        final MaskBounds tissue = centralBounds(outline);
        if (Math.min(atlas.width(), atlas.height()) < 2 || Math.min(tissue.width(), tissue.height()) < 2) {
            return baseline;
        }
        final double sx = (double) (tissue.width() - 1) / (atlas.width() - 1);
        final double sy = (double) (tissue.height() - 1) / (atlas.height() - 1);
        final AffineTransform2D upright = new AffineTransform2D(
                CoordinateSpace2D.ATLAS_PLANE_PIXEL, CoordinateSpace2D.PREVIEW_PIXEL,
                sx, 0, tissue.minimumX() - sx * atlas.minimumX(),
                0, sy, tissue.minimumY() - sy * atlas.minimumY());
        if (!plausible(upright)) {
            return baseline;
        }
        final double outlineDice = score(atlasMask, outline, upright);
        if (outlineDice <= baseline.affineDice()) {
            return baseline;
        }
        return new BaselineRegistrationProposal(level, geometry, baseline.similarity(), upright,
                RegistrationObjectiveMode.FULL_SECTION_EXTENT_DICE,
                baseline.similarityDice(), outlineDice);
    }

    private static MaskBounds centralBounds(final BinaryMask mask) {
        final int[] columns = new int[mask.width()];
        final int[] rows = new int[mask.height()];
        final BitSet foreground = mask.copyBits();
        for (int i = foreground.nextSetBit(0); i >= 0; i = foreground.nextSetBit(i + 1)) {
            columns[i % mask.width()]++;
            rows[i / mask.width()]++;
        }
        final int lastRank = foreground.cardinality() - 1;
        final int tail = lastRank / 100;
        return new MaskBounds(coordinateAtRank(columns, tail), coordinateAtRank(rows, tail),
                coordinateAtRank(columns, lastRank - tail), coordinateAtRank(rows, lastRank - tail));
    }

    private static int coordinateAtRank(final int[] histogram, final int rank) {
        int cumulative = 0;
        for (int coordinate = 0; coordinate < histogram.length; coordinate++) {
            cumulative += histogram[coordinate];
            if (cumulative > rank) {
                return coordinate;
            }
        }
        throw new IllegalArgumentException("Foreground rank exceeds mask population");
    }

    private static SimilarityTransform2D initialSimilarity(
            final Moments source,
            final Moments destination) {
        final double scale = clamp(
                Math.sqrt(destination.trace() / source.trace()),
                MINIMUM_SCALE,
                MAXIMUM_SCALE);
        final double rotation = clamp(
                normalizeRotation(destination.angle() - source.angle()),
                -MAXIMUM_ROTATION,
                MAXIMUM_ROTATION);
        final double cosine = Math.cos(rotation);
        final double sine = Math.sin(rotation);
        final double translationX = destination.centroidX()
                - scale * (cosine * source.centroidX()
                - sine * source.centroidY());
        final double translationY = destination.centroidY()
                - scale * (sine * source.centroidX()
                + cosine * source.centroidY());
        return new SimilarityTransform2D(
                CoordinateSpace2D.ATLAS_PLANE_PIXEL,
                CoordinateSpace2D.PREVIEW_PIXEL,
                scale,
                rotation,
                translationX,
                translationY);
    }

    private static SimilarityTransform2D optimizeSimilarity(
            final RegistrationObjective objective,
            final SimilarityTransform2D seed) {
        double scale = seed.scale();
        double rotation = seed.rotationRadians();
        double translationX = seed.translationX();
        double translationY = seed.translationY();
        double best = objective.score(seed.asAffine());
        double translationStep = 4;
        double rotationStep = Math.toRadians(4);
        double scaleStep = 0.04;
        for (int level = 0; level < 9; level++) {
            boolean improved;
            do {
                improved = false;
                for (int parameter = 0; parameter < 4; parameter++) {
                    for (final int direction : new int[]{-1, 1}) {
                        final double candidateScale = clamp(
                                scale + (parameter == 0
                                        ? direction * scaleStep : 0),
                                MINIMUM_SCALE,
                                MAXIMUM_SCALE);
                        final double candidateRotation = clamp(
                                rotation + (parameter == 1
                                        ? direction * rotationStep : 0),
                                -MAXIMUM_ROTATION,
                                MAXIMUM_ROTATION);
                        final double candidateX = translationX
                                + (parameter == 2
                                ? direction * translationStep : 0);
                        final double candidateY = translationY
                                + (parameter == 3
                                ? direction * translationStep : 0);
                        final SimilarityTransform2D candidate =
                                new SimilarityTransform2D(
                                        seed.sourceSpace(),
                                        seed.destinationSpace(),
                                        candidateScale,
                                        candidateRotation,
                                        candidateX,
                                        candidateY);
                        final double candidateScore =
                                objective.score(candidate.asAffine());
                        if (candidateScore > best + 1e-12) {
                            scale = candidateScale;
                            rotation = candidateRotation;
                            translationX = candidateX;
                            translationY = candidateY;
                            best = candidateScore;
                            improved = true;
                        }
                    }
                }
            } while (improved);
            translationStep *= 0.5;
            rotationStep *= 0.5;
            scaleStep *= 0.5;
        }
        return new SimilarityTransform2D(
                seed.sourceSpace(),
                seed.destinationSpace(),
                scale,
                rotation,
                translationX,
                translationY);
    }

    private static AffineTransform2D optimizeAffine(
            final RegistrationObjective objective,
            final AffineTransform2D seed) {
        final double[] values = {
            seed.m00(), seed.m01(), seed.m02(),
            seed.m10(), seed.m11(), seed.m12()
        };
        double best = objective.score(seed);
        double linearStep = 0.03;
        double translationStep = 2;
        for (int level = 0; level < 8; level++) {
            boolean improved;
            do {
                improved = false;
                for (int parameter = 0; parameter < values.length;
                        parameter++) {
                    final double step = parameter == 2 || parameter == 5
                            ? translationStep : linearStep;
                    for (final int direction : new int[]{-1, 1}) {
                        final double[] candidateValues = values.clone();
                        candidateValues[parameter] += direction * step;
                        final AffineTransform2D candidate =
                                affine(seed, candidateValues);
                        if (!plausible(candidate)) {
                            continue;
                        }
                        final double candidateScore =
                                objective.score(candidate);
                        if (candidateScore > best + 1e-12) {
                            System.arraycopy(
                                    candidateValues,
                                    0,
                                    values,
                                    0,
                                    values.length);
                            best = candidateScore;
                            improved = true;
                        }
                    }
                }
            } while (improved);
            linearStep *= 0.5;
            translationStep *= 0.5;
        }
        return affine(seed, values);
    }

    private static AffineTransform2D affine(
            final AffineTransform2D seed,
            final double[] values) {
        return new AffineTransform2D(
                seed.sourceSpace(),
                seed.destinationSpace(),
                values[0],
                values[1],
                values[2],
                values[3],
                values[4],
                values[5]);
    }

    private static boolean plausible(final AffineTransform2D transform) {
        final double determinant = transform.determinant();
        if (determinant <= MINIMUM_SCALE * MINIMUM_SCALE
                || determinant >= MAXIMUM_SCALE * MAXIMUM_SCALE) {
            return false;
        }
        final double first = transform.m00() * transform.m00()
                + transform.m10() * transform.m10();
        final double second = transform.m01() * transform.m01()
                + transform.m11() * transform.m11();
        final double trace = first + second;
        final double discriminant = Math.sqrt(Math.max(
                0, trace * trace - 4 * determinant * determinant));
        final double maximumSingular =
                Math.sqrt((trace + discriminant) * 0.5);
        final double minimumSingular =
                Math.sqrt((trace - discriminant) * 0.5);
        return minimumSingular >= MINIMUM_SCALE
                && maximumSingular <= MAXIMUM_SCALE
                && maximumSingular / minimumSingular <= 1.5;
    }

    private static double score(
            final BinaryMask source,
            final BinaryMask destination,
            final AffineTransform2D transform) {
        return MaskWarp.dice(
                MaskWarp.warp(
                        source,
                        destination.width(),
                        destination.height(),
                        transform),
                destination);
    }

    private static Moments moments(final BinaryMask mask) {
        double sumX = 0;
        double sumY = 0;
        final int count = mask.foregroundCount();
        for (int y = 0; y < mask.height(); y++) {
            for (int x = 0; x < mask.width(); x++) {
                if (mask.contains(x, y)) {
                    sumX += x;
                    sumY += y;
                }
            }
        }
        final double centroidX = sumX / count;
        final double centroidY = sumY / count;
        double xx = 0;
        double yy = 0;
        double xy = 0;
        for (int y = 0; y < mask.height(); y++) {
            for (int x = 0; x < mask.width(); x++) {
                if (mask.contains(x, y)) {
                    final double offsetX = x - centroidX;
                    final double offsetY = y - centroidY;
                    xx += offsetX * offsetX;
                    yy += offsetY * offsetY;
                    xy += offsetX * offsetY;
                }
            }
        }
        xx /= count;
        yy /= count;
        xy /= count;
        final double trace = xx + yy;
        if (trace <= 1e-12) {
            throw new IllegalArgumentException(
                    "Mask has insufficient spatial extent");
        }
        return new Moments(
                centroidX,
                centroidY,
                trace,
                0.5 * Math.atan2(2 * xy, xx - yy));
    }

    private static double normalizeRotation(final double angle) {
        double normalized = angle;
        while (normalized > Math.PI / 2) {
            normalized -= Math.PI;
        }
        while (normalized < -Math.PI / 2) {
            normalized += Math.PI;
        }
        return normalized;
    }

    private static double clamp(
            final double value,
            final double minimum,
            final double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    static int pointsPerTask(
            final int pointCount,
            final int taskCount) {
        if (pointCount <= 0 || taskCount <= 0
                || taskCount > pointCount) {
            throw new IllegalArgumentException(
                    "Task partition requires 1 <= taskCount"
                            + " <= pointCount");
        }
        return pointCount / taskCount
                + (pointCount % taskCount == 0 ? 0 : 1);
    }

    private static void requireNonEmpty(
            final BinaryMask mask,
            final String name) {
        Objects.requireNonNull(mask, name);
        if (mask.isEmpty()) {
            throw new IllegalArgumentException(
                    name + " must contain foreground");
        }
    }

    private record Moments(
            double centroidX,
            double centroidY,
            double trace,
            double angle) {
    }

    private record RegistrationObjective(
            List<Point2D> sourceBoundary,
            List<Point2D> destinationBoundary,
            NearestPointIndex sourceIndex,
            NearestPointIndex destinationIndex,
            double[] pointDistances,
            Map<AffineTransform2D, Double> evaluatedPoses,
            RegistrationObjectiveMode mode) {

        static RegistrationObjective create(
                final BinaryMask source,
                final BinaryMask destination) {
            final BoundarySet fullSource = boundaries(source);
            final BoundarySet fullDestination =
                    boundaries(destination);
            final boolean useExterior =
                    usesExteriorBoundary(
                            fullSource, fullDestination);
            return new RegistrationObjective(
                    selectedBoundary(
                            fullSource,
                            fullDestination,
                            true),
                    selectedBoundary(
                            fullSource,
                            fullDestination,
                            false),
                    useExterior
                            ? RegistrationObjectiveMode
                                    .EXACT_FULL_RESOLUTION_EXTERIOR_BOUNDARY
                            : RegistrationObjectiveMode
                                    .EXACT_FULL_RESOLUTION_COMPLETE_BOUNDARY);
        }

        private RegistrationObjective(
                final List<Point2D> sourceBoundary,
                final List<Point2D> destinationBoundary,
                final RegistrationObjectiveMode mode) {
            this(
                    sourceBoundary,
                    destinationBoundary,
                    new NearestPointIndex(sourceBoundary),
                    new NearestPointIndex(destinationBoundary),
                    new double[Math.addExact(
                            sourceBoundary.size(),
                            destinationBoundary.size())],
                    new HashMap<>(),
                    mode);
        }

        double score(final AffineTransform2D transform) {
            // Coordinate descent revisits the same pose as trial steps reverse.
            // These scores belong only to this immutable pair of boundaries.
            return evaluatedPoses.computeIfAbsent(transform, this::boundaryScore);
        }

        private double boundaryScore(final AffineTransform2D transform) {
            final AffineTransform2D inverse = transform.inverse();
            final int sourceSize = sourceBoundary.size();
            final int taskCount = Math.min(
                    Math.max(
                            1,
                            Runtime.getRuntime()
                                    .availableProcessors()),
                    pointDistances.length);
            final int pointsPerTask = pointsPerTask(
                    pointDistances.length, taskCount);
            IntStream.range(0, taskCount)
                    .parallel()
                    .forEach(task -> {
                        final int first = Math.toIntExact(
                                (long) task * pointsPerTask);
                        final int afterLast = Math.toIntExact(
                                Math.min(
                                        (long) pointDistances.length,
                                        (long) first + pointsPerTask));
                        for (int index = first;
                                index < afterLast;
                                index++) {
                            if (index < sourceSize) {
                                final Point2D point =
                                        sourceBoundary.get(index);
                                final double transformedX =
                                        transform.m00() * point.x()
                                                + transform.m01()
                                                * point.y()
                                                + transform.m02();
                                final double transformedY =
                                        transform.m10() * point.x()
                                                + transform.m11()
                                                * point.y()
                                                + transform.m12();
                                pointDistances[index] =
                                        destinationIndex
                                                .nearestSquaredDistance(
                                                        transformedX,
                                                        transformedY);
                            } else {
                                final Point2D point =
                                        destinationBoundary.get(
                                                index - sourceSize);
                                final double transformedX =
                                        inverse.m00() * point.x()
                                                + inverse.m01()
                                                * point.y()
                                                + inverse.m02();
                                final double transformedY =
                                        inverse.m10() * point.x()
                                                + inverse.m11()
                                                * point.y()
                                                + inverse.m12();
                                pointDistances[index] =
                                        sourceIndex
                                                .nearestSquaredDistance(
                                                        transformedX,
                                                        transformedY);
                            }
                        }
                    });
            double squaredDistance = 0;
            for (final double pointDistance : pointDistances) {
                squaredDistance += pointDistance;
            }
            return -squaredDistance
                    / pointDistances.length;
        }

        /**
         * Returns exact sparse topology or an exact exterior outline.
         *
         * <p>Sparse internal voids remain useful shape evidence. When the
         * complete boundary becomes highly fragmented, however, those
         * unverified signal voids must not dominate gross tissue-outline
         * registration. A deterministic flood fill then selects the exterior
         * outline.</p>
         */
        private static BoundarySet boundaries(
                final BinaryMask mask) {
            final boolean[] exteriorBackground =
                    exteriorBackground(mask);
            final List<Point2D> complete = new ArrayList<>();
            final List<Point2D> exterior = new ArrayList<>();
            for (int y = 0; y < mask.height(); y++) {
                for (int x = 0; x < mask.width(); x++) {
                    if (!mask.contains(x, y)) {
                        continue;
                    }
                    final boolean adjacentBackground =
                            !mask.contains(x - 1, y)
                            || !mask.contains(x + 1, y)
                            || !mask.contains(x, y - 1)
                            || !mask.contains(x, y + 1);
                    if (adjacentBackground) {
                        complete.add(new Point2D(x, y));
                    }
                    final boolean adjacentExterior =
                            isExterior(
                                    exteriorBackground,
                                    mask.width(),
                                    mask.height(),
                                    x - 1,
                                    y)
                            || isExterior(
                                    exteriorBackground,
                                    mask.width(),
                                    mask.height(),
                                    x + 1,
                                    y)
                            || isExterior(
                                    exteriorBackground,
                                    mask.width(),
                                    mask.height(),
                                    x,
                                    y - 1)
                            || isExterior(
                                    exteriorBackground,
                                    mask.width(),
                                    mask.height(),
                                    x,
                                    y + 1);
                    if (adjacentExterior) {
                        exterior.add(new Point2D(x, y));
                    }
                }
            }
            if (complete.isEmpty() || exterior.isEmpty()) {
                throw new IllegalArgumentException(
                    "Registration masks need a measurable boundary");
            }
            return new BoundarySet(
                    List.copyOf(complete),
                    List.copyOf(exterior));
        }

        private static List<Point2D> selectedBoundary(
                final BoundarySet source,
                final BoundarySet destination,
                final boolean selectSource) {
            final BoundarySet selected =
                    selectSource ? source : destination;
            final boolean fragmented = usesExteriorBoundary(
                    source, destination);
            return fragmented
                    ? selected.exterior()
                    : selected.complete();
        }

        private static boolean usesExteriorBoundary(
                final BoundarySet source,
                final BoundarySet destination) {
            return source.complete().size()
                            > MAXIMUM_COMPLETE_BOUNDARY_POINTS
                    || destination.complete().size()
                            > MAXIMUM_COMPLETE_BOUNDARY_POINTS;
        }

        private static boolean[] exteriorBackground(
                final BinaryMask mask) {
            final int width = mask.width();
            final int height = mask.height();
            final boolean[] exterior = new boolean[
                    Math.multiplyExact(width, height)];
            final ArrayDeque<Integer> pending =
                    new ArrayDeque<>();
            for (int x = 0; x < width; x++) {
                enqueueBackground(
                        mask, exterior, pending, x, 0);
                enqueueBackground(
                        mask, exterior, pending, x, height - 1);
            }
            for (int y = 0; y < height; y++) {
                enqueueBackground(
                        mask, exterior, pending, 0, y);
                enqueueBackground(
                        mask, exterior, pending, width - 1, y);
            }
            while (!pending.isEmpty()) {
                final int index = pending.removeFirst();
                final int x = index % width;
                final int y = index / width;
                enqueueBackground(
                        mask, exterior, pending, x - 1, y);
                enqueueBackground(
                        mask, exterior, pending, x + 1, y);
                enqueueBackground(
                        mask, exterior, pending, x, y - 1);
                enqueueBackground(
                        mask, exterior, pending, x, y + 1);
            }
            return exterior;
        }

        private static void enqueueBackground(
                final BinaryMask mask,
                final boolean[] exterior,
                final ArrayDeque<Integer> pending,
                final int x,
                final int y) {
            if (x < 0 || x >= mask.width()
                    || y < 0 || y >= mask.height()
                    || mask.contains(x, y)) {
                return;
            }
            final int index = y * mask.width() + x;
            if (!exterior[index]) {
                exterior[index] = true;
                pending.addLast(index);
            }
        }

        private static boolean isExterior(
                final boolean[] exterior,
                final int width,
                final int height,
                final int x,
                final int y) {
            return x < 0 || x >= width
                    || y < 0 || y >= height
                    || exterior[y * width + x];
        }

        private record BoundarySet(
                List<Point2D> complete,
                List<Point2D> exterior) {
        }

    }
}
