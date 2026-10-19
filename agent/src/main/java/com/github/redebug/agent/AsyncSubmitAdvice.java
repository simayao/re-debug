package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;
import java.util.concurrent.Future;

/** Tracks cancellation only for submit methods whose declared return type is Future. */
public final class AsyncSubmitAdvice {
    private AsyncSubmitAdvice() {}

    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static AsyncContext.SubmissionScope enter(
        @Advice.Argument(value = 0, readOnly = false, typing = Assigner.Typing.DYNAMIC) Object task) {
        task = AsyncContext.wrapTask(task);
        return AsyncContext.enterSubmission(task);
    }

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.Enter AsyncContext.SubmissionScope submission,
                            @Advice.Return(readOnly = false) Future<?> result,
                            @Advice.Thrown Throwable failure) {
        if (submission == null) return;
        try {
            if (failure != null) AsyncContext.rejected(submission.task);
            else if (result != null) result = AsyncContext.trackFuture(result, submission.task);
        } finally { AsyncContext.endSubmission(submission); }
    }
}
