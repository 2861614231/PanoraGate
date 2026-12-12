package com.panora.gate.fortress.media;

import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.BufferedInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Exercise real child-process pipes and asynchronous callbacks without native libraries. */
class VideoMediaProcessTest {
    @TempDir Path directory;

    @Test
    void terminatesOnlyItsWorkerWhenRawFramePipeStopsDraining() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                VideoMediaProcessTest.class.getName(), "false", "stall").start();
        CompletableFuture<VideoMediaProcess> opened = new CompletableFuture<>();
        MediaSettings settings = new MediaSettings();
        settings.setExternalFrames(true);
        settings.setShutdownTimeoutSeconds(1);
        VideoMediaProcess connection = new VideoMediaProcess("blocked-pipe", process,
                listener(opened, new CompletableFuture<>(), new AtomicInteger(), new CompletableFuture<>()), settings);
        try {
            opened.get(5, TimeUnit.SECONDS);
            connection.startMedia(null);
            var frame = MediaPipe.fromRgb(1920, 1080, 1, new int[1920 * 1080]);
            assertTimeoutPreemptively(Duration.ofSeconds(9),
                    () -> assertThrows(Exception.class, () -> connection.submitFrame(frame)));
            // Wait on the child process handle to avoid racing the exit notification on Windows.
            assertTrue(process.waitFor(2, TimeUnit.SECONDS), "Stalled media worker did not exit");
        } finally { connection.closeNormally(); }
    }

    @Test
    void finalizesRecordingOnceAndClosesOwnedProcess() throws Exception {
        Process process = worker(false);
        CompletableFuture<VideoMediaProcess> opened = new CompletableFuture<>();
        CompletableFuture<String> message = new CompletableFuture<>();
        AtomicInteger closes = new AtomicInteger();
        CompletableFuture<Void> closed = new CompletableFuture<>();
        MediaSettings properties = new MediaSettings();
        properties.setShutdownTimeoutSeconds(2);
        VideoMediaProcess connection = new VideoMediaProcess(
                "test", process, listener(opened, message, closes, closed), properties);
        try {
            assertSame(connection, opened.get(5, TimeUnit.SECONDS));
            assertTrue(connection.isOpen());
            Path recording = directory.resolve("audit.webm");
            connection.startMedia(recording);
            connection.selectWindow("fortress-capture-test");
            connection.configureVideo(1280, 720, 60);
            assertEquals(java.util.Map.of("width", 1280, "height", 720, "framesPerSecond", 60),
                    connection.getVideoSettings());
            connection.configureVideo(1280, 720, 30);
            var acceptedSettings = java.util.Map.of("width", 1280, "height", 720, "framesPerSecond", 30);
            assertEquals(acceptedSettings, connection.getVideoSettings());
            assertThrows(IllegalArgumentException.class, () -> connection.configureVideo(1279, 720, 30));
            for (int fps : new int[]{0, 1, 15, 25, 29, 31, 59, 61, 120}) {
                assertThrows(IllegalArgumentException.class, () -> connection.configureVideo(1280, 720, fps));
                assertEquals(acceptedSettings, connection.getVideoSettings());
            }
            connection.sendText("中文控制消息");
            assertEquals("中文控制消息", message.get(5, TimeUnit.SECONDS));
            assertEquals(recording, connection.finishMedia());
            assertEquals(recording, connection.finishMedia());
            connection.closeNormally();
            connection.closeNormally();
            assertFalse(process.isAlive());
            assertFalse(connection.isOpen());
            closed.get(5, TimeUnit.SECONDS);
            assertEquals(1, closes.get());
        } finally {
            connection.closeNormally();
        }
    }

    @Test
    void disconnectedControlFinalizesAndDisposesWithoutManagerCallback() throws Exception {
        Process process = worker(false);
        CompletableFuture<VideoMediaProcess> opened = new CompletableFuture<>();
        CompletableFuture<Void> closed = new CompletableFuture<>();
        VideoMediaProcess connection = new VideoMediaProcess(
                "disconnect", process, listener(opened, new CompletableFuture<>(), new AtomicInteger(), closed),
                new MediaSettings());
        try {
            opened.get(5, TimeUnit.SECONDS);
            Path recording = directory.resolve("disconnect.webm");
            connection.startMedia(recording);
            connection.sendText("disconnect");
            closed.get(5, TimeUnit.SECONDS);
            process.onExit().get(5, TimeUnit.SECONDS);
            assertEquals(recording, connection.finishMedia());
            assertFalse(connection.isOpen());
        } finally {
            connection.closeNormally();
        }
    }

    @Test
    void workerCrashClosesTransportAndFailsRecordingWait() throws Exception {
        Process process = worker(true);
        CompletableFuture<VideoMediaProcess> opened = new CompletableFuture<>();
        AtomicInteger closes = new AtomicInteger();
        CompletableFuture<Void> closed = new CompletableFuture<>();
        VideoMediaProcess connection = new VideoMediaProcess(
                "crash", process, listener(opened, new CompletableFuture<>(), closes, closed),
                new MediaSettings());
        try {
            opened.get(5, TimeUnit.SECONDS);
            assertThrows(Exception.class, () -> connection.startMedia(directory.resolve("partial.webm")));
            assertFalse(connection.isOpen());
            assertThrows(Exception.class, connection::finishMedia);
        } finally {
            connection.closeNormally();
        }
        assertFalse(process.isAlive());
        closed.get(5, TimeUnit.SECONDS);
        assertEquals(1, closes.get());
    }

    private static VideoMediaProcess.Listener listener(CompletableFuture<VideoMediaProcess> opened,
                                                 CompletableFuture<String> message, AtomicInteger closes,
                                                 CompletableFuture<Void> closed) {
        return new VideoMediaProcess.Listener() {
            public void onOpen(VideoMediaProcess channel) { opened.complete(channel); }
            public void onMessage(String payload) { message.complete(payload); }
            public void onClosed() { closes.incrementAndGet(); closed.complete(null); }
        };
    }

    private static Process worker(boolean crash) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                VideoMediaProcessTest.class.getName(), Boolean.toString(crash)).start();
    }

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.out.println("{\"type\":\"open\"}");
        System.out.flush();
        int stops = 0;
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(System.in))) {
            MediaPipe.Message packet;
            while ((packet = MediaPipe.read(input)) != null) {
                JSONObject command = packet.command();
                String response;
                switch (command.getString("type")) {
                    case "start-media" -> {
                        if (Boolean.parseBoolean(args[0])) return;
                        response = "{\"type\":\"media-started\"}";
                    }
                    case "stop-media" -> {
                        if (++stops > 1) throw new AssertionError("Repeated media finalization");
                        response = "{\"type\":\"media-stopped\",\"recorded\":true}";
                    }
                    case "select-window" -> response = "{\"type\":\"window-selected\"}";
                    case "configure-video" -> response = "{\"type\":\"video-configured\"}";
                    case "send" -> {
                        JSONObject event = new JSONObject();
                        event.put("type", "disconnect".equals(command.getString("payload")) ? "closed" : "message");
                        event.put("payload", command.getString("payload"));
                        response = event.toJSONString();
                    }
                    case "close" -> { return; }
                    default -> throw new AssertionError("Unexpected command");
                }
                System.out.println(response);
                System.out.flush();
                if ("start-media".equals(command.getString("type")) && args.length > 1) Thread.sleep(60000);
            }
        }
    }
}
