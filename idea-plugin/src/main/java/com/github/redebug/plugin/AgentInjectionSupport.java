package com.github.redebug.plugin;

import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.RunConfigurationBase;
import com.intellij.execution.configurations.RunProfile;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginId;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;

final class AgentInjectionSupport {
    private static final PluginId PLUGIN_ID = PluginId.getId("com.github.redebug");
    private static final String AGENT_PREFIX = "-javaagent:";
    private static final String AGENT_RESOURCE = "/redebug-agent.jar";
    private static volatile Path extractedAgent;

    private AgentInjectionSupport() {}

    static void inject(RunProfile configuration, JavaParameters javaParameters) {
        inject(configuration, javaParameters, false);
    }

    static boolean inject(RunProfile configuration, JavaParameters javaParameters, boolean explicitLaunch) {
        if (!(configuration instanceof RunConfigurationBase<?>)) return false;
        RunConfigurationBase<?> runConfiguration = (RunConfigurationBase<?>) configuration;
        RecorderSettings recorderSettings = RecorderSettings.getInstance(runConfiguration.getProject());
        RecorderSettings.Data settings = recorderSettings.data();
        if (!explicitLaunch && (!settings.enabled || alreadyInjected(javaParameters))) return false;

        long injectionStart = System.nanoTime();
        com.intellij.openapi.module.Module launchModule = null;
        String moduleName = "";
        if (configuration instanceof com.intellij.execution.configurations.ModuleBasedConfiguration<?, ?> moduleConfiguration) {
            com.intellij.openapi.module.Module module = moduleConfiguration.getConfigurationModule().getModule();
            if (module != null) { moduleName = module.getName(); launchModule = module; }
        }
        RecorderSettings.LaunchOptions scope = RecorderSettings.launchOptions(settings, runConfiguration.getName(), moduleName, explicitLaunch);
        if (!scope.enabled()) return false;
        if (alreadyInjected(javaParameters)) return true;

        Path agent = findAgent();
        if (agent == null) {
            System.err.println("[ReDebug] Packaged agent was not found; request recording is disabled.");
            return false;
        }
        String options = "output64=" + encode(recorderSettings.outputDirectoryPath().toString())
            + ";include64=" + encode(scope.includes())
            + ";exclude64=" + encode(scope.excludes())
            + ";port=" + (settings.automaticControlPort ? 0 : settings.controlPort)
            + ";runName64=" + encode(runConfiguration.getName())
            + ";mainClass64=" + encode(javaParameters.getMainClass() == null ? "" : javaParameters.getMainClass())
            + ";moduleName64=" + encode(moduleName)
            + ";token=" + settings.token
            + ";startupMode=" + settings.startupMode
            + ";stackMode=" + settings.stackMode
            + ";maxBodyBytes=" + settings.maxBodyBytes
            + ";maxEvents=" + settings.maxEvents;
        options += ";maxRecordingBytes=" + settings.maxRecordingBytes;
        options += ";maxConcurrentRecordings=" + settings.maxConcurrentRecordings;
        options += resourceOptions(settings);
        if (settings.projectOnly) {
            String roots = ProjectOutputRoots.capture(runConfiguration.getProject());
            options += projectOptions(true, roots);
            if (roots.isEmpty()) System.err.println("[ReDebug] No project output directories found; project-only capture will skip all classes.");
        }
        options += ";asyncWaitMillis=" + settings.asyncWaitMillis + ";maxAsyncTasks=" + settings.maxAsyncTasks;
        // Publish X-ReDebug-Recording-ID (plus Access-Control-Expose-Headers) so the browser
        // extension can correlate requests with Java recordings without manual JVM options.
        javaParameters.getVMParametersList().add("-Dredebug.browser.recordingHeader=true");
        Path sources = LaunchSources.capture(runConfiguration.getProject(), scope.includes(), launchModule);
        if (sources != null) options += ";sourceIndex64=" + encode(sources.toString());
        options += ";redactedFields64=" + encode(settings.redactedFields) + ";redactJdbcParameters=" + settings.redactJdbcParameters;
        String argument = AGENT_PREFIX + agent.toAbsolutePath() + "=" + options;
        System.err.println("[ReDebug] Injecting agent for " + runConfiguration.getName()
            + "; control=" + (settings.automaticControlPort ? "automatic" : "127.0.0.1:" + settings.controlPort) + "; stackMode=" + settings.stackMode);
        javaParameters.getVMParametersList().add(argument);
        System.err.println("[ReDebug] Launch preparation elapsedMs=" + (System.nanoTime() - injectionStart) / 1000000);
        return true;
    }

    static String resourceOptions(RecorderSettings.Data settings) {
        return ";admissionPolicy=" + settings.admissionPolicy + ";admissionWaitMillis=" + settings.admissionWaitMillis
            + ";maxBufferedBytes=" + settings.maxBufferedBytes + ";minFreeDiskBytes=" + settings.minFreeDiskBytes
            + ";retentionDays=" + settings.retentionDays + ";retentionCount=" + settings.retentionCount
            + ";retentionBytes=" + settings.retentionBytes
            + ";propagateHttpTrace=" + settings.propagateHttpTrace
            + ";captureMode=" + settings.captureMode + ";lineSnapshotInterval=" + settings.lineSnapshotInterval
            + ";includeMethods64=" + encode(settings.includeMethods) + ";excludeMethods64=" + encode(settings.excludeMethods);
    }

    static String projectOptions(boolean enabled, String roots) {
        return enabled ? ";projectOnly=true;projectRoots64=" + encode(roots) : "";
    }

    private static boolean alreadyInjected(JavaParameters parameters) {
        for (String value : parameters.getVMParametersList().getList()) {
            if (value.startsWith(AGENT_PREFIX) && value.contains("redebug-agent")) return true;
        }
        return false;
    }

    private static Path findAgent() {
        IdeaPluginDescriptor descriptor = PluginManagerCore.getPlugin(PLUGIN_ID);
        if (descriptor != null) {
            Path pluginPath = descriptor.getPluginPath();
            Path parent = pluginPath.getParent();
            Path[] candidates = new Path[] {
                pluginPath.resolve("lib").resolve("redebug-agent.jar"),
                pluginPath.resolve("redebug-agent.jar"),
                parent == null ? null : parent.resolve("lib").resolve("redebug-agent.jar"),
                parent == null ? null : parent.resolve("redebug-agent.jar")
            };
            for (Path candidate : candidates) {
                if (candidate != null && Files.isRegularFile(candidate)) return candidate;
            }
        }
        return extractBundledAgent();
    }

    private static synchronized Path extractBundledAgent() {
        if (extractedAgent != null && Files.isRegularFile(extractedAgent)) return extractedAgent;
        try (InputStream input = AgentInjectionSupport.class.getResourceAsStream(AGENT_RESOURCE)) {
            if (input == null) return null;
            Path tempFile = Files.createTempFile("redebug-agent-", ".jar");
            Files.copy(input, tempFile, StandardCopyOption.REPLACE_EXISTING);
            tempFile.toFile().deleteOnExit();
            extractedAgent = tempFile;
            return tempFile;
        } catch (IOException exception) {
            System.err.println("[ReDebug] Failed to extract bundled agent: " + exception.getMessage());
            return null;
        }
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
