package com.panora.gate.fortress.ssh;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.apache.sshd.sftp.client.SftpClient;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SftpFilesTest {
    @TempDir Path temp;
    @Test void symlinkInAnAncestorStopsReadsAndWritesBeforeOpeningAHandle() throws Exception {
        var client=mock(SftpClient.class);
        var directory=mock(SftpClient.Attributes.class);
        var link=mock(SftpClient.Attributes.class);
        when(directory.isDirectory()).thenReturn(true);
        when(link.isSymbolicLink()).thenReturn(true);
        when(client.lstat("/")).thenReturn(directory);
        when(client.lstat("/srv")).thenReturn(directory);
        when(client.lstat("/srv/link")).thenReturn(link);
        var files=new SftpFiles(client);
        assertThrows(SftpFiles.UnsafePath.class,()->files.download("/srv/link/file"));
        assertThrows(SftpFiles.UnsafePath.class,()->files.upload("/srv/link/file",false,out->fail(),()->fail()));
        verify(client,never()).lstat("/srv/link/file");
        verify(client,never()).read("/srv/link/file");
    }
    @Test void pinnedFilesOnlyConnectionAndSafePublication() throws Exception {
        var root=Files.createDirectory(temp.resolve("root"));
        var keys=new SimpleGeneratorHostKeyProvider(temp.resolve("key"));
        var pin=KeyUtils.getFingerPrint(keys.loadKeys(null).iterator().next().getPublic());
        var auth=new AtomicInteger();
        try(var server=SshServer.setUpDefaultServer()) {
            server.setHost("127.0.0.1"); server.setPort(0);
            server.setKeyPairProvider(keys);
            server.setPasswordAuthenticator((user,password,session)->{auth.incrementAndGet();return true;});
            server.setFileSystemFactory(new VirtualFileSystemFactory(root));
            server.setSubsystemFactories(List.of(new SftpSubsystemFactory.Builder().build()));
            server.start();
            assertThrows(IOException.class,()->SshConnection.connect("127.0.0.1",server.getPort(),"user","test","wrong"));
            assertEquals(0,auth.get());
            try(var connection=SshConnection.connect("127.0.0.1",server.getPort(),"user","test",pin)) {
                try(var files=connection.files()) {
                    files.mkdir("/docs");
                    var data=new byte[300000]; new Random(123).nextBytes(data);
                    files.upload("/docs/报告.bin",false,out->out.write(data),()->{});
                    assertEquals(data.length,files.size("/docs/报告.bin"));
                    assertEquals(1,files.list("/docs",path->true).size());
                    assertTrue(files.list("/docs",path->false).isEmpty());
                    assertThrows(SftpFiles.Conflict.class,()->files.upload("/docs/报告.bin",false,out->{},()->{}));
                    assertThrows(IllegalStateException.class,()->files.upload("/docs/报告.bin",true,out->out.write(1),()->{throw new IllegalStateException();}));
                    try(var in=files.download("/docs/报告.bin")) {assertArrayEquals(data,in.readAllBytes());}
                    try(var children=Files.list(root.resolve("docs"))) {assertEquals(1,children.count());}
                    files.rename("/docs/报告.bin","/docs/done");
                    files.delete("/docs/done"); files.delete("/docs");
                }
                try(var again=connection.files()) {assertTrue(again.list("/",path->true).isEmpty());}
                assertEquals(1,auth.get());
            }
        }
    }
}
