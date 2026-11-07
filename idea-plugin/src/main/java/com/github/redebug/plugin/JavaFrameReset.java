package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.intellij.debugger.jdi.ThreadReferenceProxyImpl;
import com.sun.jdi.Location;

final class JavaFrameReset {
    private JavaFrameReset() {}
    static String unavailable(ThreadReferenceProxyImpl thread, int index) throws Exception {
        if (!thread.getVirtualMachine().canPopFrames()) return "Target JVM does not support Reset Frame";
        int count = thread.frameCount();
        if (index < 0 || index >= count) return "Frame index out of range";
        if (index == count - 1) return "The bottom frame has no caller and cannot be reset";
        for (int i = 0; i <= index + 1; i++) if (thread.frame(i).location().method().isNative())
            return "Reset cannot cross a native frame or return into a native caller";
        return null;
    }
    static JsonObject location(Location location) {
        JsonObject result = new JsonObject(); result.addProperty("class", location.declaringType().name());
        result.addProperty("method", location.method().name()); result.addProperty("line", location.lineNumber()); return result;
    }
}
