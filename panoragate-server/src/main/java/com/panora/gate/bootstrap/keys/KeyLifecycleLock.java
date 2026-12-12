package com.panora.gate.bootstrap.keys;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** A stable inode shared by Docker backend(s) and the offline maintenance container. Never replace it. */
final class KeyLifecycleLock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;

    private KeyLifecycleLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    static KeyLifecycleLock acquire(Path path, boolean shared) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new KeyManagementException("Credential lifecycle lock is missing or is not a regular file");
        }
        FileChannel channel = shared
                ? FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                : FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock lock;
            try { lock = channel.tryLock(0, Long.MAX_VALUE, shared); }
            catch (OverlappingFileLockException busy) { lock = null; }
            if (lock == null) throw new KeyManagementException(shared
                    ? "Credential key maintenance is in progress; server startup refused"
                    : "Stop all server containers before credential key maintenance");
            return new KeyLifecycleLock(channel, lock);
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
    }

    @Override public void close() throws IOException {
        try { lock.release(); } finally { channel.close(); }
    }
}
