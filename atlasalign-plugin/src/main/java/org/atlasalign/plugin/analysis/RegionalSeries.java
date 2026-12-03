package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;

/** Summed sampled counts and denominators. Never extrapolates to whole-brain cell totals. */
public final class RegionalSeries {
    private RegionalSeries() { }
    public record Section(AnalysisJob job, List<RegionalMeasurements.Result> regions, String sourceManifest) {
        public Section { Objects.requireNonNull(job); regions = List.copyOf(regions); Objects.requireNonNull(sourceManifest); }
    }
    public record Summary(String animalId, String region, String side, String mode, String inputRecipe, int measuredSections,
            int selectedSections, Long objects, long validSamples, Double areaMm2, Double volumeMm3,
            Double density, List<String> warnings) { public Summary { warnings = List.copyOf(warnings); } }
    public static Section load(Path directory) throws IOException {
        if (Files.size(directory.resolve("manifest.json")) > 64L * 1024 * 1024)
            throw new IOException("Regional result manifest is too large");
        final var manifest = AnalysisFiles.JSON.readTree(directory.resolve("manifest.json").toFile());
        if (!"atlasalign-analysis-results-v1".equals(manifest.path("schema").asText())) throw new IOException("Choose an AtlasAlign regional analysis result folder");
        final Set<String> verified = new HashSet<>();
        for (var artifact : manifest.path("artifacts")) {
            final String file = artifact.path("file").asText();
            if (file.isBlank() || !Path.of(file).getFileName().toString().equals(file)
                    || !verified.add(file)
                    || !AnalysisFiles.sha256(directory.resolve(file)).equals(artifact.path("sha256").asText()))
                throw new IOException("Regional result artifact changed: " + file);
        }
        if (!verified.containsAll(List.of("job.atlasalign-analysis.json", "regions.csv")))
            throw new IOException("Regional result is missing verified job or measurement artifacts");
        final var job = new AnalysisJobStore().load(directory.resolve("job.atlasalign-analysis.json"));
        if (!job.jobId().equals(manifest.path("jobId").asText()) || !job.source().pixelSha256().equals(manifest.path("sourcePixelSha256").asText()))
            throw new IOException("Result/job source identity mismatch");
        final var rows = new ArrayList<RegionalMeasurements.Result>();
        for (var row : manifest.path("regions")) rows.add(AnalysisFiles.JSON.treeToValue(row, RegionalMeasurements.Result.class));
        if (rows.size() != job.regions().size()) throw new IOException("Result ROI count does not match the saved job");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i); var roi = job.regions().get(i);
            if (!row.regionId().equals(roi.id()) || !row.regionName().equals(roi.name()) || !row.side().equals(roi.side().name()))
                throw new IOException("Result region identity does not match the saved job");
        }
        // The manifest is written after artifact hashing. Require its actual numerical
        // measurements to agree exactly with the already verified exported CSV.
        if (!AnalysisService.regionalCsv(job, rows).equals(Files.readString(directory.resolve("regions.csv"))))
            throw new IOException("Regional measurements disagree with the verified CSV; result not imported");
        return new Section(job, rows, directory.toAbsolutePath().resolve("manifest.json").toString());
    }
    public static List<Summary> summarize(List<Section> sections) {
        final Set<String> identities = new HashSet<>();
        final Map<String, List<Section>> animals = new TreeMap<>();
        for (var section : sections) {
            if (section.job().animalId().isBlank()) throw new IllegalArgumentException("Animal IDs are required for serial summaries");
            final String id = section.job().animalId() + "\0" + section.job().sectionId();
            if (!identities.add(id)) throw new IllegalArgumentException("Duplicate section for animal: " + section.job().animalId() + " / " + section.job().sectionId());
            animals.computeIfAbsent(section.job().animalId(), key -> new ArrayList<>()).add(section);
        }
        final List<Summary> result = new ArrayList<>();
        for (var animal : animals.entrySet()) {
            final Map<List<String>, List<RegionalMeasurements.Result>> grouped = new LinkedHashMap<>();
            for (var section : animal.getValue()) {
                final Set<List<String>> withinSection = new HashSet<>();
                for (var row : section.regions()) {
                    var key = List.of(row.regionName(), row.side(), section.job().selection().mode().name(), recipe(section.job()));
                    if (!withinSection.add(key)) throw new IllegalArgumentException("Two ROIs have the same region name and side in a section. Rename them before aggregation.");
                    grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
                }
            }
            for (var entry : grouped.entrySet()) {
                var key = entry.getKey(); var rows = entry.getValue(); final List<String> warnings = new ArrayList<>();
                long count = 0, pixels = 0; double area = 0, volume = 0;
                boolean knownCount = true, knownArea = true, knownVolume = true;
                for (var row : rows) {
                    pixels = Math.addExact(pixels, row.sampleCount());
                    if (row.objectCount() == null) knownCount = false; else count = Math.addExact(count, row.objectCount());
                    if (row.areaMm2() == null) knownArea = false; else area += row.areaMm2();
                    if (row.volumeMm3() == null) knownVolume = false; else volume += row.volumeMm3();
                    if (!row.overlappingRegionIds().isEmpty()) warnings.add("Overlapping custom/parent ROIs: this regional row is independent; do not sum it with other regions");
                }
                final boolean stack = key.get(2).equals(AnalysisSelection.Mode.STACK_3D.name());
                final Double denominator = stack ? knownVolume ? volume : null : knownArea ? area : null;
                if (!knownCount) warnings.add("One or more selected sections has no reviewed object count; total count/density unavailable");
                if (denominator == null) warnings.add("Physical calibration unavailable for one or more selected sections");
                if (rows.size() < animal.getValue().size()) warnings.add("Partial region coverage: some selected sections have no result for this region/mode");
                warnings.add("Sampled sections only. Spacing is not used to extrapolate cell totals.");
                result.add(new Summary(animal.getKey(), key.get(0), key.get(1), key.get(2), key.get(3), rows.size(), animal.getValue().size(),
                        knownCount ? count : null, pixels, stack || !knownArea ? null : area,
                        !stack || !knownVolume ? null : volume, knownCount && denominator != null && denominator > 0 ? count / denominator : null,
                        warnings.stream().distinct().toList()));
            }
        }
        return List.copyOf(result);
    }
    public static void writeCsv(Path path, List<Summary> rows) throws IOException {
        final Path target = path.toAbsolutePath(), temporary = Files.createTempFile(target.getParent(), ".serial-", ".csv");
        try (var out = Files.newBufferedWriter(temporary)) {
            out.write("animal_id,region,side,input_mode,input_recipe,measured_sections,selected_sections,objects,valid_samples,area_mm2,volume_mm3,objects_per_mm2_or_mm3,warnings\n");
            for (var r : rows) out.write(String.join(",", List.of(AnalysisFiles.csv(r.animalId()), AnalysisFiles.csv(r.region()),
                    AnalysisFiles.csv(r.side()), AnalysisFiles.csv(r.mode()), AnalysisFiles.csv(r.inputRecipe()), "" + r.measuredSections(), "" + r.selectedSections(),
                    AnalysisFiles.csv(r.objects()), "" + r.validSamples(), AnalysisFiles.csv(r.areaMm2()), AnalysisFiles.csv(r.volumeMm3()),
                    AnalysisFiles.csv(r.density()), AnalysisFiles.csv(String.join("; ", r.warnings())))) + "\n");
        } catch (IOException error) { Files.deleteIfExists(temporary); throw error; }
        try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        finally { Files.deleteIfExists(temporary); }
    }
    private static String recipe(AnalysisJob job) {
        String channels = job.selection().channels().stream().map(c -> "C" + c.sourceChannel() + ":" + c.marker()).collect(java.util.stream.Collectors.joining(" | "));
        var models = java.util.regex.Pattern.compile("(?:pixel|object)_model_sha256=(?:[a-f0-9]{64}|none)").matcher(job.objectProvenance());
        var ids = new ArrayList<String>(); while (models.find()) ids.add(models.group());
        // Older/imported centre records have no model binding; keep them separate from ilastik-derived counts.
        return channels + " · " + (ids.isEmpty() ? "Imported/manual centres or unmeasured objects" : String.join("; ", ids));
    }
}
