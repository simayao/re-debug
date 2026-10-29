package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;

public final class HttpClientAdvice {
    private HttpClientAdvice() {}
    @Advice.OnMethodEnter(suppress = Throwable.class)
    public static void enter(@Advice.This Object request) { HttpTracePropagation.springRequest(request); }
}
