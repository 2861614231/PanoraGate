package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.protocol.rdp.FreeRdpNative;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import com.panora.gate.fortress.spi.desktop.DesktopLaunchRequest;
import com.panora.gate.fortress.spi.desktop.DesktopSessionLifecycleListener;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntime;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import com.monitoring.fortress.audit.nativevideo.RdpAuditJournal;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 单会话 FreeRDP JNI 运行时，原生事件循环在堡垒机任务线程内运行。 */
@Slf4j
final class FreeRdpJniSession implements DesktopSessionRuntime, FreeRdpNative.Callback {

    private static final int MOUSE_MOVE = 0;
    private static final int MOUSE_DOWN = 1;
    private static final int MOUSE_UP = 2;

    private final String sessionId;
    private final Long logId;
    private final Long userId;
    private final DesktopLaunchRequest launch;
    private final DesktopClientChannel channel;
    private final DesktopSessionLifecycleListener lifecycle;
    private final RdpProperties properties;
    private final RdpRuntimeMetrics metrics;
    private final ProtocolAuditSink auditSink;
    private final RdpNativeRecordingService nativeRecordings;
    private volatile RdpNativeRecordingService.Job graphicsJob;
    private volatile RdpGraphicsStream graphicsStream;
    private volatile RdpDisplayStream displayStream;
    private volatile RdpInputQueue inputs;
    private volatile RdpAuditJournal displayJournal;
    private volatile RdpProtocolRecording protocolRecording;
    private volatile Thread graphicsWatchdog;
    private volatile boolean auditFailed;
    private volatile boolean graphicsInitialized;
    private final Object nativeLock = new Object();
    private final Object recordingLock = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean errorSent = new AtomicBoolean(false);
    private final AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
    private volatile long nativeHandle;
    private volatile long sessionStartNanos;
    private long sentFrames;
    private long sentBytes;

    FreeRdpJniSession(String sessionId, Long logId, Long userId, DesktopLaunchRequest launch,
                      DesktopClientChannel channel, DesktopSessionLifecycleListener lifecycle,
                      RdpProperties properties,
                      RdpRuntimeMetrics metrics, ProtocolAuditSink auditSink,
                      RdpNativeRecordingService nativeRecordings) {
        this.sessionId = sessionId;
        this.logId = logId;
        this.userId = userId;
        this.launch = launch;
        this.channel = channel;
        this.lifecycle = lifecycle;
        this.properties = properties;
        this.metrics = metrics;
        this.auditSink = auditSink;
        this.nativeRecordings = nativeRecordings;
    }

