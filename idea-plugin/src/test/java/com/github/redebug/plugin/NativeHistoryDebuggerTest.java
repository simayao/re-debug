package com.github.redebug.plugin;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.frame.*;
import java.util.ArrayList;
import java.util.List;

/** Uses a real platform XDebugSession, not an emulated session implementation. */
public class NativeHistoryDebuggerTest extends BasePlatformTestCase {
    public void testOfflineSessionPublishesNativeFramesAndRejectsExecution() throws Exception {
        HistorySession history = HistorySessionTest.session();
        history.index.trace.calls.get(3L).failed = true;
        history.index.trace.calls.get(3L).endSequence = 9;
        history.index.trace.calls.get(3L).failureMessage = "IllegalStateException: native presentation test";
        history.jump(6);
        XDebugSession session = XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("ReDebug History test", null,
            new XDebugProcessStarter() {
                @Override public XDebugProcess start(XDebugSession session) { return new HistoryDebugProcess(session, history); }
            });
        HistoryDebugProcess process = (HistoryDebugProcess) session.getDebugProcess();
        try {
            pumpUntil(() -> session.getSuspendContext() != null);
            List<XStackFrame> frames = frames(session.getSuspendContext().getActiveExecutionStack());
            assertEquals(2, frames.size());
            com.intellij.ui.SimpleColoredComponent presentation = new com.intellij.ui.SimpleColoredComponent();
            frames.get(0).customizePresentation(presentation);
            assertTrue(presentation.getCharSequence(false).toString().contains(ReDebugBundle.message("Exception exit")));
            assertNotNull(presentation.getIcon());
            HistorySuspendContext.Frame parent = (HistorySuspendContext.Frame) frames.get(1);
            assertEquals(1, parent.layer.identity().callId);
            assertEquals(2, parent.layer.captured().snapshotId); // not future #15
            session.setCurrentStackFrame(session.getSuspendContext().getActiveExecutionStack(), parent);
            assertEquals(1, process.controller().copy().observedCallId());
            assertNull(parent.getEvaluator());
            assertFalse(process.checkCanPerformCommands());
            assertFalse(process.checkCanInitBreakpoints());
            assertEquals(0, process.getBreakpointHandlers().length);
            session.stepInto(); session.stepOver(false); session.stepOut(); session.resume();
            assertEquals(6, process.controller().view().cursor().snapshotId);
            assertTrue(process.jump(8));
            pumpUntil(() -> session.getSuspendContext() != null
                && session.getSuspendContext().getExecutionStacks().length == 2);
            assertEquals(8, process.controller().view().cursor().snapshotId);
            assertFalse(process.jump(999));
            assertEquals(8, process.controller().view().cursor().snapshotId);
            assertFalse(process.controller().isCurrent(0));
        } finally {
            session.stop();
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            com.intellij.openapi.util.Disposer.dispose(session.getRunContentDescriptor());
        }
        assertNull(process.controller().view());
    }

    public void testPublishedViewKeepsItsOwnVariableSourceAndBecomesObsolete() {
        HistorySessionController controller = new HistorySessionController(HistorySessionTest.session());
        controller.update(history -> history.jump(6));
        HistoryView old = controller.view();
        controller.update(history -> history.jump(15));
        assertEquals(6, old.cursor().snapshotId);
        assertEquals(2, old.layers().get(1).captured().snapshotId);
        assertFalse(controller.isCurrent(old.version()));
        controller.close();
        assertNull(controller.view());
    }

    public void testTwoNativeSessionsKeepIndependentCursorsAndCloseIndependently() throws Exception {
        HistorySession first = HistorySessionTest.session(), second = HistorySessionTest.session();
        XDebugSession one = create(first), two = create(second);
        HistoryDebugProcess a = (HistoryDebugProcess) one.getDebugProcess(), b = (HistoryDebugProcess) two.getDebugProcess();
        try {
            pumpUntil(() -> one.getSuspendContext() != null && two.getSuspendContext() != null);
            assertTrue(a.jump(8));
            pumpUntil(() -> one.getSuspendContext().getExecutionStacks().length == 2);
            assertEquals(2, b.controller().view().cursor().snapshotId);
            one.stop();
            assertTrue(b.jump(15));
            pumpUntil(() -> two.getSuspendContext() instanceof HistorySuspendContext context && context.snapshotId == 15);
            assertNull(a.controller().view());
            assertEquals(15, b.controller().view().cursor().snapshotId);
        } finally {
            one.stop(); two.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            com.intellij.openapi.util.Disposer.dispose(one.getRunContentDescriptor());
            com.intellij.openapi.util.Disposer.dispose(two.getRunContentDescriptor());
        }
    }

    public void testReopeningHistoryReusesSessionWithoutChangingOtherSession() throws Exception {
        HistorySession first = identifiedHistory("first"), second = identifiedHistory("second");
        XDebugSession one = create(first), two = create(second);
        try {
            pumpUntil(() -> one.getSuspendContext() != null && two.getSuspendContext() != null);
            com.intellij.execution.ui.RunContentManager contents = com.intellij.execution.ui.RunContentManager.getInstance(getProject());
            contents.toFrontRunContent(com.intellij.execution.executors.DefaultDebugExecutor.getDebugExecutorInstance(), two.getDebugProcess().getProcessHandler());
            first.jump(6);
            NativeHistoryDebugger.open(getProject(), first);
            // Headless platform services do not attach real tool-window tabs; UI activation is checked in the running IDE.
            pumpUntil(() -> ((HistoryDebugProcess) one.getDebugProcess()).controller().view().cursor().snapshotId == 6);
            assertEquals(2, XDebuggerManager.getInstance(getProject()).getDebugProcesses(HistoryDebugProcess.class).size());
            assertTrue(two.isSuspended());
            assertEquals(2, ((HistoryDebugProcess) two.getDebugProcess()).controller().view().cursor().snapshotId);
        } finally {
            one.stop(); two.stop(); PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            com.intellij.openapi.util.Disposer.dispose(one.getRunContentDescriptor());
            com.intellij.openapi.util.Disposer.dispose(two.getRunContentDescriptor());
        }
    }

    private HistorySession identifiedHistory(String name) {
        RequestTrace trace = HistorySessionTest.session().index.trace;
        return new HistorySession(new HistoryIndex(new RequestTrace(java.nio.file.Path.of(name), trace.schemaVersion,
            trace.calls, trace.frames, trace.diagnostics)));
    }

    private XDebugSession create(HistorySession history) throws Exception {
        return XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("ReDebug isolated history", null,
            new XDebugProcessStarter() {
                @Override public XDebugProcess start(XDebugSession session) { return new HistoryDebugProcess(session, history); }
            });
    }

    private static List<XStackFrame> frames(XExecutionStack stack) {
        List<XStackFrame> result = new ArrayList<>();
        stack.computeStackFrames(0, new XExecutionStack.XStackFrameContainer() {
            @Override public boolean isObsolete() { return false; }
            @Override public void errorOccurred(String message) { fail(message); }
            @Override public void addStackFrames(List<? extends XStackFrame> batch, boolean last) { result.addAll(batch); }
        });
        return result;
    }
    private static void pumpUntil(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            if (condition.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("Native debugger did not publish expected history context");
    }
}
