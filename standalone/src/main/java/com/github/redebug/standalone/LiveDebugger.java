package com.github.redebug.standalone;

import com.sun.jdi.*;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single live JDI session. Debug events suspend only the event thread. */
final class LiveDebugger implements AutoCloseable {
    record Variable(String name, String type, String value) {}
    record Frame(String className, String method, int line) {}
    record Breakpoint(String className, int line, int locations, String status, String condition) {}
    record StoppedThread(String id, String name, String reason, boolean selected) {}
    record Status(String state, String message, String thread, List<Frame> frames, List<Variable> variables, int selectedFrame, int breakpoints, List<Breakpoint> breakpointList, int pendingStops, long skippedStops, List<StoppedThread> stoppedThreads) {}
    private static final class BreakpointSpec {
        final String className; final int line; final ClassPrepareRequest prepare; final String condition;
        final Map<String, BreakpointRequest> locations = new LinkedHashMap<>();
        String status = "等待类加载";
        BreakpointSpec(String className, int line, ClassPrepareRequest prepare, String condition) { this.className = className; this.line = line; this.prepare = prepare; this.condition = condition; }
    }
    private final VirtualMachine vm;
    private final Object lock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Thread worker;
    private record PendingStop(EventSet events, ThreadReference thread, String reason) {}
    private static final int MAX_PENDING_STOPS = 15;
    private final Deque<PendingStop> pending = new ArrayDeque<>();
    private long skippedStops;
    private EventSet suspended;
    private ThreadReference thread;
    private String stopReason = "";
    private int selectedFrame;
    private String state = "running", message = "已连接";
    private final Map<String, BreakpointSpec> specs = new LinkedHashMap<>();

