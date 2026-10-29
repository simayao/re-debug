package com.github.redebug.agent;

import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Rewrites only recognized invocations; leaves invokedynamic bootstrap handles untouched. */
final class CallSiteRewriter extends MethodVisitor {
    private static final String HTTP = "com/github/redebug/agent/HttpTracePropagation";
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
            if (((name.equals("getInputStream") && desc.equals("()Ljava/io/InputStream;"))
                || (name.equals("getOutputStream") && desc.equals("()Ljava/io/OutputStream;"))
                || (name.equals("connect") && desc.equals("()V"))) && hierarchy.isAssignable("java/net/URLConnection", owner)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, HTTP, name, "(Ljava/net/URLConnection;" + desc.substring(1), false); return;
            }
            if (name.equals("getResponseCode") && desc.equals("()I") && hierarchy.isAssignable("java/net/HttpURLConnection", owner)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, HTTP, name, "(Ljava/net/HttpURLConnection;)I", false); return;
            }
            String parameters = "(Ljava/net/http/HttpRequest;Ljava/net/http/HttpResponse$BodyHandler;";
            boolean push = desc.equals(parameters + "Ljava/net/http/HttpResponse$PushPromiseHandler;)Ljava/util/concurrent/CompletableFuture;");
            if (((name.equals("send") && desc.equals(parameters + ")Ljava/net/http/HttpResponse;"))
                    || (name.equals("sendAsync") && (push || desc.equals(parameters + ")Ljava/util/concurrent/CompletableFuture;"))))
                && hierarchy.isAssignable("java/net/http/HttpClient", owner)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, HTTP, name,
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;" + (push ? "Ljava/lang/Object;" : "") + ")Ljava/lang/Object;", false);
                super.visitTypeInsn(Opcodes.CHECKCAST, name.equals("send") ? "java/net/http/HttpResponse" : "java/util/concurrent/CompletableFuture"); return;
            }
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
