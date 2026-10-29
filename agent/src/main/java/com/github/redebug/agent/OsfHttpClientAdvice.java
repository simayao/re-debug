package com.github.redebug.agent;

import net.bytebuddy.asm.Advice;

/** OSF 3.3 creates and sends its JDK HTTP request inside the dependency itself. */
public final class OsfHttpClientAdvice {
    private OsfHttpClientAdvice() {}

    @Advice.OnMethodExit(suppress = Throwable.class)
    public static void exit(@Advice.Return Object builder) {
        HttpTracePropagation.jdkRequestBuilder(builder);
    }
}
