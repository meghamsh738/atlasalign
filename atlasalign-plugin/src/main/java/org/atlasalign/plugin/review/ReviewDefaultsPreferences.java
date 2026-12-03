package org.atlasalign.plugin.review;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.prefs.Preferences;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.core.SourceImageMetadata;

/** User-approved reusable region and export-control defaults. */
final class ReviewDefaultsPreferences {

    static final List<String> QUICK_REGION_ACRONYMS = List.of(
            "DG", "HPF", "CTX");

    private static final String KEY_SAVED = "saved";
    private static final String KEY_REGIONS = "regions";
    private static final String KEY_CHANNEL_COUNT = "channel-count";
    private static final String KEY_CHANNEL_SCHEMA = "channel-schema";
    private static final String KEY_CHANNELS = "channels";
    private static final String KEY_COMBINED_UNION = "combined-union";
    private static final String KEY_FULL_SOURCE_MASK = "full-source-mask";
    private static final String KEY_MASKED_IMAGE = "masked-image";
    private static final String KEY_AUTOMATIC_ROI_NAMES =
            "automatic-roi-names";

    private final Preferences preferences;

    ReviewDefaultsPreferences(final Preferences preferences) {
        this.preferences = Objects.requireNonNull(
                preferences, "preferences");
    }

    static ReviewDefaultsPreferences user() {
        return new ReviewDefaultsPreferences(Preferences.userNodeForPackage(
                ReviewDefaultsPreferences.class).node("saved-review-defaults"));
    }

    Snapshot load() {
        if (!preferences.getBoolean(KEY_SAVED, false)) {
            return Snapshot.empty();
        }
        final List<String> regions = parseRegions(
                preferences.get(KEY_REGIONS, ""));
        final int channelCount = preferences.getInt(KEY_CHANNEL_COUNT, 0);
        final String channelSchema = preferences.get(KEY_CHANNEL_SCHEMA, "");
        final List<Integer> channels = parseChannels(
                preferences.get(KEY_CHANNELS, ""), channelCount);
        return new Snapshot(true, regions, channelCount, channelSchema,
                channels,
                preferences.getBoolean(KEY_COMBINED_UNION, false),
                preferences.getBoolean(KEY_FULL_SOURCE_MASK, false),
                preferences.getBoolean(KEY_MASKED_IMAGE, false),
                preferences.getBoolean(KEY_AUTOMATIC_ROI_NAMES, true));
    }

    void save(
            final SourceImageMetadata metadata,
            final List<Integer> selectedChannels,
            final List<String> regionAcronyms,
            final boolean combinedUnion,
            final boolean fullSourceMask,
            final boolean maskedImage) {
        store(metadata, selectedChannels, regionAcronyms, combinedUnion,
                fullSourceMask, maskedImage, load().automaticRoiNames());
    }

    void saveRoiEditorDefaults(
            final SourceImageMetadata metadata,
            final List<Integer> selectedChannels,
            final List<String> guideRegionAcronyms,
            final boolean combinedUnion,
            final boolean automaticRoiNames) {
        final Snapshot previous = load();
        final List<String> providedRegions = List.copyOf(Objects.requireNonNull(
                guideRegionAcronyms, "guideRegionAcronyms"));
        final List<String> regions = providedRegions.isEmpty()
                ? previous.regionAcronyms()
                : validatedRegions(providedRegions);
        store(metadata, selectedChannels, regions, combinedUnion,
                previous.fullSourceMask(), previous.maskedImage(),
                automaticRoiNames);
    }

