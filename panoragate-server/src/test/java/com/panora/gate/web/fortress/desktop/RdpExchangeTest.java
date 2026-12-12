package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.desktop.DesktopAuditService;
import com.panora.gate.fortress.protocol.rdp.RdpProperties;
import com.panora.gate.fortress.service.FortressException;
import java.io.*;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RdpExchangeTest {
    @TempDir Path root;
    final RdpProperties config=new RdpProperties();
    final DesktopAuditService audit=mock(DesktopAuditService.class);
    @BeforeEach void configure() {
        config.setFileTransferDirectory(root.toString());config.setFileTransferUploadEnabled(true);config.setFileTransferDownloadEnabled(true);
        config.setFileTransferMaxFileBytes(8);config.setFileTransferMaxSessionBytes(12);
        when(audit.attempt(anyString(),eq("rdp"),anyString())).thenReturn(31L);
    }
    @Test void driveIsIsolatedStreamedAndRemoved() throws Exception {
        byte[] data={0,-1,2,3};
        try(var a=new RdpExchange("first",config,audit); var b=new RdpExchange("second",config,audit)) {
            assertNotEquals(a.directory(),b.directory());
            a.upload("测试.txt",data.length,new ByteArrayInputStream(data),()->{});
            assertArrayEquals(data,Files.readAllBytes(Path.of(a.directory(),"测试.txt")));
            assertEquals(1,a.list().size());assertTrue(b.list().isEmpty());
            Files.write(Path.of(a.directory(),"remote.txt"),data);
            var copy=new ByteArrayOutputStream(); a.download("remote.txt",entry->copy,()->{});
            assertArrayEquals(data,copy.toByteArray());
            verify(audit).result("first","rdp","FILE_DOWNLOAD remote.txt",31L,"SUCCEEDED","bytes=4",false);
            assertThrows(FortressException.class,()->a.upload("测试.txt",0,InputStream.nullInputStream(),()->{}));
            assertThrows(FortressException.class,()->a.upload("quota.txt",5,new ByteArrayInputStream(new byte[5]),()->{}));
            assertThrows(EOFException.class,()->a.upload("partial",3,InputStream.nullInputStream(),()->{}));
            assertEquals(2,a.list().size());
            for(String name:new String[]{"../test","..","x/y","dir\\test","C:evil","bad.ExE","test.dll ",". ","NUL.txt"})
                assertThrows(FortressException.class,()->a.upload(name,0,InputStream.nullInputStream(),()->{}));
            config.setFileTransferDownloadEnabled(false);
            assertThrows(FortressException.class,()->a.download("remote.txt",entry->copy,()->{}));
            Files.createDirectories(Path.of(a.directory(),"nested","deeper"));
        }
        try(var paths=Files.list(root)) { assertEquals(0,paths.count()); }
    }
}
