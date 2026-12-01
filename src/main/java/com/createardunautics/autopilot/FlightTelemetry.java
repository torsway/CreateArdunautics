package com.createardunautics.autopilot;

import com.createardunautics.CreateArdunautics;
import com.createardunautics.core.CrashGuard;
import com.createardunautics.core.Lang;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Flight recorder with one CSV row per aircraft per tick written off the server thread
 */
public final class FlightTelemetry {

    /** One sample of one aircraft */
    public static final class Row {
        public long tick;
        public String apId = "";
        public String shipId = "";
        public String mode = "";
        public String phase = "";

        public double posX, posY, posZ;
        public double velX, velY, velZ;
        public double speed, groundSpeed, climbRate, vdot;
        public double rollDeg, pitchDeg, yawDeg, trackDeg;
        public double pDegS, qDegS, rDegS, sideslip;

        public double rollCmdDeg, pitchCmdDeg;
        public double pDemDegS, qDemDegS, rDemDegS;

        public double hDem, hdotDem, terrainFloor;
        public double vDem, vdotDem, ebErr, throttleInt, pitchInt;

        public double aileron, elevator, rudder, throttle;
        public double aileronDeg, elevatorDeg, rudderDeg;
        public double maxRollDeg, maxPitchDeg, maxYawDeg;

        public double wpIndex, distToTarget, distToRunway;

        public double vMin, vMax, cruise, climbMax, sinkMax, trimThrottle, trimPitch;
        public double attPRoll, attPPitch;

        public double rollFf, rollP, rollI, rollD, rollSign;
        public double pitchFf, pitchP, pitchI, pitchD, pitchSign;
        public double yawFf, yawP, yawI, yawD, yawSign;

        public double terminalPhase, liftExcess, needRetune, dropActive, tunedRates, tunedSpeed;

        public double gyroRollSig, gyroPitchSig, turnRadius, bankSink;

        public double aileronPhys = Double.NaN, elevatorPhys = Double.NaN, rudderPhys = Double.NaN;

        public double tPitchP = Double.NaN, tPitchFbR = Double.NaN;

        public double aoaDeg, pressure = 1.0;
        public double bankCapDeg, pitchCapUpDeg, pitchCapDownDeg, thrCap = 1.0, authBoost;
        public double rollIdB, rollIdA, pitchIdB, pitchIdA;
        public double rollMod = 1.0, pitchMod = 1.0;
        public double rollFfUsed, rollPUsed, pitchFfUsed, pitchPUsed;
        public double liftC0, liftC1, tTime;
        // lawKind 0 Sable 1 lift fix
        public double liftC2, trimA, trimB, lawKind;
    }

    private static final String HEADER = String.join(",",
            "tick", "ap", "ship", "mode", "phase",
            "posX", "posY", "posZ", "velX", "velY", "velZ",
            "speed", "groundSpeed", "climbRate", "vdot",
            "roll", "pitch", "yaw", "track",
            "p", "q", "r", "sideslip",
            "rollCmd", "pitchCmd", "pDem", "qDem", "rDem",
            "hDem", "hdotDem", "floor",
            "vDem", "vdotDem", "ebErr", "throttleInt", "pitchInt",
            "aileron", "elevator", "rudder", "throttle",
            "aileronDeg", "elevatorDeg", "rudderDeg",
            "maxRollDeg", "maxPitchDeg", "maxYawDeg",
            "wpIndex", "distToTarget", "distToRunway",
            "vMin", "vMax", "cruise", "climbMax", "sinkMax", "trimThrottle", "trimPitch",
            "attPRoll", "attPPitch",
            "rollFf", "rollP", "rollI", "rollD", "rollSign",
            "pitchFf", "pitchP", "pitchI", "pitchD", "pitchSign",
            "yawFf", "yawP", "yawI", "yawD", "yawSign",
            "terminal", "liftExcess", "needRetune", "dropActive", "tunedRates", "tunedSpeed",
            "gyroRollSig", "gyroPitchSig", "turnRadius", "bankSink",
            "aileronPhys", "elevatorPhys", "rudderPhys",
            "tPitchP", "tPitchFbR",
            "aoa", "pressure", "bankCap", "pitchCapUp", "pitchCapDown", "thrCap", "authBoost",
            "rollIdB", "rollIdA", "pitchIdB", "pitchIdA", "rollMod", "pitchMod",
            "rollFfUsed", "rollPUsed", "pitchFfUsed", "pitchPUsed",
            "liftC0", "liftC1", "tTime", "liftC2", "trimA", "trimB", "lawKind");

