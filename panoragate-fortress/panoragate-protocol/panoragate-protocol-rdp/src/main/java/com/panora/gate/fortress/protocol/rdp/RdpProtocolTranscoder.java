package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.audit.nativevideo.NativeRdpLiveRecorder;
import com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** 只在离线任务中运行：隔离子进程解协议，图形命令经有界管道直接进入现有 MP4 编码器。 */
final class RdpProtocolTranscoder {
    private static final String FEATURE = "SMRP_STREAM_REPLAY_V1";
    private static final int COMMAND = 2, FRAME = 3, END = 255;
    private static final int MAX_COMMAND = 128 * 1024 * 1024;
    private static final long STEP_MICROS = 1_000_000;
    private static final long TIMEOUT_HOURS = 12;

    record Result(long[] verification, boolean incompleteGraphicsTail) { }

    Result transcode(Path source, Path target, RdpProtocolRecording.Verification audit, String executable)
            throws IOException {
        if (audit.graphicsChannel() == 0 || audit.width() == 0 || audit.height() == 0)
            throw new RdpProtocolRecording.InvalidProtocolException("SMRP no longer has the required graphics metadata");
        NativeRdpRecorder.load();
        try (RdpReplayRuntime runtime = RdpReplayRuntime.resolve(executable)) {
            // Never leave a pipe open for the feature probe's diagnostics.
            requireFeature(runtime);
            return convert(runtime, source, target, audit);
        }
    }

    private Result convert(RdpReplayRuntime runtime, Path source, Path target,
                           RdpProtocolRecording.Verification audit) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(runtime.executable().toString(), "--transcode-smrp",
                Long.toString(audit.retainedBytes()), audit.contentSha256(),
                audit.complete() ? "1" : "0", Integer.toString(audit.graphicsChannel()),
                Integer.toString(audit.width()), Integer.toString(audit.height()));
        // Diagnostics must not mix with the binary stream, block the child, or expose target content.
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = runtime.prepare(builder).start();
        AtomicBoolean timedOut = new AtomicBoolean();
        // Wait on a cancellable watchdog instead of scheduling an uncancellable delayed closure per session.
        Thread watchdog = Thread.ofVirtual().name("rdp-transcode-timeout").start(() -> {
            try {
                if (!process.waitFor(TIMEOUT_HOURS, TimeUnit.HOURS)) {
                    timedOut.set(true);
                    process.destroyForcibly();
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            byte[] utf8Path = source.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8);
            try (DataOutputStream stdin = new DataOutputStream(process.getOutputStream())) {
                stdin.writeInt(utf8Path.length);
                stdin.write(utf8Path);
            }
            long duration = audit.durationNanos() / 1000;
            boolean partial;
            try (DataInputStream input = new DataInputStream(new BufferedInputStream(process.getInputStream(), 64 * 1024));
                 OutputStream video = new BufferedOutputStream(Files.newOutputStream(target,
                         StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), 64 * 1024);
                 NativeRdpLiveRecorder encoder = new NativeRdpLiveRecorder(audit.width(), audit.height())) {
                partial = new Encoding(encoder, video).read(input, duration);
            } catch (IOException error) {
                if (timedOut.get()) throw new IOException("SMRP offline decoding timed out", error);
                if (error instanceof EOFException) throw new IOException(
                        "SMRP offline decoder could not emit a verified graphics stream", error);
                throw error;
            }
            if (waitFor(process, 10) != 0) throw new IOException("SMRP offline decoder rejected the source");
            long frames = RdpNativeRecordingService.expectedProtocolFrames(duration);
            long[] verification = NativeRdpRecorder.verifyFixedRate(target, frames);
            if (verification.length < 5 || verification[4] < duration || verification[4] - duration > 33_334)
                throw new IOException("RDP MP4 duration does not cover the verified SMRP timeline");
            return new Result(verification, partial);
        } finally {
            watchdog.interrupt();
            stop(process);
        }
    }

    private static final class Encoding {
        private final NativeRdpLiveRecorder encoder;
        private final OutputStream output;
        private long time;
        private boolean openFrame, hasFrame;

        private Encoding(NativeRdpLiveRecorder encoder, OutputStream output) {
            this.encoder = encoder;
            this.output = output;
        }

        private boolean read(DataInputStream input, long maxTime) throws IOException {
            for (;;) {
                long micros = input.readLong();
                int type = input.readInt(), size = input.readInt();
                if (micros < time || micros > maxTime || size < 1 || size > MAX_COMMAND)
                    throw new IOException("Invalid offline RDP graphics record");
                if (type == COMMAND) {
                    if (size < 4) throw new IOException("Truncated offline RDP command");
                    byte[] command = new byte[size + 32]; // NativeRdpLiveRecorder accepts the SMRG command layout.
                    input.readFully(command, 32, size);
                    advance(micros);
                    encoder.command(command, micros);
                    if (command[32] == 0 && command[33] == 0 && command[34] == 0 && command[35] == 14)
                        openFrame = true;
                } else if (type == FRAME && size == 4) {
                    int frame = input.readInt();
                    if (!openFrame) throw new IOException("Unexpected offline RDP graphics frame");
                    advance(micros);
                    encoder.frame(frame, micros);
                    hasFrame = true;
                    openFrame = false;
                } else if (type == END && size == 1) {
                    int partial = input.readUnsignedByte();
                    if (partial > 1 || openFrame || !hasFrame || micros != maxTime || input.read() != -1)
                        throw new IOException("Invalid or incomplete offline RDP graphics stream");
                    advance(micros);
                    encoder.advance(micros, true);
                    drain();
                    return partial != 0;
                } else throw new IOException("Unknown offline RDP graphics record");
                time = micros;
                drain();
            }
        }

        // A long idle span must not fill the encoder's bounded fMP4 output buffer in one call.
        private void advance(long target) throws IOException {
            checkInterrupted();
            while (target - time > STEP_MICROS) {
                checkInterrupted();
                time += STEP_MICROS;
                encoder.advance(time, false);
                drain();
            }
        }

        private void drain() throws IOException {
            byte[] bytes = encoder.output();
            if (bytes != null) output.write(bytes);
        }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("SMRP conversion interrupted");
    }

    static void requireFeature(RdpReplayRuntime runtime) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(runtime.executable().toString(), "--features");
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process probe = runtime.prepare(builder).start();
        try (InputStream input = probe.getInputStream()) {
            if (waitFor(probe, 5) != 0 || !new String(input.readNBytes(128), StandardCharsets.US_ASCII)
                    .lines().anyMatch(FEATURE::equals))
                throw new IOException("离线回放工具不支持 SMRP 离线流式回放，请更新配套离线回放工具");
        } finally { stop(probe); }
    }

    private static int waitFor(Process process, long seconds) throws IOException {
        try {
            if (!process.waitFor(seconds, TimeUnit.SECONDS)) throw new IOException("SMRP decoder did not exit in time");
            return process.exitValue();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("SMRP conversion interrupted", error);
        }
    }

    private static void stop(Process process) {
        if (!process.isAlive()) return;
        process.destroyForcibly();
        // Wait for native files to be released before closing the private runtime directory.
        boolean interrupted = Thread.interrupted();
        try { process.onExit().get(5, TimeUnit.SECONDS); }
        catch (InterruptedException error) { interrupted = true; }
        catch (ExecutionException | TimeoutException ignored) { /* forcibly terminated above */ }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
}
