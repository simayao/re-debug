# Architecture

## Components

```mermaid
flowchart LR
    IDE["IDEA plugin"] -->|"inject -javaagent"| JVM["Spring Boot JVM"]
    IDE -->|"arm / disarm, loopback token"| Control["Agent control server"]
    JVM --> Dispatcher["DispatcherServlet advice"]
    Dispatcher --> Capture["Request/body capture"]
    JVM --> Trace["Application method advice"]
    Capture --> Recording["Atomic recording directory"]
    Trace --> Recording
    Recording --> Parser["v1/v2 RecordingRepository"]
    Parser --> Graph["Native call graph + historical frames"]
    IDE -->|"HTTP replay"| JVM
```

## Compatibility strategy

- Compile the plugin against IDEA 2023.1.5 and use public, long-lived Platform APIs:
  `ToolWindowFactory`, project services, and `JavaProgramPatcher`.
- Keep instrumentation outside the IDE process. The Agent contract is a VM argument,
  a loopback HTTP control API, and a versioned on-disk format.
- Emit Java 8 Agent bytecode so the target application's runtime is not coupled to the
  JDK used by newer IDEA releases.
- Keep `until-build` open, but run Plugin Verifier against each supported branch
  (231, 232, 233, 241, 242, 243, 251, 252, 253, and 261) before release.

## Replay-debug semantics

`Record + replay` first arms the Agent and then resends the recorded HTTP request. If
the target process is already attached to IDEA's debugger, ordinary source breakpoints,
step operations, watches, and evaluation work for that replay.

The trace file is a separate post-mortem artifact. It reconstructs method nesting and
failure paths, but cannot rewind the JVM. True time-travel requires deterministic
capture/virtualization of heap mutations and every external input, which is intentionally
outside this first version.

## Schema v2 and historical frames

Each call has a stable `callId` and `parentCallId`. `calls.jsonl` stores the dynamic
call lifecycle while `snapshots.jsonl` stores source-line snapshots linked by `callId`.
The Agent uses line/local-variable debug tables and degrades to method-level information
when they are absent. Object capture is bounded, cycle-aware, field-based, and never
invokes application getters. The IDEA plugin reads both v1 and v2 through one repository
interface and renders an offline, read-only debugger rather than a live JVM frame.

## Next extension seams

1. Instrument executor submission to propagate recording context across async threads.
2. Add WebFlux `ServerWebExchange` capture and Reactor context propagation.
3. Add pluggable redaction for JSON fields, query parameters, and headers.
4. Virtualize outbound HTTP, database, clock, UUID, and random inputs for deterministic replay.
5. Index trace events into a tree model and navigate classes/methods in the editor.
