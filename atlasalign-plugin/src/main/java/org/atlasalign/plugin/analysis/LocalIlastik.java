package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.AnalysisSelection;

/** Documented headless CLI only. One owned process per job/stage avoids cross-lane cache state. */
public final class LocalIlastik {
    @FunctionalInterface
    public interface Runner {
        void run(List<String> arguments, DetectionPreset preset, Path log, BooleanSupplier cancelled) throws IOException;
    }
    private LocalIlastik() { }
    public static List<String> command(DetectionPreset preset, Path model, Path raw, Path probabilities, Path output) throws IOException {
        final boolean stack = preset.mode() == AnalysisSelection.Mode.STACK_3D;
        final List<String> args = new ArrayList<>(List.of(preset.executable(), "--headless", "--readonly",
                "--project=" + model, "--input_axes=" + (stack ? "zyxc" : "yxc"),
                "--output_format=numpy", "--output_filename_format=" + output,
                "--output_axis_order=" + (stack ? "zyxc" : "yxc")));
        if (probabilities == null) {
            args.add("--export_source=Probabilities"); args.add("--export_dtype=float32");
            args.add("--raw_data=" + raw);
        } else {
            args.add("--export_source=Object Identities"); args.add("--export_dtype=uint32");
            // Override the model's saved table path as well as its image export path.
            if (preset.classFilteringEnabled()) IlastikModelChecks.requireConfiguredTableExport(model);
            if (IlastikModelChecks.needsTablePathOverride(model))
                args.add("--table_filename=" + output.resolveSibling("object-features.csv"));
            args.add("--raw_data=" + raw); args.add("--prediction_maps=" + probabilities);
        }
        return List.copyOf(args);
    }
    public static void run(List<String> args, DetectionPreset preset, Path log, BooleanSupplier cancelled) throws IOException {
        NumericNpy.check(cancelled);
        final Optional<String> project = args.stream().filter(a -> a.startsWith("--project=")).findFirst();
        if (project.isPresent()) {
            // Validate the immutable copied model again, immediately before process launch.
            IlastikModelChecks.requireWorkflow(Path.of(project.get().substring("--project=".length())),
                    args.contains("--export_source=Object Identities"));
        }
        final var builder = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("LAZYFLOW_THREADS", Integer.toString(preset.threads()));
        builder.environment().put("LAZYFLOW_TOTAL_RAM_MB", Integer.toString(preset.memoryMb()));
        builder.environment().put("QT_QPA_PLATFORM", "offscreen");
        final Process process = builder.start();
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(preset.timeoutSeconds());
        boolean finished = false;
        try {
            while (!process.waitFor(150, TimeUnit.MILLISECONDS)) {
                NumericNpy.check(cancelled);
                if (System.nanoTime() > deadline) throw new IOException("ilastik timed out. Reduce the field size or review the model. Log: " + log);
                if (Files.exists(log) && Files.size(log) > 32L * 1024 * 1024) throw new IOException("ilastik log exceeded 32 MiB; stopped the run. Log: " + log);
                // The macOS launcher can keep an error dialog alive after a fatal
                // Python exception. Stop only this owned process instead of waiting
                // for the full prediction timeout; ordinary warnings stay in the log.
                if (fatalLaunchError(log)) throw new IOException("ilastik could not start this model. Check its workflow and saved export settings. Log: " + log);
            }
            finished = true; NumericNpy.check(cancelled);
            if (process.exitValue() != 0)
                throw new IOException("ilastik failed (exit " + process.exitValue() + "). Check the model workflow, input axes and training channels. Density Counting projects are not pixel/object classifiers. Log: " + log);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); throw new java.util.concurrent.CancellationException("Detection interrupted");
        } finally {
            if (!finished) {
                // Capture descendants before terminating their parent; never kill unrelated ilastik sessions.
                List<ProcessHandle> children;
                try {
                    children = process.descendants().toList();
                } catch (RuntimeException unavailable) {
                    // Sandboxed JVMs can deny the process listing. We still own the launched process.
                    children = List.of();
                }
                children.forEach(ProcessHandle::destroy); process.destroy();
                try { process.waitFor(500, TimeUnit.MILLISECONDS); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                if (process.isAlive()) process.destroyForcibly();
            }
        }
    }

    private static boolean fatalLaunchError(Path log) throws IOException {
        if (!Files.exists(log)) return false;
        try (var file = new java.io.RandomAccessFile(log.toFile(), "r")) {
            final long length = file.length();
            file.seek(Math.max(0, length - 8192));
            final byte[] tail = new byte[(int) Math.min(length, 8192)]; file.readFully(tail);
            return new String(tail, java.nio.charset.StandardCharsets.UTF_8).lines()
                    .anyMatch(line -> line.strip().equals("Launch error"));
        }
    }
}
