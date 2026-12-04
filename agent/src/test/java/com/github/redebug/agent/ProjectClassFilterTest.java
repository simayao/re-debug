package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ProjectClassFilterTest {
    private static ProtectionDomain domain(Path path) throws Exception {
        return new ProtectionDomain(new CodeSource(path.toUri().toURL(), (Certificate[]) null), null);
    }
    private static String encoded(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test void samePackageDependencyJarAndUnknownSourcesAreExcluded() throws Exception {
        Path project = Files.createTempDirectory("redebug-project-output");
        Path dependency = Files.createTempFile("redebug-dependency", ".jar");
        AgentConfig config = AgentConfig.parse("include64=" + encoded("example") + ";projectOnly=true;projectRoots64=" + encoded(project.toString()));
        assertTrue(config.projectClasses.accepts(domain(project)));
        assertFalse(config.projectClasses.accepts(domain(dependency)));
        assertFalse(config.projectClasses.accepts((ProtectionDomain) null));
        assertFalse(config.projectClasses.accepts(domain(project.getParent())));
        assertTrue(AgentConfig.parse("").projectClasses.accepts(domain(dependency)));
        ProjectClassFilter badRoot = ProjectClassFilter.fromRoots(dependency.toString());
        assertFalse(badRoot.accepts(domain(dependency)));
    }

    @Test void transformerRespectsSwitchBeforeReadingClassBytes() throws Exception {
        Path project = Files.createTempDirectory("redebug-project-output");
        Path dependency = Files.createTempFile("redebug-dependency", ".jar");
        String roots = encoded(project.toString());
        AgentConfig config = AgentConfig.parse("include64=" + encoded("fixture") + ";projectOnly=true;projectRoots64=" + roots);
        LineTraceTransformer transformer = new LineTraceTransformer(config);
        java.io.InputStream input = getClass().getClassLoader().getResourceAsStream("fixture/SamplingLoopFixture.class");
        assertNotNull(input);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096]; int count;
        while ((count = input.read(buffer)) != -1) out.write(buffer, 0, count);
        input.close(); byte[] bytes = out.toByteArray();
        assertNull(transformer.transform(getClass().getClassLoader(), "fixture/SamplingLoopFixture", null, domain(dependency), bytes));
        assertNull(transformer.transform(getClass().getClassLoader(), "fixture/SamplingLoopFixture", null, null, bytes));
        assertNotNull(transformer.transform(getClass().getClassLoader(), "fixture/SamplingLoopFixture", null, domain(project), bytes));
        AgentConfig disabled = AgentConfig.parse("include64=" + encoded("fixture"));
        assertNotNull(new LineTraceTransformer(disabled).transform(getClass().getClassLoader(), "fixture/SamplingLoopFixture", null, domain(dependency), bytes));
    }

    @Test void fullStackUsesActualClassOriginsAndFailsClosedWithoutRoots() throws Exception {
        URL location = getClass().getProtectionDomain().getCodeSource().getLocation();
        ProjectClassFilter filter = ProjectClassFilter.fromRoots(java.nio.file.Paths.get(location.toURI()).toString());
        List<String> stack = filter.filterStack(Thread.currentThread().getStackTrace());
        assertTrue(stack.stream().anyMatch(line -> line.contains("ProjectClassFilterTest.fullStackUsesActualClassOrigins")), stack.toString());
        assertTrue(stack.stream().noneMatch(line -> line.startsWith("org.junit.") || line.startsWith("java.")), stack.toString());
        assertTrue(ProjectClassFilter.fromRoots("").filterStack(Thread.currentThread().getStackTrace()).isEmpty());
    }

    @Test void resolvesActualClassesWithSameNameFromOutputAndJar() throws Exception {
        String entry = "fixture/SamplingLoopFixture.class";
        Path root = Files.createTempDirectory("redebug-real-output");
        Path classFile = root.resolve(entry);
        Files.createDirectories(classFile.getParent());
        try (java.io.InputStream source = getClass().getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(source); Files.copy(source, classFile);
        }
        Path jar = Files.createTempFile("redebug-real-dependency", ".jar");
        try (java.util.jar.JarOutputStream out = new java.util.jar.JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.jar.JarEntry(entry)); Files.copy(classFile, out); out.closeEntry();
        }
        try (java.net.URLClassLoader projectLoader = new java.net.URLClassLoader(new URL[]{root.toUri().toURL()}, null);
             java.net.URLClassLoader jarLoader = new java.net.URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            Class<?> projectClass = projectLoader.loadClass("fixture.SamplingLoopFixture");
            Class<?> jarClass = jarLoader.loadClass("fixture.SamplingLoopFixture");
            assertEquals(projectClass.getName(), jarClass.getName());
            ProjectClassFilter filter = ProjectClassFilter.fromRoots(root.toString());
            assertTrue(filter.accepts(projectClass));
            assertFalse(filter.accepts(jarClass));
        }
    }

    @Test void fullStackRetainsProjectFramesOnWorkerThread() throws Exception {
        String root = java.nio.file.Paths.get(getClass().getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        java.util.concurrent.atomic.AtomicReference<List<String>> result = new java.util.concurrent.atomic.AtomicReference<List<String>>();
        Thread worker = new Thread(() -> result.set(ProjectClassFilter.fromRoots(root).filterStack(Thread.currentThread().getStackTrace())));
        worker.start(); worker.join();
        assertTrue(result.get().stream().anyMatch(frame -> frame.contains("ProjectClassFilterTest")), result.get().toString());
        assertTrue(result.get().stream().noneMatch(frame -> frame.startsWith("java.lang.Thread.")), result.get().toString());
    }
}
