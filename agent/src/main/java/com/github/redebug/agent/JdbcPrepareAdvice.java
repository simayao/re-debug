package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/** Associates a PreparedStatement instance with the SQL passed to the connection. */
public final class JdbcPrepareAdvice {
    private JdbcPrepareAdvice() {}

    @Advice.OnMethodExit(suppress = Throwable.class)
    public static void exit(@Advice.AllArguments Object[] arguments,
                            @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object statement) {
        if (statement == null || arguments.length == 0 || !(arguments[0] instanceof String)) return;
        JdbcCapture.prepared(statement, (String) arguments[0]);
    }
}
