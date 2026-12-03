package org.atlasalign.plugin.analysis;

import ij.ImagePlus;
import ij.io.Opener;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.zip.*;
import org.atlasalign.plugin.setup.RuntimeSettings;

/** Replays the frozen, nuclear-supported confocal Iba1 detector on native planes. */
final class CellsStarter {
    private static final long MAX_EXAMPLE_ARCHIVE_BYTES = 272L * 1024 * 1024;
    private static final String CONFIG = "iba1-confocal.json";
    private static final String SCRIPT = "iba1_confocal.py";
    private static final String ID = "atlasalign-iba1-confocal";
    private static final CellsWorkflow.Profile PROFILE = new CellsWorkflow.Profile(ID, 1, fingerprint(),
            "Confocal Iba1", "Iba1", true, 2, 1, 4, 18, true);
    private final Path exampleFile;
    private final CellsProfiles library;

    CellsStarter(Path root, CellsProfiles library) {
        this.library = library;
        this.exampleFile = root.resolve("starter-examples.draft");
    }
    static CellsWorkflow.Profile profile() { return PROFILE; }

    private static byte[] resource(String name) throws IOException {
        try (var stream = CellsStarter.class.getResourceAsStream("cells/" + name)) {
            if (stream == null) throw new IOException("Missing confocal detector resource " + name);
            return stream.readAllBytes();
        }
    }
    private static String fingerprint() {
        try {
            var bytes = new ByteArrayOutputStream();
            bytes.write(resource(CONFIG));
            bytes.write(resource(SCRIPT));
            return AnalysisJobStore.hash(bytes.toByteArray());
        } catch (IOException ex) { throw new ExceptionInInitializerError(ex); }
    }

    List<CellsWorkflow.Example> examples() throws IOException {
        if (Files.isRegularFile(exampleFile)) return CellsProfiles.loadDraft(exampleFile);
        String field = System.getProperty("atlasalign.cellsStarterField", "");
        if (field.isBlank() || !Files.isRegularFile(Path.of(field))) return List.of();
        ImagePlus image = new Opener().openImage(field);
        if (image == null) throw new IOException("The approved confocal training field could not be opened.");
        try {
            var settings = new CellsEngine.Settings(2, 1, 1, image.getNSlices(), 1, PROFILE.minDiameter(), PROFILE.maxDiameter());
            var marks = List.of(new CellsEngine.Mark(1,79,97,12), new CellsEngine.Mark(2,102,223,22),
                    new CellsEngine.Mark(3,199,369,18), new CellsEngine.Mark(4,130,91,12));
            var examples = new ArrayList<CellsWorkflow.Example>();
            for (var c : CellsEngine.seededBodies(image, settings, marks, () -> false)) {
                examples.add(library.example(image, settings, c,
                        c.id() == 4 ? CellsWorkflow.Decision.UNSURE : CellsWorkflow.Decision.CELL));
            }
            return List.copyOf(examples);
        } finally { image.close(); }
    }

