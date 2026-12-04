package com.github.redebug.agent;

import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.utility.JavaModule;
import java.security.ProtectionDomain;

/** Reject non-framework classes by cached headers before Byte Buddy resolves method graphs. */
final class FrameworkCandidateFilter implements AgentBuilder.RawMatcher {
    @Override public boolean matches(TypeDescription type, ClassLoader loader, JavaModule module, Class<?> redefining, ProtectionDomain domain) {
        String name = type.getName();
        if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jakarta.")
            || name.startsWith("sun.") || name.startsWith("jdk.") || name.startsWith("com.sun.")
            || name.startsWith("net.bytebuddy.") || name.startsWith("org.objectweb.asm.") || name.startsWith("com.github.redebug.agent.")) return true;
        if (name.equals("org.springframework.web.servlet.DispatcherServlet")) return false;
        if (name.equals("com.amarsoft.osf.client.HttpClient")
            || name.equals("com.amarsoft.osf.server.MicroServiceServlet")
            || name.equals("com.amarsoft.osf.server.WebserviceServlet")) return false;
        try {
            ClassHierarchy hierarchy = new ClassHierarchy(loader);
            String source = name.replace('.', '/');
            return !(hierarchy.isAssignable("java/sql/Statement", source)
                || hierarchy.isAssignable("java/sql/ResultSet", source)
                || hierarchy.isAssignable("java/sql/Connection", source)
                || hierarchy.isAssignable("org/springframework/core/task/TaskExecutor", source)
                || hierarchy.isAssignable("org/springframework/http/client/ClientHttpRequest", source));
        } catch (RuntimeException unavailable) {
            // Generated classes may have no resource. Preserve the original semantic matcher.
            return false;
        }
    }
}
