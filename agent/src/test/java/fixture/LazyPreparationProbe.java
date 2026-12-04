package fixture;

import com.github.redebug.agent.InstrumentationProbeSupport;
import com.github.redebug.agent.Recorder;

public final class LazyPreparationProbe {
    public static void main(String[] args) throws Exception {
        // Load business classes before preparation, including a child loader.
        if (work() <= 0) throw new AssertionError();
        Class<?> child = new ChildLoader().loadClass("fixture.LazyPreparationProbe$Child");
        child.getMethod("time").invoke(null);
        InstrumentationProbeSupport.prepare();
        InstrumentationProbeSupport.prepare(); // Must be idempotent.
        Recorder.RequestScope scope = InstrumentationProbeSupport.begin();
        work(); child.getMethod("time").invoke(null);
        InstrumentationProbeSupport.finish(scope);
        InstrumentationProbeSupport.assertIdle();
        System.out.println("PROBE_OK"); System.exit(0);
    }
    public static long work() { long now = System.currentTimeMillis(); return now; }
    public static final class Child { public static long time() { return System.currentTimeMillis(); } }
    private static final class ChildLoader extends ClassLoader {
        ChildLoader() { super(LazyPreparationProbe.class.getClassLoader()); }
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            if (!name.equals("fixture.LazyPreparationProbe$Child")) return super.loadClass(name);
            Class<?> loaded = findLoadedClass(name); if (loaded != null) return loaded;
            try (java.io.InputStream input = getResourceAsStream(name.replace('.', '/') + ".class")) {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int count;
                while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
                byte[] data = bytes.toByteArray(); return defineClass(name, data, 0, data.length);
            } catch (java.io.IOException failure) { throw new ClassNotFoundException(name, failure); }
        }
    }
}
