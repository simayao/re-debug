package com.github.redebug.plugin;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

@State(name = "ReDebugRecorderSettings", storages = @Storage(StoragePathMacros.WORKSPACE_FILE))
public final class RecorderSettings implements PersistentStateComponent<RecorderSettings.Data> {
    private final Project project;
    private Data data = new Data();

    public RecorderSettings(Project project) {
        this.project = project;
    }

    public static RecorderSettings getInstance(Project project) {
        return project.getService(RecorderSettings.class);
    }

    @Override
    public @Nullable Data getState() {
        return data;
    }

    @Override
    public void loadState(@NotNull Data state) {
        data = state;
        if (data.token == null || data.token.isEmpty()) data.token = UUID.randomUUID().toString();
    }

    public Data data() {
        if (data.outputDirectory == null || data.outputDirectory.trim().isEmpty()) {
            Path base = project.getBasePath() == null
                ? Paths.get(System.getProperty("user.home"), ".redebug")
                : Paths.get(project.getBasePath());
            data.outputDirectory = base.resolve("redebug-recordings").toString();
        }
        return data;
    }

    public Path outputDirectoryPath() {
        String resolved = PathMacroManager.getInstance(project).expandPath(data().outputDirectory);
        return Paths.get(resolved);
    }

    public record LaunchOptions(boolean enabled, String includes, String excludes) {}
    static LaunchOptions launchOptions(Data data, String runName, String moduleName) {
        return launchOptions(data, runName, moduleName, false);
    }

    static LaunchOptions launchOptions(Data data, String runName, String moduleName, boolean explicitLaunch) {
        LaunchScope selected = null; int score = -1;
        if (data.launchScopes != null) for (LaunchScope scope : data.launchScopes) {
            boolean run = scope.runName != null && !scope.runName.isBlank();
            boolean module = scope.moduleName != null && !scope.moduleName.isBlank();
            if ((!run && !module) || (run && !scope.runName.equals(runName)) || (module && !scope.moduleName.equals(moduleName))) continue;
            int candidate = (run ? 2 : 0) + (module ? 1 : 0);
            if (candidate > score) { selected = scope; score = candidate; }
        }
        return new LaunchOptions((explicitLaunch || data.enabled) && (selected == null || selected.enabled),
            selected == null || selected.includePackages.isBlank() ? data.includePackages : selected.includePackages,
            selected == null || selected.excludePackages.isBlank() ? data.excludePackages : selected.excludePackages);
    }
    public static final class LaunchScope {
        public String runName = "", moduleName = "", includePackages = "", excludePackages = "";
        public boolean enabled = true;
    }
    public static final class Data {
        public boolean enabled = true;
        public String outputDirectory = "";
        public String includePackages = "";
        public String excludePackages = "";
        public java.util.List<LaunchScope> launchScopes = new java.util.ArrayList<>();
        public String replayBaseUrl = "";
        public String stackMode = "trace";
        public String startupMode = "eager";
        public String requestMethod = "";
        public String requestPath = "";
        public String requestHeader = "";
        public String requestHeaderValue = "";
        public String historicalSourceRoot = "";
        public boolean automaticControlPort = true;
        public String selectedAgentInstance = "";
        public String redactedFields = "";
        public boolean redactJdbcParameters = true;
        public int controlPort = 63343;
        public int maxBodyBytes = 1024 * 1024;
        public int maxEvents = 200_000;
        public long maxRecordingBytes = 256L * 1024L * 1024L;
        public long asyncWaitMillis = 30_000L;
        public int maxAsyncTasks = 1024;
        public int maxConcurrentRecordings = 64;
        public String admissionPolicy = "skip";
        public long admissionWaitMillis = 5000;
        public long maxBufferedBytes = 512L * 1024 * 1024;
        public long minFreeDiskBytes = 256L * 1024 * 1024;
        public int retentionDays, retentionCount;
        public long retentionBytes;
        public boolean propagateHttpTrace;
        public String captureMode = "lines", includeMethods = "", excludeMethods = "";
        public boolean projectOnly;
        public int lineSnapshotInterval = 1;
        public String token = UUID.randomUUID().toString();
    }
}
