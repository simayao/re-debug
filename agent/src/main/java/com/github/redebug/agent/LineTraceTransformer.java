package com.github.redebug.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.AdviceAdapter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Instruments application methods without requiring the target application to depend on ASM. */
final class LineTraceTransformer implements ClassFileTransformer {
    private static final Type RECORDER = Type.getType(Recorder.class);
    private static final Type SCOPE = Type.getType(Recorder.MethodScope.class);
    private static final org.objectweb.asm.commons.Method ENTER = new org.objectweb.asm.commons.Method(
        "methodEnter", SCOPE, new Type[] { Type.getType(String.class), Type.getType(String.class),
        Type.getType(String.class), Type.getType(Object.class), Type.getType(Object[].class) });
    private static final org.objectweb.asm.commons.Method LINE = new org.objectweb.asm.commons.Method(
        "line", Type.VOID_TYPE, new Type[] { SCOPE, Type.INT_TYPE,
        Type.getType(String[].class), Type.getType(Object[].class) });
    private static final org.objectweb.asm.commons.Method EXIT = new org.objectweb.asm.commons.Method(
        "methodExit", Type.VOID_TYPE, new Type[] { SCOPE, Type.getType(Object.class), Type.getType(Throwable.class) });

    private final AgentConfig config;

    LineTraceTransformer(AgentConfig config) { this.config = config; }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> redefining,
                            ProtectionDomain domain, byte[] bytes) {
        String dotted = className == null ? null : className.replace('/', '.');
        if (!config.includes(dotted) || dotted.startsWith("com.github.redebug.agent.")) return null;
        try {
            ClassNode source = new ClassNode(Opcodes.ASM9);
            new ClassReader(bytes).accept(source, ClassReader.EXPAND_FRAMES);
            ClassWriter writer = new SafeClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, loader);
            source.accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor,
                                                                    String signature, String[] exceptions) {
                    org.objectweb.asm.MethodVisitor output = super.visitMethod(access, name, descriptor, signature, exceptions);
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_SYNTHETIC)) != 0
                        || "<clinit>".equals(name) || "<init>".equals(name)) return output;
                    MethodNode buffer = find(source, name, descriptor);
                    if (buffer == null) return output;
                    return new TraceAdvice(output, access, name, descriptor, dotted, buffer);
                }
            });
            return writer.toByteArray();
        } catch (Throwable failure) {
            System.err.println("[ReDebug] Line instrumentation degraded for " + dotted + ": " + failure);
            return null;
        }
    }

    private static final class SafeClassWriter extends ClassWriter {
        private final ClassLoader loader;
        SafeClassWriter(int flags, ClassLoader loader) { super(flags); this.loader = loader; }
        @Override protected String getCommonSuperClass(String left, String right) {
            try {
                Class<?> leftType = Class.forName(left.replace('/', '.'), false, loader);
                Class<?> rightType = Class.forName(right.replace('/', '.'), false, loader);
                if (leftType.isAssignableFrom(rightType)) return left;
                if (rightType.isAssignableFrom(leftType)) return right;
                if (leftType.isInterface() || rightType.isInterface()) return "java/lang/Object";
                do { leftType = leftType.getSuperclass(); } while (!leftType.isAssignableFrom(rightType));
                return leftType.getName().replace('.', '/');
            } catch (Throwable ignored) { return "java/lang/Object"; }
        }
    }

    private static MethodNode find(ClassNode node, String name, String descriptor) {
        for (MethodNode method : node.methods) if (name.equals(method.name) && descriptor.equals(method.desc)) return method;
        return null;
    }

    private static final class TraceAdvice extends AdviceAdapter {
        private final String owner;
        private final String methodName;
        private final String descriptor;
        private final List<LocalVariableNode> variables;
        private final Map<LabelNode, Integer> positions = new HashMap<LabelNode, Integer>();
        private int scopeLocal;
        private int instruction;

        TraceAdvice(org.objectweb.asm.MethodVisitor target, int access, String name, String descriptor,
                    String owner, MethodNode source) {
            super(Opcodes.ASM9, target, access, name, descriptor);
            this.owner = owner;
            this.methodName = name;
            this.descriptor = descriptor;
            this.variables = source.localVariables == null
                ? new ArrayList<LocalVariableNode>() : source.localVariables;
            int index = 0;
            for (AbstractInsnNode node : source.instructions) {
                if (node instanceof LabelNode) positions.put((LabelNode) node, Integer.valueOf(index));
                index++;
            }
        }

        @Override protected void onMethodEnter() {
            push(owner); push(methodName); push(descriptor);
            if ((methodAccess & Opcodes.ACC_STATIC) == 0) loadThis(); else visitInsn(Opcodes.ACONST_NULL);
            loadArgArray();
            invokeStatic(RECORDER, ENTER);
            scopeLocal = newLocal(SCOPE);
            storeLocal(scopeLocal);
        }

        @Override public void visitLineNumber(int line, Label start) {
            super.visitLineNumber(line, start);
            List<LocalVariableNode> active = activeVariables(instruction);
            loadLocal(scopeLocal); push(line);
            push(active.size()); newArray(Type.getType(String.class));
            for (int i = 0; i < active.size(); i++) { dup(); push(i); push(active.get(i).name); arrayStore(Type.getType(String.class)); }
            push(active.size()); newArray(Type.getType(Object.class));
            for (int i = 0; i < active.size(); i++) {
                LocalVariableNode variable = active.get(i);
                Type variableType = Type.getType(variable.desc);
                dup(); push(i); super.visitVarInsn(variableType.getOpcode(Opcodes.ILOAD), variable.index); box(variableType);
                arrayStore(Type.getType(Object.class));
            }
            invokeStatic(RECORDER, LINE);
        }

        private List<LocalVariableNode> activeVariables(int at) {
            List<LocalVariableNode> result = new ArrayList<LocalVariableNode>();
            for (LocalVariableNode variable : variables) {
                Integer start = positions.get(variable.start); Integer end = positions.get(variable.end);
                if (start != null && end != null && start.intValue() <= at && at < end.intValue()) result.add(variable);
            }
            return result;
        }

        @Override protected void onMethodExit(int opcode) {
            if (opcode == ATHROW) {
                int error = newLocal(Type.getType(Throwable.class)); storeLocal(error);
                loadLocal(scopeLocal); visitInsn(ACONST_NULL); loadLocal(error); invokeStatic(RECORDER, EXIT); loadLocal(error);
            } else if (opcode == RETURN) {
                loadLocal(scopeLocal); visitInsn(ACONST_NULL); visitInsn(ACONST_NULL); invokeStatic(RECORDER, EXIT);
            } else {
                Type type = Type.getReturnType(methodDesc);
                int returned = newLocal(type); storeLocal(returned);
                loadLocal(scopeLocal); loadLocal(returned); box(type); visitInsn(ACONST_NULL); invokeStatic(RECORDER, EXIT); loadLocal(returned);
            }
        }

        @Override public void visitInsn(int opcode) { instruction++; super.visitInsn(opcode); }
        @Override public void visitVarInsn(int opcode, int var) { instruction++; super.visitVarInsn(opcode, var); }
        @Override public void visitTypeInsn(int opcode, String type) { instruction++; super.visitTypeInsn(opcode, type); }
        @Override public void visitFieldInsn(int opcode, String owner, String name, String descriptor) { instruction++; super.visitFieldInsn(opcode, owner, name, descriptor); }
        @Override public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean iface) { instruction++; super.visitMethodInsn(opcode, owner, name, descriptor, iface); }
    }
}
