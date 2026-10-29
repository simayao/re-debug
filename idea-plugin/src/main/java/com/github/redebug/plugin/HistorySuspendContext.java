package com.github.redebug.plugin;

import com.intellij.openapi.application.ReadAction;
import com.intellij.ui.ColoredTextContainer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.frame.*;
import java.util.ArrayList;
import java.util.List;

final class HistorySuspendContext extends XSuspendContext {
    private final XExecutionStack[] stacks;
    final long snapshotId;
    final long version;
    HistorySuspendContext(HistoryView view, HistorySessionController controller, SourceResolver source, Object recording) {
        snapshotId = view.cursor() == null ? -1 : view.cursor().snapshotId;
        version = view.version();
        List<HistoryView.Layer> active = new ArrayList<>(), origins = new ArrayList<>(), uncertain = new ArrayList<>();
        for (HistoryView.Layer layer : view.layers()) {
            if (layer.identity().relation == HistoryIndex.StackLayer.Relation.ASYNC_ORIGIN) origins.add(layer);
            else if (layer.identity().relation == HistoryIndex.StackLayer.Relation.UNKNOWN) uncertain.add(layer);
            else active.add(layer);
        }
        List<XExecutionStack> result = new ArrayList<>();
        String thread = active.isEmpty() || active.get(0).identity().call == null ? "Recorded thread"
            : active.get(0).identity().call.threadLabel();
        result.add(new Stack(thread + " · historical", active, view, controller, source, recording));
        if (!origins.isEmpty()) result.add(new Stack("Async origins · historical causal chain", origins, view, controller, source, recording));
        if (!uncertain.isEmpty()) result.add(new Stack("Uncertain historical stack references", uncertain, view, controller, source, recording));
        stacks = result.toArray(XExecutionStack[]::new);
    }
    @Override public XExecutionStack getActiveExecutionStack() { return stacks[0]; }
    @Override public XExecutionStack[] getExecutionStacks() { return stacks.clone(); }
    void selectObserved(XDebugSession session, long callId) {
        for (XExecutionStack execution : stacks) for (Frame frame : ((Stack) execution).frames) {
            if (frame.layer.identity().callId == callId) {
                session.setCurrentStackFrame(execution, frame); return;
            }
        }
    }

    private static final class Stack extends XExecutionStack {
        private final List<Frame> frames;
        Stack(String name, List<HistoryView.Layer> layers, HistoryView view, HistorySessionController controller,
              SourceResolver source, Object recording) {
            super(name);
            frames = layers.stream().map(layer -> new Frame(layer, view, controller, source, recording)).toList();
        }
        @Override public XStackFrame getTopFrame() { return frames.isEmpty() ? null : frames.get(0); }
        @Override public void computeStackFrames(int first, XStackFrameContainer container) {
            int offset = Math.min(Math.max(0, first), frames.size());
            if (offset == frames.size() && !container.isObsolete()) container.addStackFrames(List.of(), true);
            while (offset < frames.size() && !container.isObsolete()) {
                int end = Math.min(offset + 100, frames.size());
                container.addStackFrames(frames.subList(offset, end), end == frames.size()); offset = end;
            }
        }
    }

    static final class Frame extends XStackFrame {
        final HistoryView.Layer layer;
        private final HistoryView view;
        private final HistorySessionController controller;
        private final SourceResolver source;
        private final Object recording;
        private final SourceResolver.Location location;
        private final XSourcePosition sourcePosition;
        Frame(HistoryView.Layer layer, HistoryView view, HistorySessionController controller, SourceResolver source, Object recording) {
            this.layer = layer; this.view = view; this.controller = controller; this.source = source; this.recording = recording;
            location = resolveLocation(layer, source);
            sourcePosition = location.descriptor() == null ? null : XDebuggerUtil.getInstance().createPositionByOffset(
                location.descriptor().getFile(), location.descriptor().getOffset());
        }
        private static SourceResolver.Location resolveLocation(HistoryView.Layer layer, SourceResolver source) {
            if (layer.identity().call == null) return new SourceResolver.Location(null, "Source call missing", false);
            return source.resolveSafely(layer.identity().call, layer.captured() == null ? -1 : layer.captured().line);
        }
        @Override public Object getEqualityObject() { return List.of(recording, layer.identity().callId); }
        @Override public void customizePresentation(ColoredTextContainer component) {
            if (layer.identity().call != null && layer.identity().call.failed) {
                component.setIcon(com.intellij.icons.AllIcons.General.Error);
                component.append("[" + ReDebugBundle.message("Exception exit") + "] ",
                    new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, com.intellij.ui.JBColor.RED));
            }
            component.append(layer.identity().toString(), SimpleTextAttributes.REGULAR_ATTRIBUTES);
            component.append(" · " + layer.provenance(view.cursor()), SimpleTextAttributes.GRAYED_ATTRIBUTES);
        }
        @Override public XSourcePosition getSourcePosition() {
            return controller.isCurrent(view.version()) ? sourcePosition : null;
        }
        @Override public void computeChildren(XCompositeNode node) {
            if (node.isObsolete() || !controller.isCurrent(view.version())) return;
            XValueChildrenList children = new XValueChildrenList();
            children.addTopGroup(new XValueGroup("ReDebug historical state · read-only") {
                @Override public void computeChildren(XCompositeNode group) {
                    if (group.isObsolete() || !controller.isCurrent(view.version())) return;
                    XValueChildrenList metadata = new XValueChildrenList();
                    metadata.add("Time cursor", text("#" + view.cursor().snapshotId));
                    metadata.add("Variable source", text(layer.provenance(view.cursor())));
                    metadata.add("Relationship", text(layer.identity().kind));
                    if (layer.identity().call != null && layer.identity().call.failed) {
                        metadata.add(ReDebugBundle.message("Recorded exception"), text(ExceptionFramePresentation.details(layer.identity().call)));
                        metadata.add(ReDebugBundle.message("Exception snapshot note"), text(ReDebugBundle.message(
                            "Captured variables may precede the exception; the exact throw line is not recorded.")));
                    }
                    metadata.add("Source", text("Launch fingerprint checked when available; compiled version unverified"));
                    metadata.add("Source resolution", text(location.message()));
                    if (!view.diagnostics().isEmpty()) metadata.add("Recording diagnostics", text(String.join("; ", view.diagnostics())));
                    group.addChildren(metadata, true);
                }
            });
            Runnable load = () -> {
                if (node.isObsolete() || !controller.isCurrent(view.version())) return;
                if (layer.captured() != null) for (CapturedValue value : layer.captured().variables)
                    children.add(value.name, new HistoryXValue(value.value, 0, () -> controller.isCurrent(view.version())));
                if (!node.isObsolete() && controller.isCurrent(view.version())) node.addChildren(children, true);
            };
            if (layer.captured() != null && layer.captured().variables instanceof SnapshotVariables)
                com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(load);
            else load.run();
        }
        private HistoryXValue text(String value) {
            return new HistoryXValue(new com.google.gson.JsonPrimitive(value), 0, () -> controller.isCurrent(view.version()));
        }
    }
}
