package com.panora.gate.fortress.protocol.rdp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the shipping ARM64 resources and their manifests, even in an x86_64 build. */
class RdpArm64ResourcesTest {
    private static final String ARM = "/native/linux-aarch64/";
    private static final String REPLAY = "/native/rdp-replay/linux-aarch64/";

    @Test void linuxUsesTheSameArm64BundleForBothArchitectureNames() throws Exception {
        assertEquals(RdpReplayRuntime.Platform.LINUX_AARCH64, RdpReplayRuntime.Platform.select("Linux", "aarch64"));
        assertEquals(RdpReplayRuntime.Platform.LINUX_AARCH64, RdpReplayRuntime.Platform.select("Linux", "arm64"));
        assertThrows(IOException.class, () -> RdpReplayRuntime.Platform.select("Windows", "arm64"));
    }

    @Test void arm64ContainsMatchingJniAuditAndOfflineReplayBinaries() throws Exception {
        assertManifest(ARM + "native-libraries.list", "libsmart-rdp-jni.so");
        assertManifest(ARM + "audit-libraries.list", "libsmart-vnc-audit.so");
        assertAarch64(ARM + "legacy.so");

        List<String> files = lines(REPLAY + "runtime-files.list");
        assertEquals("panoragate-rdp-replay", files.getFirst());
        assertEquals(files, lines(REPLAY + "runtime-files.sha256").stream().map(line -> line.split("\\s+", 2)[1]).toList());
        for (String line : lines(REPLAY + "runtime-files.sha256")) {
            String[] entry = line.split("\\s+", 2);
            String resource = (entry[1].equals(files.getFirst()) ? REPLAY : ARM) + entry[1];
            assertAarch64(resource);
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(resource(resource), digest)) {
                input.transferTo(java.io.OutputStream.nullOutputStream());
            }
            assertEquals(entry[0], HexFormat.of().formatHex(digest.digest()), resource);
        }
        for (String removed : List.of(ARM + "libjpeg.so.8", ARM + "libjpeg.so.62",
                "/native/linux-x86_64/libjpeg.so.8", "/native/linux-x86_64/libjpeg.so.62", "/native/linux-x86_64/libpng16.so.16"))
            assertNull(getClass().getResource(removed), removed);
    }

    private static void assertManifest(String name, String library) throws Exception {
        List<String> entries = lines(name);
        assertEquals(library, entries.getLast());
        for (String entry : entries) assertAarch64(ARM + entry);
    }

    private static void assertAarch64(String name) throws Exception {
        try (InputStream input = resource(name)) {
            byte[] elf = input.readNBytes(20);
            assertEquals(20, elf.length, name);
            assertArrayEquals(new byte[]{0x7f, 'E', 'L', 'F', 2, 1}, java.util.Arrays.copyOf(elf, 6), name);
            assertEquals(183, Byte.toUnsignedInt(elf[18]), name);
            assertEquals(0, elf[19], name);
        }
    }

    private static List<String> lines(String name) throws IOException {
        try (InputStream input = resource(name)) {
            return new String(input.readAllBytes(), StandardCharsets.US_ASCII).lines()
                    .map(String::strip).filter(line -> !line.isEmpty()).toList();
        }
    }

    private static InputStream resource(String name) {
        InputStream input = RdpArm64ResourcesTest.class.getResourceAsStream(name);
        assertNotNull(input, name);
        return input;
    }
}
