package com.github.redebug.plugin;

import com.intellij.execution.Executor;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ReDebugExecutorStartupTest {
    @Test
    public void actionRegistrationDoesNotLoadHistoryClasses() throws Exception {
        var loader = new ClassLoader(ReDebugExecutor.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(HistoryText.class.getName())) throw new ClassNotFoundException(name);
                if (!name.startsWith("com.github.redebug.plugin.")) return super.loadClass(name, resolve);
                Class<?> type = findLoadedClass(name);
                if (type == null) type = findClass(name);
                if (resolve) resolveClass(type);
                return type;
            }

            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                try (var source = getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (source == null) throw new ClassNotFoundException(name);
                    byte[] bytes = source.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException failure) {
                    throw new ClassNotFoundException(name, failure);
                }
            }
        };
        var executor = (Executor) loader.loadClass(ReDebugExecutor.class.getName()).getConstructor().newInstance();
        assertTrue(executor.getStartActionText().contains("ReDebug"));
        assertTrue(executor.getStartActionText("Sample").contains("Sample"));
        assertFalse(executor.getDescription().isBlank());
    }
}
