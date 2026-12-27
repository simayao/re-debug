package com.github.redebug.plugin;

import com.google.gson.*;
import com.intellij.debugger.engine.JavaDebugProcess;
import com.intellij.debugger.engine.events.DebuggerCommandImpl;
import com.intellij.debugger.jdi.StackFrameProxyImpl;
import com.intellij.debugger.ui.breakpoints.JavaLineBreakpointType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.xdebugger.*;
import com.intellij.xdebugger.breakpoints.*;
import com.sun.jdi.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

final class IdeaDebugTools implements CodexMcpServer.Backend {
    private final Project project;
    private final ScenarioQueries scenarios = new ScenarioQueries();
    private final IdeaRecordingTools recordings = new IdeaRecordingTools();
    private final IdeaApplicationTools applications;
    private final Semaphore pauseWaiter = new Semaphore(1);
    private final JavaDebugRules rules = new JavaDebugRules();
    private final Map<XDebugSession, String> sessions = new IdentityHashMap<>();
    private final Map<XDebugSession, PauseStamp> pauses = new IdentityHashMap<>();
    private record PauseStamp(com.intellij.xdebugger.frame.XSuspendContext context, String id, java.util.concurrent.atomic.AtomicBoolean consumed) {}
    IdeaDebugTools(Project project) { this.project = project; this.applications = new IdeaApplicationTools(project); }
    @Override public JsonArray tools() {
        JsonArray tools = new JsonArray();
        add(tools, "idea_application_list", "List this project's Spring Boot and Java Application run configurations and IDEA-managed processes, including ones started manually in IDEA.", "");
        add(tools, "idea_application_start", "Start an existing local IDEA application configuration in a mode returned by idea_application_list: run, debug, or redebug. Use the configuration ID from idea_application_list. The request is asynchronous; list applications and debug sessions to check progress.", "configuration:string,mode:string");
        add(tools, "idea_application_wait_for_listener", "Wait for an exact IDEA-managed process to publish its ReDebug Agent and for the specified loopback HTTP(S) port to accept TCP connections. Returns Agent instance and PID. TCP availability alone does not prove application health.", "process:string,url:string,timeoutMs?:integer");
        add(tools, "idea_application_stop", "Stop the exact IDEA-managed application process listed by idea_application_list. The request is asynchronous.", "process:string");
        add(tools, "idea_debug_wait_for_pause", "Wait for an IDEA Java session to suspend. Pass afterPause from the previous pause when stepping or resuming. timeoutMs defaults to 5000 and accepts 0..10000. Returns paused, timeout, or stopped.", "session:string,afterPause?:string,timeoutMs?:integer");
        add(tools, "idea_debug_sessions", "List live Java debug sessions in this IDEA project.", "");
        add(tools, "idea_debug_breakpoints", "List Java line breakpoints in this project.", "");
        add(tools, "idea_debug_add_breakpoint", "Set a Java line breakpoint. File must be inside this project; line is 1-based. threadOnly keeps other JVM threads running when a new breakpoint hits.", "file:string,line:integer,threadOnly?:boolean");
        add(tools, "idea_debug_set_condition", "Set or clear a Java condition on an existing line breakpoint. An empty condition clears it. Java conditions can invoke target methods.", "file:string,line:integer,condition:string");
        add(tools, "idea_debug_set_variable", "Change a visible local/parameter, instance field path or array element in a suspended frame. value is a primitive/string/char/null literal or an existing variable path; no method calls. Returns before/after values.", "session:string,frame:integer,target:string,value:string");
        add(tools, "idea_debug_add_rule", "In one Java debug session, at the exact class/method/source line, evaluate a Java boolean condition and assign target=value on a match, then automatically continue. once defaults true; seconds defaults 300 (1..3600). Java conditions may invoke target methods. Failure disables the rule and keeps the event paused. Does not alter ordinary breakpoints.", "session:string,class:string,method:string,line:integer,condition:string,target:string,value:string,once?:boolean,seconds?:integer");
        add(tools, "idea_debug_rules", "List automatic mutation rules, phases, hit/application counts, last before/after values and failures.", "");
        add(tools, "idea_debug_remove_rule", "Cancel/remove an automatic mutation rule. Completed and failed records can also be removed.", "rule:string");
        add(tools, "idea_debug_remove_breakpoint", "Remove a Java line breakpoint at file and 1-based line.", "file:string,line:integer");
        add(tools, "idea_debug_frames", "Read paused session frames and local variables without invoking target methods. frame is a zero-based index.", "session:string,frame:integer");
        add(tools, "idea_debug_reset_frame", "Reset (drop) a selected live Java stack frame and all frames above it, leaving its caller paused at the invocation. Requires pause and threadId from a fresh idea_debug_frames response. Does not undo heap, database or HTTP side effects; popped finally blocks are not executed. Then force_step_into, read fresh frames, change parameters with set_variable, and resume to rerun the method.", "session:string,frame:integer,pause:string,threadId:string");
        add(tools, "idea_debug_control", "Control an existing Java session: pause, resume, step_over, step_into, force_step_into, step_out. Actions return immediately; poll sessions for completion.", "session:string,action:string");
        add(tools, "idea_agent_targets", "Discover running ReDebug Agents for this project.", "");
        add(tools, "idea_agent_status", "Read Agent status and snapshot probe state.", "instance:string");
        add(tools, "idea_agent_arm", "Record the next matching HTTP request with the Agent.", "instance:string,method:string,path:string,requestId?:string");
        add(tools, "idea_agent_install_probe", "Install a bounded dynamic snapshot probe. line=-1 captures method events. Requires an application launched with the ReDebug Agent.", "instance:string,class:string,method:string,line:integer,hits:integer,seconds:integer");
        add(tools, "idea_agent_clear_probe", "Clear the selected Agent snapshot probe.", "instance:string");
        add(tools, "redebug_session_status", "Latest Chrome selection in this project, without credentials.", "");
        add(tools, "redebug_scenario_list", "Read the latest 50 browser scenario summaries without URLs.", "");
        add(tools, "redebug_fullstack_trace", "Link requests to recording directory IDs for idea_recording_summary. Use nextOffset for subsequent pages.", "scenario:string,offset?:integer");
        add(tools, "idea_recording_sql", "Read bounded JDBC event offsets and grouping IDs without SQL text or parameters.", "recording:string");
        add(tools, "idea_recording_list", "Find local recordings by exact service, HTTP method, URL path, status, or debug request ID. Returns up to 50 newest matches.", "service?:string,method?:string,path?:string,status?:integer,requestId?:string");
        add(tools, "idea_recording_summary", "Read captured failures and slow calls for one recording, with last captured snapshot IDs.", "recording:string");
        add(tools, "idea_recording_snapshot", "Read one recorded snapshot by ID, including recorded source location and bounded variable previews.", "recording:string,snapshot:string");
        return tools;
    }
    private static void add(JsonArray tools, String name, String description, String fields) {
        JsonObject tool = new JsonObject(); tool.addProperty("name", name); tool.addProperty("description", description);
        JsonObject schema = new JsonObject(); schema.addProperty("type", "object"); JsonObject properties = new JsonObject(); JsonArray required = new JsonArray();
        if (!fields.isEmpty()) for (String field : fields.split(",")) { String[] pair = field.split(":"); JsonObject type = new JsonObject(); type.addProperty("type", pair[1]); String key = pair[0].replace("?", ""); properties.add(key, type); if (!pair[0].endsWith("?")) required.add(key); }
        schema.add("properties", properties); schema.add("required", required); schema.addProperty("additionalProperties", false); tool.add("inputSchema", schema); tools.add(tool);
    }
    @Override public JsonElement call(String name, JsonObject args) throws Exception {
        JsonObject schema = null;
        for (JsonElement tool : tools()) if (tool.getAsJsonObject().get("name").getAsString().equals(name)) schema = tool.getAsJsonObject().getAsJsonObject("inputSchema");
        if (schema == null) throw new IllegalArgumentException("Unknown tool: " + name);
        JsonObject properties = schema.getAsJsonObject("properties");
        for (String key : args.keySet()) if (!properties.has(key)) throw new IllegalArgumentException("Unknown argument: " + key);
        for (String key : properties.keySet()) {
            JsonElement value = args.get(key);
            if (value == null && !schema.getAsJsonArray("required").contains(new JsonPrimitive(key))) continue;
            if (value == null || !value.isJsonPrimitive()) throw new IllegalArgumentException("Missing or invalid argument: " + key);
            String type = properties.getAsJsonObject(key).get("type").getAsString();
            if (type.equals("string") && !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(key + " must be a string");
            if (type.equals("boolean") && !value.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException(key + " must be a boolean");
            if (type.equals("integer")) {
                try { value.getAsBigDecimal().intValueExact(); }
                catch (RuntimeException invalid) { throw new IllegalArgumentException(key + " must be a 32-bit integer"); }
                if (!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(key + " must be an integer");
            }
        }
        if (name.equals("idea_application_wait_for_listener")) {
            String process = text(args, "process");
            int timeout = args.has("timeoutMs") ? args.get("timeoutMs").getAsInt() : 5000;
            if (timeout < 100 || timeout > 10000) throw new IllegalArgumentException("timeoutMs must be 100..10000");
            JsonObject managed = edt(() -> applications.process(process));
            if (!managed.has("pid") || !"running".equals(managed.get("state").getAsString()))
                throw new IllegalStateException("IDEA process has no active local PID");
            var settings = RecorderSettings.getInstance(project);
            AgentEndpoint endpoint = LocalApplicationReadiness.await(managed.get("pid").getAsLong(),
                edt(settings::outputDirectoryPath), java.net.URI.create(text(args, "url")), java.time.Duration.ofMillis(timeout));
            JsonObject result = new JsonObject();
            result.addProperty("instance", endpoint.instance());
            result.addProperty("pid", endpoint.pid());
            return result;
        }
        if (name.equals("idea_debug_wait_for_pause")) return waitForPause(args);
        if (name.equals("idea_debug_reset_frame")) return resetFrame(args);
        if (name.equals("idea_debug_set_variable")) return setVariable(args);
        if (name.equals("idea_debug_add_rule")) {
            var debugProcess = edt(() -> ((JavaDebugProcess) session(text(args, "session")).getDebugProcess()).getDebuggerSession().getProcess());
            return rules.install(debugProcess, text(args, "session"), args);
        }
        if (name.equals("idea_debug_rules")) return rules.list();
        if (name.equals("idea_debug_remove_rule")) return rules.remove(text(args, "rule"));
        if (name.equals("redebug_session_status")) return ScenarioGatewayService.getInstance(project).session.latest();
        if (name.startsWith("redebug_")) {
            var settings = RecorderSettings.getInstance(project);
            return scenarios.query(edt(settings::outputDirectoryPath), name, args);
        }
        if (name.startsWith("idea_recording_")) {
            var settings = RecorderSettings.getInstance(project);
            return recordings.call(edt(settings::outputDirectoryPath), name, args);
        }
        if (name.startsWith("idea_agent_")) return agent(name, args);
        if (name.equals("idea_debug_frames")) return frames(args);
        return edt(() -> {
            if (project.isDisposed()) throw new IllegalStateException("Project is closed");
            switch (name) {
                case "idea_application_list": return applications.list();
                case "idea_application_start": return applications.start(text(args, "configuration"), text(args, "mode"));
                case "idea_application_stop": return applications.stop(text(args, "process"));
                case "idea_debug_sessions": {
                    JsonArray result = new JsonArray(); List<XDebugSession> active = active(); sessions.keySet().retainAll(active); pauses.keySet().retainAll(active);
                    for (XDebugSession session : active) {
                        JsonObject item = new JsonObject(); item.addProperty("session", sessions.computeIfAbsent(session, ignored -> UUID.randomUUID().toString()));
                        item.addProperty("name", session.getSessionName()); item.addProperty("suspended", session.isSuspended());
                        XSourcePosition position = session.getCurrentPosition();
                        if (position != null) { item.addProperty("file", position.getFile().getPath()); item.addProperty("line", position.getLine() + 1); }
                        result.add(item);
                    }
                    return result;
                }
                case "idea_debug_breakpoints": {
                    JsonArray result = new JsonArray();
                    for (XBreakpoint<?> breakpoint : manager().getAllBreakpoints()) if (breakpoint instanceof XLineBreakpoint<?> line && breakpoint.getType() instanceof JavaLineBreakpointType && inProject(line.getFileUrl())) {
                        JsonObject item = new JsonObject(); item.addProperty("file", line.getFileUrl()); item.addProperty("line", line.getLine() + 1); item.addProperty("enabled", line.isEnabled()); var condition = line.getConditionExpression(); item.addProperty("condition", condition == null ? null : condition.getExpression()); result.add(item);
                    }
                    return result;
                }
                case "idea_debug_add_breakpoint": case "idea_debug_remove_breakpoint": case "idea_debug_set_condition": {
                    Path path = Path.of(text(args, "file")); if (!path.isAbsolute()) path = Path.of(project.getBasePath()).resolve(path);
                    path = path.toRealPath();
                    if (!path.startsWith(Path.of(project.getBasePath()).toRealPath())) throw new IllegalArgumentException("File must be inside this project");
                    var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
                    int line = args.get("line").getAsInt() - 1; if (line < 0 || file == null) throw new IllegalArgumentException("Invalid source file or line");
                    var type = XDebuggerUtil.getInstance().findBreakpointType(JavaLineBreakpointType.class);
                    if (name.equals("idea_debug_add_breakpoint") && !ApplicationManager.getApplication().runReadAction((com.intellij.openapi.util.Computable<Boolean>) () -> type.canPutAt(file, line, project))) throw new IllegalArgumentException("No Java breakpoint location at this line");
                    WriteCommandAction.runWriteCommandAction(project, () -> {
                        var existing = manager().findBreakpointAtLine(type, file, line);
                        if (name.equals("idea_debug_set_condition")) {
                            if (existing == null) throw new IllegalArgumentException("No Java line breakpoint at this location");
                            String condition = text(args, "condition");
                            if (condition.length() > 4096) throw new IllegalArgumentException("Condition is too long");
                            existing.setCondition(condition.isBlank() ? null : condition);
                        } else if (name.equals("idea_debug_remove_breakpoint")) { if (existing != null) manager().removeBreakpoint(existing); }
                        else if (existing == null) {
                            var breakpoint = manager().addLineBreakpoint(type, file.getUrl(), line, type.createBreakpointProperties(file, line));
                            if (args.has("threadOnly") && args.get("threadOnly").getAsBoolean())
                                breakpoint.setSuspendPolicy(SuspendPolicy.THREAD);
                        }
                    });
                    return new JsonPrimitive("ok");
                }
                case "idea_debug_control": {
                    XDebugSession session = session(text(args, "session")); String action = text(args, "action");
                    if (!action.equals("pause") && !session.isSuspended()) throw new IllegalStateException("Session must be suspended");
                    switch (action) { case "pause": session.pause(); break; case "resume": session.resume(); break; case "step_over": session.stepOver(false); break; case "step_into": session.stepInto(); break; case "force_step_into": session.forceStepInto(); break; case "step_out": session.stepOut(); break; default: throw new IllegalArgumentException("Unknown debugger action"); }
                    return new JsonPrimitive("accepted");
                }
                default: throw new IllegalArgumentException("Unknown tool: " + name);
            }
        });
    }
    private JsonObject waitForPause(JsonObject args) throws Exception {
        int timeout = args.has("timeoutMs") ? args.get("timeoutMs").getAsInt() : 5000;
        if (timeout < 0 || timeout > 10000) throw new IllegalArgumentException("timeoutMs must be 0..10000");
        String afterPause = args.has("afterPause") ? text(args, "afterPause") : null;
        if (!pauseWaiter.tryAcquire()) throw new IllegalStateException("A pause wait is already active; list sessions or retry");
        try {
            XDebugSession target = edt(() -> session(text(args, "session")));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
            while (true) {
                JsonObject status = edt(() -> {
                    JsonObject result = new JsonObject();
                    if (target.isStopped() || project.isDisposed()) {
                        result.addProperty("state", "stopped");
                        return result;
                    }
                    if (!target.isSuspended() || target.getSuspendContext() == null) return null;
                    String currentPause = pause(target).id();
                    if (currentPause.equals(afterPause)) return null;
                    result.addProperty("state", "paused");
                    result.addProperty("pause", currentPause);
                    XSourcePosition position = target.getCurrentPosition();
                    if (position != null) {
                        result.addProperty("file", position.getFile().getPath());
                        result.addProperty("line", position.getLine() + 1);
                    }
                    return result;
                });
                if (status != null) return status;
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    JsonObject result = new JsonObject();
                    result.addProperty("state", "timeout");
                    return result;
                }
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(75)));
            }
        } finally {
            pauseWaiter.release();
        }
    }
    private PauseStamp pause(XDebugSession session) {
        if (!session.isSuspended() || session.getSuspendContext() == null) throw new IllegalStateException("Session must be suspended");
        PauseStamp stamp = pauses.get(session);
        if (stamp == null || stamp.context() != session.getSuspendContext() || stamp.consumed().get()) {
            stamp = new PauseStamp(session.getSuspendContext(), UUID.randomUUID().toString(), new java.util.concurrent.atomic.AtomicBoolean());
            pauses.put(session, stamp);
        }
        return stamp;
    }
    private record ResetResult(JsonObject output, com.intellij.xdebugger.frame.XSuspendContext context) {}
    private JsonElement resetFrame(JsonObject args) throws Exception {
        XDebugSession session = edt(() -> session(text(args, "session")));
        PauseStamp stamp = edt(() -> pause(session));
        if (!stamp.id().equals(text(args, "pause"))) throw new IllegalStateException("Stale pause token; read frames again before resetting");
        int index = args.get("frame").getAsInt();
        if (index < 0 || index >= 100) throw new IllegalArgumentException("frame must be 0..99");
        var debugger = ((JavaDebugProcess) session.getDebugProcess()).getDebuggerSession();
        CompletableFuture<ResetResult> result = new CompletableFuture<>();
        debugger.getProcess().getManagerThread().invoke(new DebuggerCommandImpl() {
            @Override protected void action() {
                if (result.isCancelled()) return;
                try {
                    if (!session.isSuspended() || session.getSuspendContext() != stamp.context() || stamp.consumed().get()) throw new IllegalStateException("Suspension changed; read frames again");
                    var context = debugger.getContextManager().getContext();
                    var thread = context.getThreadProxy();
                    if (thread == null || !Long.toString(thread.getThreadReference().uniqueID()).equals(text(args, "threadId"))) throw new IllegalStateException("Selected thread changed; read frames again");
                    String reason = JavaFrameReset.unavailable(thread, index);
                    if (reason != null) throw new IllegalArgumentException(reason);
                    if (context.getSuspendContext() == null || context.getSuspendContext().isResumed() || context.getSuspendContext().isEvaluating()) throw new IllegalStateException("Thread is not available for reset");
                    JsonObject output = new JsonObject(); output.addProperty("status", "reset"); output.addProperty("droppedFrames", index + 1);
                    output.add("method", JavaFrameReset.location(thread.frame(index).location()));
                    output.add("caller", JavaFrameReset.location(thread.frame(index + 1).location()));
                    if (!stamp.consumed().compareAndSet(false, true)) throw new IllegalStateException("Pause already used; read frames again");
                    thread.popFrames(thread.frame(index));
                    debugger.getProcess().getSuspendManager().popFrame(context.getSuspendContext());
                    output.addProperty("next", "Read frames again, force_step_into the method, then set_variable on its parameters before continuing. Caller local changes alone may not change saved invocation arguments.");
                    result.complete(new ResetResult(output, debugger.getProcess().getSuspendManager().getPausedContext()));
                } catch (Exception failure) { result.completeExceptionally(failure); }
            }
            @Override protected void commandCancelled() { result.completeExceptionally(new IllegalStateException("Debug session changed")); }
        });
        try {
            ResetResult reset = result.get(10, TimeUnit.SECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!edt(() -> session.isSuspended() && session.getSuspendContext() == reset.context())) {
                if (session.isStopped() || System.nanoTime() >= deadline) throw new IllegalStateException("Frames were reset, but IDEA has not published the refreshed pause yet; read frames again");
                Thread.sleep(10);
            }
            return reset.output();
        }
        catch (TimeoutException | InterruptedException failure) { result.cancel(false); throw failure; }
    }
    private JsonElement setVariable(JsonObject args) throws Exception {
        XDebugSession session = edt(() -> session(text(args, "session")));
        var suspension = edt(() -> {
            if (!session.isSuspended()) throw new IllegalStateException("Session must be suspended");
            return session.getSuspendContext();
        });
        int index = args.get("frame").getAsInt();
        if (index < 0 || index >= 100) throw new IllegalArgumentException("frame must be 0..99");
        JavaDebugMutation.validateTarget(text(args, "target"));
        var debugger = ((JavaDebugProcess) session.getDebugProcess()).getDebuggerSession();
        CompletableFuture<JsonElement> result = new CompletableFuture<>();
        debugger.getProcess().getManagerThread().invoke(new DebuggerCommandImpl() {
            @Override protected void action() {
                if (result.isCancelled()) return;
                try {
                    if (!session.isSuspended() || session.getSuspendContext() != suspension) throw new IllegalStateException("Suspension changed; read frames again before assigning");
                    var thread = debugger.getContextManager().getContext().getThreadProxy();
                    if (thread == null || index >= thread.frameCount()) throw new IllegalArgumentException("Frame unavailable");
                    result.complete(JavaDebugMutation.assign(thread.frame(index), text(args, "target"), text(args, "value")));
                    ApplicationManager.getApplication().invokeLater(() -> { if (!session.isStopped() && session.getSuspendContext() == suspension) session.rebuildViews(); });
                } catch (Exception failure) { result.completeExceptionally(failure); }
            }
            @Override protected void commandCancelled() { result.completeExceptionally(new IllegalStateException("Debug session changed")); }
        });
        try { return result.get(10, TimeUnit.SECONDS); }
        catch (TimeoutException | InterruptedException failure) { result.cancel(false); throw failure; }
    }
    @Override public void close() { rules.close(); }
    private JsonElement agent(String name, JsonObject args) throws Exception {
        RecorderSettings settings = RecorderSettings.getInstance(project);
        var endpoints = AgentEndpoint.discover(edt(settings::outputDirectoryPath));
        if (name.equals("idea_agent_targets")) {
            JsonArray result = new JsonArray();
            for (AgentEndpoint endpoint : endpoints) { JsonObject item = new JsonObject(); item.addProperty("instance", endpoint.instance()); item.addProperty("pid", endpoint.pid()); item.addProperty("name", endpoint.name()); result.add(item); }
            return result;
        }
        String instance = text(args, "instance");
        AgentEndpoint endpoint = endpoints.stream().filter(item -> item.instance().equals(instance)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown Agent instance; discover targets again"));
        AgentControlClient client = new AgentControlClient(edt(() -> AgentControlClient.snapshot(settings.data())), endpoint);
        String response;
        switch (name) {
            case "idea_agent_status": response = client.status(); break;
            case "idea_agent_arm": {
                String id = args.has("requestId") ? text(args, "requestId") : "";
                if (args.has("requestId") && !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
                    throw new IllegalArgumentException("requestId must be a lowercase UUID sent in X-ReDebug-Request-ID");
                response = client.arm(text(args, "method"), text(args, "path"), id.isEmpty() ? "" : "X-ReDebug-Request-ID", id);
                break;
            }
            case "idea_agent_install_probe": response = client.installProbe(text(args, "class"), text(args, "method"), args.get("line").getAsInt(), args.get("hits").getAsInt(), args.get("seconds").getAsInt()); break;
            case "idea_agent_clear_probe": response = client.clearProbe(); break;
            default: throw new IllegalArgumentException("Unknown tool: " + name);
        }
        return JsonParser.parseString(response);
    }
    private JsonElement frames(JsonObject args) throws Exception {
        XDebugSession session = edt(() -> session(text(args, "session")));
        PauseStamp stamp = edt(() -> pause(session));
        int index = args.get("frame").getAsInt(); if (index < 0 || index >= 100) throw new IllegalArgumentException("frame must be 0..99");
        var debugger = ((JavaDebugProcess) session.getDebugProcess()).getDebuggerSession();
        CompletableFuture<JsonElement> result = new CompletableFuture<>();
        debugger.getProcess().getManagerThread().invoke(new DebuggerCommandImpl() {
            @Override protected void action() {
                try {
                    if (!session.isSuspended() || session.getSuspendContext() != stamp.context() || stamp.consumed().get()) throw new IllegalStateException("Suspension changed; read frames again");
                    var context = debugger.getContextManager().getContext(); var thread = context.getThreadProxy();
                    if (thread == null) throw new IllegalStateException("No suspended thread selected in IDEA");
                    JsonObject output = new JsonObject(); JsonArray frames = new JsonArray();
                    int count = Math.min(thread.frameCount(), 100);
                    for (int i = 0; i < count; i++) { var location = thread.frame(i).location(); JsonObject frame = new JsonObject(); frame.addProperty("frame", i); frame.addProperty("class", location.declaringType().name()); frame.addProperty("method", location.method().name()); frame.addProperty("line", location.lineNumber()); String resetReason = JavaFrameReset.unavailable(thread, i); frame.addProperty("canReset", resetReason == null); if (resetReason != null) frame.addProperty("resetUnavailable", resetReason); frames.add(frame); }
                    output.add("frames", frames); if (index >= count) throw new IllegalArgumentException("Frame index out of range");
                    StackFrameProxyImpl frame = thread.frame(index); JsonObject variables = new JsonObject();
                    java.util.concurrent.atomic.AtomicInteger remaining = new java.util.concurrent.atomic.AtomicInteger(200);
                    try { for (var variable : frame.visibleVariables()) { if (variables.size() >= 100) break; variables.add(variable.name(), value(frame.getValue(variable), 2, remaining)); } }
                    catch (com.intellij.debugger.engine.evaluation.EvaluateException missing) { output.addProperty("variablesUnavailable", missing.getMessage()); }
                    variables.add("this", value(frame.thisObject(), 2, remaining)); output.add("variables", variables); output.addProperty("thread", thread.name()); output.addProperty("threadId", Long.toString(thread.getThreadReference().uniqueID())); output.addProperty("pause", stamp.id()); result.complete(output);
                } catch (Exception failure) { result.completeExceptionally(failure); }
            }
            @Override protected void commandCancelled() { result.completeExceptionally(new IllegalStateException("Debug session changed")); }
        });
        return result.get(10, TimeUnit.SECONDS);
    }
    private static JsonElement value(Value value, int depth, java.util.concurrent.atomic.AtomicInteger remaining) {
        if (remaining.getAndDecrement() <= 0) return new JsonPrimitive("<value limit>");
        if (value == null) return JsonNull.INSTANCE;
        if (value instanceof StringReference string) { String text = string.value(); return new JsonPrimitive(text.substring(0, Math.min(text.length(), 4096))); }
        if (value instanceof PrimitiveValue) return new JsonPrimitive(value.toString());
        JsonObject object = new JsonObject(); object.addProperty("type", value.type().name());
        if (value instanceof ObjectReference reference) object.addProperty("objectId", reference.uniqueID());
        if (value instanceof ArrayReference array) {
            object.addProperty("length", array.length());
            if (depth > 0 && remaining.get() > 0) {
                JsonArray elements = new JsonArray();
                for (Value element : array.getValues(0, Math.min(array.length(), 20))) { if (remaining.get() <= 0) break; elements.add(value(element, depth - 1, remaining)); }
                object.add("elements", elements);
            }
        } else if (value instanceof ObjectReference reference && depth > 0 && remaining.get() > 0) {
            JsonObject fields = new JsonObject();
            try {
                var selected = reference.referenceType().allFields().stream().filter(field -> !field.isStatic()).limit(20).toList();
                var values = reference.getValues(selected);
                for (Field field : selected) { if (remaining.get() <= 0) break; fields.add(field.declaringType().name() + "." + field.name(), value(values.get(field), depth - 1, remaining)); }
            } catch (RuntimeException unavailable) { object.addProperty("fieldsUnavailable", unavailable.getClass().getSimpleName()); }
            object.add("fields", fields);
        }
        return object;
    }
    private List<XDebugSession> active() { return Arrays.stream(XDebuggerManager.getInstance(project).getDebugSessions()).filter(s -> s.getDebugProcess() instanceof JavaDebugProcess && !s.isStopped()).toList(); }
    private XDebugSession session(String id) { return active().stream().filter(s -> id.equals(sessions.get(s))).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown session; list sessions again")); }
    private XBreakpointManager manager() { return XDebuggerManager.getInstance(project).getBreakpointManager(); }
    private boolean inProject(String url) { try { return Path.of(java.net.URI.create(url)).normalize().startsWith(Path.of(project.getBasePath()).normalize()); } catch (RuntimeException invalid) { return false; } }
    private static String text(JsonObject args, String key) { if (!args.has(key) || !args.get(key).isJsonPrimitive()) throw new IllegalArgumentException("Missing " + key); return args.get(key).getAsString(); }
    private static <T> T edt(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        if (ApplicationManager.getApplication().isDispatchThread()) task.run(); else ApplicationManager.getApplication().invokeLater(task);
        try { return task.get(10, TimeUnit.SECONDS); } catch (TimeoutException timeout) { task.cancel(false); throw timeout; }
        catch (InterruptedException interrupted) { task.cancel(false); Thread.currentThread().interrupt(); throw interrupted; }
    }
}
