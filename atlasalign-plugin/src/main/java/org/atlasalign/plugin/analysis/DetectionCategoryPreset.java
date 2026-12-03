package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/** User-selected object categories bound to the exact object-classifier bytes. */
public record DetectionCategoryPreset(String schema, String objectModelSha256, List<String> categories) {
    public static final String SCHEMA = "atlasalign-detection-category-preset-v1";

    public DetectionCategoryPreset {
        if (!SCHEMA.equals(schema)) throw new IllegalArgumentException("Unsupported category preset");
        if (!Objects.requireNonNull(objectModelSha256).matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Category preset needs an object model hash");
        categories = Objects.requireNonNull(categories).stream().map(String::strip).filter(s -> !s.isEmpty()).distinct().sorted().toList();
        if (categories.isEmpty()) throw new IllegalArgumentException("Select one or more cell categories");
    }

    public static DetectionCategoryPreset forModel(DetectionPreset preset, List<String> categories) {
        if (preset.objectModel() == null) throw new IllegalArgumentException("Select an object-classification model first");
        return new DetectionCategoryPreset(SCHEMA, preset.objectModel().sha256(), categories);
    }

    public void verify(DetectionPreset preset) throws IOException {
        if (preset.objectModel() == null || !objectModelSha256.equals(preset.objectModel().sha256()))
            throw new IOException("This category preset belongs to a different object model. Open a compatible preset or select categories again.");
        preset.objectModel().verify();
    }
}
