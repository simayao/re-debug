package com.github.redebug.agent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class AdviceBoundaryVisibilityTest {
    @Test
    void methodsCalledFromInlinedAdviceArePublic() throws Exception {
        assertPublic(Recorder.class.getDeclaredMethod("maxBodyBytes"));
        assertPublic(Recorder.class.getDeclaredMethod("begin", RequestCapture.class));
        assertPublic(Recorder.class.getDeclaredMethod(
            "finish", Recorder.RequestScope.class, Object.class, Throwable.class));
        assertPublic(Recorder.class.getDeclaredMethod(
            "methodEnter", String.class, String.class, String.class));
        assertPublic(Recorder.class.getDeclaredMethod(
            "methodExit", Recorder.MethodScope.class, Throwable.class));
        assertPublic(RequestCapture.class.getDeclaredMethod("wrap", Object.class, int.class));
    }

    private static void assertPublic(Method method) {
        assertTrue(Modifier.isPublic(method.getModifiers()),
            method.getDeclaringClass().getSimpleName() + "." + method.getName()
                + " must be public because Byte Buddy Advice is inlined into other packages");
    }
}
