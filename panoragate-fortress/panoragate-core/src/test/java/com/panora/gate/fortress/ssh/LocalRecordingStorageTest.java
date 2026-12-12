package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.AuditPersistenceException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalRecordingStorageTest {
    Path directory;
    @BeforeEach void directory() throws Exception {
        Path parent=Path.of("target","test-work");Files.createDirectories(parent);directory=Files.createTempDirectory(parent,"storage-");
    }
    String id() {return UUID.randomUUID().toString();}
    @Test void freeDiskReserveStopsAdmissionAndMidSessionOutput() throws Exception {
        var available=new AtomicLong(1000);
        try(var recorder=new Recorder(directory,0,4096,available)) {
            String id=id();assertThrows(AuditPersistenceException.class,()->recorder.value.startRecording(id,"ssh",2L));
            available.set(10000000);recorder.value.startRecording(id,"ssh",2L);
            long before=Files.size(directory.resolve(id+".cast"));available.set(4096);
            assertThrows(AuditPersistenceException.class,()->recorder.value.recordOutput(id,"must not be delivered"));
            assertEquals(before,Files.size(directory.resolve(id+".cast")));assertEquals("BLOCKED",recorder.value.storageStatus().status());
        }
    }
    @Test void concurrentRecordingsShareOneQuotaIncludingOrphanFiles() throws Exception {
        Files.write(directory.resolve("orphan.cast"),new byte[100000]);
        try(var recorder=new Recorder(directory,1048576,0,new AtomicLong(10000000))) {
            String first=id(),second=id();recorder.value.startRecording(first,"ssh",2L);recorder.value.startRecording(second,"ssh",3L);
            try(var threads=Executors.newVirtualThreadPerTaskExecutor()) {
                var start=new CountDownLatch(1);var tasks=new ArrayList<Future<Integer>>();
                for(String id:List.of(first,second))tasks.add(threads.submit(()->{
                    start.await();int blocked=0;for(int i=0;i<40;i++)try {recorder.value.recordOutput(id,"x".repeat(30000));}catch(AuditPersistenceException ex) {blocked++;}return blocked;
                }));
                start.countDown();assertTrue(tasks.getFirst().get()+tasks.getLast().get()>0);
            }
            var status=recorder.value.storageStatus();assertTrue(status.usedBytes()<=1048576);assertEquals(3,status.fileCount());
            long actual;try(var stream=Files.list(directory)) {actual=stream.filter(p->p.toString().endsWith(".cast")).mapToLong(p->{try{return Files.size(p);}catch(Exception ex){throw new RuntimeException(ex);}}).sum();}
            assertEquals(actual,status.usedBytes());assertEquals("WARNING",status.status());
        }
    }
    @Test void deletionSkipsActiveFilesAndOpenDownloadLeases() throws Exception {
        try(var recorder=new Recorder(directory,0,0,new AtomicLong(10000000))) {
            String id=id();recorder.value.startRecording(id,"ssh",2L);recorder.value.recordOutput(id,"persisted");
            assertFalse(recorder.value.deleteClosedRecording(id));recorder.value.stopRecording(id);
            var stream=recorder.value.openRecording(id);assertFalse(recorder.value.deleteClosedRecording(id));
            assertTrue(new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).contains("persisted"));
            stream.close();stream.close();assertTrue(recorder.value.deleteClosedRecording(id));assertTrue(recorder.value.deleteClosedRecording(id));
            assertEquals(0,recorder.value.storageStatus().usedBytes());
        }
    }
    @Test void recordingDirectoryCannotBeSharedByTwoInstancesAndCanBeReopenedAfterClose() {
        var first=new LocalSessionRecorder(directory.toString(),1048576);var second=new LocalSessionRecorder(directory.toString(),1048576);
        try {
            assertEquals("NORMAL",first.storageStatus().status());assertEquals("UNAVAILABLE",second.storageStatus().status());
            assertThrows(AuditPersistenceException.class,()->second.startRecording(id(),"ssh",2L));
            first.close();assertEquals("NORMAL",second.storageStatus().status());
        }finally {first.close();second.close();}
    }
    @Test void unexpectedDirectoriesFailClosedAndInvalidLimitsAreRejected() throws Exception {
        Files.createDirectory(directory.resolve("unexpected"));
        try(var recorder=new Recorder(directory,0,0,new AtomicLong(10000000))) {
            assertEquals("UNAVAILABLE",recorder.value.storageStatus().status());
            assertThrows(AuditPersistenceException.class,()->recorder.value.startRecording(id(),"ssh",2L));
            assertThrows(AuditPersistenceException.class,()->recorder.value.deleteClosedRecording("../outside"));
        }
        assertThrows(IllegalArgumentException.class,()->new LocalSessionRecorder(directory.toString(),1048576,100,0,80,p->1000000));
        assertThrows(IllegalArgumentException.class,()->new LocalSessionRecorder(directory.toString(),1048576,0,0,100,p->1000000));
    }
    private static class Recorder implements AutoCloseable {
        final LocalSessionRecorder value;
        Recorder(Path path,long limit,long reserve,AtomicLong available) {value=new LocalSessionRecorder(path.toString(),1048576,limit,reserve,80,p->available.get());}
        @Override public void close() {value.close();}
    }
}
