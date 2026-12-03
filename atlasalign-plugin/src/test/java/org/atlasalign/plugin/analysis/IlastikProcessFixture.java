package org.atlasalign.plugin.analysis;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Small, local child processes for detector tests on Windows, macOS and Linux. */
public final class IlastikProcessFixture {
    private IlastikProcessFixture() { }

    static boolean windows() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString();
    }

    static List<String> command(String mode) throws URISyntaxException {
        final Path classes = Path.of(IlastikProcessFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        return List.of(javaExecutable(), "-cp", classes.toString(), IlastikProcessFixture.class.getName(), mode);
    }

    /** A shell kept open on stdin can record the arguments used to launch it. */
    static Path shellExecutable() {
        if (windows()) {
            final String commandInterpreter = System.getenv("ComSpec");
            if (commandInterpreter == null || commandInterpreter.isBlank())
                throw new IllegalStateException("Windows command interpreter is unavailable");
            return Path.of(commandInterpreter);
        }
        return Path.of("/bin/sh");
    }

    static void requestLaunchArguments(Process process, Path marker) throws IOException {
        final String path = marker.toAbsolutePath().toString();
        final String commands = windows()
                ? "@echo(%CMDCMDLINE% > \"" + path + "\"\r\n@exit /b 0\r\n"
                : "printf '%s' \"$#\" > '" + path.replace("'", "'\\''") + "'\nexit\n";
        try (var input = process.getOutputStream()) {
            input.write(commands.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Entry point used by {@link #command}; deliberately uses only the JDK. */
    public static void main(String[] args) throws InterruptedException {
        if (args.length != 1 || !(args[0].equals("sleep") || args[0].equals("launch-error")))
            throw new IllegalArgumentException("Choose a known test process");
        if (args[0].equals("launch-error")) {
            System.out.println("Launch error");
            System.out.flush();
        }
        Thread.sleep(30_000);
    }
}
