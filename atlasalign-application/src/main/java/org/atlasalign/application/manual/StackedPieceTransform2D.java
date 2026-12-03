package org.atlasalign.application.manual;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.atlasalign.core.CoordinateSpace2D;
import org.atlasalign.core.Point2D;

/**
 * Globally invertible preview transform for vertically stacked tissue pieces.
 *
 * <p>Row bands define a piecewise-linear vertical map and piecewise-linear
 * horizontal center and width. Positive widths and strictly ordered source
 * and target rows make every interval invertible. Outside the first and last
 * band, Y continues as a unit-slope translation and the endpoint horizontal
 * affine map is held fixed. Optional columns refine the vertical map after
 * the row map, keeping upper and lower pieces in one shared coordinate space.</p>
 */
public final class StackedPieceTransform2D
        implements ReviewedOutlineTransform2D {

    public static final String ALGORITHM_REVISION =
            "stacked-piece-linear-row-column-refinement-v1";
    public static final int MAXIMUM_PREVIEW_DIMENSION = 8_192;
    public static final int MAXIMUM_BANDS = 128;
    public static final int MAXIMUM_COLUMNS = 128;
    public static final int COLUMN_KNOT_COUNT = 4;
    public static final int MAXIMUM_PATH_SAMPLES = 1_000_000;

    private static final double MINIMUM_KNOT_SEPARATION = 1e-6;
    private static final double MINIMUM_WIDTH = 1e-6;
    private static final double MAXIMUM_ABSOLUTE_COORDINATE = 1_000_000.0;
    private static final double PATH_CHORD_ERROR_PIXELS = 0.25;
    private static final double STRAIGHT_PATH_TOLERANCE_PIXELS = 1e-9;
    private static final int MAXIMUM_PATH_SUBDIVISION_DEPTH = 16;

    private final int previewWidth;
    private final int previewHeight;
    private final List<Band> bands;
    private final List<Column> columns;
    private final double[] sourceRows;
    private final double[] targetRows;
    private final double[] sourceCenters;
    private final double[] targetCenters;
    private final double[] sourceWidths;
    private final double[] targetWidths;
    private final double[] columnXs;
    private final double[][] columnSourceRows;
    private final double[][] columnTargetRows;
    private final String contentSha256;

    public StackedPieceTransform2D(
            final int previewWidth,
            final int previewHeight,
            final List<Band> bands) {
        this(previewWidth, previewHeight, bands, List.of());
    }

    public StackedPieceTransform2D(
            final int previewWidth,
            final int previewHeight,
            final List<Band> bands,
            final List<Column> columns) {
        if (previewWidth <= 1 || previewHeight <= 1
                || previewWidth > MAXIMUM_PREVIEW_DIMENSION
                || previewHeight > MAXIMUM_PREVIEW_DIMENSION) {
            throw new IllegalArgumentException(
                    "Preview dimensions must be between 2 and "
                            + MAXIMUM_PREVIEW_DIMENSION);
        }
        this.previewWidth = previewWidth;
        this.previewHeight = previewHeight;
        this.bands = List.copyOf(Objects.requireNonNull(bands, "bands"));
        this.columns = List.copyOf(
                Objects.requireNonNull(columns, "columns"));
        if (this.bands.size() < 2 || this.bands.size() > MAXIMUM_BANDS) {
            throw new IllegalArgumentException("A transform requires 2 to "
                    + MAXIMUM_BANDS + " row bands");
        }
        if (this.columns.size() > MAXIMUM_COLUMNS) {
            throw new IllegalArgumentException("A transform accepts at most "
                    + MAXIMUM_COLUMNS + " columns");
        }

        final int bandCount = this.bands.size();
        sourceRows = new double[bandCount];
        targetRows = new double[bandCount];
        sourceCenters = new double[bandCount];
        targetCenters = new double[bandCount];
        sourceWidths = new double[bandCount];
        targetWidths = new double[bandCount];
        validateBands();

        columnXs = new double[this.columns.size()];
        columnSourceRows = new double[this.columns.size()][COLUMN_KNOT_COUNT];
        columnTargetRows = new double[this.columns.size()][COLUMN_KNOT_COUNT];
        validateColumns();
        contentSha256 = contentHash();
    }

    /** One matched horizontal and vertical cross-section of the two pieces. */
    public record Band(
            double sourceY,
            double sourceCenterX,
            double sourceWidth,
            double targetY,
            double targetCenterX,
            double targetWidth) {

        public Band {
            sourceY = canonicalFinite(sourceY, "sourceY");
            sourceCenterX = canonicalFinite(
                    sourceCenterX, "sourceCenterX");
            sourceWidth = canonicalFinite(sourceWidth, "sourceWidth");
            targetY = canonicalFinite(targetY, "targetY");
            targetCenterX = canonicalFinite(
                    targetCenterX, "targetCenterX");
            targetWidth = canonicalFinite(targetWidth, "targetWidth");
            if (sourceWidth < MINIMUM_WIDTH || targetWidth < MINIMUM_WIDTH) {
                throw new IllegalArgumentException(
                        "Band widths must be at least " + MINIMUM_WIDTH);
            }
        }
    }

    /** Four upper/lower piece edges matched at one post-row X coordinate. */
    public record Column(
            double x,
            List<Double> sourceY,
            List<Double> targetY) {

        public Column {
            x = canonicalFinite(x, "x");
            sourceY = canonicalKnots(sourceY, "sourceY");
            targetY = canonicalKnots(targetY, "targetY");
            if (sourceY.size() != COLUMN_KNOT_COUNT
                    || targetY.size() != COLUMN_KNOT_COUNT) {
                throw new IllegalArgumentException(
                        "Each column requires exactly " + COLUMN_KNOT_COUNT
                                + " source and target Y knots");
            }
            requireStrictlyIncreasing(sourceY, "sourceY");
            requireStrictlyIncreasing(targetY, "targetY");
        }
    }

    public List<Band> bands() {
        return bands;
    }

    public List<Column> columns() {
        return columns;
    }

    @Override
    public int previewWidth() {
        return previewWidth;
    }

    @Override
    public int previewHeight() {
        return previewHeight;
    }

    @Override
    public CoordinateSpace2D sourceSpace() {
        return CoordinateSpace2D.PREVIEW_PIXEL;
    }

    @Override
    public CoordinateSpace2D destinationSpace() {
        return CoordinateSpace2D.PREVIEW_PIXEL;
    }

    @Override
    public String algorithmRevision() {
        return ALGORITHM_REVISION;
    }

    @Override
    public String contentSha256() {
        return contentSha256;
    }

    @Override
    public MidlineEndpoints hemisphereMidline() {
        final Band dorsal = bands.get(0);
        final Band ventral = bands.get(bands.size() - 1);
        return new MidlineEndpoints(
                apply(new Point2D(dorsal.sourceCenterX(), dorsal.sourceY())),
                apply(new Point2D(ventral.sourceCenterX(), ventral.sourceY())));
    }

    @Override
    public Point2D apply(final Point2D point) {
        Objects.requireNonNull(point, "point");
        final double sourceY = point.y();
        final int segment = segment(sourceRows, sourceY);
        final double sourceCenter = interpolate(
                sourceCenters, sourceRows, sourceY, segment);
        final double targetCenter = interpolate(
                targetCenters, sourceRows, sourceY, segment);
        final double sourceWidth = interpolate(
                sourceWidths, sourceRows, sourceY, segment);
        final double targetWidth = interpolate(
                targetWidths, sourceRows, sourceY, segment);
        final double targetX = targetCenter
                + (targetWidth / sourceWidth) * (point.x() - sourceCenter);
        double targetY = mapRows(sourceY, segment);
        if (!columns.isEmpty()) {
            targetY = mapColumnY(targetX, targetY, false);
        }
        return new Point2D(targetX, targetY);
    }

    @Override
    public Point2D inverse(final Point2D point) {
        Objects.requireNonNull(point, "point");
        final double rowY = columns.isEmpty() ? point.y()
                : mapColumnY(point.x(), point.y(), true);
        final int segment = segment(targetRows, rowY);
        final double sourceY = inverseRows(rowY, segment);
        final double sourceCenter = interpolate(
                sourceCenters, sourceRows, sourceY, segment);
        final double targetCenter = interpolate(
                targetCenters, sourceRows, sourceY, segment);
        final double sourceWidth = interpolate(
                sourceWidths, sourceRows, sourceY, segment);
        final double targetWidth = interpolate(
                targetWidths, sourceRows, sourceY, segment);
        final double sourceX = sourceCenter
                + (sourceWidth / targetWidth) * (point.x() - targetCenter);
        return new Point2D(sourceX, sourceY);
    }

    /**
     * Maps a connected preview-pixel path, sampling long segments at one
     * source pixel and subdividing further when the mapped curve bends.
     *
     * <p>For a closed path, the returned list does not repeat its first point.
     * Exactly straight mapped segments are kept as their endpoints.</p>
     */
    public List<Point2D> mapPath(
            final List<Point2D> path, final boolean closed) {
        final List<Point2D> supplied = Objects.requireNonNull(path, "path");
        if (supplied.size() > MAXIMUM_PATH_SAMPLES) {
            throw new IllegalArgumentException(
                    "Path has too many input points to map safely");
        }
        final ArrayList<Point2D> input = new ArrayList<>(supplied);
        input.forEach(point -> Objects.requireNonNull(point, "path point"));
        if (closed && input.size() > 1
                && samePoint(input.get(0), input.get(input.size() - 1))) {
            input.remove(input.size() - 1);
        }
        if (closed && input.size() < 3) {
            throw new IllegalArgumentException(
                    "A closed path requires at least three distinct points");
        }
        if (input.isEmpty()) {
            return List.of();
        }
        if (!closed && input.size() == 1) {
            return List.of(apply(input.get(0)));
        }

        final ArrayList<Point2D> output = new ArrayList<>();
        final int[] sampleCount = {0};
        final int segmentCount = closed ? input.size() : input.size() - 1;
        for (int index = 0; index < segmentCount; index++) {
            final Point2D start = input.get(index);
            final Point2D end = input.get((index + 1) % input.size());
            final List<Point2D> mapped = mapPathSegment(
                    start, end, sampleCount);
            if (index == 0) {
                output.add(mapped.get(0));
            }
            final int endpoint = mapped.size() - 1;
            for (int mappedIndex = 1; mappedIndex <= endpoint;
                    mappedIndex++) {
                if (closed && index == segmentCount - 1
                        && mappedIndex == endpoint) {
                    continue;
                }
                final Point2D point = mapped.get(mappedIndex);
                if (!samePoint(point, output.get(output.size() - 1))) {
                    output.add(point);
                }
            }
        }
        return List.copyOf(output);
    }

    private List<Point2D> mapPathSegment(
            final Point2D start,
            final Point2D end,
            final int[] sampleCount) {
        final double deltaX = end.x() - start.x();
        final double deltaY = end.y() - start.y();
        final double length = Math.hypot(deltaX, deltaY);
        if (!Double.isFinite(length)
                || length > MAXIMUM_PATH_SAMPLES) {
            throw new IllegalArgumentException(
                    "Path segment exceeds the bounded sampling length");
        }
        final int baseSteps = Math.max(1, (int) Math.ceil(length));
        final double[] parameters = new double[baseSteps + bands.size() + 2];
        int parameterCount = 0;
        parameters[parameterCount++] = 0.0;
        for (int step = 1; step <= baseSteps; step++) {
            parameters[parameterCount++] = (double) step / baseSteps;
        }
        if (deltaY != 0.0) {
            for (final Band band : bands) {
                final double parameter = (band.sourceY() - start.y())
                        / deltaY;
                if (parameter > 0.0 && parameter < 1.0) {
                    parameters[parameterCount++] = parameter;
                }
            }
        }
        Arrays.sort(parameters, 0, parameterCount);

        final ArrayList<Point2D> mapped = new ArrayList<>(parameterCount);
        double previousParameter = parameters[0];
        Point2D previousMapped = mapAt(start, end, previousParameter,
                sampleCount);
        mapped.add(previousMapped);
        for (int index = 1; index < parameterCount; index++) {
            final double parameter = parameters[index];
            if (parameter <= previousParameter) {
                continue;
            }
            final Point2D mappedEnd = mapAt(
                    start, end, parameter, sampleCount);
            appendAdaptivePathSegment(start, end,
                    previousParameter, parameter,
                    previousMapped, mappedEnd, 0, mapped, sampleCount);
            previousParameter = parameter;
            previousMapped = mappedEnd;
        }

        if (mapped.size() <= 2 || isStraight(mapped)) {
            return List.of(mapped.get(0), mapped.get(mapped.size() - 1));
        }
        return List.copyOf(mapped);
    }

    private void appendAdaptivePathSegment(
            final Point2D sourceStart,
            final Point2D sourceEnd,
            final double startParameter,
            final double endParameter,
            final Point2D mappedStart,
            final Point2D mappedEnd,
            final int depth,
            final List<Point2D> mapped,
            final int[] sampleCount) {
        final double interval = endParameter - startParameter;
        final double quarterParameter = startParameter + interval * 0.25;
        final double middleParameter = startParameter + interval * 0.5;
        final double threeQuarterParameter = startParameter + interval * 0.75;
        final Point2D mappedQuarter = mapAt(sourceStart, sourceEnd,
                quarterParameter, sampleCount);
        final Point2D mappedMiddle = mapAt(sourceStart, sourceEnd,
                middleParameter, sampleCount);
        final Point2D mappedThreeQuarter = mapAt(sourceStart, sourceEnd,
                threeQuarterParameter, sampleCount);
        final double maximumError = Math.max(
                distanceToSegment(mappedQuarter, mappedStart, mappedEnd),
                Math.max(distanceToSegment(mappedMiddle, mappedStart, mappedEnd),
                        distanceToSegment(
                                mappedThreeQuarter, mappedStart, mappedEnd)));
        if (maximumError <= PATH_CHORD_ERROR_PIXELS) {
            mapped.add(mappedEnd);
            return;
        }
        if (depth >= MAXIMUM_PATH_SUBDIVISION_DEPTH) {
            throw new IllegalArgumentException(
                    "Path transform exceeded its bounded chord-error refinement");
        }
        appendAdaptivePathSegment(sourceStart, sourceEnd,
                startParameter, middleParameter,
                mappedStart, mappedMiddle, depth + 1, mapped, sampleCount);
        appendAdaptivePathSegment(sourceStart, sourceEnd,
                middleParameter, endParameter,
                mappedMiddle, mappedEnd, depth + 1, mapped, sampleCount);
    }

    private Point2D mapAt(
            final Point2D start,
            final Point2D end,
            final double parameter,
            final int[] sampleCount) {
        if (++sampleCount[0] > MAXIMUM_PATH_SAMPLES) {
            throw new IllegalArgumentException(
                    "Path exceeded the bounded transform sample count");
        }
        return apply(new Point2D(
                start.x() + parameter * (end.x() - start.x()),
                start.y() + parameter * (end.y() - start.y())));
    }

    private static boolean isStraight(final List<Point2D> points) {
        final Point2D start = points.get(0);
        final Point2D end = points.get(points.size() - 1);
        for (int index = 1; index < points.size() - 1; index++) {
            if (distanceToSegment(points.get(index), start, end)
                    > STRAIGHT_PATH_TOLERANCE_PIXELS) {
                return false;
            }
        }
        return true;
    }

    private static boolean samePoint(
            final Point2D first, final Point2D second) {
        return first.x() == second.x() && first.y() == second.y();
    }

    private static double distanceToSegment(
            final Point2D point,
            final Point2D start,
            final Point2D end) {
        final double deltaX = end.x() - start.x();
        final double deltaY = end.y() - start.y();
        final double lengthSquared = deltaX * deltaX + deltaY * deltaY;
        if (lengthSquared == 0.0) {
            return Math.hypot(point.x() - start.x(), point.y() - start.y());
        }
        final double projection = Math.max(0.0, Math.min(1.0,
                ((point.x() - start.x()) * deltaX
                        + (point.y() - start.y()) * deltaY) / lengthSquared));
        return Math.hypot(point.x() - (start.x() + projection * deltaX),
                point.y() - (start.y() + projection * deltaY));
    }

    private double mapRows(final double y, final int segment) {
        if (y < sourceRows[0]) {
            return y + (targetRows[0] - sourceRows[0]);
        }
        final int last = sourceRows.length - 1;
        if (y > sourceRows[last]) {
            return y + (targetRows[last] - sourceRows[last]);
        }
        return interpolate(targetRows, sourceRows, y, segment);
    }

    private double inverseRows(final double y, final int segment) {
        if (y < targetRows[0]) {
            return y - (targetRows[0] - sourceRows[0]);
        }
        final int last = targetRows.length - 1;
        if (y > targetRows[last]) {
            return y - (targetRows[last] - sourceRows[last]);
        }
        return interpolate(sourceRows, targetRows, y, segment);
    }

    /** Returns the left knot index, or an endpoint marker for a translation tail. */
    private static int segment(final double[] knots, final double value) {
        if (value < knots[0]) {
            return -1;
        }
        final int last = knots.length - 1;
        if (value > knots[last]) {
            return last;
        }
        final int found = Arrays.binarySearch(knots, value);
        if (found >= 0) {
            return Math.min(found, last - 1);
        }
        return -found - 2;
    }

    /** Linear interpolation between knots, with endpoint values in the tails. */
    private static double interpolate(
            final double[] values,
            final double[] domain,
            final double coordinate,
            final int segment) {
        if (segment < 0) {
            return values[0];
        }
        final int last = values.length - 1;
        if (segment >= last) {
            return values[last];
        }
        final double fraction = (coordinate - domain[segment])
                / (domain[segment + 1] - domain[segment]);
        return values[segment]
                + fraction * (values[segment + 1] - values[segment]);
    }

    private double mapColumnY(
            final double x, final double y, final boolean inverse) {
        final double[] domain = inverse ? columnTargetRows[0]
                : columnSourceRows[0];
        final double[] range = inverse ? columnSourceRows[0]
                : columnTargetRows[0];
        final int lastColumn = columnXs.length - 1;
        if (columnXs.length == 1 || x <= columnXs[0]) {
            return mapPiecewiseY(domain, range, y);
        }
        if (x >= columnXs[lastColumn]) {
            final double[] lastDomain = inverse
                    ? columnTargetRows[lastColumn]
                    : columnSourceRows[lastColumn];
            final double[] lastRange = inverse
                    ? columnSourceRows[lastColumn]
                    : columnTargetRows[lastColumn];
            return mapPiecewiseY(lastDomain, lastRange, y);
        }

        final int columnSegment = segment(columnXs, x);
        final double fraction = (x - columnXs[columnSegment])
                / (columnXs[columnSegment + 1] - columnXs[columnSegment]);
        for (int knot = 0; knot < COLUMN_KNOT_COUNT - 1; knot++) {
            final double domainStart = interpolateColumnKnot(
                    inverse, true, columnSegment, knot, fraction);
            final double domainEnd = interpolateColumnKnot(
                    inverse, true, columnSegment, knot + 1, fraction);
            final double rangeStart = interpolateColumnKnot(
                    inverse, false, columnSegment, knot, fraction);
            final double rangeEnd = interpolateColumnKnot(
                    inverse, false, columnSegment, knot + 1, fraction);
            if (y <= domainEnd) {
                if (y < domainStart) {
                    break;
                }
                final double ratio = (y - domainStart)
                        / (domainEnd - domainStart);
                return rangeStart + ratio * (rangeEnd - rangeStart);
            }
        }
        final double domainLast = interpolateColumnKnot(
                inverse, true, columnSegment, COLUMN_KNOT_COUNT - 1,
                fraction);
        final double rangeLast = interpolateColumnKnot(
                inverse, false, columnSegment, COLUMN_KNOT_COUNT - 1,
                fraction);
        final double domainFirst = interpolateColumnKnot(
                inverse, true, columnSegment, 0, fraction);
        final double rangeFirst = interpolateColumnKnot(
                inverse, false, columnSegment, 0, fraction);
        if (y < domainFirst) {
            return y + (rangeFirst - domainFirst);
        }
        return y + (rangeLast - domainLast);
    }

    private double interpolateColumnKnot(
            final boolean inverse,
            final boolean domain,
            final int segment,
            final int knot,
            final double fraction) {
        final double[][] values;
        if (domain) {
            values = inverse ? columnTargetRows : columnSourceRows;
        } else {
            values = inverse ? columnSourceRows : columnTargetRows;
        }
        return values[segment][knot] + fraction
                * (values[segment + 1][knot] - values[segment][knot]);
    }

    private static double mapPiecewiseY(
            final double[] domain, final double[] range, final double y) {
        if (y < domain[0]) {
            return y + (range[0] - domain[0]);
        }
        final int last = domain.length - 1;
        if (y > domain[last]) {
            return y + (range[last] - domain[last]);
        }
        final int segment = segment(domain, y);
        return interpolate(range, domain, y, segment);
    }

    private void validateBands() {
        final double maximumWidth = Math.max(1.0, 16.0 * previewWidth);
        for (int index = 0; index < bands.size(); index++) {
            final Band band = Objects.requireNonNull(
                    bands.get(index), "bands[" + index + "]");
            sourceRows[index] = band.sourceY();
            targetRows[index] = band.targetY();
            sourceCenters[index] = band.sourceCenterX();
            targetCenters[index] = band.targetCenterX();
            sourceWidths[index] = band.sourceWidth();
            targetWidths[index] = band.targetWidth();
            if (band.sourceY() < 0.0 || band.sourceY() > previewHeight - 1.0
                    || band.targetY() < 0.0
                    || band.targetY() > previewHeight - 1.0) {
                throw new IllegalArgumentException(
                        "Band rows must lie within the preview height");
            }
            requireRange(band.sourceCenterX(), -2.0 * previewWidth,
                    3.0 * previewWidth, "sourceCenterX");
            requireRange(band.targetCenterX(), -2.0 * previewWidth,
                    3.0 * previewWidth, "targetCenterX");
            requireRange(band.sourceWidth(), MINIMUM_WIDTH, maximumWidth,
                    "sourceWidth");
            requireRange(band.targetWidth(), MINIMUM_WIDTH, maximumWidth,
                    "targetWidth");
            if (index > 0) {
                requireSeparated(sourceRows[index - 1], sourceRows[index],
                        "sourceY");
                requireSeparated(targetRows[index - 1], targetRows[index],
                        "targetY");
            }
        }
    }

    private void validateColumns() {
        for (int index = 0; index < columns.size(); index++) {
            final Column column = Objects.requireNonNull(
                    columns.get(index), "columns[" + index + "]");
            columnXs[index] = column.x();
            requireRange(column.x(), -2.0 * previewWidth,
                    3.0 * previewWidth, "column x");
            if (index > 0) {
                requireSeparated(columnXs[index - 1], columnXs[index],
                        "column x");
            }
            for (int knot = 0; knot < COLUMN_KNOT_COUNT; knot++) {
                final double sourceY = column.sourceY().get(knot);
                final double targetY = column.targetY().get(knot);
                requireRange(sourceY, -2.0 * previewHeight,
                        3.0 * previewHeight, "column sourceY");
                requireRange(targetY, -2.0 * previewHeight,
                        3.0 * previewHeight, "column targetY");
                columnSourceRows[index][knot] = sourceY;
                columnTargetRows[index][knot] = targetY;
            }
        }
    }

    private String contentHash() {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(
                    "SHA-256 is required by the Java runtime", impossible);
        }
        updateString(digest, ALGORITHM_REVISION);
        updateInt(digest, previewWidth);
        updateInt(digest, previewHeight);
        updateInt(digest, bands.size());
        for (final Band band : bands) {
            updateDouble(digest, band.sourceY());
            updateDouble(digest, band.sourceCenterX());
            updateDouble(digest, band.sourceWidth());
            updateDouble(digest, band.targetY());
            updateDouble(digest, band.targetCenterX());
            updateDouble(digest, band.targetWidth());
        }
        updateInt(digest, columns.size());
        for (final Column column : columns) {
            updateDouble(digest, column.x());
            for (final double value : column.sourceY()) {
                updateDouble(digest, value);
            }
            for (final double value : column.targetY()) {
                updateDouble(digest, value);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void updateString(
            final MessageDigest digest, final String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        updateInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static void updateInt(final MessageDigest digest, final int value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }

    private static void updateDouble(
            final MessageDigest digest, final double value) {
        digest.update(ByteBuffer.allocate(Double.BYTES)
                .putLong(Double.doubleToLongBits(value)).array());
    }

    private static List<Double> canonicalKnots(
            final List<Double> values, final String name) {
        final List<Double> copy = List.copyOf(
                Objects.requireNonNull(values, name));
        for (int index = 0; index < copy.size(); index++) {
            final Double value = Objects.requireNonNull(
                    copy.get(index), name + "[" + index + "]");
            canonicalFinite(value.doubleValue(), name + "[" + index + "]");
        }
        return copy.stream().map(value -> value == 0.0 ? 0.0 : value).toList();
    }

    private static void requireStrictlyIncreasing(
            final List<Double> values, final String name) {
        for (int index = 1; index < values.size(); index++) {
            requireSeparated(values.get(index - 1), values.get(index), name);
        }
    }

    private static void requireSeparated(
            final double previous, final double current, final String name) {
        if (current - previous < MINIMUM_KNOT_SEPARATION) {
            throw new IllegalArgumentException(name
                    + " values must be strictly increasing and separated by at least "
                    + MINIMUM_KNOT_SEPARATION);
        }
    }

    private static void requireRange(
            final double value,
            final double minimum,
            final double maximum,
            final String name) {
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(
                    name + " lies outside the supported preview range");
        }
    }

    private static double canonicalFinite(
            final double value, final String name) {
        if (!Double.isFinite(value)
                || Math.abs(value) > MAXIMUM_ABSOLUTE_COORDINATE) {
            throw new IllegalArgumentException(
                    name + " must be finite and within supported coordinates");
        }
        return value == 0.0 ? 0.0 : value;
    }

    @Override
    public boolean equals(final Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof StackedPieceTransform2D transform)) {
            return false;
        }
        return previewWidth == transform.previewWidth
                && previewHeight == transform.previewHeight
                && bands.equals(transform.bands)
                && columns.equals(transform.columns);
    }

    @Override
    public int hashCode() {
        return Objects.hash(previewWidth, previewHeight, bands, columns);
    }
}
