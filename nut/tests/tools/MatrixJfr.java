import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;

/** Offline JDK 21 extractor for synthetic runs. Omit paths, stack arguments, users and world names. */
public final class MatrixJfr {
    private static final Set<String> WANTED = Set.of("ExecutionSample", "NativeMethodSample", "ObjectAllocationSample",
            "JavaMonitorEnter", "JavaMonitorWait", "ThreadPark", "FileRead", "FileWrite", "FileForce",
            "GarbageCollection", "DataLoss");

    private static String group(RecordedThread thread) {
        if (thread == null || thread.getJavaName() == null) return "other";
        String name = thread.getJavaName();
        if (name.equals("Server thread")) return "main";
        if (name.startsWith("Nut-")) return "nut";
        if (name.contains("File IO") || name.contains("File IO Thread") || name.contains("FileIO")) return "io";
        return "other";
    }

    private static String file(String path) {
        if (path == null) return "unknown";
        if (path.endsWith("level.dat_new")) return "level";
        if (path.endsWith("forcedchunks.dat") || path.contains("forcedchunks.")) return "tickets";
        if (path.endsWith(".mca")) return "region";
        if (path.endsWith("session.lock")) return "session";
        if (path.endsWith(".yml") || path.endsWith(".cfg")) return "config";
        if (path.endsWith(".dat")) return "dat";
        return "other";
    }

    public static void main(String[] args) throws Exception {
        try (RecordingFile input = new RecordingFile(Path.of(args[0]));
             BufferedWriter out = Files.newBufferedWriter(Path.of(args[1]), StandardCharsets.UTF_8)) {
            while (input.hasMoreEvents()) {
                RecordedEvent event = input.readEvent();
                String kind = event.getEventType().getName().substring(4);
                if (!WANTED.contains(kind)) continue;
                Instant time = event.getStartTime();
                long epoch = time.getEpochSecond() * 1000000000L + time.getNano();
                String group = group(event.hasField("sampledThread") ? event.getThread("sampledThread") : event.getThread());
                long weight = event.getDuration().toNanos();
                String label = "-";
                if (kind.equals("ObjectAllocationSample")) {
                    weight = event.getLong("weight");
                    label = event.getClass("objectClass").getName();
                } else if (kind.startsWith("File")) {
                    label = file(event.getString("path"));
                } else if (kind.startsWith("JavaMonitor")) {
                    label = event.getClass("monitorClass").getName();
                }
                out.write(epoch + "\t" + kind + "\t" + group + "\t" + weight + "\t" + label + "\t");
                if (event.getStackTrace() != null) {
                    for (RecordedFrame frame : event.getStackTrace().getFrames()) {
                        RecordedMethod m = frame.getMethod();
                        if (m != null) out.write(m.getType().getName() + "." + m.getName() + " ");
                    }
                }
                out.newLine();
            }
        }
    }
}
