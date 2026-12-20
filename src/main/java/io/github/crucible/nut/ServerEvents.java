package io.github.crucible.nut;

import java.util.function.Consumer;

/**
 * Full server START and END dispatch and admitted outer ASM callbacks.
 * This is outside the individual worlds. No event, target or world is retained.
 * The writer uses the same bounded hand-off as the other profile tables.
 */
final class ServerEvents {
    private final ProfileWindow.Samples methods = new ProfileWindow.Samples(1024);
    private long pre, post, preNanos, postNanos, calls, nanos;

    void dispatch(boolean end, long elapsed) {
        if (end) {
            post++;
            postNanos += elapsed;
        } else {
            pre++;
            preNanos += elapsed;
        }
    }

    void listener(String name, boolean end, long elapsed) {
        calls++;
        nanos += elapsed;
        methods.record(name, end ? 1 : 0, 0, 0, 0, 0, elapsed);
    }

    String totals() {
        return " preCalls=" + pre + " postCalls=" + post + " preNs=" + preNanos + " postNs=" + postNanos
                + " serverHandlers=" + calls + " serverHandlerNs=" + nanos + " serverOverflow=" + methods.missed;
    }

    void publish(Consumer<String> sink, int window, int limit) {
        for (int i : methods.top(limit)) {
            if (i < 0) break;
            sink.accept("[NutServerEvent] window=" + window + " phase=" + (methods.metas[i] == 1 ? "END" : "START")
                    + " method=" + methods.names[i] + " calls=" + methods.count[i]
                    + " totalNs=" + methods.total[i] + " peakNs=" + methods.peak[i]);
        }
    }

    void clear() {
        pre = post = preNanos = postNanos = calls = nanos = 0;
        methods.clear();
    }
}