    @Override
    public void run() {
        Throwable failure = null;
        long handle = 0;
        sessionStartNanos = System.nanoTime();
        boolean measured = false;
        try {
            if (stopping.get()) return;
            String readinessError = FreeRdpNativeLibrary.readinessError(properties.getNativeLibrary());
            if (readinessError != null) throw new IOException(readinessError);
            if (FreeRdpNative.nativeGraphicsAbi() != 2 || FreeRdpNative.nativeProtocolReplayAbi() != FreeRdpNative.PROTOCOL_AUDIT_ABI)
                throw new IOException("请使用支持当前图形和 SMRP 审计元数据的 RDP 原生库");
            String auditError = nativeRecordings.readinessError();
            if (auditError != null) throw new IOException(auditError);
            if (stopping.get()) return;
            graphicsJob = nativeRecordings.beginProtocol(sessionId, userId);
            var job = graphicsJob;
            protocolRecording = new RdpProtocolRecording(job.directory(), nativeRecordings.maximumSourceBytes(sessionId),
                    error -> failAudit(job, error));
            protocolRecording.offerStart(launch.getWidth(), launch.getHeight());
            handle = FreeRdpNative.nativeCreate(this);
            if (handle == 0) throw new IOException("无法创建 FreeRDP JNI 会话");
            FreeRdpNative.nativeProtocolAudit(handle, true);
            metrics.sessionOpened();
            measured = true;
            synchronized (nativeLock) {
                if (stopping.get()) return;
                nativeHandle = handle;
            }
            sendStatus("正在连接 RDP 目标");
            int result = FreeRdpNative.nativeRun(handle, launch.getHost(), launch.getPort(),
                    launch.getUsername(), launch.getPassword(), launch.getDomain(),
                    launch.getWidth(), launch.getHeight(),
                    properties.isAcceptUntrustedCertificates(), clipboardChannelEnabled(),
                    clipboardMaxChars(),
                    RdpRuntimeConstants.INPUT_QUEUE_CAPACITY,
                    launch.getTransferDirectory(), launch.getTransferDriveName());
            Throwable callbackError = callbackFailure.get();
            if (callbackError != null) throw callbackError;
            if (result != 0 && !stopping.get()) throw new IOException("FreeRDP 会话异常退出: " + result);
        } catch (Throwable e) {
            Throwable callbackError = callbackFailure.get();
            if (callbackError != null || !stopping.get()) {
                failure = callbackError != null ? callbackError : e;
                sendError(concise(failure));
                log.warn("RDP JNI 会话异常: sessionId={}, message={}", sessionId, failure.getMessage());
            }
        } finally {
            graphicsInitialized = false;
            synchronized (nativeLock) {
                nativeHandle = 0;
                if (handle != 0) FreeRdpNative.nativeDestroy(handle);
            }
            try { closeGraphicsRecording(failure != null || callbackFailure.get() != null); }
            catch (Exception cleanup) { failCallback(cleanup); }
            // Closing the browser after an error must not turn that session into a normal stop.
            if (failure == null) failure = callbackFailure.get();
            if (measured) metrics.sessionClosed(System.nanoTime() - sessionStartNanos, failure != null);
            log.info("RDP JNI 会话结束: sessionId={}, frames={}, bytes={}, failed={}",
                    sessionId, sentFrames, sentBytes, failure != null);
            lifecycle.onTerminated(this, failure);
        }
    }

    @Override
    public void dispatch(String messageJson) {
        if (stopping.get()) return;
        try {
            JSONObject message = JSON.parseObject(messageJson);
            if (message == null) return;
            String type = message.getString("type");
            if (!graphicsInitialized) return;
            if ("frame-ack".equals(type)) {
                RdpGraphicsStream stream = graphicsStream;
                long id = message.getLongValue("frameId"), total = message.getLongValue("totalFramesDecoded");
                if (id < 0 || id > 0xffffffffL || total < 1 || total > 0xffffffffL) throw new IOException("Invalid RDP frame ACK");
                if (stream != null && stream.acknowledge((int) id, total))
                    invoke(handle -> FreeRdpNative.nativeGraphicsAck(handle, (int) id, (int) total));
                return;
            }
            if ("mouse".equals(type)) {
                String action = message.getString("action");
                int nativeAction = "down".equals(action) ? MOUSE_DOWN : "up".equals(action) ? MOUSE_UP : MOUSE_MOVE;
                int x = message.getIntValue("x"), y = message.getIntValue("y");
                int button = message.getIntValue("button");
                recordInput(message, 0, handle -> FreeRdpNative.nativeMouse(handle, nativeAction, x, y, button));
            } else if ("wheel".equals(type)) {
                int x = message.getIntValue("x"), y = message.getIntValue("y");
                double deltaX = message.getDoubleValue("deltaX"), deltaY = message.getDoubleValue("deltaY");
                recordInput(message, 0, handle -> FreeRdpNative.nativeWheel(handle, x, y, deltaX, deltaY));
            } else if ("key".equals(type)) {
                String code = message.getString("code");
                if (code != null && code.length() <= 32) {
                    boolean down = "down".equals(message.getString("action")), repeat = message.getBooleanValue("repeat");
                    recordInput(message, 0, handle -> FreeRdpNative.nativeKey(handle, down, repeat, code));
                }
            } else if ("text".equals(type)) {
                String text = message.getString("text");
                if (text != null && !text.isEmpty() && text.length() <= 16_384) {
                    recordInput(message, text.length() * 2, handle -> FreeRdpNative.nativeText(handle, text));
                }
            } else if ("clipboard".equals(type)) {
                String text = message.getString("text");
                if (!clipboardUploadEnabled()) {
                    auditClipboard("RDP-CLIPBOARD-BLOCKED", text, "本机到远程剪贴板已被策略禁止");
                } else if (text != null && text.length() > clipboardMaxChars()) {
                    auditClipboard("RDP-CLIPBOARD-BLOCKED", text,
                            "本机到远程剪贴板超过字符上限 " + clipboardMaxChars());
                } else if (text != null) {
                    boolean paste = message.getBooleanValue("paste");
                    auditClipboard("RDP-CLIPBOARD-UPLOAD", text,
                            paste ? "同步到远程并粘贴" : "同步到远程剪贴板");
                    recordClipboard("upload", text.length(), paste,
                            () -> invoke(handle -> FreeRdpNative.nativeClipboard(handle, text, paste)));
                }
            } else if ("resize".equals(type) && properties.isDynamicResolutionEnabled()) {
                int width = clamp(message.getIntValue("width"), 640, 7680);
                int height = clamp(message.getIntValue("height"), 480, 4320);
                recordInput(message, 0, handle -> FreeRdpNative.nativeResize(handle, width, height));
            }
        } catch (IOException | com.panora.gate.fortress.spi.AuditPersistenceException e) {
            auditFailed = true;
            failCallback(e);
        } catch (Exception e) {
            log.debug("忽略非法 RDP 输入: sessionId={}", sessionId);
        }
    }