    private static final int QUEUE_CAPACITY = 8192;
    private static final long MAX_BYTES = 512L * 1024L * 1024L;
    private static final int FLUSH_EVERY = 200;

    private static final ArrayBlockingQueue<Row> QUEUE = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicLong WRITTEN = new AtomicLong();

    private static volatile boolean enabled = true;
    private static volatile int interval = 1;
    private static volatile boolean running;
    private static volatile Path file;
    private static volatile long bytesWritten;
    private static Thread writerThread;

    private FlightTelemetry() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static void setInterval(int ticks) {
        interval = Math.max(1, Math.min(200, ticks));
    }

    public static int interval() {
        return interval;
    }

    public static boolean shouldSample(long tick) {
        return enabled && (interval <= 1 || tick % interval == 0);
    }

    public static Component status() {
        Path current = file;
        return Lang.tr("telemetry.status", Lang.tr(enabled ? "telemetry.on" : "telemetry.off"), interval,
                WRITTEN.get(), DROPPED.get(),
                current == null ? Lang.tr("telemetry.no_file") : current.getFileName().toString());
    }

    public static void submit(MinecraftServer server, Row row) {
        if (!enabled || server == null) {
            return;
        }
        try {
            if (!running) {
                start(server);
            }
            if (running && !QUEUE.offer(row)) {
                DROPPED.incrementAndGet();
            }
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            enabled = false;
        }
    }

