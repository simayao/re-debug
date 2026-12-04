package com.github.redebug.plugin;

import com.google.gson.JsonObject;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManager;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionUtil;
import com.intellij.execution.impl.ExecutionManagerImpl;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.execution.application.ApplicationConfiguration;
import com.intellij.execution.application.ApplicationConfigurationType;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.roots.CompilerModuleExtension;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.github.redebug.plugin.IdeaLiveDebugTest.call;

public final class IdeaApplicationToolsTest extends BasePlatformTestCase {
    public void testStartsAndStopsAnIdeaManagedJvmThroughMcp() throws Exception {
        var runManager = RunManager.getInstance(getProject());
        var settings = runManager.createConfiguration("MCP lifecycle test", ApplicationConfigurationType.class);
        var application = (ApplicationConfiguration) settings.getConfiguration();
        var source = myFixture.addFileToProject("ManagedApplication.java",
            "public class ManagedApplication { public static void main(String[] args) throws Exception { Thread.sleep(60000); } }");
        Path directory = Files.createTempDirectory("redebug-application-test");
        Path output = Files.createDirectory(directory.resolve("classes"));
        var sdk = JavaSdk.getInstance().createJdk("ReDebug test JDK", System.getProperty("java.home"), false);
        WriteAction.run(() -> ProjectJdkTable.getInstance().addJdk(sdk));
        try {
            Path sourceFile = Files.writeString(directory.resolve("ManagedApplication.java"), source.getText());
            var compiler = new ProcessBuilder(System.getProperty("redebug.live.javac"), "-d",
                output.toString(), sourceFile.toString()).inheritIO().start();
            assertEquals(0, compiler.waitFor());
            var classes = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(output);
            assertNotNull(classes);
            PsiTestUtil.setCompilerOutputPath(myFixture.getModule(), classes.getUrl(), false);
            WriteAction.run(() -> CompilerModuleExtension.getInstance(myFixture.getModule()).inheritCompilerOutputPath(false));
            application.setModule(myFixture.getModule());
            application.setMainClassName("ManagedApplication");
            application.setWorkingDirectory(directory.toString());
            application.setAlternativeJrePath(sdk.getName());
            application.setAlternativeJrePathEnabled(true);
            settings.getConfiguration().setBeforeRunTasks(java.util.List.of());
            runManager.addConfiguration(settings);
            DumbService.getInstance(getProject()).completeJustSubmittedTasks();

            try (var mcp = new CodexMcpServer(new IdeaDebugTools(getProject()))) {
                JsonObject args = new JsonObject();
                var configurations = call(mcp, "idea_application_list", args).getAsJsonObject().getAsJsonArray("configurations");
                assertEquals(settings.getUniqueID(), configurations.get(0).getAsJsonObject().get("configuration").getAsString());
                args.addProperty("configuration", settings.getUniqueID());
                for (String mode : java.util.List.of("run", "debug")) {
                    args.addProperty("mode", mode);
                    assertEquals("start_requested", call(mcp, "idea_application_start", args).getAsJsonObject().get("state").getAsString());
                    JsonObject process = waitForProcess(mcp, true);
                    assertTrue(ProcessHandle.of(process.get("pid").getAsLong()).filter(ProcessHandle::isAlive).isPresent());
                    assertEquals(settings.getUniqueID(), process.getAsJsonArray("configurations").get(0).getAsJsonObject().get("configuration").getAsString());
                    if ("debug".equals(mode)) {
                        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                        while (call(mcp, "idea_debug_sessions", new JsonObject()).getAsJsonArray().isEmpty()) {
                            assertTrue("IDEA did not expose a Java Debug session", System.nanoTime() < deadline);
                        }
                    }
                    stopProcess(mcp, process);
                }

                // A launch made through IDEA, outside MCP, is also visible and stoppable.
                ExecutionUtil.runConfiguration(settings, DefaultRunExecutor.getRunExecutorInstance());
                stopProcess(mcp, waitForProcess(mcp, true));
            }
        } finally {
            var manager = (ExecutionManagerImpl) ExecutionManager.getInstance(getProject());
            var content = manager.getContentManager();
            for (var descriptor : manager.getDescriptors(settings::equals)) {
                if (!descriptor.getProcessHandler().isProcessTerminated()) descriptor.getProcessHandler().destroyProcess();
                var executor = manager.getExecutors(descriptor).stream().findFirst()
                    .orElse(DefaultDebugExecutor.getDebugExecutorInstance());
                if (!content.removeRunContent(executor, descriptor)) {
                    com.intellij.openapi.util.Disposer.dispose(descriptor);
                }
            }
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            runManager.removeConfiguration(settings);
            WriteAction.run(() -> ProjectJdkTable.getInstance().removeJdk(sdk));
            if (sdk instanceof com.intellij.openapi.Disposable resource) com.intellij.openapi.util.Disposer.dispose(resource);
            com.intellij.openapi.util.io.FileUtil.delete(directory.toFile());
        }
    }

    private static void stopProcess(CodexMcpServer mcp, JsonObject process) throws Exception {
        JsonObject stop = new JsonObject();
        stop.add("process", process.get("process"));
        assertEquals("stop_requested", call(mcp, "idea_application_stop", stop).getAsJsonObject().get("state").getAsString());
        waitForProcess(mcp, false);
    }

    private static JsonObject waitForProcess(CodexMcpServer mcp, boolean running) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        do {
            var processes = call(mcp, "idea_application_list", new JsonObject()).getAsJsonObject().getAsJsonArray("processes");
            if (running && !processes.isEmpty()) return processes.get(0).getAsJsonObject();
            if (!running && processes.isEmpty()) return null;
        } while (System.nanoTime() < deadline);
        throw new AssertionError("IDEA application did not reach the expected state");
    }
}