    private void invoke(NativeCall call) {
        synchronized (nativeLock) {
            if (nativeHandle != 0 && canSend()) call.accept(nativeHandle);
        }
    }

    @Override
    public boolean onNativeReady(int width, int height) {
        if (!canSend()) return false;
        try {
            openGraphicsRecording(width, height);
            JSONObject ready = new JSONObject();
            ready.put("type", "ready");
            ready.put("sessionId", sessionId);
            ready.put("transport", "gfx");
            if (properties.isWebFramePacingEnabled()) ready.put("targetFps", RdpRuntimeConstants.WEB_PACED_FRAME_RATE);
            ready.put("width", width);
            ready.put("height", height);
            ready.put("dynamicResolutionEnabled", properties.isDynamicResolutionEnabled());
            ready.put("clipboardEnabled", clipboardChannelEnabled());
            ready.put("clipboardUploadEnabled", clipboardUploadEnabled());
            ready.put("clipboardDownloadEnabled", clipboardDownloadEnabled());
            ready.put("clipboardMaxChars", clipboardMaxChars());
            ready.put("fileTransferEnabled", fileTransferChannelEnabled());
            ready.put("fileTransferUploadEnabled", fileTransferUploadEnabled());
            ready.put("fileTransferDownloadEnabled", fileTransferDownloadEnabled());
            ready.put("fileTransferDriveName", launch.getTransferDriveName());
            ready.put("fileTransferMaxFileBytes", properties.getFileTransferMaxFileBytes());
            if (properties.isWatermarkEnabled()) {
                JSONObject watermark = new JSONObject();
                watermark.put("enabled", true);
                watermark.put("prefix", properties.getWatermarkPrefix());
                watermark.put("operator", launch.getWatermarkOperator());
                watermark.put("target", launch.getWatermarkTarget());
                watermark.put("session", launch.getWatermarkSession());
                watermark.put("opacity", Math.max(0.05, Math.min(0.5, properties.getWatermarkOpacity())));
                watermark.put("refreshSeconds", clamp(properties.getWatermarkRefreshSeconds(), 10, 300));
                ready.put("watermark", watermark);
            }
            channel.sendText(ready.toJSONString());
            graphicsStream.start();
            graphicsInitialized = true;
            return true;
        } catch (Throwable e) {
            // A job may exist even when constructing or forcing INIT failed.
            auditFailed = true;
            failCallback(e);
            return false;
        }
    }

