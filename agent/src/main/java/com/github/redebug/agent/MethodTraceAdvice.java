package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

public final class MethodTraceAdvice {
    private MethodTraceAdvice() {}

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static Recorder.MethodScope enter(@Advice.Origin("#t") String className,
                                             @Advice.Origin("#m") String methodName,
                                             @Advice.Origin("#d") String descriptor,
                                             @Advice.This(optional = true, typing = Assigner.Typing.DYNAMIC) Object receiver,
                                             @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) Object[] arguments) {
        return Recorder.methodEnter(className, methodName, descriptor, receiver, arguments);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter Recorder.MethodScope scope,
                            @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object returnValue,
                            @Advice.Thrown Throwable failure) {
        Recorder.methodExit(scope, returnValue, failure);
    }
}
