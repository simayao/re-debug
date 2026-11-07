package com.github.redebug.standalone;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class JavaProcessesTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path root;
    @Test void classifiesOnlyJavaExecutablesAndDoesNotExposeArguments() throws Exception {
        assertTrue(JavaProcesses.isJava("/opt/jdk/bin/java"));
        assertTrue(JavaProcesses.isJava("/opt/jdk/bin/java.exe"));
        assertFalse(JavaProcesses.isJava("/opt/jdk/bin/javac"));
        assertEquals("probable", JavaProcesses.classify(new String[]{"org.springframework.boot.loader.launch.JarLauncher"}));
        assertEquals("unknown", JavaProcesses.classify(new String[]{"-Dpassword=secret", "-jar", "server.jar"}));
        var boot = root.resolve("application.jar");
        try (var out = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(boot))) {
            out.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\nMain-Class: org.springframework.boot.loader.launch.JarLauncher\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertEquals("probable", JavaProcesses.classify(new String[]{"-jar", boot.toString()}));
        assertEquals("probable", JavaProcesses.classify(new String[]{"-jar", "application.jar"}, root));
        assertEquals("unknown", JavaProcesses.classify(new String[]{"-jar", "application.jar"}, null));
        var other = root.resolve("other.jar");
        try (var out = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(other))) {
            out.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
            out.write("Manifest-Version: 1.0\nMain-Class: demo.Main\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertEquals("unknown", JavaProcesses.classify(new String[]{"-jar", other.toString()}));
        var own = JavaProcesses.discover(List.of()).stream().filter(p -> p.pid() == ProcessHandle.current().pid()).findFirst().orElseThrow();
        assertFalse(own.toString().contains("password"));
        assertFalse(own.agentRegistered());
    }
}