    @Override
    public boolean onNativeGraphics(byte[] command, int frameId, boolean endFrame) {
        if (!canSend()) return false;
        try {
            RdpAuditJournal journal = displayJournal;
            RdpDisplayStream display = displayStream;
            if (journal == null || display == null || protocolRecording == null)
                throw new IOException("RDP graphics received before audit initialization");
            protocolRecording.checkFailure();
            if (command == null || command.length > maxUpdateBytes() || (endFrame && command.length != 0))
                throw new IOException("Invalid RDP graphics callback");
            if (endFrame) journal.stageFrame(frameId, System.nanoTime());
            else journal.stageCommand(command, System.nanoTime());
            if (!journal.hasOpenFrame()) {
                for (byte[] packet : journal.takeBufferedRecords()) display.offer(packet);
            }
            return true;
        } catch (Throwable error) {
            auditFailed = true;
            failCallback(error);
            return false;
        }
    }

    @Override
    public void onNativeStatus(String message) {
        log.info("RDP 原生状态: sessionId={}, message={}", sessionId, message);
        sendStatus(message);
    }

    @Override
    public void onNativeClipboard(String text) {
        if (text == null || !canSend()) return;
        if (!graphicsInitialized) return;
        log.info("收到 RDP 远程剪贴板: sessionId={}, chars={}", sessionId, text.length());
        if (text.length() > clipboardMaxChars()) {
            auditClipboard("RDP-CLIPBOARD-BLOCKED", text,
                    "远程到本机剪贴板超过字符上限 " + clipboardMaxChars());
            return;
        }
        if (!clipboardDownloadEnabled()) {
            auditClipboard("RDP-CLIPBOARD-BLOCKED", text, "远程到本机剪贴板已被策略禁止");
            return;
        }
        try {
            auditClipboard("RDP-CLIPBOARD-DOWNLOAD", text, "同步到本机剪贴板");
            recordClipboard("download", text.length(), false, () -> {
                if (!canSend()) return;
                JSONObject payload = new JSONObject();
                payload.put("type", "clipboard");
                payload.put("text", text);
                channel.sendText(payload.toJSONString());
            });
        } catch (Throwable e) {
            auditFailed = true;
            failCallback(e);
        }
    }

    @Override
    public void onNativeError(String message) {
        log.warn("RDP 原生错误: sessionId={}, message={}", sessionId, message);
        failCallback(new IOException(message));
        sendError(message);
    }

    private boolean canSend() {
        return !stopping.get() && channel.isOpen() && callbackFailure.get() == null;
    }

    private void failCallback(Throwable failure) {
        if (!callbackFailure.compareAndSet(null, failure)) return;
        synchronized (nativeLock) {
            if (nativeHandle != 0) FreeRdpNative.nativeStop(nativeHandle);
        }
    }

    private void failAudit(RdpNativeRecordingService.Job job, Throwable failure) {
        auditFailed = true;
        if (job != null) log.warn("RDP protocol audit stopped: sessionId={}, error={}", sessionId, concise(failure));
        failCallback(failure);
    }

    @Override public boolean onNativeProtocolPdu(byte[] packet) {
        try { protocolRecording.offer(RdpProtocolRecording.PDU, packet); return true; }
        catch (Throwable error) { failAudit(graphicsJob, error); return false; }
    }

    @Override public boolean onNativeProtocolConfig(String json) {
        try { protocolRecording.offer(RdpProtocolRecording.CONFIG, json.getBytes(StandardCharsets.UTF_8)); return true; }
        catch (Throwable error) { failAudit(graphicsJob, error); return false; }
    }

