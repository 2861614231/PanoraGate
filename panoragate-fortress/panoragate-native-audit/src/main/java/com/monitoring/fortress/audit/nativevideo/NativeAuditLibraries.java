package com.monitoring.fortress.audit.nativevideo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Extracts the Linux recorder and its dependencies from the application classpath. */
final class NativeAuditLibraries {
    private static final String MAIN_LIBRARY = "libsmart-vnc-audit.so";
    private static final String MANIFEST = "audit-libraries.list";

    private NativeAuditLibraries() {
    }

    static void loadLinux(String platform) throws IOException {
        loadBundled("/native/" + platform + "/", NativeAuditLibraries.class::getResourceAsStream,
                library -> System.load(library.toAbsolutePath().toString()));
    }

    static void loadBundled(String resourceDirectory, ResourceLookup resources, LibraryLoader loader)
            throws IOException {
        String manifestResource = resourceDirectory + MANIFEST;
        List<String> libraries;
        try (InputStream input = resources.open(manifestResource)) {
            if (input == null) throw new IOException("Missing native-audit library manifest: " + manifestResource);
            libraries = readManifest(input);
        }

        Path directory = Files.createTempDirectory("smart-audit-native-").toAbsolutePath();
        directory.toFile().deleteOnExit();
        // Extract every dependency before loading any library: dependencies may use $ORIGIN.
        for (String name : libraries) {
            String resource = resourceDirectory + name;
            try (InputStream input = resources.open(resource)) {
                if (input == null) throw new IOException("Missing native-audit library resource: " + resource);
                Path target = directory.resolve(name);
                Files.copy(input, target);
                target.toFile().deleteOnExit();
            }
        }
        for (String name : libraries) loader.load(directory.resolve(name));
    }

    static List<String> readManifest(InputStream input) throws IOException {
        List<String> libraries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (String line : new String(input.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
            String name = line.trim();
            if (name.isEmpty() || name.startsWith("#")) continue;
            // Validate independently of the host OS: a manifest is shared across build platforms.
            if (!name.matches("[A-Za-z0-9][A-Za-z0-9._+-]*") || !name.contains(".so")
                    || name.equals(".") || name.equals("..")) {
                throw new IOException("Invalid native-audit library name: " + name);
            }
            if (!names.add(name)) throw new IOException("Duplicate native-audit library: " + name);
            libraries.add(name);
        }
        if (libraries.isEmpty() || !MAIN_LIBRARY.equals(libraries.getLast())) {
            throw new IOException("Native-audit manifest must end with " + MAIN_LIBRARY);
        }
        return List.copyOf(libraries);
    }

    @FunctionalInterface
    interface ResourceLookup {
        InputStream open(String resource) throws IOException;
    }

    @FunctionalInterface
    interface LibraryLoader {
        void load(Path library) throws IOException;
    }
}