    private void store(
            final SourceImageMetadata metadata,
            final List<Integer> selectedChannels,
            final List<String> regionAcronyms,
            final boolean combinedUnion,
            final boolean fullSourceMask,
            final boolean maskedImage,
            final boolean automaticRoiNames) {
        final SourceImageMetadata source = Objects.requireNonNull(
                metadata, "metadata");
        final List<Integer> channels = validatedChannels(
                selectedChannels, source.channels());
        final List<String> regions = validatedRegions(regionAcronyms);
        preferences.putBoolean(KEY_SAVED, true);
        preferences.put(KEY_REGIONS, String.join("\n", regions));
        preferences.putInt(KEY_CHANNEL_COUNT, source.channels());
        preferences.put(KEY_CHANNEL_SCHEMA, channelSchema(source));
        preferences.put(KEY_CHANNELS, channels.stream()
                .map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
        preferences.putBoolean(KEY_COMBINED_UNION, combinedUnion);
        preferences.putBoolean(KEY_FULL_SOURCE_MASK, fullSourceMask);
        preferences.putBoolean(KEY_MASKED_IMAGE, maskedImage);
        preferences.putBoolean(KEY_AUTOMATIC_ROI_NAMES, automaticRoiNames);
    }

    void reset() {
        for (final String key : List.of(KEY_SAVED, KEY_REGIONS,
                KEY_CHANNEL_COUNT, KEY_CHANNEL_SCHEMA, KEY_CHANNELS,
                KEY_COMBINED_UNION, KEY_FULL_SOURCE_MASK, KEY_MASKED_IMAGE,
                KEY_AUTOMATIC_ROI_NAMES)) {
            preferences.remove(key);
        }
    }

    record Snapshot(
            boolean saved,
            List<String> regionAcronyms,
            int channelCount,
            String channelSchema,
            List<Integer> channels,
            boolean combinedUnion,
            boolean fullSourceMask,
            boolean maskedImage,
            boolean automaticRoiNames) {
        Snapshot {
            regionAcronyms = List.copyOf(regionAcronyms);
            channelSchema = Objects.requireNonNull(channelSchema,
                    "channelSchema");
            channels = List.copyOf(channels);
        }

        static Snapshot empty() {
            return new Snapshot(false, List.of(), 0, "", List.of(),
                    false, false, false, true);
        }

        Optional<List<Integer>> compatibleChannels(
                final SourceImageMetadata metadata) {
            final SourceImageMetadata checked = Objects.requireNonNull(
                    metadata, "metadata");
            if (!saved || channelCount != checked.channels()
                    || !channelSchema.equals(
                            ReviewDefaultsPreferences.channelSchema(checked))
                    || channels.isEmpty()) {
                return Optional.empty();
            }
            try {
                return Optional.of(validatedChannels(
                        channels, checked.channels()));
            } catch (final IllegalArgumentException ignored) {
                return Optional.empty();
            }
        }

        ExportSelection selectionFor(
                final SourceImageMetadata metadata,
                final ExportSelection current) {
            final ExportSelection baseline = Objects.requireNonNull(
                    current, "current");
            return compatibleChannels(metadata)
                    .map(channels -> new ExportSelection(channels,
                            baseline.slice(), baseline.frame()))
                    .orElse(baseline);
        }

        ExportSelection selectionForNewReview(
                final SourceImageMetadata metadata,
                final ExportSelection current,
                final boolean explicitSelection) {
            return explicitSelection ? Objects.requireNonNull(current,
                    "current") : selectionFor(metadata, current);
        }
    }

    private static List<String> parseRegions(final String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        final List<String> regions = new ArrayList<>();
        for (final String line : value.split("\\R")) {
            final String region = line.trim();
            if (!region.isEmpty() && regions.stream().noneMatch(existing ->
                    existing.equalsIgnoreCase(region))) {
                regions.add(region);
            }
        }
        return List.copyOf(regions);
    }

    private static List<Integer> parseChannels(
            final String value,
            final int channelCount) {
        if (value == null || value.isBlank() || channelCount <= 0) {
            return List.of();
        }
        try {
            return validatedChannels(java.util.Arrays.stream(value.split(","))
                    .map(String::trim).map(Integer::parseInt).toList(),
                    channelCount);
        } catch (final IllegalArgumentException error) {
            return List.of();
        }
    }

    private static List<Integer> validatedChannels(
            final List<Integer> selectedChannels,
            final int channelCount) {
        final List<Integer> checked = List.copyOf(Objects.requireNonNull(
                selectedChannels, "selectedChannels"));
        if (checked.isEmpty() || checked.stream().anyMatch(channel ->
                channel == null || channel <= 0 || channel > channelCount)
                || checked.stream().distinct().count() != checked.size()
                || !checked.equals(checked.stream().sorted().toList())) {
            throw new IllegalArgumentException(
                    "Select ascending, distinct source channels before saving defaults");
        }
        return checked;
    }

    private static List<String> validatedRegions(
            final List<String> regionAcronyms) {
        final List<String> checked = new ArrayList<>();
        for (final String value : Objects.requireNonNull(regionAcronyms,
                "regionAcronyms")) {
            final String acronym = Objects.requireNonNull(value,
                    "regionAcronym").trim();
            if (acronym.isEmpty()) {
                throw new IllegalArgumentException(
                        "Region acronyms must not be blank");
            }
            if (checked.stream().noneMatch(existing ->
                    existing.equalsIgnoreCase(acronym))) {
                checked.add(acronym);
            }
        }
        return List.copyOf(checked);
    }

    private static String channelSchema(
            final SourceImageMetadata metadata) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(ByteBuffer.allocate(Integer.BYTES)
                    .putInt(metadata.channels()).array());
            for (final String label : metadata.channelLabels()) {
                final byte[] bytes = label.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES)
                        .putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
