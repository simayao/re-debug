package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.debugger.SourcePosition;
import com.intellij.debugger.engine.*;
import com.intellij.debugger.engine.evaluation.*;
import com.intellij.debugger.engine.evaluation.expression.EvaluatorBuilderImpl;
import com.intellij.debugger.engine.events.*;
import com.intellij.debugger.requests.ClassPrepareRequestor;
import com.intellij.debugger.ui.breakpoints.FilteredRequestor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.ui.classFilter.ClassFilter;
import com.intellij.debugger.InstanceFilter;
import com.sun.jdi.*;
import com.sun.jdi.event.LocatableEvent;
import java.util.*;
import java.util.concurrent.*;

/** Requests belong to one DebugProcess, never to the project's shared breakpoint collection. */
final class JavaDebugRules implements AutoCloseable {
    private final Map<String, Rule> rules = new ConcurrentHashMap<>();
    private final ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ReDebug-rule-expiry"); thread.setDaemon(true); return thread;
    });
    private volatile boolean closed;

    JsonObject install(DebugProcessImpl process, String session, JsonObject args) throws Exception {
        if (closed) throw new IllegalStateException("MCP has stopped");
        if (rules.size() >= 128) throw new IllegalStateException("Rule limit reached; remove old rules first");
        Rule rule = new Rule(process, session, args);
        rules.put(rule.id, rule);
        try {
            return command(process, () -> {
                if (closed) throw new IllegalStateException("MCP has stopped");
                process.addDebugProcessListener(rule.listener);
                var prepared = process.getRequestsManager().createClassPrepareRequest(rule, rule.owner);
                if (prepared == null) throw new IllegalStateException("Java debugger is not attached yet");
                process.getRequestsManager().enableRequest(prepared);
                for (ReferenceType type : process.getVirtualMachineProxy().getVirtualMachine().classesByName(rule.owner)) rule.prepare(type);
                rule.expiration = expiry.schedule(() -> rule.terminate("expired"), rule.seconds, TimeUnit.SECONDS);
                return rule.json();
            });
        } catch (Exception failure) { rule.terminate("failed"); rules.remove(rule.id); throw failure; }
    }
    JsonArray list() {
        JsonArray result = new JsonArray(); rules.values().stream().sorted(Comparator.comparing(rule -> rule.id)).forEach(rule -> result.add(rule.json())); return result;
    }
    JsonObject remove(String id) {
        Rule rule = rules.remove(id);
        if (rule == null) throw new IllegalArgumentException("Unknown rule");
        rule.terminate("cancelled"); return rule.json();
    }
    @Override public void close() { closed = true; rules.values().forEach(rule -> rule.terminate("cancelled")); rules.clear(); expiry.shutdownNow(); }

    private final class Rule implements FilteredRequestor, ClassPrepareRequestor {
        final String id = UUID.randomUUID().toString(), session, owner, method, condition, target, expression;
        final DebugProcessImpl process;
        final int line, seconds;
        final boolean once;
        final Set<Location> locations = new HashSet<>(); // debugger manager thread only
        volatile String phase = "waiting_class", error = "";
        volatile long hits, applications;
        volatile JsonObject lastChange;
        volatile ScheduledFuture<?> expiration;
        final DebugProcessListener listener = new DebugProcessListener() {
            @Override public void processDetached(DebugProcess ignored, boolean closedByUser) { terminate("session_stopped"); }
        };
        Rule(DebugProcessImpl process, String session, JsonObject args) {
            this.process = process; this.session = session;
            owner = args.get("class").getAsString(); method = args.get("method").getAsString(); line = args.get("line").getAsInt();
            condition = args.get("condition").getAsString(); target = args.get("target").getAsString(); expression = args.get("value").getAsString();
            once = !args.has("once") || args.get("once").getAsBoolean(); seconds = args.has("seconds") ? args.get("seconds").getAsInt() : 300;
            if (!owner.matches("[A-Za-z_$][A-Za-z0-9_$.]*") || !method.matches("[A-Za-z_$][A-Za-z0-9_$]*") || line < 1)
                throw new IllegalArgumentException("An exact Java class, method and positive source line are required");
            if (condition.isBlank() || condition.length() > 4096 || expression.length() > 4096 || seconds < 1 || seconds > 3600)
                throw new IllegalArgumentException("Condition/value limit is 4096 characters; seconds must be 1..3600");
            JavaDebugMutation.validateTarget(target);
        }
        boolean active() { return !closed && (phase.equals("armed") || phase.equals("waiting_class")); }
        void prepare(ReferenceType type) throws Exception {
            if (!active()) return;
            boolean found = false;
            for (Location location : type.locationsOfLine(line)) if (location.method().name().equals(method)) {
                found = true;
                if (locations.add(location)) {
                    var request = process.getRequestsManager().createBreakpointRequest(this, location);
                    process.getRequestsManager().enableRequest(request);
                }
            }
            if (!found) throw new IllegalArgumentException("No executable location in " + owner + "." + method + " at line " + line);
            phase = "armed";
        }
        @Override public void processClassPrepare(DebugProcess ignored, ReferenceType type) {
            try { prepare(type); } catch (Exception failure) { fail(failure); }
        }
        @Override public boolean processLocatableEvent(SuspendContextCommandImpl command, LocatableEvent event) {
            if (!active()) return false;
            phase = "evaluating"; hits++;
            try {
                SuspendContextImpl suspend = command.getSuspendContext();
                var frame = suspend.getThread().frame(0);
                SourcePosition position = process.getPositionManager().getSourcePosition(event.location());
                if (position == null) throw new IllegalStateException("Source is unavailable for condition evaluation");
                var evaluator = ReadAction.compute(() -> EvaluatorBuilderImpl.build(
                    new TextWithImportsImpl(CodeFragmentKind.EXPRESSION, condition), position.getElementAt(), position, process.getProject()));
                Value value = evaluator.evaluate(new EvaluationContextImpl(suspend, frame));
                if (!(value instanceof BooleanValue matches)) throw new IllegalArgumentException("Condition must evaluate to boolean");
                if (closed || !phase.equals("evaluating")) return false;
                if (!matches.value()) { phase = "armed"; return false; }
                lastChange = JavaDebugMutation.assign(frame, target, expression); applications++;
                if (once) { phase = "completed"; cleanup(); } else phase = "armed";
                return false; // Vote to resume; another user breakpoint can still keep this event suspended.
            } catch (Exception failure) {
                if (phase.equals("evaluating")) { fail(failure); return true; } // Keep the failing event paused for inspection.
                return false;
            }
        }
        void fail(Exception failure) { error = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage(); phase = "failed"; cleanup(); }
        void terminate(String reason) {
            if (active() || phase.equals("evaluating")) phase = reason;
            cleanup();
        }
        void cleanup() {
            ScheduledFuture<?> timer = expiration; if (timer != null) timer.cancel(false);
            process.getManagerThread().invoke(new DebuggerCommandImpl() {
                @Override protected void action() {
                    try { process.getRequestsManager().deleteRequest(Rule.this); }
                    catch (VMDisconnectedException ignored) { }
                    finally { process.removeDebugProcessListener(listener); }
                }
            });
        }
        JsonObject json() {
            JsonObject value = new JsonObject(); value.addProperty("rule", id); value.addProperty("session", session);
            value.addProperty("class", owner); value.addProperty("method", method); value.addProperty("line", line);
            value.addProperty("condition", condition); value.addProperty("target", target); value.addProperty("value", expression);
            value.addProperty("once", once); value.addProperty("seconds", seconds); value.addProperty("phase", phase);
            value.addProperty("hits", hits); value.addProperty("applications", applications);
            if (!error.isEmpty()) value.addProperty("error", error);
            if (lastChange != null) value.add("lastChange", lastChange.deepCopy());
            return value;
        }
        @Override public String getSuspendPolicy() { return "SuspendAll"; }
        @Override public boolean isInstanceFiltersEnabled() { return false; }
        @Override public InstanceFilter[] getInstanceFilters() { return new InstanceFilter[0]; }
        @Override public boolean isCountFilterEnabled() { return false; }
        @Override public int getCountFilter() { return 0; }
        @Override public boolean isClassFiltersEnabled() { return false; }
        @Override public ClassFilter[] getClassFilters() { return ClassFilter.EMPTY_ARRAY; }
        @Override public ClassFilter[] getClassExclusionFilters() { return ClassFilter.EMPTY_ARRAY; }
    }
    private static <T> T command(DebugProcessImpl process, Callable<T> operation) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        process.getManagerThread().invoke(new DebuggerCommandImpl() {
            @Override protected void action() { if (result.isCancelled()) return; try { result.complete(operation.call()); } catch (Exception failure) { result.completeExceptionally(failure); } }
            @Override protected void commandCancelled() { result.completeExceptionally(new IllegalStateException("Debug session changed")); }
        });
        try { return result.get(10, TimeUnit.SECONDS); }
        catch (TimeoutException | InterruptedException failure) { result.cancel(false); throw failure; }
    }
}
