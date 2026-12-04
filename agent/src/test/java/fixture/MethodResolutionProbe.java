package fixture;

import com.github.redebug.agent.InstrumentationProbeSupport;
import com.github.redebug.agent.Recorder;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.HashMap;
import org.objectweb.asm.Opcodes;

/** Valid JVM calls whose erased/signature-polymorphic descriptors defeat strict resolution. */
public final class MethodResolutionProbe {
    public static void main(String[] arguments) throws Throwable {
        Recorder.RequestScope request = InstrumentationProbeSupport.begin();
        Json json = new Json();
        if (json.put("key", "value") != null || !"value".equals(json.get("key"))) {
            throw new AssertionError("Map semantics changed");
        }
        if (!"value".equals(erasedPut(json, "key", "updated"))
            || !"updated".equals(json.get("key"))) {
            throw new AssertionError("Erased bridge invocation changed");
        }
        MethodHandle identity = MethodHandles.identity(String.class);
        if (!"value".equals((String) identity.invokeExact("value"))) {
            throw new AssertionError("MethodHandle semantics changed");
        }
        System.currentTimeMillis();
        InstrumentationProbeSupport.finish(request);
        System.out.println("PROBE_OK");
        System.exit(0);
    }

    public static final class Json extends HashMap<String, Object> {
        @Override public Object put(String key, Object value) { return super.put(key, value); }
    }

    private static Object erasedPut(Json json, Object key, Object value) throws Exception {
        // Invoke the compiler-generated bridge using exactly put(Object,Object):Object.
        org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "fixture/ErasedJsonCaller", null, "java/lang/Object", null);
        org.objectweb.asm.MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "put",
            "(Lfixture/MethodResolutionProbe$Json;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", null, null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "fixture/MethodResolutionProbe$Json", "put",
            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(3, 3);
        method.visitEnd();
        writer.visitEnd();
        return new BridgeLoader().define(writer.toByteArray()).getMethod("put", Json.class, Object.class, Object.class)
            .invoke(null, json, key, value);
    }

    private static final class BridgeLoader extends ClassLoader {
        BridgeLoader() { super(MethodResolutionProbe.class.getClassLoader()); }
        Class<?> define(byte[] bytes) { return defineClass("fixture.ErasedJsonCaller", bytes, 0, bytes.length); }
    }
}
