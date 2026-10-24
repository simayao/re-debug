package com.github.redebug.agent;

import org.objectweb.asm.*;
import org.objectweb.asm.commons.AdviceAdapter;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Minimal lifecycle hooks retain SQL/parameters created before lazy full preparation. */
final class StartupJdbcTransformer implements ClassFileTransformer {
    @Override public byte[] transform(ClassLoader loader, String name, Class<?> redefining, ProtectionDomain domain, byte[] bytes) {
        if (name == null || name.startsWith("java/") || name.startsWith("javax/") || name.startsWith("jakarta/")
            || name.startsWith("sun/") || name.startsWith("jdk/") || name.startsWith("com/sun/")
            || name.startsWith("com/github/redebug/agent/") || name.startsWith("net/bytebuddy/") || name.startsWith("org/objectweb/asm/")) return null;
        try {
            ClassReader reader = new ClassReader(bytes);
            if ((reader.getAccess() & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ANNOTATION)) != 0) return null;
            ClassHierarchy hierarchy = new ClassHierarchy(loader); hierarchy.seed(bytes);
            boolean connection = hierarchy.isAssignable("java/sql/Connection", name);
            boolean statement = hierarchy.isAssignable("java/sql/Statement", name);
            if (!connection && !statement) return null;
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            final boolean[] changed = {false};
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override public MethodVisitor visitMethod(int access, String method, String desc, String signature, String[] exceptions) {
                    MethodVisitor output = super.visitMethod(access, method, desc, signature, exceptions);
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_STATIC)) != 0) return output;
                    Type[] args = Type.getArgumentTypes(desc); Type result = Type.getReturnType(desc);
                    boolean prepare = connection && method.equals("prepareStatement") && args.length > 0 && args[0].equals(Type.getType(String.class)) && result.getSort() == Type.OBJECT;
                    boolean parameter = statement && method.startsWith("set") && args.length >= 2 && args.length <= 4 && args[0].equals(Type.INT_TYPE);
                    boolean clear = statement && method.equals("clearParameters") && args.length == 0;
                    if (!prepare && !parameter && !clear) return output;
                    changed[0] = true;
                    return new AdviceAdapter(Opcodes.ASM9, output, access, method, desc) {
                        @Override protected void onMethodExit(int opcode) {
                            if (opcode == ATHROW) return;
                            Type capture = Type.getType(JdbcCapture.class);
                            if (prepare && opcode == ARETURN) {
                                dup(); loadArg(0);
                                invokeStatic(capture, new org.objectweb.asm.commons.Method("startupPrepared", "(Ljava/lang/Object;Ljava/lang/String;)V"));
                            } else if (parameter) {
                                loadThis(); loadArg(0);
                                if (method.equals("setNull")) visitInsn(ACONST_NULL); else { loadArg(1); box(args[1]); }
                                invokeStatic(capture, new org.objectweb.asm.commons.Method("startupParameter", "(Ljava/lang/Object;ILjava/lang/Object;)V"));
                            } else if (clear) {
                                loadThis(); invokeStatic(capture, new org.objectweb.asm.commons.Method("startupClearParameters", "(Ljava/lang/Object;)V"));
                            }
                        }
                    };
                }
            }, ClassReader.EXPAND_FRAMES);
            return changed[0] ? writer.toByteArray() : null;
        } catch (Throwable failure) {
            // Header resolution may be unavailable for generated classes; no SQL promise in that case.
            PerformanceDiagnostics.failure(name + " startup JDBC", failure); return null;
        }
    }
}