    private void openGraphicsRecording(int width, int height) throws IOException {
        synchronized (recordingLock) {
            if (graphicsStream != null) throw new IOException("Duplicate RDP graphics initialization");
            RdpNativeRecordingService.Job job = graphicsJob;
            if (protocolRecording == null || job == null) throw new IOException("RDP protocol audit is not initialized");
            RdpAuditJournal journal = RdpAuditJournal.inMemory(width, height);
            displayJournal = journal;
            RdpGraphicsStream stream = new RdpGraphicsStream(journal, packet -> {
                if (!canSend()) return;
                channel.sendBinary(packet);
                sentBytes += packet.length;
                metrics.frameSent(packet.length);
                if (Byte.toUnsignedInt(packet[5]) == RdpAuditJournal.FRAME) {
                    sentFrames++;
                    if (canSend() && started.compareAndSet(false, true)) lifecycle.onStarted(this);
                }
            }, RdpRuntimeConstants.GRAPHICS_MAX_PENDING_FRAMES, RdpRuntimeConstants.GRAPHICS_ACK_TIMEOUT_SECONDS,
                    properties.isWebFramePacingEnabled(), metrics);
            graphicsStream = stream;
            displayStream = new RdpDisplayStream(stream::publish, this::failCallback);
            inputs = new RdpInputQueue(protocolRecording, error -> failAudit(job, error));
            graphicsWatchdog = Thread.ofVirtual().name("rdp-graphics-ack-" + sessionId).start(() -> {
                try {
                    while (!stopping.get() && callbackFailure.get() == null) {
                        Thread.sleep(1000);
                        stream.checkAckTimeout();
                    }
                } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                catch (Throwable error) { failCallback(error); }
            });
        }
    }

    private void recordInput(JSONObject message, int retainedBytes, NativeCall call) throws IOException {
        RdpInputQueue input = inputs;
        if (input == null) throw new IOException("RDP input received before audit initialization");
        // Keep an allowlist: do not copy arbitrary browser fields or literal typed text into INPUT metadata.
        JSONObject metadata = new JSONObject();
        String type = message.getString("type");
        metadata.put("type", type);
        switch (type) {
            case "mouse", "wheel" -> {
                metadata.put("x", message.getIntValue("x"));
                metadata.put("y", message.getIntValue("y"));
                if ("mouse".equals(type)) {
                    String action = message.getString("action");
                    metadata.put("action", "down".equals(action) || "up".equals(action) ? action : "move");
                    metadata.put("button", message.getIntValue("button"));
                } else {
                    metadata.put("deltaX", message.getDoubleValue("deltaX"));
                    metadata.put("deltaY", message.getDoubleValue("deltaY"));
                }
            }
            case "key" -> {
                String code = message.getString("code");
                if (code != null && code.matches("[A-Za-z][A-Za-z0-9]{0,31}")) metadata.put("code", code);
                metadata.put("action", "down".equals(message.getString("action")) ? "down" : "up");
                metadata.put("repeat", message.getBooleanValue("repeat"));
            }
            case "text" -> metadata.put("chars", message.getString("text").length());
            case "resize" -> {
                metadata.put("width", message.getIntValue("width"));
                metadata.put("height", message.getIntValue("height"));
            }
            default -> throw new IOException("Invalid RDP input type");
        }
        byte[] payload = metadata.toJSONString().getBytes(StandardCharsets.UTF_8);
        input.offer(payload, retainedBytes, () -> invoke(call));
    }

    private void recordClipboard(String direction, int chars, boolean paste, RdpInputQueue.Action action)
            throws IOException {
        JSONObject metadata = new JSONObject();
        metadata.put("type", "clipboard");
        metadata.put("direction", direction); metadata.put("chars", chars); metadata.put("paste", paste);
        RdpInputQueue input = inputs;
        if (input == null) throw new IOException("RDP clipboard received before audit initialization");
        // 仅保存方向、字符数与粘贴标志；不把剪贴板文本写进 SMRP。
        input.offer(metadata.toJSONString().getBytes(StandardCharsets.UTF_8),
                chars * 2, action);
    }

