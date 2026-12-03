package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IlastikModelChecksTest {
    @TempDir Path temporary;

    @Test void wrappedHdf5LockFailureExplainsHowToRetryBeforeInference() {
        final RuntimeException nativeFailure = new RuntimeException(
                "HDF5FileInterfaceException: H5FD_sec2_lock unable to lock file, errno = 35, Resource temporarily unavailable");
        final IOException wrapped = new IOException("metadata reader failed", new IllegalStateException("JHDF5 failed", nativeFailure));

        final IOException result = IlastikModelChecks.metadataReadFailure(wrapped, "generic model read failure");

        assertTrue(result.getMessage().contains("Save and close the project in ilastik, then retry"));
        assertTrue(result.getMessage().contains("no inference was started"));
        assertSame(wrapped, result.getCause());
    }

    @Test void invalidHdf5FilesKeepEachMetadataReadersExistingGuidance() throws Exception {
        final Path invalid = temporary.resolve("not-an-ilp.ilp");
        Files.writeString(invalid, "not an HDF5 model");

        final IOException workflow = assertThrows(IOException.class,
                () -> IlastikModelChecks.requireWorkflow(invalid, false));
        assertEquals("Could not verify the saved ilastik workflow; no inference was started. Choose a valid .ilp model.", workflow.getMessage());

        final IOException tableOverride = assertThrows(IOException.class,
                () -> IlastikModelChecks.needsTablePathOverride(invalid));
        assertEquals("Could not verify the model's table export settings; no inference was started.", tableOverride.getMessage());

        final IOException tableExport = assertThrows(IOException.class,
                () -> IlastikModelChecks.hasConfiguredTableExport(invalid));
        assertEquals("Could not verify the saved object-table export settings. Configure CSV table export in the ilastik GUI, save the model, then try again.", tableExport.getMessage());
    }
}
