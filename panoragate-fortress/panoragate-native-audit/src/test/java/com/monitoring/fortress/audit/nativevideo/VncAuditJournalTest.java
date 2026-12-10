package com.monitoring.fortress.audit.nativevideo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import static org.junit.jupiter.api.Assertions.*;

class VncAuditJournalTest {
    @TempDir Path directory;
    @Test void finalizedRecordsMatchDeliveredBytesAndChecksumsIncludingEmptyPayloads() throws Exception {
        Path path=directory.resolve("session.smvj"); List<byte[]> delivered=new ArrayList<>();
        try(VncAuditJournal journal=new VncAuditJournal(path,4096,16,16)) {
            delivered.add(journal.initialRecord());
            delivered.addAll(journal.offerFrame(List.of(ByteBuffer.allocate(16).putShort((short)0).putShort((short)0).putShort((short)1).putShort((short)1).putInt(0).putInt(0xff0000).array())));
            delivered.add(journal.offer(VncAuditJournal.INPUT,new byte[]{5,0,0,1,0,2}));
        }
        byte[] disk=Files.readAllBytes(path);int offset=0;
        for(byte[] record:delivered){assertArrayEquals(record,Arrays.copyOfRange(disk,offset,offset+record.length));offset+=record.length;}
        assertEquals(disk.length-32,offset);
        ByteBuffer data=ByteBuffer.wrap(disk);long sequence=0,time=0;int type=0;
        while(data.hasRemaining()) {
            int begin=data.position(); assertEquals(VncAuditJournal.MAGIC,data.getInt());assertEquals(1,data.get());type=data.get();assertEquals(0,data.getShort());
            assertEquals(++sequence,data.getLong());long current=data.getLong();assertTrue(current>=time);time=current;
            int length=data.getInt(),checksum=data.getInt();CRC32 crc=new CRC32();crc.update(data.array(),begin,28);crc.update(data.array(),begin+32,length);assertEquals(checksum,(int)crc.getValue());
            data.position(begin+32+length);
        }
        assertEquals(VncAuditJournal.END,type);assertEquals(5,sequence);
        assertTrue(VncJournalRecovery.inspect(path).complete());
    }
    @Test void quotaFailureStopsFurtherWritesAndLeavesRecoverableSource() throws Exception {
        Path path=directory.resolve("full.smvj");
        VncAuditJournal journal=new VncAuditJournal(path,72,16,16);
        assertThrows(IOException.class,()->journal.offerFrame(List.of(new byte[12])));
        assertThrows(IOException.class,()->journal.offer(VncAuditJournal.INPUT,new byte[0]));
        assertThrows(IOException.class,journal::close);
        var result=VncJournalRecovery.recover(path,directory.resolve("recovered.smvj"));
        assertFalse(result.complete());assertEquals(40,result.retainedBytes());
        assertEquals(40,Files.size(path));
    }

