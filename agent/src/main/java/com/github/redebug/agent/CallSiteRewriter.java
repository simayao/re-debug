package com.github.redebug.agent;

import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Rewrites only recognized invocations; leaves invokedynamic bootstrap handles untouched. */
final class CallSiteRewriter extends MethodVisitor {
    private static final String ASYNC = "com/github/redebug/agent/AsyncContext";
    private final ClassHierarchy hierarchy;
    CallSiteRewriter(MethodVisitor next, ClassHierarchy hierarchy) { super(Opcodes.ASM9, next); this.hierarchy = hierarchy; }
    @Override public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
        if (opcode == Opcodes.INVOKESTATIC && owner.equals("java/lang/System") && name.equals("currentTimeMillis") && desc.equals("()J")) {
            super.visitMethodInsn(opcode, "com/github/redebug/agent/DeterministicTime", name, desc, false); return;
        }
        if (opcode == Opcodes.INVOKESTATIC && owner.equals("java/util/concurrent/CompletableFuture")
            && ((name.equals("runAsync") && (desc.equals("(Ljava/lang/Runnable;)Ljava/util/concurrent/CompletableFuture;") || desc.equals("(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")))
             || (name.equals("supplyAsync") && (desc.equals("(Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;") || desc.equals("(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))))) {
            super.visitMethodInsn(opcode, ASYNC, name, desc, false); return;
        }
        if (opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKEINTERFACE) {
            String receiver = null;
            if (name.equals("execute") && desc.equals("(Ljava/lang/Runnable;)V")) receiver = "java/util/concurrent/Executor";
            if (name.equals("submit") && (desc.equals("(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;")
                || desc.equals("(Ljava/util/concurrent/Callable;)Ljava/util/concurrent/Future;")
                || desc.equals("(Ljava/lang/Runnable;Ljava/lang/Object;)Ljava/util/concurrent/Future;"))) receiver = "java/util/concurrent/ExecutorService";
            if (receiver != null && hierarchy.isAssignable(receiver, owner)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, ASYNC, name, "(L" + receiver + ";" + desc.substring(1), false); return;
            }
        }
        super.visitMethodInsn(opcode, owner, name, desc, itf);
    }
}
