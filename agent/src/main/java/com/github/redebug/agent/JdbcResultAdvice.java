package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** Observe only getters actually invoked by the application. Never advance a cursor. */
public final class JdbcResultAdvice {
    @Advice.OnMethodExit(suppress = Throwable.class)
    public static void exit(@Advice.This Object resultSet, @Advice.Argument(0) Object column,
                            @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object value) {
        if (!Recorder.isTracing()) return;
        JdbcCapture.resultValue(resultSet, column, value);
    }
}