    @Test void admissionDoesNotWaitForBlockedWriterAndCloseDrainsInOrder() throws Exception {
        Path source=directory.resolve("async.smvj");
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        VncAuditJournal journal=new VncAuditJournal(source,4096,16,16,()->blockFirstCheck(entered,release),error->fail(error));
        var producer=Executors.newSingleThreadExecutor();
        List<byte[]> expected=new ArrayList<>();
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            expected.add(journal.initialRecord());
            expected.addAll(producer.submit(()->journal.offerFrame(List.of(new byte[12]))).get(2,TimeUnit.SECONDS));
            expected.add(producer.submit(()->journal.offer(VncAuditJournal.INPUT,new byte[6])).get(2,TimeUnit.SECONDS));
            assertEquals(0,Files.size(source));
        } finally {
            release.countDown();producer.shutdownNow();journal.close();
        }
        byte[] prefix=concat(expected.toArray(byte[][]::new));
        assertArrayEquals(prefix,Arrays.copyOf(Files.readAllBytes(source),prefix.length));
        assertTrue(VncJournalRecovery.inspect(source).complete());
    }

    @Test void boundedQueueCountsInFlightBytesAndRejectsWholeFrameBeforeDelivery() throws Exception {
        Path source=directory.resolve("queue-full.smvj");
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        VncAuditJournal journal=new VncAuditJournal(source,4096,16,16,()->blockFirstCheck(entered,release),error->fail(error),512,3);
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            journal.offer(VncAuditJournal.INPUT,new byte[6]);
            // INIT remains charged while in flight. The frame cannot reserve both RECT and FRAME.
            assertThrows(IOException.class,()->journal.offerFrame(List.of(new byte[12])));
            assertThrows(IOException.class,()->journal.offer(VncAuditJournal.INPUT,new byte[6]));
        } finally { release.countDown();assertThrows(IOException.class,journal::close); }
        assertEquals(40+38,Files.size(source));
        assertFalse(VncJournalRecovery.inspect(source).complete());
    }

    @Test void asynchronousWriterFailureIsReportedAndCannotSealSource() throws Exception {
        Path source=directory.resolve("failed-writer.smvj");
        AtomicInteger checks=new AtomicInteger();CompletableFuture<Throwable> failure=new CompletableFuture<>();
        VncAuditJournal journal=new VncAuditJournal(source,4096,16,16,()->{
            if(checks.incrementAndGet()>1)throw new IllegalStateException("simulated quota/storage failure");
        },failure::complete);
        journal.offerFrame(List.of());
        assertThrows(IOException.class,journal::close);
        assertNotNull(failure.get(5,TimeUnit.SECONDS));
        assertThrows(IOException.class,journal::checkFailure);
        assertFalse(VncJournalRecovery.inspect(source).complete());
    }

    @Test void idleWriterPeriodicallyFlushesAndIncompleteCloseDoesNotInventEnd() throws Exception {
        Path source=directory.resolve("periodic.smvj");
        CountDownLatch periodicCheck=new CountDownLatch(1);AtomicInteger checks=new AtomicInteger();
        VncAuditJournal journal = new VncAuditJournal(source,4096,16,16,()->{
            if(checks.incrementAndGet()==2)periodicCheck.countDown();
        },error->fail(error));
        try {
            journal.offerFrame(List.of());
            assertTrue(periodicCheck.await(5,TimeUnit.SECONDS));
            assertEquals(72,Files.size(source));
            assertFalse(VncJournalRecovery.inspect(source).complete());
            journal.beginIncomplete();
        } finally {journal.close();}
        assertEquals(72,Files.size(source));
        assertFalse(VncJournalRecovery.inspect(source).complete());
    }

    private static void blockFirstCheck(CountDownLatch entered,CountDownLatch release) {
        entered.countDown();
        try {if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("writer fixture timed out");}
        catch(InterruptedException error){Thread.currentThread().interrupt();throw new IllegalStateException(error);}
    }
    @Test void recoveryDropsUncommittedRectanglesAndPreservesOriginal() throws Exception {
        Path source=directory.resolve("crash.smvj");
        byte[] original=concat(VncAuditJournal.packet(1,1,0,ByteBuffer.allocate(8).putInt(16).putInt(16).array()),
                VncAuditJournal.packet(3,2,100,new byte[0]),VncAuditJournal.packet(2,3,200,new byte[12]),new byte[]{1,2,3});
        Files.write(source,original);Path recovered=directory.resolve("recovered.smvj");
        assertEquals(new VncJournalRecovery.Result(72,47,100,false),VncJournalRecovery.inspect(source));
        assertFalse(Files.exists(recovered));
        var result=VncJournalRecovery.recover(source,recovered);
        assertEquals(72,result.retainedBytes());assertEquals(47,result.discardedBytes());assertEquals(100,result.lastTimestampMicros());
        assertArrayEquals(original,Files.readAllBytes(source));
        byte[] output=Files.readAllBytes(recovered);assertEquals(104,output.length);assertEquals(5,output[77]);assertEquals(3,ByteBuffer.wrap(output).getLong(80));
    }
    @Test void corruptRecordCannotEnterRecoveredPrefix() throws Exception {
        Path source=directory.resolve("bad.smvj");
        byte[] bytes=concat(VncAuditJournal.packet(1,1,0,ByteBuffer.allocate(8).putInt(16).putInt(16).array()),VncAuditJournal.packet(3,2,10,new byte[0]));bytes[71]^=1;
        Files.write(source,bytes);assertEquals(40,VncJournalRecovery.recover(source,directory.resolve("r.smvj")).retainedBytes());
        bytes[0]=0;Files.write(source,bytes);assertThrows(IOException.class,()->VncJournalRecovery.recover(source,directory.resolve("r.smvj")));
    }
    static byte[] concat(byte[]... parts){int size=Arrays.stream(parts).mapToInt(p->p.length).sum();ByteBuffer result=ByteBuffer.allocate(size);for(byte[] part:parts)result.put(part);return result.array();}
}
