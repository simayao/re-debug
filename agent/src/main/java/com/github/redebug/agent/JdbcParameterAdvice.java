package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;

/** Captures the common PreparedStatement setter calls (index, value). */
public final class JdbcParameterAdvice {
    private JdbcParameterAdvice() {}

    @Advice.OnMethodExit(suppress = Throwable.class)
    public static void exit(@Advice.This Object statement,
                            @Advice.AllArguments Object[] arguments) {
        if (arguments.length == 2 && arguments[0] instanceof Number) {
            JdbcCapture.parameter(statement, ((Number) arguments[0]).intValue(), arguments[1]);
        }
    }
}
