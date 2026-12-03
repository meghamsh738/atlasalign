package org.atlasalign.plugin.analysis;

import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.core.CalibrationFieldStatus;
import org.atlasalign.core.CalibrationMetadata;
import org.atlasalign.core.SourceImageMetadata;

/** Immutable, display-only description of captured image axes and calibration. */
public record ImageInputSummary(String sourceTitle, String dimensions, String modeAndRange,
        String channelMapping, String roiScope, String physicalScale, String zSpacingEvidence,
        String calibrationTooltip) {
    public ImageInputSummary {
        Objects.requireNonNull(sourceTitle);
        Objects.requireNonNull(dimensions);
        Objects.requireNonNull(modeAndRange);
        Objects.requireNonNull(channelMapping);
        Objects.requireNonNull(roiScope);
        Objects.requireNonNull(physicalScale);
        Objects.requireNonNull(zSpacingEvidence);
        Objects.requireNonNull(calibrationTooltip);
    }

    /** Format captured source axes without treating channel labels as marker identities. */
    public static String dimensions(final SourceImageMetadata metadata) {
        Objects.requireNonNull(metadata);
        return dimensions(metadata.width(), metadata.height(), metadata.channels(), metadata.slices(),
                metadata.frames(), metadata.bitDepth());
    }

    /** Format already-captured dimensions without reading, hashing, or modifying an image. */
    public static String dimensions(final int width, final int height, final int channels,
            final int slices, final int frames, final int bitDepth) {
        return width + " × " + height + " px · "
                + channels + (channels == 1 ? " channel" : " channels") + " · "
                + slices + (slices == 1 ? " depth plane (Z)" : " depth planes (Z)") + " · "
                + frames + (frames == 1 ? " time point" : " time points") + " · "
                + bitDepth + "-bit";
    }

    /**
     * Display only the image metadata values and their physical-unit availability.
     * This method never claims that acquisition scale or section spacing was checked.
     */
    public static String physicalScale(final CalibrationMetadata calibration) {
        Objects.requireNonNull(calibration);
        final String unit = calibration.canonicalSpatialUnit().orElse(null);
        if (unit == null) return "Physical pixel size: unknown · measurements stay in pixels";
        final String x = axis(calibration.pixelWidth(), calibration.pixelWidthStatus(), unit, "px");
        final String y = axis(calibration.pixelHeight(), calibration.pixelHeightStatus(), unit, "px");
        if (calibration.pixelWidthStatus() != CalibrationFieldStatus.VALID
                || calibration.pixelHeightStatus() != CalibrationFieldStatus.VALID) {
            return "Physical pixel size: incomplete · X " + x + " · Y " + y + " · area measurements unavailable";
        }
        return "Physical pixel size from image metadata: X " + x + " · Y " + y;
    }

    /** Exact source calibration values and field validity for a display tooltip. */
    public static String calibrationTooltip(final CalibrationMetadata calibration) {
        return calibrationTooltip(calibration, "");
    }

    /** Exact source calibration values, field validity, and saved Z-spacing evidence for a tooltip. */
    public static String calibrationTooltip(final CalibrationMetadata calibration, final String zSpacingEvidence) {
        Objects.requireNonNull(calibration);
        return exactCalibration(calibration, zSpacingEvidence);
    }

    public static ImageInputSummary from(final AnalysisJob job) {
        Objects.requireNonNull(job);
        final SourceImageMetadata metadata = job.source().metadata();
        final AnalysisSelection selection = job.selection();
        final String channels = selection.channels().stream().map(channel -> {
            final String sourceLabel = metadata.channelLabels().get(channel.sourceChannel() - 1);
            final String sourceIdentity = sourceLabel == null || sourceLabel.isBlank()
                    ? "C" + channel.sourceChannel()
                    : "C" + channel.sourceChannel() + " [" + sourceLabel + "]";
            return sourceIdentity + " → " + channel.marker();
        }).collect(Collectors.joining(" · "));
        final String mode = switch (selection.mode()) {
            case PLANE_2D -> "Single plane (2D)";
            case PROJECTION_2D -> "Already-created projection (2D)";
            case STACK_3D -> "Raw Z stack (3D)";
        };
        final String zEvidence = job.hasVerifiedZSpacing()
                ? "Z spacing: checked against acquisition metadata"
                : "Z spacing: not verified against acquisition metadata";
        return new ImageInputSummary(job.sourceTitle(), dimensions(metadata),
                mode + " · source Z " + selection.firstSlice() + "–" + selection.lastSlice()
                        + " · source T " + selection.frame(),
                channels, job.regions().size() + " captured ROI(s) · section " + job.sectionId(),
                physicalScale(metadata.calibration()), zEvidence, calibrationTooltip(metadata.calibration(), job.zSpacingEvidence()));
    }

    private static String axis(final double value, final CalibrationFieldStatus valueStatus,
            final String unit, final String denominator) {
        if (unit == null) return "unknown";
        if (valueStatus != CalibrationFieldStatus.VALID) {
            return "unavailable";
        }
        return String.format(Locale.ROOT, "%.4g %s/%s", value, unit, denominator);
    }

    private static String exactCalibration(final CalibrationMetadata calibration, final String evidence) {
        return "Full source calibration values (unchanged): X=" + Double.toString(calibration.pixelWidth())
                + ", Y=" + Double.toString(calibration.pixelHeight()) + ", Z=" + Double.toString(calibration.pixelDepth())
                + " " + calibration.spatialUnit() + "; field status X=" + calibration.pixelWidthStatus()
                + ", Y=" + calibration.pixelHeightStatus() + ", Z=" + calibration.pixelDepthStatus()
                + ", unit=" + calibration.spatialUnitStatus() + ". Z acquisition evidence: "
                + (evidence == null || evidence.isBlank() ? "not recorded" : evidence);
    }
}
