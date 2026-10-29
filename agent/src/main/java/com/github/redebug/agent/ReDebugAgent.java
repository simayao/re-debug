package com.github.redebug.agent;

import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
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
        long installationStart = System.nanoTime();
        System.err.println("[ReDebug] Runtime Java " + System.getProperty("java.version")
            + "; agent=" + librarySource(ReDebugAgent.class)
            + "; Byte Buddy=" + librarySource(AgentBuilder.class)
            + "; ASM=" + librarySource(org.objectweb.asm.ClassReader.class));
        AgentConfig config = AgentConfig.parse(arguments);
        PerformanceDiagnostics.configure(config.diagnostics);
        Runtime.getRuntime().addShutdownHook(new Thread(PerformanceDiagnostics::report, "redebug-metrics"));
        Recorder.initialize(config);
        if (config.lazyInstrumentation && !instrumentation.isRetransformClassesSupported()) {
            System.err.println("[ReDebug] Retransformation unavailable; falling back to eager instrumentation");
            config.lazyInstrumentation = false;
        }
        if (config.lazyInstrumentation) instrumentation.addTransformer(new StartupJdbcTransformer(), false);
        LineTraceTransformer line = new LineTraceTransformer(config);
        instrumentation.addTransformer(line, instrumentation.isRetransformClassesSupported());
        InstrumentationPreparation.initialize(instrumentation, config, line);
        com.sun.net.httpserver.HttpServer controlServer = ControlServer.start(config);
        if (config.includePrefixes.isEmpty()) {
            System.err.println("[ReDebug] Application tracing is disabled: configure App packages and restart the application.");
        }
        if (!config.lazyInstrumentation) installFramework(instrumentation, false);
        PerformanceDiagnostics.premainNanos = System.nanoTime() - installationStart;
        if (controlServer != null) System.err.println("[ReDebug] Agent ready on 127.0.0.1:"
            + controlServer.getAddress().getPort() + "; startupMode=" + (config.lazyInstrumentation ? "lazy" : "eager"));
        else System.err.println("[ReDebug] Agent instrumentation installed, but recording control is unavailable. Check the control port.");
    }

    static void installFramework(Instrumentation instrumentation, boolean retransform) {

        AgentBuilder builder = new AgentBuilder.Default()
            .disableClassFormatChanges()
            .ignore(new FrameworkCandidateFilter())
            .type(named("org.springframework.web.servlet.DispatcherServlet")
                .or(named("com.amarsoft.osf.server.MicroServiceServlet"))
                .or(named("com.amarsoft.osf.server.WebserviceServlet")))
            .transform(new AgentBuilder.Transformer() {
                @Override
                public DynamicType.Builder<?> transform(DynamicType.Builder<?> target,
                                                        TypeDescription type,
                                                        ClassLoader classLoader,
                                                        JavaModule module,
                                                        ProtectionDomain domain) {
                    return target.visit(Advice.to(DispatcherAdvice.class)
                        .on(named("doDispatch").or(named("doPost")).or(named("doGet"))
                            .and(takesArguments(2)).and(not(isAbstract())).and(not(isNative()))));
                }
            })
            .type(named("com.amarsoft.osf.client.HttpClient"))
            .transform(new AgentBuilder.Transformer() {
                @Override public DynamicType.Builder<?> transform(DynamicType.Builder<?> target, TypeDescription type,
                    ClassLoader loader, JavaModule module, ProtectionDomain domain) {
                    return target.visit(Advice.to(OsfHttpClientAdvice.class).on(named("requestBuilder")
                        .and(takesArguments(String.class)).and(returns(named("java.net.http.HttpRequest$Builder")))));
                }
            })
            .type(hasSuperType(named("org.springframework.http.client.ClientHttpRequest")))
            .transform(new AgentBuilder.Transformer() {
                @Override public DynamicType.Builder<?> transform(DynamicType.Builder<?> target, TypeDescription type,
                    ClassLoader loader, JavaModule module, ProtectionDomain domain) {
                    return target.visit(Advice.to(HttpClientAdvice.class).on(named("execute").and(takesArguments(0))
                        .and(isMethod()).and(not(isAbstract())).and(not(isNative()))));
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
                    DynamicType.Builder<?> result = target.visit(Advice.to(JdbcAdvice.class).on(
                        named("execute").or(named("executeQuery")).or(named("executeUpdate"))
                            .and(isMethod()).and(not(isAbstract())).and(not(isNative()))));
                    if (retransform) return result;
                    return result.visit(Advice.to(JdbcParameterAdvice.class).on(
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
                    if (retransform) return target;
                    return target.visit(Advice.to(JdbcPrepareAdvice.class).on(
                        named("prepareStatement").and(isMethod()).and(not(isAbstract())).and(not(isNative()))));
                }
            })
            .with(new AgentBuilder.Listener.Adapter() {
                private final ThreadLocal<Long> started = new ThreadLocal<>();
                @Override public void onDiscovery(String name, ClassLoader loader, JavaModule module, boolean loaded) { started.set(System.nanoTime()); }
                @Override public void onComplete(String name, ClassLoader loader, JavaModule module, boolean loaded) {
                    Long start = started.get(); started.remove();
                    if (start != null) PerformanceDiagnostics.frameworkNanos.add(System.nanoTime() - start);
                }
                @Override public void onTransformation(TypeDescription type, ClassLoader loader, JavaModule module, boolean loaded, DynamicType dynamicType) {
                    PerformanceDiagnostics.framework.increment();
                }
                @Override
                public void onError(String typeName, ClassLoader classLoader, JavaModule module,
                                    boolean loaded, Throwable throwable) {
                    PerformanceDiagnostics.failure(typeName, throwable);
                }
            });

        if (retransform) builder = builder.with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
            .with(AgentBuilder.RedefinitionStrategy.DiscoveryStrategy.Reiterating.INSTANCE);
        builder.installOn(instrumentation);
    }

    private static String librarySource(Class<?> type) {
        try {
            java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
            return type.getName() + "@" + (source == null ? "unknown" : source.getLocation());
        } catch (SecurityException restricted) {
            return type.getName() + "@restricted";
        }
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
