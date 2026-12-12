package com.panora.gate.fortress.ssh.vt;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class VtReplayTest {
    static VtEmulator terminal(int columns, int rows, ByteArrayOutputStream replies) {
        return new VtEmulator(columns, rows, new ChannelTerminalOutput(replies, true));
    }

    @Test void unicodeAndSplitUtf8() {
        VtEmulator vt = terminal(20, 6, new ByteArrayOutputStream());
        byte[] data = "\u4e2d\u6587e\u0301".getBytes(StandardCharsets.UTF_8);
        for (byte b : data) vt.append(new byte[]{b});
        assertEquals("\u4e2d\u6587e\u0301", vt.snapshot().lines().getFirst());
        assertEquals(5, vt.snapshot().cursorColumn());
        vt.append("\ud83d");
        vt.append("\ude00");
        assertTrue(vt.snapshot().lines().getFirst().endsWith("\ud83d\ude00"));
    }

    @Test void styleRoundTrip() {
        int effects = TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE;
        for (int foreground : new int[]{7, 256, 0xff123456}) {
            for (int background : new int[]{0, 257, 0xffabcdef}) {
                long style = TextStyle.encode(foreground, background, effects);
                assertEquals(foreground, TextStyle.decodeForeColor(style));
                assertEquals(background, TextStyle.decodeBackColor(style));
                assertEquals(effects, TextStyle.decodeEffect(style) & 511);
                TerminalRow row = new TerminalRow(20, style);
                row.setChar(0, 0x4e2d, style);
                assertEquals(style, row.getStyle(0));
            }
        }
    }

    @Test void oversizedImagesAndApcRemainQuarantined() {
        for (String prefix : new String[]{"\033Pq", "\033]1337;File=inline=1:", "\033_"}) {
            VtEmulator vt = terminal(20, 6, new ByteArrayOutputStream());
            vt.append("before" + prefix);
            vt.append("X".repeat(100000));
            vt.append("\033");
            vt.append("\\after");
            assertEquals("beforeafter", vt.snapshot().lines().getFirst());
        }
    }

    @Test void terminalRepliesAndShadowSilence() {
        ByteArrayOutputStream replies = new ByteArrayOutputStream();
        VtEmulator vt = terminal(80, 24, replies);
        vt.append("\033[3;5H\033[6n\033[>c");
        assertTrue(replies.toString(StandardCharsets.UTF_8).contains("\033[3;5R"));
        assertTrue(replies.toString(StandardCharsets.UTF_8).contains("\033[>41;320;0c"));
        ByteArrayOutputStream shadow = new ByteArrayOutputStream();
        new VtEmulator(80, 24, new ChannelTerminalOutput(shadow, false)).append("\033[6n");
        assertEquals(0, shadow.size());
    }

    @Test void alternateScreenAndResizePreserveMainScreen() {
        VtEmulator vt = terminal(20, 6, new ByteArrayOutputStream());
        vt.append("operator$ \033[?1049h\033[Htop\r\nPID USER CPU\033[?1049l");
        assertFalse(vt.snapshot().alternateScreen());
        assertEquals("operator$", vt.snapshot().lines().getFirst().stripTrailing());
        vt.resize(10, 8);
        assertTrue(String.join("", vt.snapshot().lines()).contains("operator$"));
        vt.resize(80, 24);
        assertTrue(String.join("", vt.snapshot().lines()).contains("operator$"));
    }

    @Test void replaySanitizedFixtures() throws Exception {
        for (String name : new String[]{"top", "vim", "tmux"}) {
            try (var stream = getClass().getResourceAsStream("/cast/" + name + ".cast")) {
                assertNotNull(stream);
                String[] lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8).split("\n");
                VtEmulator vt = terminal(80, 24, new ByteArrayOutputStream());
                for (int i = 1; i < lines.length; i++) {
                    JSONArray frame = JSON.parseArray(lines[i]);
                    if ("o".equals(frame.getString(1))) vt.append(frame.getString(2));
                }
                assertTrue(vt.snapshot().alternateScreen());
                assertEquals(name + " sanitized replay", vt.snapshot().lines().getFirst());
            }
        }
    }

    @Test void replayLocalRecordingsWithoutPublishingContents() throws Exception {
        if(System.getProperty("vt.recordings")==null) return;
        Path root = Path.of(System.getProperty("vt.recordings"));
        if (!Files.isDirectory(root)) return;
        int count = 0;
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".cast")).toList()) {
                try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    JSONObject header = JSON.parseObject(reader.readLine());
                    int columns = header.getIntValue("width"), rows = header.getIntValue("height");
                    VtEmulator vt = terminal(columns, rows, new ByteArrayOutputStream());
                    for (String line; (line = reader.readLine()) != null;) {
                        if (line.isBlank()) continue;
                        JSONArray frame = JSON.parseArray(line);
                        String type = frame.getString(1);
                        if ("o".equals(type)) vt.append(frame.getString(2));
                        else if ("r".equals(type)) {
                            String[] size = frame.getString(2).split("x");
                            vt.resize(Integer.parseInt(size[0]), Integer.parseInt(size[1]));
                        } else if ("output".equals(type)) {
                            JSONObject payload = frame.getJSONObject(2);
                            if (payload != null && payload.getBooleanValue("is_raw"))
                                vt.append(Base64.getDecoder().decode(payload.getString("data")));
                            else if (payload != null) vt.append(payload.getString("data"));
                        }
                    }
                    assertEquals(rows, vt.snapshot().lines().size());
                    count++;
                }
            }
        }
        System.out.println("VT local recording replay count=" + count);
        assertTrue(count >= 40, "Expected at least 40 local recording fixtures");
    }
}
