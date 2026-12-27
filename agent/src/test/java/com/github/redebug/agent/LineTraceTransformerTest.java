package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import static org.junit.jupiter.api.Assertions.*;

final class LineTraceTransformerTest {
    @Test
    void missingHttpHelperLeavesApplicationBytecodeUntouched() throws Exception {
        ClassLoader isolated = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals("com.github.redebug.agent.HttpTracePropagation")) throw new ClassNotFoundException(name);
                return super.loadClass(name, resolve);
            }
        };
        assertNull(tryTransform(isolated));
    }

    @Test
    void recorderFailuresPreserveResultsExceptionsAndOperandStacks() throws Exception {
        FixtureLoader loader = new FixtureLoader();
        Class<?> failingRecorder = loader.define("com.github.redebug.agent.Recorder", failingRecorder());
        // A non-null scope forces line capture to execute and fail, exercising its protected region.
        java.lang.reflect.Constructor<Recorder.MethodScope> constructor = Recorder.MethodScope.class.getDeclaredConstructor(
            Recorder.Recording.class, long.class, int.class, long.class, long.class, String.class, String.class, String.class);
        constructor.setAccessible(true);
        Recorder.MethodScope scope = constructor.newInstance(null, 0L, 0, 0L, 0L, "", "", "");
        failingRecorder.getField("scope").set(null, scope);
        byte[] bytes = transformed(loader);
        Class<?> type = loader.define("fixture.FailureIsolationFixture", bytes);
        assertEquals(9, type.getMethod("handled").invoke(null));
        assertEquals(3, type.getMethod("pendingOperands").invoke(null));
        InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
            () -> type.getMethod("divide", int.class).invoke(null, 0));
        assertTrue(thrown.getCause() instanceof ArithmeticException, thrown.toString());
    }

    @Test
    void keepsCatchTypeAnnotationsOnTheirOriginalHandlers() throws Exception {
        ClassNode type = new ClassNode();
        new ClassReader(transformed(getClass().getClassLoader())).accept(type, 0);
        int annotations = 0;
        for (MethodNode method : type.methods) {
            for (int i = 0; i < method.tryCatchBlocks.size(); i++) {
                TryCatchBlockNode handler = method.tryCatchBlocks.get(i);
                if (handler.visibleTypeAnnotations == null) continue;
                for (TypeAnnotationNode annotation : handler.visibleTypeAnnotations) {
                    annotations++;
                    assertEquals("java/lang/ArithmeticException", handler.type);
                    assertEquals(i, new TypeReference(annotation.typeRef).getTryCatchBlockIndex());
                }
            }
        }
        assertEquals(1, annotations);
    }

    private byte[] transformed(ClassLoader loader) throws Exception {
        byte[] result = tryTransform(loader);
        assertNotNull(result);
        return result;
    }

    private byte[] tryTransform(ClassLoader loader) throws Exception {
        byte[] source;
        try (InputStream input = getClass().getResourceAsStream("/fixture/FailureIsolationFixture.class")) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            source = output.toByteArray();
        }
        return new LineTraceTransformer(AgentConfig.parse("include64=Zml4dHVyZQ"))
            .transform(loader, "fixture/FailureIsolationFixture", null, null, source);
    }

    private static byte[] failingRecorder() {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/github/redebug/agent/Recorder", null, "java/lang/Object", null);
        String scopeType = "Lcom/github/redebug/agent/Recorder$MethodScope;";
        writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "scope", scopeType, null, null).visitEnd();
        MethodVisitor active = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "isTracing", "()Z", null, null);
        active.visitCode(); active.visitInsn(Opcodes.ICONST_1); active.visitInsn(Opcodes.IRETURN);
        active.visitMaxs(0, 0); active.visitEnd();
        MethodVisitor capturing = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "isCapturing", "(" + scopeType + ")Z", null, null);
        capturing.visitCode(); capturing.visitInsn(Opcodes.ICONST_1); capturing.visitInsn(Opcodes.IRETURN);
        capturing.visitMaxs(0, 0); capturing.visitEnd();
        MethodVisitor enter = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "methodEnter",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;[Ljava/lang/Object;)" + scopeType, null, null);
        enter.visitCode(); enter.visitFieldInsn(Opcodes.GETSTATIC, "com/github/redebug/agent/Recorder", "scope", scopeType);
        enter.visitInsn(Opcodes.ARETURN); enter.visitMaxs(0, 0); enter.visitEnd();
        for (String[] method : new String[][] {
            { "line", "(" + scopeType + "I[Ljava/lang/String;[Ljava/lang/Object;)V" },
            { "methodExit", "(" + scopeType + "Ljava/lang/Object;Ljava/lang/Throwable;)V" }
        }) {
            MethodVisitor visitor = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, method[0], method[1], null, null);
            visitor.visitCode(); visitor.visitTypeInsn(Opcodes.NEW, "java/lang/AssertionError"); visitor.visitInsn(Opcodes.DUP);
            visitor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/AssertionError", "<init>", "()V", false);
            visitor.visitInsn(Opcodes.ATHROW); visitor.visitMaxs(0, 0); visitor.visitEnd();
        }
        writer.visitEnd(); return writer.toByteArray();
    }

    private static final class FixtureLoader extends ClassLoader {
        FixtureLoader() { super(LineTraceTransformerTest.class.getClassLoader()); }
        Class<?> define(String name, byte[] bytes) { return defineClass(name, bytes, 0, bytes.length); }
    }
}
