package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

import java.util.concurrent.Callable;

/** Propagates recording context through Spring TaskExecutor/@Async adapters. */
public final class AsyncTaskAdvice {
    private AsyncTaskAdvice() {}

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static void enter(
        @Advice.Argument(value = 0, readOnly = false, typing = Assigner.Typing.DYNAMIC) Object task) {
        if (task instanceof Runnable) task = AsyncContext.wrap((Runnable) task);
        else if (task instanceof Callable<?>) task = AsyncContext.wrap((Callable<?>) task);
    }
}
