package com.github.redebug.agent;

import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.asm.MemberSubstitution;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.utility.JavaModule;

import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

import static net.bytebuddy.matcher.ElementMatchers.*;

public final class ReDebugAgent {
    private ReDebugAgent() {}

    static String version() {
        String version = ReDebugAgent.class.getPackage().getImplementationVersion();
        return version == null ? "development" : version;
    }

    public static void premain(String arguments, Instrumentation instrumentation) {
        install(arguments, instrumentation);
    }

    public static void agentmain(String arguments, Instrumentation instrumentation) {
        install(arguments, instrumentation);
    }

    private static void install(String arguments, Instrumentation instrumentation) {
        System.err.println("[ReDebug] Runtime Java " + System.getProperty("java.version")
            + "; agent=" + librarySource(ReDebugAgent.class)
            + "; Byte Buddy=" + librarySource(AgentBuilder.class)
            + "; ASM=" + librarySource(org.objectweb.asm.ClassReader.class));
        AgentConfig config = AgentConfig.parse(arguments);
        Recorder.initialize(config);
        com.sun.net.httpserver.HttpServer controlServer = ControlServer.start(config);
        if (config.includePrefixes.isEmpty()) {
            System.err.println("[ReDebug] Application tracing is disabled: configure App packages and restart the application.");
        }
        instrumentation.addTransformer(new LineTraceTransformer(config), false);

        AgentBuilder builder = new AgentBuilder.Default()
            .disableClassFormatChanges()
            .ignore(nameStartsWith("net.bytebuddy.")
                .or(nameStartsWith("org.objectweb.asm."))
                .or(nameStartsWith("com.github.redebug.agent."))
                .or(nameStartsWith("java."))
                .or(nameStartsWith("javax."))
                .or(nameStartsWith("jakarta."))
                .or(nameStartsWith("sun."))
                .or(nameStartsWith("jdk."))
                .or(nameStartsWith("com.sun.")))
            .type(named("org.springframework.web.servlet.DispatcherServlet"))
            .transform(new AgentBuilder.Transformer() {
                @Override
                public DynamicType.Builder<?> transform(DynamicType.Builder<?> target,
                                                        TypeDescription type,
                                                        ClassLoader classLoader,
                                                        JavaModule module,
                                                        ProtectionDomain domain) {
                    return target.visit(Advice.to(DispatcherAdvice.class)
                        .on(named("doDispatch").and(takesArguments(2))));
                }
            })
            .type(new ApplicationTypeMatcher(config))
            .transform(new AgentBuilder.Transformer() {
                @Override
                public DynamicType.Builder<?> transform(DynamicType.Builder<?> target,
                                                        TypeDescription type,
                                                        ClassLoader classLoader,
                                                        JavaModule module,
                                                        ProtectionDomain domain) {
                    return target
                        // Make wall-clock reads deterministic during replay. The replacement is
                        // limited to application bytecode, so the agent itself remains unaffected.
                        // Unrelated bridge/signature-polymorphic calls may not resolve in
                        // Byte Buddy's method graph. Preserve them instead of rejecting the class.
                        .visit(MemberSubstitution.relaxed()
                            .method(named("currentTimeMillis").and(isDeclaredBy(System.class)).and(isStatic()))
                            .replaceWith(currentTimeMethod())
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("execute").and(takesArguments(Runnable.class))
                                .and(isDeclaredBy(hasSuperType(named("java.util.concurrent.Executor")))))
                            .onVirtualCall()
                            .replaceWith(asyncExecuteMethod())
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("submit").and(takesArguments(Runnable.class))
                                .and(returns(java.util.concurrent.Future.class))
                                .and(isDeclaredBy(hasSuperType(named("java.util.concurrent.ExecutorService")))))
                            .onVirtualCall()
                            .replaceWith(asyncMethod("submit", java.util.concurrent.ExecutorService.class, Runnable.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("submit").and(takesArguments(java.util.concurrent.Callable.class))
                                .and(returns(java.util.concurrent.Future.class))
                                .and(isDeclaredBy(hasSuperType(named("java.util.concurrent.ExecutorService")))))
                            .onVirtualCall()
                            .replaceWith(asyncMethod("submit", java.util.concurrent.ExecutorService.class, java.util.concurrent.Callable.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("submit").and(takesArguments(Runnable.class, Object.class))
                                .and(returns(java.util.concurrent.Future.class))
                                .and(isDeclaredBy(hasSuperType(named("java.util.concurrent.ExecutorService")))))
                            .onVirtualCall()
                            .replaceWith(asyncMethod("submit", java.util.concurrent.ExecutorService.class, Runnable.class, Object.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("runAsync").and(isDeclaredBy(java.util.concurrent.CompletableFuture.class))
                                .and(isStatic()).and(takesArguments(Runnable.class)))
                            .replaceWith(asyncMethod("runAsync", Runnable.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("runAsync").and(isDeclaredBy(java.util.concurrent.CompletableFuture.class))
                                .and(isStatic()).and(takesArguments(Runnable.class, java.util.concurrent.Executor.class)))
                            .replaceWith(asyncMethod("runAsync", Runnable.class, java.util.concurrent.Executor.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("supplyAsync").and(isDeclaredBy(java.util.concurrent.CompletableFuture.class))
                                .and(isStatic()).and(takesArguments(java.util.function.Supplier.class)))
                            .replaceWith(asyncMethod("supplyAsync", java.util.function.Supplier.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("supplyAsync").and(isDeclaredBy(java.util.concurrent.CompletableFuture.class))
                                .and(isStatic()).and(takesArguments(java.util.function.Supplier.class, java.util.concurrent.Executor.class)))
                            .replaceWith(asyncMethod("supplyAsync", java.util.function.Supplier.class, java.util.concurrent.Executor.class))
                            .on(isMethod()));
                }
            }) 
            .type(hasSuperType(named("java.sql.Statement")))
            .transform(new AgentBuilder.Transformer() {
                @Override
                public DynamicType.Builder<?> transform(DynamicType.Builder<?> target,
                                                        TypeDescription type,
                                                        ClassLoader classLoader,
                                                        JavaModule module,
                                                        ProtectionDomain domain) {
                    return target.visit(Advice.to(JdbcAdvice.class).on(
                        named("execute").or(named("executeQuery")).or(named("executeUpdate"))
                            .and(isMethod()).and(not(isAbstract())).and(not(isNative()))))
                        .visit(Advice.to(JdbcParameterAdvice.class).on(
                            nameStartsWith("set").and(isMethod()).and(takesArgument(0, int.class))
                                .and(not(isAbstract())).and(not(isNative())).and(takesArguments(2).or(takesArguments(3)).or(takesArguments(4)))))
                        .visit(Advice.to(JdbcClearParametersAdvice.class).on(
                            named("clearParameters").and(takesArguments(0)).and(not(isAbstract())).and(not(isNative()))));
                }
            })
            .type(hasSuperType(named("java.sql.ResultSet")))
            .transform(new AgentBuilder.Transformer() {
                @Override public DynamicType.Builder<?> transform(DynamicType.Builder<?> target, TypeDescription type,
                    ClassLoader classLoader, JavaModule module, ProtectionDomain domain) {
                    return target.visit(Advice.to(JdbcResultAdvice.class).on(
                        named("getString").or(named("getInt")).or(named("getLong")).or(named("getBoolean"))
                            .or(named("getDouble")).or(named("getFloat")).or(named("getShort")).or(named("getByte"))
                            .or(named("getBigDecimal")).or(named("getDate")).or(named("getTime")).or(named("getTimestamp"))
                            .or(named("getObject")).and(takesArguments(1))
                            .and(takesArgument(0, int.class).or(takesArgument(0, String.class)))
                            .and(not(isAbstract())).and(not(isNative()))));
                }
            })
            .type(hasSuperType(named("org.springframework.core.task.TaskExecutor")))
            .transform(new AgentBuilder.Transformer() {
                @Override
                public DynamicType.Builder<?> transform(DynamicType.Builder<?> target,
                                                        TypeDescription type,
                                                        ClassLoader classLoader,
                                                        JavaModule module,
                                                        ProtectionDomain domain) {
                    return target.visit(Advice.to(AsyncTaskAdvice.class).on(
                        named("execute").and(isMethod()).and(not(isAbstract())).and(takesArgument(0, Runnable.class))))
                        .visit(Advice.to(AsyncSubmitAdvice.class).on(
                            named("submit").and(isMethod()).and(not(isAbstract())).and(returns(java.util.concurrent.Future.class))
                                .and(takesArgument(0, Runnable.class).or(takesArgument(0, java.util.concurrent.Callable.class)))));
                }
            })
            .type(hasSuperType(named("java.sql.Connection")))
            .transform(new AgentBuilder.Transformer() {
                @Override
                public DynamicType.Builder<?> transform(DynamicType.Builder<?> target,
                                                        TypeDescription type,
                                                        ClassLoader classLoader,
                                                        JavaModule module,
                                                        ProtectionDomain domain) {
                    return target.visit(Advice.to(JdbcPrepareAdvice.class).on(
                        named("prepareStatement").and(isMethod()).and(not(isAbstract())).and(not(isNative()))));
                }
            })
            .with(new AgentBuilder.Listener.Adapter() {
                @Override
                public void onError(String typeName, ClassLoader classLoader, JavaModule module,
                                    boolean loaded, Throwable throwable) {
                    System.err.println("[ReDebug] Cannot instrument " + typeName + ": " + throwable);
                    throwable.printStackTrace(System.err);
                }
            });

        builder.installOn(instrumentation);
        if (controlServer != null) System.err.println("[ReDebug] Agent ready on 127.0.0.1:"
            + controlServer.getAddress().getPort());
        else System.err.println("[ReDebug] Agent instrumentation installed, but recording control is unavailable. Check the control port.");
    }

    private static String librarySource(Class<?> type) {
        try {
            java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
            return type.getName() + "@" + (source == null ? "unknown" : source.getLocation());
        } catch (SecurityException restricted) {
            return type.getName() + "@restricted";
        }
    }

    private static java.lang.reflect.Method currentTimeMethod() {
        try {
            return DeterministicTime.class.getMethod("currentTimeMillis");
        } catch (NoSuchMethodException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static java.lang.reflect.Method asyncExecuteMethod() {
        try {
            return AsyncContext.class.getMethod("execute", java.util.concurrent.Executor.class, Runnable.class);
        } catch (NoSuchMethodException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static java.lang.reflect.Method asyncMethod(String name, Class<?>... parameters) {
        try { return AsyncContext.class.getMethod(name, parameters); }
        catch (NoSuchMethodException exception) { throw new IllegalStateException(exception); }
    }

    static final class ApplicationTypeMatcher implements net.bytebuddy.matcher.ElementMatcher<TypeDescription> {
        private final AgentConfig config;

        ApplicationTypeMatcher(AgentConfig config) {
            this.config = config;
        }

        @Override
        public boolean matches(TypeDescription type) {
            return !type.isInterface() && !type.isAnnotation() && config.includes(type.getName());
        }
    }
}
