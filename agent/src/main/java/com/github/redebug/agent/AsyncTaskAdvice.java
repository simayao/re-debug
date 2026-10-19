package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** Propagates recording context through Spring TaskExecutor/@Async adapters. */
public final class AsyncTaskAdvice {
    private AsyncTaskAdvice() {}

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static Object enter(
        @Advice.Argument(value = 0, readOnly = false, typing = Assigner.Typing.DYNAMIC) Object task) {
        task = AsyncContext.wrapTask(task);
        return task;
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter Object task, @Advice.Thrown Throwable failure) {
        if (failure != null) AsyncContext.rejected(task);
    }
}
