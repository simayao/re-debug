package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import static org.junit.jupiter.api.Assertions.*;

final class LargeMethodInstrumentationTest {
    @Test
    void largeMethodsFallBackIndividuallyWithoutLosingOtherMethods() throws Exception {
        byte[] original = fixture();
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        PrintStream previous = System.err;
        byte[] enhanced;
        try {
            System.setErr(new PrintStream(diagnostics, true, "UTF-8"));
            enhanced = new LineTraceTransformer(AgentConfig.parse("include64=Zml4dHVyZQ"))
                .transform(getClass().getClassLoader(), "fixture/LargeMethods", null, null, original);
        } finally {
            System.setErr(previous);
        }
        assertNotNull(enhanced, diagnostics.toString("UTF-8"));
        ClassNode type = new ClassNode();
        new ClassReader(enhanced).accept(type, 0);
        assertTrue(hasRecorderCall(type, "normal", "lineSampled"));
        assertTrue(hasRecorderCall(type, "dense", "methodEnter"));
        assertTrue(hasRecorderCall(type, "dense", "methodExit"));
        assertFalse(hasRecorderCall(type, "dense", "lineSampled"));
        assertFalse(hasRecorderCall(type, "nearLimit", "methodEnter"));
        String log = diagnostics.toString("UTF-8");
        assertTrue(log.contains("dense()I"), log);
        assertTrue(log.contains("nearLimit()I"), log);
        assertFalse(log.contains("Line instrumentation degraded for"), log);
        // Loading and invoking verifies the emitted frames and the original results.
        Class<?> loaded = new FixtureLoader().define(enhanced);
        assertEquals(1, loaded.getMethod("normal").invoke(null));
        assertEquals(1, loaded.getMethod("dense").invoke(null));
        assertEquals(1, loaded.getMethod("nearLimit").invoke(null));
    }

    private static boolean hasRecorderCall(ClassNode type, String methodName, String called) {
        for (MethodNode method : type.methods) {
            if (!method.name.equals(methodName)) continue;
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode) {
                    MethodInsnNode call = (MethodInsnNode) instruction;
                    if (call.owner.equals("com/github/redebug/agent/Recorder") && call.name.equals(called)) return true;
                }
            }
        }
        return false;
    }

    private static byte[] fixture() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "fixture/LargeMethods", null, "java/lang/Object", null);
        method(writer, "normal", 1, true);
        method(writer, "dense", 2500, true);
        method(writer, "nearLimit", 65530, false);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void method(ClassWriter writer, String name, int nops, boolean denseLines) {
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, "()I", null, null);
        method.visitCode();
        for (int i = 0; i < nops; i++) {
            if (denseLines || i == 0) {
                Label line = new Label();
                method.visitLabel(line);
                method.visitLineNumber(i + 1, line);
            }
            method.visitInsn(Opcodes.NOP);
        }
        method.visitInsn(Opcodes.ICONST_1);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
    }

    private static final class FixtureLoader extends ClassLoader {
        FixtureLoader() { super(LargeMethodInstrumentationTest.class.getClassLoader()); }
        Class<?> define(byte[] bytes) { return defineClass("fixture.LargeMethods", bytes, 0, bytes.length); }
    }
}
