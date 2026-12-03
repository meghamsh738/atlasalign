package org.atlasalign.deepslice;

import java.util.List;
import java.nio.file.Path;
import org.atlasalign.application.DeepSliceUnavailableException;

/**
 * Wraps an argv-only worker command in an operating-system network boundary.
 */
@FunctionalInterface
public interface NetworkIsolation {

    List<String> isolate(List<String> command)
            throws DeepSliceUnavailableException;

    default List<String> isolate(List<String> command, Path protectedRuntime)
            throws DeepSliceUnavailableException {
        return isolate(command);
    }
}