    private LiveDebugger(VirtualMachine vm) {
        this.vm = vm;
        worker = new Thread(this::events, "redebug-jdi-events"); worker.setDaemon(true); worker.start();
    }
    static LiveDebugger connect(int port) throws Exception {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("JDWP 端口无效");
        AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
            .filter(c -> c.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow(() -> new IOException("JDI socket connector 不可用"));
        Map<String, Connector.Argument> args = connector.defaultArguments();
        args.get("hostname").setValue("127.0.0.1"); args.get("port").setValue(Integer.toString(port));
        if (args.containsKey("timeout")) args.get("timeout").setValue("5000");
        return new LiveDebugger(connector.attach(args));
    }
    void setBreakpoint(String owner, int requestedLine) throws IOException { setBreakpoint(owner, requestedLine, ""); }
    void setBreakpoint(String owner, int requestedLine, String condition) throws IOException {
        validateBreakpoint(owner, requestedLine);
        if (condition == null || condition.length() > 512) throw new IOException("断点条件过长");
        synchronized (lock) {
            ensureOpen(); String key = breakpointKey(owner, requestedLine);
            if (specs.containsKey(key)) { message = "该断点已存在"; return; }
            if (specs.size() >= 100) throw new IOException("断点数量已达上限");
            EventRequestManager requests = vm.eventRequestManager();
            ClassPrepareRequest prepare = requests.createClassPrepareRequest();
            BreakpointSpec spec = new BreakpointSpec(owner, requestedLine, prepare, condition);
            try {
                prepare.addClassFilter(owner); prepare.putProperty("redebug.breakpoint", key);
                prepare.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD); specs.put(key, spec); prepare.enable();
                for (ReferenceType type : vm.classesByName(owner)) if (type.isPrepared()) install(spec, type);
                message = "断点已添加：" + owner + ":" + requestedLine;
            } catch (RuntimeException failure) {
                specs.remove(key); requests.deleteEventRequest(prepare);
                requests.deleteEventRequests(new ArrayList<>(spec.locations.values())); throw failure;
            }
        }
    }
    void removeBreakpoint(String owner, int requestedLine) throws IOException {
        validateBreakpoint(owner, requestedLine);
        synchronized (lock) {
            ensureOpen(); BreakpointSpec spec = specs.remove(breakpointKey(owner, requestedLine));
            if (spec == null) throw new IOException("断点不存在");
            vm.eventRequestManager().deleteEventRequest(spec.prepare);
            vm.eventRequestManager().deleteEventRequests(new ArrayList<>(spec.locations.values()));
            message = "断点已移除：" + owner + ":" + requestedLine;
        }
    }
    private static void validateBreakpoint(String owner, int line) {
        if (owner == null || !owner.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*") || owner.length() > 300 || line < 1)
            throw new IllegalArgumentException("请输入有效类名和源码行号");
    }
    private static String breakpointKey(String owner, int line) { return owner + ":" + line; }
    private void install(BreakpointSpec spec, ReferenceType type) {
        try {
            List<Location> locations = type.locationsOfLine(spec.line);
            if (locations.isEmpty()) { spec.status = "该类没有对应行号"; return; }
            for (Location location : locations) {
                String key = type.classLoader() == null ? "bootstrap" : Long.toString(type.classLoader().uniqueID());
                key += ":" + location.method().name() + location.method().signature() + ":" + location.codeIndex();
                if (spec.locations.containsKey(key)) continue;
                BreakpointRequest request = vm.eventRequestManager().createBreakpointRequest(location);
                try { request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD); request.putProperty("redebug.breakpoint", breakpointKey(spec.className, spec.line)); request.enable(); spec.locations.put(key, request); }
                catch (RuntimeException failure) { vm.eventRequestManager().deleteEventRequest(request); throw failure; }
            }
            spec.status = "已生效";
        } catch (AbsentInformationException unavailable) { spec.status = "类缺少行号调试信息"; }
    }
    Status status() {
        synchronized (lock) {
            List<Frame> frames = new ArrayList<>(); List<Variable> variables = new ArrayList<>(); String threadName = "";
            if (thread != null && suspended != null) {
                try {
                    threadName = thread.name();
                    for (StackFrame frame : thread.frames(0, Math.min(thread.frameCount(), 100))) {
                        Location location = frame.location(); frames.add(new Frame(location.declaringType().name(), location.method().name(), location.lineNumber()));
                    }
                    if (!frames.isEmpty()) {
                        StackFrame top = thread.frame(selectedFrame);
                        try { for (LocalVariable variable : top.visibleVariables()) {
                            if (variables.size() >= 100) break;
                            Value value = top.getValue(variable); String text = value == null ? "null" : value.toString();
                            variables.add(new Variable(variable.name(), variable.typeName(), text.length() > 4096 ? text.substring(0, 4096) + "…" : text));
                        } } catch (AbsentInformationException unavailable) { message = "已暂停；此方法缺少局部变量调试信息"; }
                    }
                } catch (IncompatibleThreadStateException | VMDisconnectedException unavailable) { message = "暂停线程已不可用"; }
            }
            List<StoppedThread> stoppedThreads = new ArrayList<>();
            try {
                if (thread != null && suspended != null) stoppedThreads.add(new StoppedThread(Long.toString(thread.uniqueID()), threadName, stopReason, true));
                for (PendingStop stop : pending) stoppedThreads.add(new StoppedThread(Long.toString(stop.thread().uniqueID()), stop.thread().name(), stop.reason(), false));
            } catch (VMDisconnectedException | ObjectCollectedException unavailable) { stoppedThreads.clear(); }
            List<Breakpoint> breakpoints = specs.values().stream().map(spec -> new Breakpoint(spec.className, spec.line, spec.locations.size(), spec.status, spec.condition)).toList();
            int count = specs.values().stream().mapToInt(spec -> spec.locations.size()).sum();
            return new Status(state, message, threadName, List.copyOf(frames), List.copyOf(variables), selectedFrame, count, breakpoints, pending.size(), skippedStops, List.copyOf(stoppedThreads));
        }
    }
    void selectThread(String id) throws IOException {
        synchronized (lock) {
            ensureOpen();
            if (suspended == null || thread == null) throw new IOException("当前没有暂停的线程");
            if (id == null || !id.matches("[0-9]{1,20}")) throw new IOException("线程标识无效");
            if (Long.toString(thread.uniqueID()).equals(id)) return;
            Iterator<PendingStop> iterator = pending.iterator();
            while (iterator.hasNext()) {
                PendingStop next = iterator.next();
                if (Long.toString(next.thread().uniqueID()).equals(id)) {
                    iterator.remove(); pending.addFirst(new PendingStop(suspended, thread, stopReason));
                    activate(next); message = "已切换暂停线程"; return;
                }
            }
            throw new IOException("暂停线程不存在或已恢复");
        }
    }
    void selectFrame(int index) throws IOException {
        synchronized (lock) {
            ensureOpen();
            if (suspended == null || thread == null) throw new IOException("当前没有暂停的线程");
            try {
                if (index < 0 || index >= Math.min(thread.frameCount(), 100)) throw new IOException("调用栈帧不存在");
                selectedFrame = index; message = "已选择调用栈帧 " + index;
            } catch (IncompatibleThreadStateException unavailable) { throw new IOException("暂停线程已不可用", unavailable); }
        }
    }
    Object evaluate(String expression) throws IOException {
        synchronized (lock) {
            ensureOpen();
            if (suspended == null || thread == null) throw new IOException("当前没有暂停的线程");
            try { return DebugExpression.present(DebugExpression.evaluate(expression, thread.frame(selectedFrame))); }
            catch (IncompatibleThreadStateException unavailable) { throw new IOException("暂停线程已不可用", unavailable); }
        }
    }
    void setVariable(String name, com.google.gson.JsonElement literal) throws IOException {
        synchronized (lock) {
            ensureOpen();
            if (suspended == null || thread == null) throw new IOException("当前没有暂停的线程");
            if (name == null || name.length() > 256 || literal == null) throw new IOException("变量或值无效");
            try {
                StackFrame frame = thread.frame(selectedFrame);
                LocalVariable variable = frame.visibleVariableByName(name);
                if (variable == null) throw new IOException("当前栈帧中没有该变量");
                Value value = literalValue(variable.typeName(), literal);
                frame.setValue(variable, value); message = "已修改变量 " + name;
            } catch (AbsentInformationException | IncompatibleThreadStateException | InvalidTypeException | ClassNotLoadedException unavailable) {
                throw new IOException("无法修改变量：" + unavailable.getClass().getSimpleName(), unavailable);
            }
        }
    }
    private Value literalValue(String type, com.google.gson.JsonElement literal) throws IOException {
        if (literal.isJsonNull()) {
            if (Set.of("boolean", "byte", "short", "int", "long", "float", "double", "char").contains(type)) throw new IOException("基本类型不能赋值 null");
            return null;
        }
        if (!literal.isJsonPrimitive()) throw new IOException("只支持 JSON 基本类型值");
        com.google.gson.JsonPrimitive value = literal.getAsJsonPrimitive();
        try {
            switch (type) {
                case "boolean": if (value.isBoolean()) return vm.mirrorOf(value.getAsBoolean()); break;
                case "char": if (value.isString() && value.getAsString().length() == 1) return vm.mirrorOf(value.getAsString().charAt(0)); break;
                case "java.lang.String": if (value.isString() && value.getAsString().length() <= 4096) return vm.mirrorOf(value.getAsString()); break;
                case "byte": if (value.isNumber()) return vm.mirrorOf(value.getAsBigDecimal().byteValueExact()); break;
                case "short": if (value.isNumber()) return vm.mirrorOf(value.getAsBigDecimal().shortValueExact()); break;
                case "int": if (value.isNumber()) return vm.mirrorOf(value.getAsBigDecimal().intValueExact()); break;
                case "long": if (value.isNumber()) return vm.mirrorOf(value.getAsBigDecimal().longValueExact()); break;
                case "float": if (value.isNumber() && Float.isFinite(value.getAsFloat())) return vm.mirrorOf(value.getAsFloat()); break;
                case "double": if (value.isNumber() && Double.isFinite(value.getAsDouble())) return vm.mirrorOf(value.getAsDouble()); break;
                default: break;
            }
        } catch (ArithmeticException | NumberFormatException invalid) { throw new IOException("变量值超出类型范围", invalid); }
        throw new IOException("值与变量类型不匹配；对象类型只支持 null");
    }
    void resume(String mode) throws IOException {
        synchronized (lock) {
            ensureOpen(); if (suspended == null || thread == null) throw new IOException("当前没有暂停的线程");
            EventRequestManager manager = vm.eventRequestManager();
            for (StepRequest existing : new ArrayList<>(manager.stepRequests())) if (existing.thread().equals(thread)) manager.deleteEventRequest(existing);
            if (!mode.equals("continue")) {
                int depth = switch (mode) { case "into" -> StepRequest.STEP_INTO; case "over" -> StepRequest.STEP_OVER; case "out" -> StepRequest.STEP_OUT; default -> throw new IllegalArgumentException("未知单步模式"); };
                StepRequest step = manager.createStepRequest(thread, StepRequest.STEP_LINE, depth); step.addCountFilter(1); step.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD); step.enable();
            }
            EventSet event = suspended; suspended = null; thread = null; state = "running"; message = "目标线程已继续";
            event.resume();
            PendingStop next = pending.pollFirst();
            if (next != null) activate(next);
        }
    }
    private void events() {
        try {
            while (!closed.get()) {
                EventSet set = vm.eventQueue().remove(500); if (set == null) continue;
                boolean hold = false;
                try {
                synchronized (lock) {
                    for (Event event : set) {
                        if (event instanceof ClassPrepareEvent prepared) {
                            Object key = prepared.request().getProperty("redebug.breakpoint");
                            BreakpointSpec spec = specs.get(key);
                            if (spec != null && prepared.referenceType().name().equals(spec.className)) install(spec, prepared.referenceType());
                        }
                        else if (event instanceof BreakpointEvent breakpoint && !hold) {
                            BreakpointSpec spec = specs.get(breakpoint.request().getProperty("redebug.breakpoint"));
                            boolean matches = true; String reason = "命中断点";
                            if (spec != null && !spec.condition.isBlank()) {
                                try {
                                    Object value = DebugExpression.evaluate(spec.condition, breakpoint.thread().frame(0));
                                    if (!(value instanceof Boolean)) throw new IOException("断点条件必须返回布尔值");
                                    matches = (Boolean) value;
                                } catch (IOException | IncompatibleThreadStateException error) { reason = "断点条件错误，线程已暂停：" + error.getMessage(); }
                            }
                            if (matches) hold = retain(set, breakpoint.thread(), reason);
                        }
                        else if (event instanceof StepEvent step && !hold) { hold = retain(set, step.thread(), "单步完成"); }
                        else if (event instanceof VMDeathEvent || event instanceof VMDisconnectEvent) { state = "disconnected"; message = "目标 JVM 已退出"; }
                    }
                }
                } finally { if (!hold) set.resume(); }
            }
        } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        catch (VMDisconnectedException ignored) { synchronized (lock) { suspended = null; thread = null; pending.clear(); state = "disconnected"; message = "目标 JVM 已断开"; } }
        catch (RuntimeException error) {
            synchronized (lock) {
                try { vm.dispose(); } catch (RuntimeException ignored) { }
                suspended = null; thread = null; pending.clear(); state = "error"; message = "调试事件错误，会话已释放：" + error.getClass().getSimpleName();
            }
        }
    }
    private boolean retain(EventSet events, ThreadReference eventThread, String reason) {
        PendingStop stop = new PendingStop(events, eventThread, reason);
        if (suspended == null) { activate(stop); return true; }
        if (pending.size() >= MAX_PENDING_STOPS) {
            skippedStops++; message = "等待中的暂停已达上限，部分断点命中已放行"; return false;
        }
        pending.addLast(stop); return true;
    }
    private void activate(PendingStop stop) {
        suspended = stop.events(); thread = stop.thread(); stopReason = stop.reason(); selectedFrame = 0; state = "suspended"; message = stop.reason();
    }
    private void ensureOpen() throws IOException { if (closed.get() || state.equals("disconnected") || state.equals("error")) throw new IOException("调试会话不可用"); }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        synchronized (lock) {
            try { vm.dispose(); } catch (VMDisconnectedException ignored) { }
            suspended = null; thread = null; pending.clear(); state = "disconnected"; message = "已断开";
        }
        worker.interrupt();
    }
}
