package com.monitoring.fortress.audit.nativevideo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;
import static org.junit.jupiter.api.Assertions.*;

class RdpAuditJournalTest {
    @TempDir Path directory;
    @Test void frameBatchIsDurableBeforeReturnedAndMetadataPreservesSequence() throws Exception {
        Path source = directory.resolve("session.smrg");
        List<byte[]> delivered = new ArrayList<>();
        try (RdpAuditJournal journal = new RdpAuditJournal(source, 32, 16)) {
            delivered.add(journal.initialRecord());
            assertTrue(journal.command(words(14, 7, 12)).isEmpty());
            assertTrue(journal.command(words(2, 0, 32, 16, 0x20)).isEmpty());
            List<byte[]> prefix = journal.metadata(RdpAuditJournal.INPUT, "{\"type\":\"key\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(3, prefix.size());
            delivered.addAll(prefix);
            delivered.addAll(journal.frame(7));
            byte[] disk = Files.readAllBytes(source);
            assertArrayEquals(join(delivered), disk);
            verify(disk);
        }
        assertEquals(5, Files.readAllBytes(source)[Files.readAllBytes(source).length - 27]);
    }
    @Test void recoveryDropsIncompleteTransactionEvenIfInputsForcedIt() throws Exception {
        Path source = directory.resolve("crash.smrg"), recovered = directory.resolve("recovered.smrg");
        RdpAuditJournal journal = new RdpAuditJournal(source, 16, 16);
        byte[] init = journal.initialRecord();
        journal.command(words(14, 1, 0));
        journal.command(words(2, 0, 16, 16, 0x20));
        journal.metadata(RdpAuditJournal.INPUT, new byte[]{123, 125});
        assertThrows(IOException.class, journal::close);
        byte[] original = Files.readAllBytes(source);
        var result = RdpJournalRecovery.recover(source, recovered);
        assertFalse(result.complete());
        assertEquals(init.length, result.retainedBytes());
        assertTrue(result.discardedBytes() > 0);
        assertArrayEquals(original, Files.readAllBytes(source));
        assertArrayEquals(init, Arrays.copyOf(Files.readAllBytes(recovered), init.length));
        verify(Files.readAllBytes(recovered));
    }
    @Test void corruptionAndMismatchedFramesCannotBePublishedAsComplete() throws Exception {
        Path source = directory.resolve("bad.smrg"), recovered = directory.resolve("prefix.smrg");
        try (RdpAuditJournal journal = new RdpAuditJournal(source, 16, 16)) {
            journal.command(words(14, 1, 0)); journal.frame(1);
        }
        byte[] good = Files.readAllBytes(source);
        byte[] bad = good.clone(); bad[good.length - 1] ^= 1; Files.write(source, bad);
        assertFalse(RdpJournalRecovery.recover(source, recovered).complete());
        assertArrayEquals(bad, Files.readAllBytes(source));
        Path wrong = directory.resolve("wrong.smrg");
        try (RdpAuditJournal journal = new RdpAuditJournal(wrong, 16, 16)) {
            journal.command(words(14, 9, 0));
            assertThrows(IOException.class, () -> journal.frame(8));
        }
        assertFalse(RdpJournalRecovery.recover(wrong, recovered).complete());
        Path noInit = directory.resolve("no-init.smrg"); Files.write(noInit, new byte[]{1,2,3});
        assertThrows(RdpJournalRecovery.InvalidJournalException.class, () -> RdpJournalRecovery.recover(noInit, recovered));
    }
    @Test void accumulatedRecordingBytesDoNotStopLaterBatches() throws Exception {
        Path source = directory.resolve("unlimited.smrg");
        List<byte[]> delivered = new ArrayList<>();
        try (RdpAuditJournal journal = new RdpAuditJournal(source, 16, 16)) {
            delivered.add(journal.initialRecord());
            for (int i = 0; i < 256; i++) {
                delivered.addAll(journal.command(words(13, i, i)));
            }
            assertTrue(Files.size(source) > 8192);
            assertArrayEquals(join(delivered), Files.readAllBytes(source));
        }
        byte[] complete = Files.readAllBytes(source);
        verify(complete);
        var recovered = RdpJournalRecovery.recover(source, directory.resolve("complete.smrg"));
        assertTrue(recovered.complete());
        assertEquals(complete.length, recovered.retainedBytes());
        assertEquals(0, recovered.discardedBytes());
    }
    @Test void malformedMetadataStopsAppendingAndPreservesValidPrefix() throws Exception {
        Path source = directory.resolve("invalid-metadata.smrg");
        try (RdpAuditJournal journal = new RdpAuditJournal(source, 16, 16)) {
            assertThrows(IOException.class, () -> journal.metadata(RdpAuditJournal.INPUT, new byte[0]));
            assertThrows(IOException.class, () -> journal.command(words(13, 5, 6)));
        }
        assertEquals(40, Files.size(source));
    }
    private static byte[] words(int... values) { ByteBuffer b=ByteBuffer.allocate(values.length*4); for(int value:values)b.putInt(value);return b.array(); }
    private static byte[] join(List<byte[]> records) { int n=records.stream().mapToInt(a->a.length).sum();ByteBuffer b=ByteBuffer.allocate(n);records.forEach(b::put);return b.array(); }
    private static void verify(byte[] records) {
        ByteBuffer data=ByteBuffer.wrap(records);long seq=0;
        while(data.hasRemaining()) {
            int start=data.position();assertEquals(RdpAuditJournal.MAGIC,data.getInt());assertEquals(1,data.get());data.get();assertEquals(0,data.getShort());assertEquals(++seq,data.getLong());assertTrue(data.getLong()>=0);
            int size=data.getInt(),crc=data.getInt();CRC32 expected=new CRC32();expected.update(records,start,28);expected.update(records,start+32,size);assertEquals((int)expected.getValue(),crc);data.position(start+32+size);
        }
    }
}
