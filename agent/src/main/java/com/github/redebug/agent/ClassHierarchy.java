package com.github.redebug.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import java.io.InputStream;
import java.io.IOException;
import java.util.*;

/** Reads headers only. Cache values contain no Class or loader references. */
final class ClassHierarchy {
    private static final Map<ClassLoader, Map<String, Header>> CACHES = Collections.synchronizedMap(new WeakHashMap<ClassLoader, Map<String, Header>>());
    private final ClassLoader loader;
    private final Map<String, Header> cache;
    private final Map<String, Header> current = new HashMap<>();
    ClassHierarchy(ClassLoader loader) {
        this.loader = loader;
        synchronized (CACHES) {
            Map<String, Header> found = CACHES.get(loader);
            if (found == null) { found = Collections.synchronizedMap(new HashMap<String, Header>()); CACHES.put(loader, found); }
            cache = found;
        }
    }
    void seed(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        current.put(reader.getClassName(), new Header(reader));
    }
    private Header header(String name) {
        Header own = current.get(name); if (own != null) return own;
        Header found = cache.get(name); if (found != null) return found;
        try (InputStream input = loader == null ? ClassLoader.getSystemResourceAsStream(name + ".class") : loader.getResourceAsStream(name + ".class")) {
            if (input == null) throw new IllegalStateException("Missing hierarchy resource: " + name);
            found = new Header(new ClassReader(input));
            // Bound metadata retained per loader. Missing resources are deliberately not cached.
            synchronized (cache) { if (cache.size() >= 20000) cache.clear(); cache.put(name, found); }
            return found;
        } catch (IOException failure) { throw new IllegalStateException("Cannot read hierarchy: " + name, failure); }
    }
    boolean isAssignable(String target, String source) { return isAssignable(target, source, new HashSet<String>()); }
    private boolean isAssignable(String target, String source, Set<String> seen) {
        if (target.equals(source) || "java/lang/Object".equals(target)) return true;
        if (source.startsWith("[")) {
            if ("java/lang/Cloneable".equals(target) || "java/io/Serializable".equals(target)) return true;
            if (!target.startsWith("[")) return false;
            String a = target.substring(1), b = source.substring(1);
            if (a.length() == 1 || b.length() == 1) return a.equals(b);
            return isAssignable(component(a), component(b), seen);
        }
        if (target.startsWith("[") || !seen.add(source)) return false;
        Header h = header(source);
        for (String iface : h.interfaces) if (isAssignable(target, iface, seen)) return true;
        return h.parent != null && isAssignable(target, h.parent, seen);
    }
    String common(String left, String right) {
        if (isAssignable(left, right)) return left;
        if (isAssignable(right, left)) return right;
        if (left.startsWith("[") && right.startsWith("[")) {
            String a = left.substring(1), b = right.substring(1);
            if (a.length() > 1 && b.length() > 1) {
                String common = common(component(a), component(b));
                return "[" + (common.startsWith("[") ? common : "L" + common + ";");
            }
            return "java/lang/Object";
        }
        if (left.startsWith("[") || right.startsWith("[") || header(left).isInterface || header(right).isInterface) return "java/lang/Object";
        String parent = header(left).parent;
        while (parent != null) {
            if (isAssignable(parent, right)) return parent;
            parent = header(parent).parent;
        }
        return "java/lang/Object";
    }
    private static String component(String descriptor) { return descriptor.startsWith("L") ? descriptor.substring(1, descriptor.length()-1) : descriptor; }
    private static final class Header {
        final String parent; final String[] interfaces; final boolean isInterface;
        Header(ClassReader r) { parent = r.getSuperName(); interfaces = r.getInterfaces(); isInterface = (r.getAccess() & Opcodes.ACC_INTERFACE) != 0; }
    }
}
