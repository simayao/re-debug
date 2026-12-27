package com.github.redebug.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodTooLargeException;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypeReference;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.tree.TypeAnnotationNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.commons.AdviceAdapter;
import org.objectweb.asm.commons.AnalyzerAdapter;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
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
    private static final org.objectweb.asm.commons.Method ACTIVE = new org.objectweb.asm.commons.Method(
        "isTracing", Type.BOOLEAN_TYPE, new Type[0]);
    private static final org.objectweb.asm.commons.Method ENTER = new org.objectweb.asm.commons.Method(
        "methodEnter", SCOPE, new Type[] { Type.getType(String.class), Type.getType(String.class),
        Type.getType(String.class), Type.getType(Object.class), Type.getType(Object[].class) });
    private static final org.objectweb.asm.commons.Method LINE = new org.objectweb.asm.commons.Method(
        "lineSampled", Type.VOID_TYPE, new Type[] { SCOPE, Type.INT_TYPE,
        Type.getType(String[].class), Type.getType(Object[].class) });
    private static final org.objectweb.asm.commons.Method EXIT = new org.objectweb.asm.commons.Method(
        "methodExit", Type.VOID_TYPE, new Type[] { SCOPE, Type.getType(Object.class), Type.getType(Throwable.class) });

    private final AgentConfig config;
    private volatile boolean enabled;
    static final class DynamicTarget {
        final String owner, method;
        DynamicTarget(String owner, String method) { this.owner = owner; this.method = method; }
        boolean matches(String className, String methodName) { return owner.equals(className) && method.equals(methodName); }
    }
    private volatile DynamicTarget dynamicTarget;
    DynamicTarget dynamicTarget() { return dynamicTarget; }
    void setDynamicTarget(DynamicTarget target) { dynamicTarget = target; }

    LineTraceTransformer(AgentConfig config) { this.config = config; this.enabled = !config.lazyInstrumentation; }
    void enable() { enabled = true; }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> redefining,
                            ProtectionDomain domain, byte[] bytes) {
        PerformanceDiagnostics.visited.increment();
        String dotted = className == null ? null : className.replace('/', '.');
        if (!enabled || !config.includes(dotted) || !config.projectClasses.accepts(domain)) return null;
        long started = System.nanoTime();
        try {
            // Rewritten calls are direct invokestatic instructions. Resolve their owners before
            // publishing bytecode so a missing helper cannot break an unrelated application request.
            Class.forName("com.github.redebug.agent.HttpTracePropagation", false, loader);
            Class.forName("com.github.redebug.agent.AsyncContext", false, loader);
            Class.forName("com.github.redebug.agent.DeterministicTime", false, loader);
            DynamicTarget dynamic = dynamicTarget;
            Map<String, TraceLevel> reducedMethods = new HashMap<>();
            while (true) {
                try {
                    byte[] result = instrument(loader, dotted, bytes, reducedMethods, dynamic);
                    if (result != null) PerformanceDiagnostics.transformed(dotted, bytes.length, result.length, System.nanoTime() - started);
                    return result;
                } catch (MethodTooLargeException oversized) {
                    PerformanceDiagnostics.retries.increment();
                    PerformanceDiagnostics.reducedMethods.increment();
                    String method = oversized.getMethodName() + oversized.getDescriptor();
                    TraceLevel previous = reducedMethods.get(method);
                    if (previous == TraceLevel.NONE) throw oversized;
                    TraceLevel next = previous == null ? TraceLevel.CALLS : TraceLevel.NONE;
                    reducedMethods.put(method, next);
                    System.err.println("[ReDebug] Method instrumentation reduced for " + dotted + "." + method
                        + ": enhanced code size " + oversized.getCodeSize() + " exceeds 65535 bytes; "
                        + (next == TraceLevel.CALLS ? "retrying with call events only (no line snapshots)"
                            : "preserving original method (no line or call events from line transformer)"));
                }
            }
        } catch (Throwable failure) {
            PerformanceDiagnostics.failure(dotted, failure);
            return null;
        }
    }

    private enum TraceLevel { CALLS, NONE }

    private byte[] instrument(ClassLoader loader, String dotted, byte[] bytes,
                              Map<String, TraceLevel> reducedMethods, DynamicTarget dynamic) {
        // Retry from pristine input: failed writers and their labels must never be reused.
        ClassNode source = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(source, ClassReader.EXPAND_FRAMES);
        if ((source.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ANNOTATION)) != 0) return null;
        ClassHierarchy hierarchy = new ClassHierarchy(loader);
        hierarchy.seed(bytes);
        ClassWriter writer = new SafeClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, hierarchy);
        Map<String, MethodNode> methods = new HashMap<>();
        Map<String, Map<Label, List<LocalVariableNode>>> localScopes = new HashMap<>();
        for (MethodNode method : source.methods) {
            String key = method.name + method.desc;
            methods.put(key, method);
            if (!config.captureLines || !includesMethod(dotted, method.name, dynamic) || reducedMethods.containsKey(key) || (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) continue;
            org.objectweb.asm.commons.CodeSizeEvaluator size = new org.objectweb.asm.commons.CodeSizeEvaluator(null);
            for (AbstractInsnNode insn : method.instructions) insn.accept(size);
            Map<Label, List<LocalVariableNode>> scopes = lineVariables(method); localScopes.put(key, scopes);
            long estimate = size.getMaxSize() + 256L;
            for (AbstractInsnNode insn : method.instructions) if (insn instanceof org.objectweb.asm.tree.LineNumberNode) {
                List<LocalVariableNode> active = scopes.get(((org.objectweb.asm.tree.LineNumberNode) insn).start.getLabel());
                estimate += 96L + 24L * (active == null ? 0 : active.size());
            }
            TraceLevel reduction = size.getMaxSize() > 64000 ? TraceLevel.NONE : estimate > 60000 ? TraceLevel.CALLS : null;
            if (reduction != null) {
                reducedMethods.put(key, reduction); PerformanceDiagnostics.reducedMethods.increment();
                System.err.println("[ReDebug] Method instrumentation reduced for " + dotted + "." + key
                    + ": preflight budget; " + (reduction == TraceLevel.CALLS ? "call events only" : "preserving original method"));
            }
        }
        source.accept(new org.objectweb.asm.ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public org.objectweb.asm.MethodVisitor visitMethod(int access, String name, String descriptor,
                                                                String signature, String[] exceptions) {
                org.objectweb.asm.MethodVisitor output = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!name.startsWith("<")) output = new CallSiteRewriter(output, hierarchy);
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_SYNTHETIC)) != 0
                    || "<clinit>".equals(name)) return output;
                TraceLevel level = reducedMethods.get(name + descriptor);
                if (level == TraceLevel.NONE || !includesMethod(dotted, name, dynamic)) return output;
                MethodNode buffer = methods.get(name + descriptor);
                if (buffer == null) return output;
                TraceAdvice advice = new TraceAdvice(output, access, name, descriptor, dotted, buffer,
                    config.captureLines && level != TraceLevel.CALLS, localScopes.get(name + descriptor));
                advice.analyzer = new AnalyzerAdapter(source.name, access, name, descriptor, advice);
                return advice.analyzer;
            }
        });
        return writer.toByteArray();
    }

    private boolean includesMethod(String owner, String method, DynamicTarget dynamic) {
        return config.includesMethod(owner, method) || (dynamic != null && dynamic.matches(owner, method) && !config.excludesMethod(owner, method));
    }

    private static final class SafeClassWriter extends ClassWriter {
        private final ClassHierarchy hierarchy;
        SafeClassWriter(int flags, ClassHierarchy hierarchy) { super(flags); this.hierarchy = hierarchy; }
        @Override protected String getCommonSuperClass(String left, String right) { return hierarchy.common(left, right); }
    }

    private static Map<Label, List<LocalVariableNode>> lineVariables(MethodNode method) {
        Map<LabelNode, List<LocalVariableNode>> starts = new HashMap<>(), ends = new HashMap<>();
        java.util.Set<LabelNode> lines = new java.util.HashSet<>();
        if (method.localVariables != null) for (LocalVariableNode variable : method.localVariables) {
            if (variable.start == variable.end) continue;
            starts.computeIfAbsent(variable.start, key -> new ArrayList<>()).add(variable);
            ends.computeIfAbsent(variable.end, key -> new ArrayList<>()).add(variable);
        }
        for (AbstractInsnNode node : method.instructions) if (node instanceof org.objectweb.asm.tree.LineNumberNode)
            lines.add(((org.objectweb.asm.tree.LineNumberNode) node).start);
        java.util.Set<LocalVariableNode> active = new java.util.LinkedHashSet<>();
        Map<Label, List<LocalVariableNode>> result = new HashMap<>();
        for (AbstractInsnNode node : method.instructions) if (node instanceof LabelNode) {
            LabelNode label = (LabelNode) node;
            List<LocalVariableNode> ending = ends.get(label), starting = starts.get(label);
            if (ending != null) active.removeAll(ending);
            if (starting != null) active.addAll(starting);
            if (lines.contains(label)) result.put(label.getLabel(), new ArrayList<>(active));
        }
        return result;
    }

    private static final class TraceAdvice extends AdviceAdapter {
        private final String owner;
        private final String methodName;
        private final String descriptor;
        private final Map<Label, List<LocalVariableNode>> localScopes;
        private final boolean captureLines;
        private int scopeLocal;
        private boolean entered;
        private AnalyzerAdapter analyzer;
        private final Label bodyStart = new Label();
        private final List<TryCatchBlockNode> originalHandlers = new ArrayList<>();
        private final List<TypeAnnotationNode> visibleCatchAnnotations = new ArrayList<>();
        private final List<TypeAnnotationNode> invisibleCatchAnnotations = new ArrayList<>();
        private int injectedHandlers;

        TraceAdvice(org.objectweb.asm.MethodVisitor target, int access, String name, String descriptor,
                    String owner, MethodNode source, boolean captureLines, Map<Label, List<LocalVariableNode>> localScopes) {
            super(Opcodes.ASM9, target, access, name, descriptor);
            this.owner = owner;
            this.methodName = name;
            this.descriptor = descriptor;
            this.captureLines = captureLines;
            this.localScopes = localScopes == null ? java.util.Collections.emptyMap() : localScopes;
        }

        @Override protected void onMethodEnter() {
            scopeLocal = newLocal(SCOPE);
            visitInsn(Opcodes.ACONST_NULL);
            storeLocal(scopeLocal);
            guarded(() -> {
                Label inactive = new Label();
                invokeStatic(RECORDER, ACTIVE);
                ifZCmp(EQ, inactive);
                push(owner); push(methodName); push(descriptor);
                if ((methodAccess & Opcodes.ACC_STATIC) == 0) loadThis(); else visitInsn(Opcodes.ACONST_NULL);
                if (captureLines) loadArgArray(); else visitInsn(Opcodes.ACONST_NULL);
                invokeStatic(RECORDER, ENTER);
                storeLocal(scopeLocal);
                mark(inactive);
            });
            mark(bodyStart);
            entered = true;
        }

        @Override public void visitLineNumber(int line, Label start) {
            super.visitLineNumber(line, start);
            if (!captureLines || !entered || analyzer.stack == null) return;
            List<Type> stackTypes = new ArrayList<>();
            for (Object item : analyzer.stack) {
                // A snapshot between NEW and invokespecial must not expose an uninitialized object.
                if (item instanceof Label || Opcodes.UNINITIALIZED_THIS.equals(item)) return;
                if (Opcodes.TOP.equals(item)) continue;
                if (Opcodes.INTEGER.equals(item)) stackTypes.add(Type.INT_TYPE);
                else if (Opcodes.FLOAT.equals(item)) stackTypes.add(Type.FLOAT_TYPE);
                else if (Opcodes.LONG.equals(item)) stackTypes.add(Type.LONG_TYPE);
                else if (Opcodes.DOUBLE.equals(item)) stackTypes.add(Type.DOUBLE_TYPE);
                else if (item instanceof String) stackTypes.add(Type.getObjectType((String) item));
                else stackTypes.add(Type.getType(Object.class));
            }
            int[] savedStack = new int[stackTypes.size()];
            for (int i = stackTypes.size() - 1; i >= 0; i--) {
                savedStack[i] = newLocal(stackTypes.get(i));
                storeLocal(savedStack[i]);
            }
            List<LocalVariableNode> active = localScopes.getOrDefault(start, java.util.Collections.emptyList());
            Label inactive = new Label();
            guarded(() -> {
                loadLocal(scopeLocal); push(line);
                invokeStatic(RECORDER, new org.objectweb.asm.commons.Method("shouldCaptureSampledLine", Type.BOOLEAN_TYPE, new Type[] { SCOPE, Type.INT_TYPE }));
                ifZCmp(EQ, inactive);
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
            });
            mark(inactive);
            for (int local : savedStack) loadLocal(local);
        }

        @Override protected void onMethodExit(int opcode) {
            // ATHROW may be caught inside this method. Only the outer handler records an escaping failure.
            if (!entered || opcode == ATHROW) return;
            if (opcode == RETURN) {
                guarded(() -> {
                    Label inactive = new Label();
                    loadLocal(scopeLocal); ifNull(inactive);
                    loadLocal(scopeLocal); visitInsn(ACONST_NULL); visitInsn(ACONST_NULL); invokeStatic(RECORDER, EXIT);
                    mark(inactive);
                });
            } else {
                Type type = Type.getReturnType(methodDesc);
                int returned = newLocal(type); storeLocal(returned);
                guarded(() -> {
                    Label inactive = new Label();
                    loadLocal(scopeLocal); ifNull(inactive);
                    loadLocal(scopeLocal); loadLocal(returned); box(type); visitInsn(ACONST_NULL); invokeStatic(RECORDER, EXIT);
                    mark(inactive);
                });
                loadLocal(returned);
            }
        }

        @Override public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            originalHandlers.add(new TryCatchBlockNode(
                new LabelNode(start), new LabelNode(end), new LabelNode(handler), type));
        }

        @Override public AnnotationVisitor visitTryCatchAnnotation(int typeRef, TypePath typePath,
                                                                   String descriptor, boolean visible) {
            TypeAnnotationNode annotation = new TypeAnnotationNode(typeRef, typePath, descriptor);
            (visible ? visibleCatchAnnotations : invisibleCatchAnnotations).add(annotation);
            return annotation;
        }

        private void guarded(Runnable emission) {
            Label start = new Label(), end = new Label(), handler = new Label(), done = new Label();
            // Recorder failures must be handled before the application's own catch blocks.
            super.visitTryCatchBlock(start, end, handler, "java/lang/Throwable");
            injectedHandlers++;
            mark(start);
            emission.run();
            mark(end);
            goTo(done);
            mark(handler);
            pop();
            mark(done);
        }

        @Override public void visitMaxs(int maxStack, int maxLocals) {
            for (TryCatchBlockNode handler : originalHandlers) {
                super.visitTryCatchBlock(handler.start.getLabel(), handler.end.getLabel(), handler.handler.getLabel(), handler.type);
            }
            writeCatchAnnotations(visibleCatchAnnotations, true);
            writeCatchAnnotations(invisibleCatchAnnotations, false);
            if (entered) {
                Label bodyEnd = new Label(), handler = new Label();
                mark(bodyEnd);
                // Registered last so application catch/finally blocks retain their original priority.
                super.visitTryCatchBlock(bodyStart, bodyEnd, handler, "java/lang/Throwable");
                mark(handler);
                int error = newLocal(Type.getType(Throwable.class));
                storeLocal(error);
                guarded(() -> {
                    loadLocal(scopeLocal); visitInsn(ACONST_NULL); loadLocal(error); invokeStatic(RECORDER, EXIT);
                });
                loadLocal(error);
                mv.visitInsn(ATHROW);
            }
            super.visitMaxs(maxStack, maxLocals);
        }

        private void writeCatchAnnotations(List<TypeAnnotationNode> annotations, boolean visible) {
            for (TypeAnnotationNode annotation : annotations) {
                int originalIndex = new TypeReference(annotation.typeRef).getTryCatchBlockIndex();
                int typeRef = TypeReference.newTryCatchReference(originalIndex + injectedHandlers).getValue();
                annotation.accept(super.visitTryCatchAnnotation(typeRef, annotation.typePath, annotation.desc, visible));
            }
        }
    }
}
