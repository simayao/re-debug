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

    public static void premain(String arguments, Instrumentation instrumentation) {
        install(arguments, instrumentation);
    }

    public static void agentmain(String arguments, Instrumentation instrumentation) {
        install(arguments, instrumentation);
    }

    private static void install(String arguments, Instrumentation instrumentation) {
        AgentConfig config = AgentConfig.parse(arguments);
        Recorder.initialize(config);
        ControlServer.start(config);
        instrumentation.addTransformer(new LineTraceTransformer(config), false);

        AgentBuilder builder = new AgentBuilder.Default()
            .disableClassFormatChanges()
            .ignore(nameStartsWith("net.bytebuddy.")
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
                        .visit(MemberSubstitution.strict()
                            .method(named("currentTimeMillis"))
                            .replaceWith(currentTimeMethod())
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("execute").and(takesArguments(Runnable.class)))
                            .replaceWith(asyncExecuteMethod())
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("runAsync").and(isStatic()).and(takesArguments(Runnable.class)))
                            .replaceWith(asyncMethod("runAsync", Runnable.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("runAsync").and(isStatic()).and(takesArguments(Runnable.class, java.util.concurrent.Executor.class)))
                            .replaceWith(asyncMethod("runAsync", Runnable.class, java.util.concurrent.Executor.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("supplyAsync").and(isStatic()).and(takesArguments(java.util.function.Supplier.class)))
                            .replaceWith(asyncMethod("supplyAsync", java.util.function.Supplier.class))
                            .on(isMethod()))
                        .visit(MemberSubstitution.relaxed()
                            .method(named("supplyAsync").and(isStatic()).and(takesArguments(java.util.function.Supplier.class, java.util.concurrent.Executor.class)))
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
                            nameStartsWith("set").and(isMethod()).and(takesArguments(2))));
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
                        named("execute").or(named("submit")).and(isMethod()).and(takesArgument(0, Runnable.class)
                            .or(takesArgument(0, java.util.concurrent.Callable.class)))));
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
                }
            });

        builder.installOn(instrumentation);
        System.err.println("[ReDebug] Agent ready on 127.0.0.1:" + config.controlPort);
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

    private static final class ApplicationTypeMatcher implements net.bytebuddy.matcher.ElementMatcher<TypeDescription> {
        private final AgentConfig config;

        private ApplicationTypeMatcher(AgentConfig config) {
            this.config = config;
        }

        @Override
        public boolean matches(TypeDescription type) {
            String name = type.getName();
            if (type.isInterface() || type.isAnnotation() || excluded(name)) return false;
            if (config.includePrefixes.isEmpty()) return true;
            for (String prefix : config.includePrefixes) {
                if (name.startsWith(prefix)) return true;
            }
            return false;
        }

        private boolean excluded(String name) {
            // Spring Boot 2 on Java 17 creates CGLIB subclasses during context
            // initialization. They contain synthetic bridge methods that do not
            // resolve against the original application type and must not be
            // instrumented as application classes.
            return name.contains("$$")
                || name.startsWith("org.springframework.")
                || name.startsWith("org.apache.")
                || name.startsWith("org.hibernate.")
                || name.startsWith("org.slf4j.")
                || name.startsWith("ch.qos.logback.")
                || name.startsWith("com.fasterxml.")
                || name.startsWith("com.zaxxer.")
                || name.startsWith("io.netty.")
                || name.startsWith("kotlin.")
                || name.startsWith("reactor.")
                || name.startsWith("org.junit.")
                || name.startsWith("org.gradle.")
                || name.startsWith("org.jetbrains.");
        }
    }
}
