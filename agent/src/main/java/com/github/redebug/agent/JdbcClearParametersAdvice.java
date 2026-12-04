package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;

public final class JdbcClearParametersAdvice {
    @Advice.OnMethodExit(suppress = Throwable.class)
    public static void exit(@Advice.This Object statement) { JdbcCapture.clearParameters(statement); }
}
