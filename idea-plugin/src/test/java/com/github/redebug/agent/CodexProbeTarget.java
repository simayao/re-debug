package com.github.redebug.agent;

import com.github.redebug.historyfixture.business.CodexProbeWork;
import java.nio.file.*;

public final class CodexProbeTarget {
    public static void main(String[] args) throws Exception {
        Class.forName(CodexProbeWork.class.getName());
        Path trigger = Paths.get(args[0]);
        Files.write(trigger.resolveSibling("ready"), new byte[]{1});
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while (!Files.exists(trigger)) {
            if (System.nanoTime() > deadline) throw new AssertionError("Trigger timed out");
            Thread.sleep(10);
        }
        Recorder.RequestScope scope = Recorder.begin(RequestCapture.wrap(new HistoryRecordingProbe.Request("http://localhost/probe"), 1024));
        if (new CodexProbeWork().calculate(7) != 42) throw new AssertionError("Business result changed");
        Recorder.finish(scope, new HistoryRecordingProbe.Response(), null);
        while (!"idle".equals(Recorder.status()) && System.nanoTime() < deadline) Thread.sleep(10);
        System.out.println("CODEX_PROBE_RECORDED");
        while (System.nanoTime() < deadline) Thread.sleep(50);
    }
}
