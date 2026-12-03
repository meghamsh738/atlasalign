package org.atlasalign.plugin.analysis;

import ch.systemsx.cisd.hdf5.HDF5DataClass;
import ch.systemsx.cisd.hdf5.HDF5Factory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import hdf.hdf5lib.H5;
import static hdf.hdf5lib.HDF5Constants.*;

/** Reads only HDF5 metadata, before ilastik can execute a saved workflow or export. */
final class IlastikModelChecks {
    static final String PIXEL = "Pixel Classification";
    static final String OBJECTS = "Object Classification (from prediction image)";
    private IlastikModelChecks() { }

    static boolean needsTablePathOverride(Path model) throws IOException {
        // ilastik 1.4 serializes this slot with pickle protocol 0. Recognize only
        // the exact unset values; never deserialize a model's Python objects.
        // An override on an unset slot is an error in ilastik. Every other value
        // must receive an owned destination, even when its format is unfamiliar.
        final String path = "/ObjectClassification/ExportSettings";
        try (var hdf = HDF5Factory.openForReading(model.toFile())) {
            if (!hdf.object().exists(path)) return false;
            final var info = hdf.object().getDataSetInformation(path);
            if (info.getTypeInformation().getDataClass() != HDF5DataClass.OPAQUE) return true;
            final long size = info.isScalar() ? info.getTypeInformation().getElementSize() : info.getSize();
            if (size <= 0 || size > 16) return true;
            final byte[] value = info.isScalar() ? readOpaqueScalar(model, path, (int) size) : hdf.opaque().readArray(path);
            return !Arrays.equals(value, "N.".getBytes(StandardCharsets.US_ASCII))
                    && !Arrays.equals(value, "(NNtp0\n.".getBytes(StandardCharsets.US_ASCII));
        } catch (RuntimeException | LinkageError error) {
            throw metadataReadFailure(error, "Could not verify the model's table export settings; no inference was started.");
        }
    }

    /** True only when the model contains a non-empty GUI-saved object-table export configuration. */
    static boolean hasConfiguredTableExport(Path model) throws IOException {
        final String path = "/ObjectClassification/ExportSettings";
        try (var hdf = HDF5Factory.openForReading(model.toFile())) {
            if (!hdf.object().exists(path)) return false;
            final var info = hdf.object().getDataSetInformation(path);
            if (info.getTypeInformation().getDataClass() != HDF5DataClass.OPAQUE)
                throw new IOException("Could not verify the saved object-table export settings. Configure CSV table export in the ilastik GUI, save the model, then try again.");
            final long size = info.isScalar() ? info.getTypeInformation().getElementSize() : info.getSize();
            if (size <= 0 || size > 16) return true;
            final byte[] value = info.isScalar() ? readOpaqueScalar(model, path, (int) size) : hdf.opaque().readArray(path);
            return !Arrays.equals(value, "N.".getBytes(StandardCharsets.US_ASCII))
                    && !Arrays.equals(value, "(NNtp0\n.".getBytes(StandardCharsets.US_ASCII));
        } catch (RuntimeException | LinkageError error) {
            throw metadataReadFailure(error, "Could not verify the saved object-table export settings. Configure CSV table export in the ilastik GUI, save the model, then try again.");
        }
    }

    static void requireConfiguredTableExport(Path model) throws IOException {
        if (!hasConfiguredTableExport(model))
            throw new IOException("Enable CSV object-table export in ilastik's GUI and save the object-classification project before using category filtering. This legacy model can still be used for manual object review.");
    }

    private static byte[] readOpaqueScalar(Path model, String path, int size) {
        // JHDF5 19.04.1's array reader returns zero bytes for scalar opaque data.
        // Its bundled HDF5 API reads the bounded scalar without interpreting it.
        final long file = H5.H5Fopen(model.toString(), H5F_ACC_RDONLY, H5P_DEFAULT);
        try {
            final long dataset = H5.H5Dopen(file, path, H5P_DEFAULT);
            try {
                final long type = H5.H5Dget_type(dataset);
                try {
                    final byte[] bytes = new byte[size];
                    H5.H5Dread(dataset, type, H5S_ALL, H5S_ALL, H5P_DEFAULT, bytes);
                    return bytes;
                } finally { H5.H5Tclose(type); }
            } finally { H5.H5Dclose(dataset); }
        } finally { H5.H5Fclose(file); }
    }

    static void requireWorkflow(Path model, boolean objects) throws IOException {
        if (Files.size(model) > 512L * 1024 * 1024)
            throw new IOException("Model is larger than the supported 512 MiB");
        final String expected = objects ? OBJECTS : PIXEL;
        try (var hdf = HDF5Factory.openForReading(model.toFile())) {
            var info = hdf.object().getDataSetInformation("/workflowName");
            if (!info.isScalar() || info.getTypeInformation().getDataClass() != HDF5DataClass.STRING)
                throw new IOException("The ilastik model has no scalar workflow name");
            final String actual = hdf.string().read("/workflowName");
            if (!expected.equals(actual))
                throw new IOException("Choose an ilastik " + expected + " model. Selected workflow: " + actual
                        + ". Density Counting estimates totals; it does not supply individual cell identities. No inference was started.");
        } catch (LinkageError error) {
            throw metadataReadFailure(error, "Fiji's HDF5 reader is unavailable. Install/update Fiji's HDF5 support before running detection; no inference was started.");
        } catch (RuntimeException error) {
            throw metadataReadFailure(error, "Could not verify the saved ilastik workflow; no inference was started. Choose a valid .ilp model.");
        }
    }

    static IOException metadataReadFailure(final Throwable error, final String fallback) {
        if (isHdf5FileLockFailure(error))
            return new IOException("The ilastik project file is locked (often because it is open in the ilastik GUI). Save and close the project in ilastik, then retry; no inference was started.", error);
        return new IOException(fallback, error);
    }

    private static boolean isHdf5FileLockFailure(final Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            final String message = cause.getMessage();
            if (message == null) continue;
            final String lower = message.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("h5fd_sec2_lock")) return true;
            if (lower.contains("unable to lock file")
                    && (lower.contains("resource temporarily unavailable")
                            || lower.matches("(?s).*\\berrno\\s*=\\s*35\\b.*"))) return true;
        }
        return false;
    }
}