    // Writes from the calling thread unlike the rows so the log survives a crash
    public static synchronized void tuneLine(MinecraftServer server, String apId, String line) {
        if (server == null || line == null || line.isEmpty()) {
            return;
        }
        try {
            if (tuneFile == null) {
                Path directory = server.getWorldPath(LevelResource.ROOT).resolve("createardunautics_telemetry");
                Files.createDirectories(directory);
                String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
                tuneFile = directory.resolve("autotune-" + stamp + ".log");
            }
            String stamped = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                    + "  [" + apId + "]  " + line + System.lineSeparator();
            Files.writeString(tuneFile, stamped, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            tuneFile = null;
        }
    }

    private static volatile Path tuneFile;

    private static synchronized void start(MinecraftServer server) {
        if (running) {
            return;
        }
        try {
            Path directory = server.getWorldPath(LevelResource.ROOT).resolve("createardunautics_telemetry");
            Files.createDirectories(directory);
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path target = directory.resolve("flight-" + stamp + ".csv");
            BufferedWriter writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            writer.write(HEADER);
            writer.newLine();
            writer.flush();

            file = target;
            bytesWritten = HEADER.length();
            running = true;
            writerThread = new Thread(() -> writeLoop(writer), "createardunautics-flight-recorder");
            writerThread.setDaemon(true);
            writerThread.setPriority(Thread.MIN_PRIORITY + 1);
            writerThread.start();
            CreateArdunautics.LOGGER.info("[createardunautics] flight recorder started: {}", target);
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            running = false;
            enabled = false;
            CreateArdunautics.LOGGER.warn("[createardunautics] flight recorder could not start: {}", throwable.toString());
        }
    }

    private static void writeLoop(BufferedWriter writer) {
        StringBuilder builder = new StringBuilder(1024);
        int sinceFlush = 0;
        try {
            while (running || !QUEUE.isEmpty()) {
                Row row = QUEUE.poll(200, TimeUnit.MILLISECONDS);
                if (row == null) {
                    if (sinceFlush > 0) {
                        writer.flush();
                        sinceFlush = 0;
                    }
                    continue;
                }
                builder.setLength(0);
                append(builder, row);
                writer.write(builder.toString());
                writer.newLine();
                bytesWritten += builder.length() + 1;
                WRITTEN.incrementAndGet();
                if (++sinceFlush >= FLUSH_EVERY) {
                    writer.flush();
                    sinceFlush = 0;
                }
                if (bytesWritten > MAX_BYTES) {
                    CreateArdunautics.LOGGER.warn("[createardunautics] flight recorder reached {} MB, stopping",
                            MAX_BYTES / (1024 * 1024));
                    enabled = false;
                    running = false;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable throwable) {
            CrashGuard.rethrowIfFatal(throwable);
            CreateArdunautics.LOGGER.warn("[createardunautics] flight recorder failed: {}", throwable.toString());
        } finally {
            running = false;
            try {
                writer.flush();
                writer.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static void stop() {
        running = false;
        file = null;
        QUEUE.clear();
    }

    private static void append(StringBuilder out, Row r) {
        out.append(r.tick).append(',');
        text(out, r.apId).append(',');
        text(out, r.shipId).append(',');
        text(out, r.mode).append(',');
        text(out, r.phase).append(',');

        num(out, r.posX); num(out, r.posY); num(out, r.posZ);
        num(out, r.velX); num(out, r.velY); num(out, r.velZ);
        num(out, r.speed); num(out, r.groundSpeed); num(out, r.climbRate); num(out, r.vdot);
        num(out, r.rollDeg); num(out, r.pitchDeg); num(out, r.yawDeg); num(out, r.trackDeg);
        num(out, r.pDegS); num(out, r.qDegS); num(out, r.rDegS); num(out, r.sideslip);
        num(out, r.rollCmdDeg); num(out, r.pitchCmdDeg);
        num(out, r.pDemDegS); num(out, r.qDemDegS); num(out, r.rDemDegS);
        num(out, r.hDem); num(out, r.hdotDem); num(out, r.terrainFloor);
        num(out, r.vDem); num(out, r.vdotDem); num(out, r.ebErr);
        num(out, r.throttleInt); num(out, r.pitchInt);
        num(out, r.aileron); num(out, r.elevator); num(out, r.rudder); num(out, r.throttle);
        num(out, r.aileronDeg); num(out, r.elevatorDeg); num(out, r.rudderDeg);
        num(out, r.maxRollDeg); num(out, r.maxPitchDeg); num(out, r.maxYawDeg);
        num(out, r.wpIndex); num(out, r.distToTarget); num(out, r.distToRunway);
        num(out, r.vMin); num(out, r.vMax); num(out, r.cruise);
        num(out, r.climbMax); num(out, r.sinkMax); num(out, r.trimThrottle); num(out, r.trimPitch);
        num(out, r.attPRoll); num(out, r.attPPitch);
        num(out, r.rollFf); num(out, r.rollP); num(out, r.rollI); num(out, r.rollD); num(out, r.rollSign);
        num(out, r.pitchFf); num(out, r.pitchP); num(out, r.pitchI); num(out, r.pitchD); num(out, r.pitchSign);
        num(out, r.yawFf); num(out, r.yawP); num(out, r.yawI); num(out, r.yawD); num(out, r.yawSign);
        num(out, r.terminalPhase); num(out, r.liftExcess); num(out, r.needRetune);
        num(out, r.dropActive); num(out, r.tunedRates); num(out, r.tunedSpeed);
        num(out, r.gyroRollSig); num(out, r.gyroPitchSig); num(out, r.turnRadius);
        num(out, r.bankSink);
        num(out, r.aileronPhys); num(out, r.elevatorPhys); num(out, r.rudderPhys);
        num(out, r.tPitchP); num(out, r.tPitchFbR);
        num(out, r.aoaDeg); num(out, r.pressure);
        num(out, r.bankCapDeg); num(out, r.pitchCapUpDeg); num(out, r.pitchCapDownDeg);
        num(out, r.thrCap); num(out, r.authBoost);
        num(out, r.rollIdB); num(out, r.rollIdA); num(out, r.pitchIdB); num(out, r.pitchIdA);
        num(out, r.rollMod); num(out, r.pitchMod);
        num(out, r.rollFfUsed); num(out, r.rollPUsed); num(out, r.pitchFfUsed);
        num(out, r.pitchPUsed); num(out, r.liftC0); num(out, r.liftC1);
        num(out, r.tTime); num(out, r.liftC2); num(out, r.trimA); num(out, r.trimB);
        // last column without a trailing separator
        out.append(fmt(r.lawKind));
    }

    private static void num(StringBuilder out, double value) {
        out.append(fmt(value)).append(',');
    }

    private static String fmt(double value) {
        if (!Double.isFinite(value)) {
            return "";                                        // an empty cell plots as a gap
        }
        return String.format(Locale.ROOT, "%.4g", value);
    }

    // quoted because the phase line is prose with commas
    private static StringBuilder text(StringBuilder out, String value) {
        String safe = value == null ? "" : value;
        out.append('"');
        for (int i = 0; i < safe.length(); i++) {
            char c = safe.charAt(i);
            if (c == '"') {
                out.append('"');
            }
            out.append(c == '\n' || c == '\r' ? ' ' : c);
        }
        return out.append('"');
    }
}
