package com.github.redebug.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

final class WebStormSource {
    private static final Path MAC_APP = Path.of("/Applications/WebStorm.app");

    static List<Path> resolve(Path directory, String source) throws IOException {
        return BrowserSourceResolver.sourcePath(source).isEmpty() ? List.of() : FrontendSources.resolve(directory, source);
    }

    static void open(Path file, String launcher, long line, long column) throws IOException {
        new ProcessBuilder(command(file, launcher, line, column)).start();
    }

    static List<String> command(Path file, String launcher, long line, long column) throws IOException {
        Path executable = launcher.isBlank() ? MAC_APP.resolve("Contents/MacOS/webstorm")
            : Path.of(launcher).toAbsolutePath();
        if (launcher.isBlank() && (!System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")
            || !Files.isExecutable(executable))) {
            throw new IOException("Configure the WebStorm launcher path.");
        }
        var command = new java.util.ArrayList<String>();
        command.add(executable.toString());
        if (line > 0) {
            command.add("--line");
            command.add(Long.toString(line));
            if (column > 0) {
                command.add("--column");
                command.add(Long.toString(column));
            }
        }
        command.add(file.toString());
        return command;
    }
}
