package com.github.redebug.agent;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

final class ClassHierarchyTest {
    @Test void resolvesClassesInterfacesAndArraysWithoutLoadingTargetClasses() {
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("java.util.")) throw new AssertionError("must not load: " + name);
                return super.loadClass(name, resolve);
            }
        };
        ClassHierarchy h = new ClassHierarchy(loader);
        assertTrue(h.isAssignable("java/util/concurrent/Executor", "java/util/concurrent/ThreadPoolExecutor"));
        assertEquals("java/util/AbstractList", h.common("java/util/ArrayList", "java/util/LinkedList"));
        assertEquals("[Ljava/lang/Object;", h.common("[Ljava/lang/String;", "[Ljava/lang/Integer;"));
        assertEquals("[Ljava/lang/Object;", h.common("[[I", "[[J"));
        assertEquals("java/lang/Object", h.common("[I", "[J"));
        assertTrue(h.isAssignable("java/io/Serializable", "[I"));
        assertFalse(h.isAssignable("[[Ljava/lang/Object;", "[[I"));
    }
    @Test void usesCurrentBytesForGeneratedClassesAndFailsClosedOnMissingResources() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "generated/Fresh", null, "java/util/ArrayList", null); writer.visitEnd();
        ClassHierarchy h = new ClassHierarchy(getClass().getClassLoader()); h.seed(writer.toByteArray());
        assertTrue(h.isAssignable("java/util/List", "generated/Fresh"));
        assertThrows(IllegalStateException.class, () -> h.common("generated/Missing", "java/lang/String"));
    }
}
