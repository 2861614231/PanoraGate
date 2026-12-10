package com.monitoring.fortress.audit.nativevideo;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeAuditLibrariesTest {
    private static final String ROOT = "/native/linux-x86_64/";
    private static final String MAIN = "libsmart-vnc-audit.so";

    @Test
    void extractsEveryDependencyBeforeLoadingInManifestOrder() throws Exception {
        Map<String, byte[]> resources = Map.of(
                ROOT + "audit-libraries.list", bytes("# dependencies before JNI\nlibavutil.so.60\n" + MAIN + "\n"),
                ROOT + "libavutil.so.60", new byte[]{1, 2, 3},
                ROOT + MAIN, new byte[]{4, 5, 6});
        List<Path> loaded = new ArrayList<>();
        NativeAuditLibraries.loadBundled(ROOT, resource -> stream(resources.get(resource)), library -> {
            assertTrue(Files.isRegularFile(library.getParent().resolve("libavutil.so.60")));
            assertTrue(Files.isRegularFile(library.getParent().resolve(MAIN)));
            assertTrue(library.isAbsolute());
            loaded.add(library);
        });
        assertEquals(List.of("libavutil.so.60", MAIN), loaded.stream().map(path -> path.getFileName().toString()).toList());
        assertEquals(loaded.getFirst().getParent(), loaded.getLast().getParent());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(loaded.getFirst()));
    }

    @Test
    void missingDependencyFailsBeforeLoadingAnyLibrary() {
        Map<String, byte[]> resources = Map.of(
                ROOT + "audit-libraries.list", bytes("libavutil.so.60\nlibavcodec.so.62\n" + MAIN),
                ROOT + "libavutil.so.60", new byte[]{1, 2, 3});
        List<Path> loaded = new ArrayList<>();
        IOException error = assertThrows(IOException.class, () -> NativeAuditLibraries.loadBundled(ROOT,
                resource -> stream(resources.get(resource)),
                loaded::add));
        assertEquals("Missing native-audit library resource: " + ROOT + "libavcodec.so.62", error.getMessage());
        assertTrue(loaded.isEmpty());
    }

    @Test
    void missingManifestReportsItsClasspathLocation() {
        IOException error = assertThrows(IOException.class,
                () -> NativeAuditLibraries.loadBundled(ROOT, resource -> null,
                        library -> { throw new AssertionError("Must not load without manifest"); }));
        assertEquals("Missing native-audit library manifest: " + ROOT + "audit-libraries.list", error.getMessage());
    }

    @Test
    void rejectsPathsAndDuplicateLibrariesBeforeExtraction() {
        for (String invalid : List.of("../libx.so", "/libx.so", "C:\\libx.so", "a\\libx.so", "..\\libx.so", "libx.so/liby.so")) {
            assertThrows(IOException.class, () -> NativeAuditLibraries.readManifest(stream(bytes(invalid + "\n" + MAIN))), invalid);
        }
        assertThrows(IOException.class,
                () -> NativeAuditLibraries.readManifest(stream(bytes("libx.so\nlibx.so\n" + MAIN))));
    }

    @Test
    void requiresJniLastAndRejectsEmptyManifest() {
        for (String invalid : List.of("", "# empty", "libavutil.so.60", MAIN + "\nlibavutil.so.60")) {
            assertThrows(IOException.class, () -> NativeAuditLibraries.readManifest(stream(bytes(invalid))), invalid);
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static InputStream stream(byte[] value) {
        return value == null ? null : new ByteArrayInputStream(value);
    }
}
