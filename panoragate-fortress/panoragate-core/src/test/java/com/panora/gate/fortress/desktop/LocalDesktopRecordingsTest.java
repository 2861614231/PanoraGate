package com.panora.gate.fortress.desktop;

import com.panora.gate.fortress.spi.AuditPersistenceException;
import com.panora.gate.fortress.spi.desktop.DesktopRecordingRequest;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalDesktopRecordingsTest {
    Path root;
    DesktopAuditService audit=mock(DesktopAuditService.class);
    LocalDesktopRecordings store;
    @BeforeEach void setup() throws Exception {
        Files.createDirectories(Path.of("target","desktop-test"));root=Files.createTempDirectory(Path.of("target","desktop-test"),"recordings-");
        store=new LocalDesktopRecordings(root.toString(),1048576,2097152,0,root.resolve("public").toString(),audit);
    }
    @AfterEach void close(){store.close();}
    String id(){return UUID.randomUUID().toString();}
    @Test void writesDurableSmrrFramesAndFinalizesOnlyAfterWriterStops() throws Exception {
        String id=id();store.reserve(id,"rdp");
        var recording=store.open(new DesktopRecordingRequest(id,"rdp",2L,1280,720,8,1048576));
        assertTrue(recording.recordFrame(12,true,new byte[]{1,2,3}));
        assertEquals(43,Files.size(root.resolve(id+".smrd")));
        assertThrows(com.panora.gate.fortress.service.FortressException.class,()->store.openRead(id,"rdp"));
        recording.close();store.finish(id,false);
        try(var channel=store.openRead(id,"rdp")) {
            var data=ByteBuffer.allocate(43);channel.read(data);data.flip();assertEquals(0x534D5252,data.getInt());assertEquals(1,data.getInt());
            assertEquals(1280,data.getInt());assertEquals(720,data.getInt());data.getLong();assertEquals(12,data.getLong());assertEquals(1,data.getInt());assertEquals(3,data.getInt());
        }
        verify(audit).recording(id,"READY",43);
    }
    @Test void reservationAccountsForOtherEncodersAndOrphanFiles() throws Exception {
        String first=id(),second=id();store.reserve(first,"vnc");store.reserve(second,"rdp");
        assertThrows(AuditPersistenceException.class,()->store.reserve(id(),"rdp"));
        store.finish(first,true);Files.write(root.resolve("orphan.mp4"),new byte[1048576]);
        assertThrows(AuditPersistenceException.class,()->store.reserve(id(),"vnc"));
    }
    @Test void fullRecordingRejectsNextFrameAndIncompleteFilesAreNotMarkedReady() throws Exception {
        String id=id();store.reserve(id,"rdp");var r=store.open(new DesktopRecordingRequest(id,"rdp",2L,1280,720,8,1048576));
        assertFalse(r.recordFrame(0,true,new byte[1048576]));r.close();store.finish(id,true);
        verify(audit).recording(id,"INCOMPLETE",24);
    }
    @Test void unexpectedPathsAndForeignVideoFinalizationFailClosed() throws Exception {
        assertThrows(AuditPersistenceException.class,()->store.reserve("../../outside","vnc"));
        String id=id();store.reserve(id,"vnc");
        assertThrows(AuditPersistenceException.class,()->store.allocate("rdp",id,2L));
        assertThrows(AuditPersistenceException.class,()->store.archive("vnc",id,2L,root.resolve("foreign.mp4"),null,List.of()));
        store.finish(id,true);verify(audit).recording(id,"INCOMPLETE",0);
    }
    @Test void independentStoreCannotWriteIntoLockedDirectory() {
        String id=id();store.reserve(id,"vnc");
        var second=new LocalDesktopRecordings(root.toString(),1048576,2097152,0,root.resolve("public").toString(),audit);
        try{assertThrows(AuditPersistenceException.class,()->second.reserve(id(),"vnc"));}finally{second.close();}
    }
    @Test void nativeSourceRecoveryAndMp4ShareOneReservedBudget() throws Exception {
        String id=id();store.reserveNative(id,"rdp");Path directory=store.beginNative("rdp",id,2L);
        assertEquals(root.resolve("rdp-native").resolve(id).toAbsolutePath(),directory);
        assertTrue(store.nativeSourceMaxBytes("rdp",id)<1048576/4);
        Files.write(directory.resolve("session.smrg"),new byte[180000]);
        Files.write(directory.resolve("session.recovered.smrg"),new byte[180000]);
        Files.write(directory.resolve("session.mp4.part"),new byte[180000]);
        store.check(id);store.reserveNative(id(),"vnc");
        assertThrows(AuditPersistenceException.class,()->store.reserveNative(id(),"rdp"));
        Files.write(directory.resolve("session.mp4.part"),new byte[800000]);
        assertThrows(AuditPersistenceException.class,()->store.check(id));
    }
    @Test void nativeArchiveWaitsForSessionClosureThenPublishesARecoveredMp4() throws Exception {
        String id=id();store.reserveNative(id,"vnc");Path directory=store.beginNative("vnc",id,2L);
        Files.writeString(directory.resolve("job.json"),"{}");Files.write(directory.resolve("session.smvj"),new byte[100]);
        Path video=directory.resolve("session.mp4");Files.write(video,new byte[32]);
        var session=new DesktopModels.Session();session.setId(id);session.setUserId(2L);session.setProtocol("vnc");session.setState("ACTIVE");
        when(audit.requireSession(id,2L,false)).thenReturn(session);
        store.nativePending("vnc",id,true);store.finish(id,true);
        assertFalse(store.archiveFinalized("vnc",id,2L,video,null,null,List.of("recovery"),id));
        verify(audit,never()).recording(eq(id),eq("READY"),anyLong());
        session.setState("FAILED");
        assertThrows(AuditPersistenceException.class,()->store.archiveFinalized("vnc",id,2L,root.resolve("foreign.mp4"),null,null,List.of(),id));
        assertTrue(store.archiveFinalized("vnc",id,2L,video,null,null,List.of("recovery"),id));
        verify(audit).recording(id,"RECOVERED",32);
        try(var channel=store.openRead(id,"vnc")){assertEquals(32,channel.size());}
    }
    @Test void restartClaimsExistingJobsAndMissingJournalCannotBecomeReady() throws Exception {
        String id=id();store.reserveNative(id,"rdp");store.finish(id,true);
        verify(audit).recording(id,"INCOMPLETE",0);
        Path directory=root.resolve("rdp-native").resolve(id);
        Files.writeString(directory.resolve("job.json"),"{}");Files.write(directory.resolve("session.smrg"),new byte[100]);
        store.close();
        store=new LocalDesktopRecordings(root.toString(),1048576,2097152,0,root.resolve("public").toString(),audit);
        store.claimNative("rdp",id);store.check(id);
        assertEquals(directory.toAbsolutePath(),store.beginNative("rdp",id,2L));
        assertThrows(AuditPersistenceException.class,()->store.checkNative("vnc",id));
    }
    @Test void auditFailureReleasesReservationAndLeavesOrphanForCapacityAccounting() {
        String id=id();doThrow(new AuditPersistenceException("synthetic")).when(audit).recording(id,"RECORDING",0);
        assertThrows(AuditPersistenceException.class,()->store.reserve(id,"vnc"));
        assertThrows(AuditPersistenceException.class,()->store.allocate("vnc",id,2L));
        store.reserve(id(),"vnc");
    }
}