    private void closeGraphicsRecording(boolean incomplete) {
        graphicsInitialized = false;
        RdpGraphicsStream stream = graphicsStream;
        if (stream != null) stream.stopDelivery();
        Thread watcher = graphicsWatchdog;
        if (watcher != null) watcher.interrupt();
        RdpInputQueue input = inputs;
        if (input != null) input.close();
        RdpDisplayStream display = displayStream;
        if (display != null) display.close();
        RdpProtocolRecording recording = protocolRecording;
        RdpNativeRecordingService.Job job = graphicsJob;
        graphicsJob = null;
        protocolRecording = null;
        if (recording != null) {
            recording.endNow();
            try {
                if (incomplete || auditFailed || callbackFailure.get() != null) recording.beginIncomplete();
                else if (displayJournal != null && displayJournal.hasOpenFrame())
                    recording.offer(RdpProtocolRecording.CONFIG,
                            "{\"endAtPduBoundary\":true,\"graphicsTransactionComplete\":false}".getBytes(StandardCharsets.UTF_8));
            } catch (IOException error) {
                recording.beginIncomplete();
                failAudit(job, error);
            } finally {
                try { recording.close(); }
                catch (IOException error) { failAudit(job, error); }
            }
        }
        if (displayJournal != null) {
            try { displayJournal.abort(); }
            catch (IOException error) { failCallback(error); }
        }
        if (job != null) nativeRecordings.finish(job, recording == null || incomplete || auditFailed || callbackFailure.get() != null);
    }

    private void sendStatus(String message) {
        sendControl("status", message);
    }

    private void sendError(String message) {
        if (errorSent.compareAndSet(false, true)) sendControl("error", message);
    }

    private void sendControl(String type, String message) {
        if (!channel.isOpen()) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", type);
            payload.put("message", message);
            channel.sendText(payload.toJSONString());
        } catch (Exception ignored) {
        }
    }

    @Override
    public void stop() {
        if (!stopping.compareAndSet(false, true)) return;
        synchronized (nativeLock) {
            if (nativeHandle != 0) FreeRdpNative.nativeStop(nativeHandle);
        }
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private int clipboardMaxChars() {
        return clamp(properties.getClipboardMaxChars(), 1, 60_000);
    }

    private boolean clipboardChannelEnabled() {
        return clipboardUploadEnabled() || clipboardDownloadEnabled();
    }

    private boolean clipboardUploadEnabled() {
        return launch.isClipboardUpload() && properties.isClipboardEnabled() && properties.isClipboardUploadEnabled();
    }

    private boolean clipboardDownloadEnabled() {
        return launch.isClipboardDownload() && properties.isClipboardEnabled() && properties.isClipboardDownloadEnabled();
    }

    private boolean fileTransferChannelEnabled() {
        return properties.isFileTransferEnabled()
                && (properties.isFileTransferUploadEnabled() || properties.isFileTransferDownloadEnabled())
                && launch.getTransferDirectory() != null && !launch.getTransferDirectory().isBlank();
    }

    private boolean fileTransferUploadEnabled() {
        return fileTransferChannelEnabled() && properties.isFileTransferUploadEnabled();
    }

    private boolean fileTransferDownloadEnabled() {
        return fileTransferChannelEnabled() && properties.isFileTransferDownloadEnabled();
    }

    private void auditClipboard(String protocol, String text, String result) {
        if (!properties.isClipboardAuditEnabled()) return;
        String content;
        int length = text == null ? 0 : text.length();
        if (!properties.isClipboardAuditContentEnabled()) {
            content = "[内容审计已关闭，字符数=" + length + "]";
        } else {
            int limit = clamp(properties.getClipboardAuditMaxChars(), 1, clipboardMaxChars());
            content = text == null ? "" : text.length() <= limit
                    ? text : text.substring(0, limit) + "...[已截断，原字符数=" + length + "]";
        }
        long startedAt = sessionStartNanos;
        long offset = startedAt == 0 ? 0
                : TimeUnit.NANOSECONDS.toMillis(Math.max(0, System.nanoTime() - startedAt));
        auditSink.auditCommandWithOffset(userId, sessionId, protocol, content, result, offset);
    }

    private int maxUpdateBytes() {
        return RdpRuntimeConstants.MAX_UPDATE_BYTES;
    }

    private static String concise(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) message = "RDP JNI 会话失败";
        return message.length() > 320 ? message.substring(0, 320) : message;
    }

    @FunctionalInterface
    private interface NativeCall {
        void accept(long handle);
    }

    @Override public String getSessionId() { return sessionId; }
    @Override public Long getLogId() { return logId; }
    @Override public Long getUserId() { return userId; }
    @Override public boolean isStopped() { return stopping.get(); }
}
