package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

public final class DispatcherAdvice {
    private DispatcherAdvice() {}

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static Recorder.RequestScope enter(
        @Advice.Argument(value = 0, readOnly = false, typing = Assigner.Typing.DYNAMIC) Object request) {
        RequestCapture capture = RequestCapture.wrap(request, Recorder.maxBodyBytes());
        request = capture.wrappedRequest();
        return Recorder.begin(capture);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter Recorder.RequestScope scope,
                            @Advice.Argument(1) Object response,
                            @Advice.Thrown Throwable failure) {
        Recorder.finish(scope, response, failure);
    }
}
