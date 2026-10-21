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

    public static final class Data {
        public boolean enabled = true;
        public String outputDirectory = "";
        public String includePackages = "";
        public String replayBaseUrl = "";
        public String stackMode = "trace";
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
        public String token = UUID.randomUUID().toString();
    }
}
