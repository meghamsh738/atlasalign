package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import ij.gui.Roi;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.atlasalign.plugin.setup.RuntimeSettings;

/** Main user operations for supervised single-marker cell detection in native image coordinates. */
public final class CellsWorkflow {
    public enum Decision { AUTO, CELL, REJECT, UNSURE }

    public record Profile(String id, int version, String fingerprint, String name, String marker,
            boolean threeD, int markerChannel, int nuclearChannel, double minDiameter,
            double maxDiameter, boolean starter) {
        @Override public String toString() { return name + " · v" + version + (threeD ? " · 3D" : " · 2D"); }
    }

    /** Source X/Y in pixels, Z and originZ are absolute one-based source planes. */
    public record Example(String source, int id, double x, double y, int z, Decision decision,
            double[] features, byte[] crop, int originX, int originY, int originZ) {
        public Example {
            Objects.requireNonNull(source); Objects.requireNonNull(decision);
            features = features.clone(); crop = crop.clone();
        }
        @Override public double[] features() { return features.clone(); }
        @Override public byte[] crop() { return crop.clone(); }
    }

    /** Null body retains the predicted body; an empty replacement withholds measurements. */
    public record Edit(CellsEngine.Candidate cell, Decision decision, boolean skipBody, int[] body) {
        public Edit {
            Objects.requireNonNull(cell); Objects.requireNonNull(decision);
            if (body != null) body = body.clone();
        }
        @Override public int[] body() { return body == null ? null : body.clone(); }
    }

    private final CellsProfiles library;
    private final CellsStarter starterFiles;

    public CellsWorkflow() { this(RuntimeSettings.defaultRoot().resolve("cell-detectors")); }
    public CellsWorkflow(Path root) { library = new CellsProfiles(root); starterFiles = new CellsStarter(root, library); }

    public Profile starter() { return CellsStarter.profile(); }
    public List<Profile> profiles() throws IOException {
        var all = new ArrayList<Profile>();
        all.add(starter()); all.addAll(library.profiles());
        return List.copyOf(all);
    }
    public Profile importDetector(Path path) throws IOException {
        if (starterFiles.importIfStarter(path)) return starter();
        return library.importDetector(path);
    }
    public void exportDetector(Profile profile, Path path) throws IOException {
        if (profile.starter()) starterFiles.export(path);
        else library.exportDetector(profile, path);
    }
    public List<Example> examples(Profile profile) throws IOException {
        return profile.starter() ? starterFiles.examples() : library.examples(profile);
    }
    public Example example(ImagePlus image, CellsEngine.Settings settings, CellsEngine.Candidate cell,
            Decision decision) throws IOException {
        return library.example(image, settings, cell, decision);
    }
    public static CellsEngine.Model fitExamples(List<Example> examples) {
        var labelled = examples.stream().filter(e -> e.decision() == Decision.CELL || e.decision() == Decision.REJECT)
                .map(e -> new CellsEngine.TrainingExample(e.features(), e.decision() == Decision.CELL)).toList();
        return CellsEngine.fit(labelled);
    }
    public CellsEngine.Model fit(List<Example> examples) { return fitExamples(examples); }
    public Profile save(String name, String marker, ImagePlus image, CellsEngine.Settings settings,
            List<Example> examples, Profile previous) throws IOException {
        return library.save(name, marker, image, settings, examples, previous);
    }
    public void saveDraft(Path file, List<Example> examples) throws IOException { CellsProfiles.saveDraft(file, examples); }
    public List<Example> loadDraft(Path file) throws IOException { return CellsProfiles.loadDraft(file); }

    public List<CellsEngine.Candidate> predict(ImagePlus image, CellsEngine.Settings settings,
            Profile profile, BooleanSupplier cancelled) throws IOException {
        if (profile == null) return CellsEngine.propose(image, settings, cancelled);
        if (profile.starter()) return CellsStarter.predict(image, settings, cancelled);
        library.checkCompatibility(profile, image, settings);
        return CellsEngine.classify(CellsEngine.propose(image, settings, cancelled), library.model(profile));
    }
    public static List<CellsEngine.Candidate> inScope(ImagePlus image, AnalysisJob job, Roi roi,
            CellsEngine.Settings settings, List<CellsEngine.Candidate> cells, BooleanSupplier cancelled) {
        return CellsResults.inScope(image, job, roi, settings, cells, cancelled);
    }
    public Path analyse(Path parent, ImagePlus image, AnalysisJob job, Roi roi, CellsEngine.Settings settings,
            Profile profile, List<Edit> entries, int[] channels, BooleanSupplier cancelled) throws IOException {
        return CellsResults.write(parent, image, job, roi, settings, profile, entries, channels, cancelled);
    }
}
