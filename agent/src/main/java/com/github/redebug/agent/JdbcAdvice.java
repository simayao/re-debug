package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** Captures JDBC Statement executions without changing their return values. */
public final class JdbcAdvice {
    private JdbcAdvice() {}

    @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
    public static void exit(@Advice.This Object statement,
                            @Advice.AllArguments Object[] arguments,
                            @Advice.Origin("#m") String operation,
                            @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object result,
                            @Advice.Thrown Throwable failure) {
        if (!Recorder.isTracing()) return;
        String sql = arguments.length > 0 && arguments[0] instanceof String
            ? (String) arguments[0] : null;
        JdbcCapture.executed(statement, operation, sql, result, failure);
    }
}