    void export(Path destination) throws IOException {
        List<CellsWorkflow.Example> approved = examples();
        if (approved.isEmpty()) throw new IOException("Install the approved training field or import a portable Confocal Iba1 detector before exporting.");
        var temp = Files.createTempDirectory("atlasalign-starter-export-");
        Path archive = Files.createTempFile(destination.toAbsolutePath().getParent(), ".confocal-", ".zip");
        try {
            var draft = temp.resolve("examples");
            CellsProfiles.saveDraft(draft, approved);
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry(ID)); zip.write(PROFILE.fingerprint().getBytes(java.nio.charset.StandardCharsets.UTF_8)); zip.closeEntry();
                zip.putNextEntry(new ZipEntry("approved-examples")); Files.copy(draft, zip); zip.closeEntry();
            }
            Files.move(archive, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(archive); AnalysisFiles.deleteOwnedTemporary(temp); }
    }

    boolean importIfStarter(Path source) throws IOException {
        try (var zip = new ZipFile(source.toFile())) {
            var identity = zip.getEntry(ID);
            if (identity == null) return false;
            try (var in = zip.getInputStream(identity)) {
                var hash = new String(in.readNBytes(65), java.nio.charset.StandardCharsets.UTF_8);
                if (!PROFILE.fingerprint().equals(hash)) throw new IOException("Unsupported Confocal Iba1 version.");
            }
            var entry = zip.getEntry("approved-examples");
            if (entry == null || entry.getSize() < 1 || entry.getSize() > MAX_EXAMPLE_ARCHIVE_BYTES)
                throw new IOException("Missing or unreadable confocal training examples.");
            Files.createDirectories(exampleFile.getParent());
            Path temp = Files.createTempFile(exampleFile.getParent(), ".approved-", ".draft");
            try {
                try (var in = zip.getInputStream(entry); var out = Files.newOutputStream(temp)) { in.transferTo(out); }
                var restored = CellsProfiles.loadDraft(temp);
                if (restored.size() != 4 || restored.stream().filter(e -> e.decision() == CellsWorkflow.Decision.CELL).count() != 3
                        || restored.stream().filter(e -> e.decision() == CellsWorkflow.Decision.UNSURE).count() != 1)
                    throw new IOException("The confocal starter requires its four reviewed examples.");
                Files.move(temp, exampleFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally { Files.deleteIfExists(temp); }
            return true;
        } catch (ZipException differentFormat) { return false; }
    }

    static List<CellsEngine.Candidate> predict(ImagePlus image, CellsEngine.Settings s, BooleanSupplier cancel) throws IOException {
        if (image.getBitDepth() != 16 || s.nuclearChannel() < 1 || s.markerChannel() == s.nuclearChannel()
                || Math.max(s.markerChannel(),s.nuclearChannel()) > image.getNChannels()
                || s.lastZ() > image.getNSlices() || s.lastZ() - s.firstZ() < 2 || s.frame() > image.getNFrames())
            throw new IOException("Confocal Iba1 needs a 16-bit stack, at least three native Z planes and separate nuclear and Iba1 channels.");
        var cal = image.getCalibration();
        double dx = microns(cal.pixelWidth, cal.getXUnit()), dy = microns(cal.pixelHeight,cal.getYUnit()),
                dz = microns(cal.pixelDepth,cal.getZUnit());
        if (s.markerChannel() != PROFILE.markerChannel() || s.nuclearChannel() != PROFILE.nuclearChannel())
            throw new IOException("The saved confocal Iba1 detector uses C2 for Iba1 and C1 for nuclei.");
        var expected = AnalysisFiles.JSON.readTree(resource(CONFIG)).get("spacing_zyx_um");
        if (!nearScale(dz, expected.get(0).asDouble()) || !nearScale(dy, expected.get(1).asDouble())
                || !nearScale(dx, expected.get(2).asDouble()))
            throw new IOException("Confocal Iba1 was trained at 0.1804 µm in XY and 0.9994 µm in Z. Train a detector for this acquisition scale.");
        var runtime = new RuntimeSettings().paths().deepSliceRuntime();
        Path python = Path.of(System.getProperty("atlasalign.cellsPython",
                runtime.resolve(System.getProperty("os.name").startsWith("Windows") ? "Scripts/python.exe" : "bin/python3").toString()));
        if (!Files.isExecutable(python)) throw new IOException("Select the AtlasAlign Python runtime in Setup to run Confocal Iba1.");
        Path dir = Files.createTempDirectory("atlasalign-confocal-");
        try {
            Path raw = dir.resolve("planes.u16"), config = dir.resolve(CONFIG), script = dir.resolve(SCRIPT),
                    csv = dir.resolve("cells.csv"), log = dir.resolve("run.log");
            Files.write(config, resource(CONFIG)); Files.write(script, resource(SCRIPT));
            int width = image.getWidth(), height = image.getHeight();
            var buffer = ByteBuffer.allocate(Math.multiplyExact(Math.multiplyExact(width,height),2)).order(ByteOrder.LITTLE_ENDIAN);
            var view = buffer.asShortBuffer();
            try (var out = new BufferedOutputStream(Files.newOutputStream(raw))) {
                int[] channels = { s.nuclearChannel(), s.markerChannel() };
                for (int z = s.firstZ(); z <= s.lastZ(); z++) for (int c : channels) {
                    check(cancel);
                    short[] pixels = (short[])image.getStack().getProcessor(image.getStackIndex(c,z,s.frame())).getPixels();
                    view.clear(); view.put(pixels); out.write(buffer.array());
                }
            }
            var process = new ProcessBuilder(python.toString(),script.toString(),raw.toString(),config.toString(),
                    csv.toString(),Integer.toString(s.lastZ()-s.firstZ()+1),Integer.toString(height),Integer.toString(width),
                    Double.toString(dz), Double.toString(dy), Double.toString(dx))
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                while (!process.waitFor(150, TimeUnit.MILLISECONDS)) check(cancel);
                if (process.exitValue() != 0) {
                    var lines = Files.readAllLines(log);
                    throw new IOException("Confocal Iba1 could not run. " + (lines.isEmpty() ? "Check the configured Python runtime." : lines.get(lines.size()-1)));
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); throw new CancellationException();
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            var marks = new ArrayList<CellsEngine.Mark>(); var lines = Files.readAllLines(csv);
            for (var line : lines) {
                var p = line.split(",");
                marks.add(new CellsEngine.Mark(marks.size()+1,Double.parseDouble(p[1]),Double.parseDouble(p[2]),
                        s.firstZ()-1+(int)Math.round(Double.parseDouble(p[3]))));
            }
            if (marks.isEmpty()) return List.of();
            var results = new ArrayList<CellsEngine.Candidate>();
            for (var body : CellsEngine.seededBodies(image,s,marks,cancel)) {
                var p = lines.get(body.id()-1).split(",");
                var mark = marks.get(body.id()-1);
                results.add(new CellsEngine.Candidate(body.id(),mark.x(),mark.y(),mark.z(),-1,
                        CellsEngine.Status.valueOf(p[0]),body.clipped() || p[5].equals("1"),
                        body.voxels(),body.features(),s.firstZ()-1+Double.parseDouble(p[3]),body.bodyNeedsReview()));
            }
            return List.copyOf(results);
        } finally { AnalysisFiles.deleteOwnedTemporary(dir); }
    }
    private static boolean nearScale(double actual, double expected) {
        return Math.abs(actual - expected) <= 1e-8 + .02 * expected;
    }
    private static void check(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException();
    }
    private static double microns(double value, String unit) throws IOException {
        double factor = switch (unit.toLowerCase(Locale.ROOT).replace('μ','u').replace('µ','u')) {
            case "um","micron","microns","micrometer","micrometers","micrometre","micrometres" -> 1;
            case "nm" -> .001;
            case "mm" -> 1000;
            default -> throw new IOException("Confocal Iba1 needs calibrated X, Y and Z in physical units.");
        };
        if (!Double.isFinite(value) || value <= 0) throw new IOException("Check the voxel spacing before running Confocal Iba1.");
        return value * factor;
    }
}
