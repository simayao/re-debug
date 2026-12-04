package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the distributed agent, independently of Gradle's dependency class loader. */
final class AgentCompatibilityTest {
    @Test
    void packagedAgentDoesNotExposeHostBytecodeLibraries() throws Exception {
        try (JarFile jar = new JarFile(System.getProperty("redebug.test.agentJar"))) {
            assertFalse(jar.stream().anyMatch(entry -> entry.getName().startsWith("org/objectweb/asm/")
                || entry.getName().startsWith("net/bytebuddy/")),
                "Agent dependencies must be relocated to avoid host library conflicts");
        }
    }

    @Test
    void packagedTransformersAcceptJava17AndJava26ClassFiles() throws Exception {
        URL jar = Paths.get(System.getProperty("redebug.test.agentJar")).toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(new URL[] { jar }, null)) {
            Class<?> configType = loader.loadClass("com.github.redebug.agent.AgentConfig");
            Method parse = configType.getDeclaredMethod("parse", String.class);
            parse.setAccessible(true);
            Object config = parse.invoke(null, "include64=Zml4dHVyZQ");
            Class<?> transformerType = loader.loadClass("com.github.redebug.agent.LineTraceTransformer");
            Constructor<?> constructor = transformerType.getDeclaredConstructor(configType);
            constructor.setAccessible(true);
            Object transformer = constructor.newInstance(config);
            Method transform = transformerType.getDeclaredMethod("transform", ClassLoader.class,
                String.class, Class.class, java.security.ProtectionDomain.class, byte[].class);
            transform.setAccessible(true);
            Class<?> reader = loader.loadClass(
                "com.github.redebug.agent.internal.bytebuddy.utility.OpenedClassReader");
            for (int major : new int[] { 61, 70 }) {
                ClassWriter writer = new ClassWriter(0);
                writer.visit(major, Opcodes.ACC_PUBLIC, "fixture/CompatibilityFixture", null, "java/lang/Object", null);
                org.objectweb.asm.MethodVisitor method = writer.visitMethod(
                    Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "value", "()I", null, null);
                method.visitCode();
                method.visitInsn(Opcodes.ICONST_1);
                method.visitInsn(Opcodes.IRETURN);
                method.visitMaxs(1, 0);
                method.visitEnd();
                writer.visitEnd();
                byte[] original = writer.toByteArray();
                assertNotNull(reader.getMethod("of", byte[].class).invoke(null, (Object) original));
                byte[] enhanced = (byte[]) transform.invoke(transformer, loader,
                    "fixture/CompatibilityFixture", null, null, original);
                assertNotNull(enhanced, "Line instrumentation degraded for class version " + major);
                assertEquals(major, ((enhanced[6] & 255) << 8) | (enhanced[7] & 255));
            }
        }
    }
}
