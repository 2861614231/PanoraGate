package com.panora.gate.fortress.media;

import com.alibaba.fastjson2.JSONObject;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;


/** One owned native media JVM per session. */
@Slf4j
public final class VideoMediaProcess implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor PIPE_WATCHDOG = pipeWatchdog();

    private static ScheduledThreadPoolExecutor pipeWatchdog() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon(true).name("media-pipe-watchdog").factory());
        timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    public interface Listener {
        void onOpen(VideoMediaProcess channel);
        void onMessage(String payload);
        void onClosed();
        default void onStats(JSONObject values) { }
    }

    public static VideoMediaProcess open(String sessionId, MediaSettings settings,
                                         Map<String, String> environment, Listener listener) throws Exception {
        settings.validate();
        List<String> arguments = VideoMediaWorker.javaCommand();
        Path argumentFile = Files.createTempFile("fortress-media-", ".args");
        VideoMediaProcess channel = null;
        try {
            List<String> lines = new ArrayList<>();
            for (String argument : arguments.subList(1, arguments.size())) {
                lines.add("\"" + argument.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
            }
            Files.write(argumentFile, lines, StandardCharsets.UTF_8);
            ProcessBuilder builder = new ProcessBuilder(arguments.getFirst(), "@" + argumentFile);
            // Media workers receive no database, login, token or credential configuration.
            var parentEnvironment = new java.util.HashMap<>(builder.environment());
            builder.environment().clear();
            for (String key : java.util.List.of("SystemRoot", "WINDIR", "PATH", "TEMP", "TMP", "HOME", "USERPROFILE", "LANG", "LC_ALL", "DISPLAY", "XAUTHORITY")) {
                if (parentEnvironment.containsKey(key)) builder.environment().put(key, parentEnvironment.get(key));
            }
            for (var entry : environment.entrySet()) {
                if (!java.util.Set.of("DISPLAY", "XAUTHORITY").contains(entry.getKey())) throw new IllegalArgumentException("Unsupported media environment");
                builder.environment().put(entry.getKey(), entry.getValue());
            }
            channel = new VideoMediaProcess(sessionId, builder.start(), listener, settings);
            channel.write(settings.command());
            channel.environment = Map.copyOf(channel.ready.get(settings.getStartupTimeoutSeconds(), TimeUnit.SECONDS));
            return channel;
        } catch (Exception error) {
            if (channel != null) channel.closeNormally();
            throw error;
        } finally { Files.deleteIfExists(argumentFile); }
    }

    public String acceptOffer(String sdp) throws Exception {
        JSONObject offer = new JSONObject();
        offer.put("type", "offer");
        offer.put("sdp", sdp);
        write(offer);
        return answer.get(capture.getSignalingTimeoutSeconds() * 3L + capture.getIceGatheringTimeoutSeconds(), TimeUnit.SECONDS);
    }

    public void onDisposed(Runnable cleanup) { disposed.thenRun(cleanup); }
    public Throwable failure() { return failure; }
    @Override public void close() { closeNormally(); }

    public void submitFrame(MediaPipe.RawFrame frame) throws Exception {
        if (!isOpen() || !startRequested || finishRequested || !capture.isExternalFrames()) {
            throw new IllegalStateException("原始视频通道未准备或已关闭");
        }
        withPipe(() -> {
            if (finishRequested || closed.get()) throw new IllegalStateException("视频采集已停止");
            MediaPipe.writeFrame(input, frame);
        });
    }

    private final String sessionId;
    private final Process process;
    private final Listener listener;
    private final MediaSettings capture;
    private final DataOutputStream input;
    private final ReentrantLock pipeLock = new ReentrantLock();
    private volatile Throwable failure;
    private final ExecutorService callbacks = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon(true).name("browser-media-callback-", 0).factory());
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean notifiedClosed = new AtomicBoolean();
    private final Object callbackLock = new Object();
    private final CompletableFuture<Void> disposed = new CompletableFuture<>();
    private final CompletableFuture<Void> errorsDrained = new CompletableFuture<>();
    private final StringBuilder startupErrors = new StringBuilder();
    private final CompletableFuture<Map<String, String>> ready = new CompletableFuture<>();
    private final CompletableFuture<String> answer = new CompletableFuture<>();
    private final CompletableFuture<Void> mediaStarted = new CompletableFuture<>();
    private volatile CompletableFuture<Void> windowSelected = new CompletableFuture<>();
    private volatile CompletableFuture<Void> videoConfigured = new CompletableFuture<>();
    private final CompletableFuture<Path> mediaStopped = new CompletableFuture<>();
    private volatile Map<String, String> environment = Map.of();
    private volatile boolean opened;
    private volatile Path recordingFile;
    private volatile boolean startRequested;
    private volatile boolean finishRequested;

    public VideoMediaProcess(String sessionId, Process process, Listener listener,
               MediaSettings capture) {
        this.sessionId = sessionId;
        this.process = process;
        this.listener = listener;
        this.capture = capture;
        this.input = new DataOutputStream(new BufferedOutputStream(process.getOutputStream(), 64 * 1024));
        Thread.ofPlatform().daemon(true).name("browser-media-output-" + sessionId).start(this::readOutput);
        Thread.ofPlatform().daemon(true).name("browser-media-errors-" + sessionId).start(() -> {
            try (BufferedReader errors = new BufferedReader(new InputStreamReader(
                    process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = errors.readLine()) != null) {
                    // 仅保留 JVM 启动诊断，第三方媒体日志可能包含 SDP/TURN 凭证。
                    if (line.startsWith("Error:") || line.startsWith("Caused by:")
                            || line.startsWith("Exception in thread") || line.startsWith("\tat ")
                            || line.startsWith("java.lang.") || line.startsWith("Unrecognized option:")) {
                        synchronized (startupErrors) {
                            if (startupErrors.length() < 8192) startupErrors.append(line, 0,
                                    Math.min(line.length(), 8192 - startupErrors.length())).append('\n');
                        }
                    }
                }
            } catch (Exception ignored) { }
            finally { errorsDrained.complete(null); }
        });
    }

    private void readOutput() {
        try (BufferedReader output = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = readEvent(output)) != null) handle(JSONObject.parseObject(line));
            try { errorsDrained.get(200, TimeUnit.MILLISECONDS); } catch (Exception ignored) { }
            String diagnostic;
            synchronized (startupErrors) { diagnostic = startupErrors.toString(); }
            fail(new IllegalStateException("会话媒体进程已结束"
                    + (process.isAlive() ? "" : "，退出码=" + process.exitValue())
                    + (diagnostic.isBlank() ? "" : "\n" + diagnostic)));
        } catch (Exception e) {
            fail(new IllegalStateException("会话媒体进程通信失败", e));
        }
    }

    private static String readEvent(BufferedReader output) throws Exception {
        StringBuilder line = new StringBuilder();
        int character;
        while ((character = output.read()) != -1) {
            if (character == '\n') return line.toString();
            if (line.length() >= 2 * 1024 * 1024) {
                throw new IllegalStateException("媒体进程事件超出大小限制");
            }
            line.append((char) character);
        }
        return line.isEmpty() ? null : line.toString();
    }

    private void handle(JSONObject event) {
        switch (event.getString("type")) {
            case "ready" -> ready.complete(event.getString("display") == null ? Map.of()
                    : Map.of("DISPLAY", event.getString("display"), "XAUTHORITY", event.getString("xauthority")));
            case "answer" -> answer.complete(event.getString("sdp"));
            case "open" -> {
                if (closed.get() || notifiedClosed.get() || opened) return;
                opened = true;
                dispatchCallback(() -> listener.onOpen(this));
            }
            case "message" -> {
                dispatchCallback(() -> listener.onMessage(event.getString("payload")));
            }
            case "stats" -> {
                log.info("会话 WebRTC 性能采样: sessionId={}, metrics={}", sessionId, event.get("metrics"));
                dispatchCallback(() -> listener.onStats(event.getJSONObject("metrics")));
            }
            case "stats-error" -> log.debug("读取会话 WebRTC 性能统计失败: sessionId={}, error={}",
                    sessionId, event.getString("message"));
            case "media-started" -> {
                log.info("会话原生视频已启动: sessionId={}, codec={}, encoder={}, encoderThreads={}",
                        sessionId, event.getString("codec"), event.getString("encoder"), event.get("encoderThreads"));
                mediaStarted.complete(null);
            }
            case "window-selected" -> windowSelected.complete(null);
            case "video-configured" -> videoConfigured.complete(null);
            case "media-stopped" -> mediaStopped.complete(event.getBooleanValue("recorded") ? recordingFile : null);
            case "closed" -> {
                opened = false;
                notifyClosed();
                Thread.ofPlatform().daemon(true).name("browser-media-close-" + sessionId)
                        .start(this::closeNormally);
            }
            case "error" -> fail(new IllegalStateException(event.getString("message")));
            default -> throw new IllegalArgumentException("未知媒体进程事件");
        }
    }

    private void fail(Exception failure) {
        this.failure = failure;
        ready.completeExceptionally(failure);
        answer.completeExceptionally(failure);
        mediaStarted.completeExceptionally(failure);
        windowSelected.completeExceptionally(failure);
        videoConfigured.completeExceptionally(failure);
        mediaStopped.completeExceptionally(failure);
        opened = false;
        if (!closed.get()) {
            log.warn("会话原生媒体进程失败: sessionId={}", sessionId, failure);
            notifyClosed();
            Thread.ofPlatform().daemon(true).name("browser-media-failure-" + sessionId)
                    .start(this::closeNormally);
        }
    }

    private void dispatchCallback(Runnable action) {
        synchronized (callbackLock) {
            if (!closed.get() && !notifiedClosed.get()) {
                callbacks.execute(() -> { if (!closed.get()) action.run(); });
            }
        }
    }

    private void notifyClosed() {
        synchronized (callbackLock) {
            if (notifiedClosed.compareAndSet(false, true)) {
                callbacks.execute(listener::onClosed);
                callbacks.shutdown();
            }
        }
    }

    private void write(JSONObject command) throws Exception {
        withPipe(() -> MediaPipe.writeCommand(input, command));
    }

    @FunctionalInterface
    private interface PipeWrite { void run() throws Exception; }

    private void withPipe(PipeWrite action) throws Exception {
        if (!pipeLock.tryLock(2, TimeUnit.SECONDS)) throw new IllegalStateException("媒体进程输入阻塞");
        // A lock timeout alone cannot interrupt a full OS pipe. Kill only this worker
        // if it stops consuming stdin, which also unblocks its current writer.
        AtomicBoolean completed = new AtomicBoolean();
        var deadline = PIPE_WATCHDOG.schedule(() -> {
            if (completed.compareAndSet(false, true)) process.destroyForcibly();
        }, 5, TimeUnit.SECONDS);
        try { action.run(); }
        finally {
            completed.set(true);
            deadline.cancel(false);
            pipeLock.unlock();
        }
    }

    public boolean isOpen() { return opened && !closed.get() && process.isAlive(); }
    public Map<String, String> getBrowserEnvironment() { return environment; }

    public void sendText(String payload) throws Exception {
        if (!isOpen()) throw new IllegalStateException("WebRTC 控制通道已关闭");
        JSONObject command = new JSONObject();
        command.put("type", "send");
        command.put("payload", payload);
        write(command);
    }


    public synchronized void selectWindow(String title) throws Exception {
        windowSelected = new CompletableFuture<>();
        JSONObject command = new JSONObject();
        command.put("type", "select-window");
        command.put("title", title);
        write(command);
        windowSelected.get(capture.getStartupTimeoutSeconds(), TimeUnit.SECONDS);
    }

    public synchronized Map<String, Integer> getVideoSettings() {
        return Map.of("width", capture.getWidth(), "height", capture.getHeight(),
                "framesPerSecond", capture.getFramesPerSecond());
    }

    public synchronized void configureVideo(int width, int height, int framesPerSecond) throws Exception {
        MediaSettings.validateVideoFormat(width, height, framesPerSecond);
        if (!isOpen() || !startRequested || finishRequested || capture.isExternalFrames()) {
            throw new IllegalStateException("桌面视频尚未准备或已结束");
        }
        videoConfigured = new CompletableFuture<>();
        JSONObject command = new JSONObject();
        command.put("type", "configure-video");
        command.put("width", width);
        command.put("height", height);
        command.put("framesPerSecond", framesPerSecond);
        write(command);
        videoConfigured.get(capture.getStartupTimeoutSeconds(), TimeUnit.SECONDS);
        capture.setWidth(width);
        capture.setHeight(height);
        capture.setFramesPerSecond(framesPerSecond);
    }

    public synchronized void startMedia(Path target) throws Exception {
        if (startRequested) throw new IllegalStateException("媒体采集已启动");
        if (!isOpen()) throw new IllegalStateException("媒体通道尚未建立");
        recordingFile = target == null ? null : target.toAbsolutePath().normalize();
        JSONObject command = new JSONObject();
        command.put("type", "start-media");
        command.put("recordingPath", recordingFile == null ? null : recordingFile.toString());
        startRequested = true;
        write(command);
        mediaStarted.get(capture.getStartupTimeoutSeconds(), TimeUnit.SECONDS);
    }

    public synchronized Path finishMedia() throws Exception {
        if (!startRequested) return null;
        if (!finishRequested) {
            finishRequested = true;
            JSONObject command = new JSONObject();
            command.put("type", "stop-media");
            write(command);
        }
        return mediaStopped.get(capture.getShutdownTimeoutSeconds(), TimeUnit.SECONDS);
    }

    public void closeNormally() {
        if (!closed.compareAndSet(false, true)) {
            try { disposed.get(capture.getShutdownTimeoutSeconds() * 2L + 1, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (Exception ignored) { }
            return;
        }
        try {
            finishMedia();
        } catch (Exception e) {
            log.warn("直接采集录像未确认完成，保留本地文件: sessionId={}", sessionId);
        }
        try {
            JSONObject command = new JSONObject();
            command.put("type", "close");
            write(command);
            if (!process.waitFor(capture.getShutdownTimeoutSeconds(), TimeUnit.SECONDS)) terminateProcess();
        } catch (Exception e) {
            terminateProcess();
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            try { input.close(); } catch (Exception ignored) { }
            notifyClosed();
            disposed.complete(null);
        }
    }

    private void terminateProcess() {
        // 只终止当前 worker 的后代，绝不按进程名清理其他会话。
        List<ProcessHandle> descendants = process.descendants().toList();
        process.destroy();
        descendants.forEach(ProcessHandle::destroy);
        descendants.forEach(handle -> { if (handle.isAlive()) handle.destroyForcibly(); });
        if (process.isAlive()) process.destroyForcibly();
    }
}
