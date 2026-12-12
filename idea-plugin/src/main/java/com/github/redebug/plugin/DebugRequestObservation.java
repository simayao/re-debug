package com.github.redebug.plugin;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.util.concurrency.AppExecutorUtil;

import java.io.IOException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Observes the exact request while the HTTP exchange can be blocked by the debugger. */
final class DebugRequestObservation implements AutoCloseable {
    private ScheduledFuture<?> polling;
    private boolean closed;

    static DebugRequestObservation start(AgentControlClient control, String requestId, Runnable observed) {
        var observation = new DebugRequestObservation();
        observation.polling = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
            () -> observation.poll(control, requestId, observed), 400, 700, TimeUnit.MILLISECONDS);
        return observation;
    }

    private void poll(AgentControlClient control, String requestId, Runnable observed) {
        try {
            var status = JsonParser.parseString(control.status()).getAsJsonObject();
            if (!status.has("activeDebugRequestIds")) {
                close();
                return;
            }
            if (status.getAsJsonArray("activeDebugRequestIds").contains(new JsonPrimitive(requestId))) {
                synchronized (this) {
                    if (closed) return;
                    observed.run();
                    close();
                }
            }
        } catch (IOException | RuntimeException unavailable) {
            // Status observation is optional and never interrupts the main HTTP exchange.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        polling.cancel(false);
    }
}
