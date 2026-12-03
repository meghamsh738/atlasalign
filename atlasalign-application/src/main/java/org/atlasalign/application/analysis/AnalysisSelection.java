package org.atlasalign.application.analysis;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.atlasalign.core.SourceImageMetadata;

/** Explicit analysis axes; source indices are one-based, channel order is intentional. */
public record AnalysisSelection(Mode mode, List<Channel> channels,
        int firstSlice, int lastSlice, int frame) {
    public enum Mode {
        PLANE_2D("Single plane · 2D"),
        PROJECTION_2D("Existing projection · 2D"),
        STACK_3D("Raw stack · 3D");
        private final String label;
        Mode(final String label) { this.label = label; }
        @Override public String toString() { return label; }
    }
    public record Channel(int sourceChannel, String marker) {
        public Channel {
            if (sourceChannel < 1) throw new IllegalArgumentException("Source channel must be positive");
            marker = Objects.requireNonNull(marker, "marker").trim();
            if (marker.isEmpty()) throw new IllegalArgumentException("Name each selected channel's marker or signal");
        }
    }
    public AnalysisSelection {
        Objects.requireNonNull(mode, "mode");
        channels = List.copyOf(channels);
        if (channels.isEmpty()) throw new IllegalArgumentException("Select at least one analysis channel");
        final var unique = new HashSet<Integer>();
        for (final Channel channel : channels) {
            if (!unique.add(channel.sourceChannel())) throw new IllegalArgumentException("Analysis channels must be distinct");
        }
        if (firstSlice < 1 || lastSlice < firstSlice || frame < 1)
            throw new IllegalArgumentException("Choose a valid source Z range and time point");
        if (mode != Mode.STACK_3D && firstSlice != lastSlice)
            throw new IllegalArgumentException("A 2D input contains one source plane; generate a projection separately first");
        if (mode == Mode.STACK_3D && firstSlice == lastSlice)
            throw new IllegalArgumentException("True 3D analysis requires at least two actual source Z planes");
    }
    public int slices() { return lastSlice - firstSlice + 1; }
    public void validateAgainst(final SourceImageMetadata source) {
        if (source.bitDepth() == 24) throw new IllegalArgumentException("Choose separate grayscale source channels for analysis");
        if (lastSlice > source.slices() || frame > source.frames()
                || channels.stream().anyMatch(c -> c.sourceChannel() > source.channels()))
            throw new IllegalArgumentException("Analysis indices exceed the source dimensions");
    }
}
