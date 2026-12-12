package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.account.*;
import com.panora.gate.fortress.mapper.SftpAuditMapper;
import com.panora.gate.fortress.mapper.SftpAuditMapper.Event;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.*;
import com.panora.gate.fortress.ssh.SftpPolicy.Action;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SftpSessionTest {
    @TempDir Path temp;
    @Test void standaloneUsesNoShellBindsLoginAndRechecksEveryTransfer() throws Exception {
        var access=mock(SshAccessService.class);
        var audit=mock(SshAuditService.class);
        var recorder=mock(LocalSessionRecorder.class);
        var sessions=new SshSessions(access,mock(ManagedCredentialService.class),audit,recorder,mock(SshLoginSessions.class));
        var events=mock(SftpAuditMapper.class);
        var history=new ArrayList<Event>();
        when(events.start(any())).thenAnswer(call->{ Event e=call.getArgument(0); history.add(e); e.setId((long)history.size()); return 1; });
        when(events.finish(any())).thenReturn(1);
        var operations=new SftpOperations(access,events);
        operations.globalLimit=3; operations.perSession=1; operations.perUser=2; operations.maxBytes=4096;
        var root=Files.createDirectory(temp.resolve("root"));
        try(var server=SshServer.setUpDefaultServer()) {
            var keys=new SimpleGeneratorHostKeyProvider(temp.resolve("key"));
            String pin=KeyUtils.getFingerPrint(keys.loadKeys(null).iterator().next().getPublic());
            server.setHost("127.0.0.1"); server.setPort(0); server.setKeyPairProvider(keys);
            server.setPasswordAuthenticator((user,password,session)->password.equals("fixture"));
            server.setFileSystemFactory(new VirtualFileSystemFactory(root));
            server.setSubsystemFactories(List.of(new SftpSubsystemFactory.Builder().build()));
            server.start();
            var target=new AuthorizedConnectionTarget();target.setIpAddress("127.0.0.1");target.setPort(server.getPort());
            var grant=new SshModels.Grant(2L,"manual","test",target,pin,1);
            var request=new SshModels.ConnectRequest("endpoint","ip",null,"approval",80,24,new ManualLogin("test","fixture",null),null,true);
            var handshake=new SshTickets.Handshake(grant,"login","http://localhost","127.0.0.1",request,Instant.now().plusSeconds(30));
            var policy=SftpPolicy.update(1L,7L,new SftpPolicy.Write("/",Set.of(Action.LIST,Action.UPLOAD,Action.DOWNLOAD),List.of()));
            when(access.fileGrants(grant)).thenReturn(List.of(policy));
            var socket=mock(WebSocketSession.class);
            when(socket.isOpen()).thenReturn(true);when(socket.getId()).thenReturn("socket");
            var ready=new CompletableFuture<String>();
            doAnswer(call->{
                if(call.getArgument(0) instanceof TextMessage message) {
                    var json=tools.jackson.databind.json.JsonMapper.builder().build().readTree(message.getPayload());
                    if(json.has("sessionId")) ready.complete(json.get("sessionId").asString());
                }
                return null;
            }).when(socket).sendMessage(any());
            sessions.register(socket,handshake);
            var id=ready.get(10,TimeUnit.SECONDS);
            verify(audit).create(id,grant,"127.0.0.1","WEB_SFTP");
            verify(access,times(1)).checkApproval(grant,"approval",true);
            verifyNoInteractions(recorder);
            assertThrows(FortressException.class,()->sessions.files(id,3L,"login","127.0.0.1"));
            assertThrows(FortressException.class,()->sessions.files(id,2L,"other-login","127.0.0.1"));
            assertThrows(FortressException.class,()->sessions.files(id,2L,"login","192.0.2.1"));
            var s=sessions.files(id,2L,"login","127.0.0.1");
            var upload=new SftpOperations.Request(7,Action.UPLOAD,"/sample",null,3L,false);
            var t=operations.prepare(id,s,upload);
            assertEquals(429,assertThrows(FortressException.class,()->operations.prepare(id,s,upload)).status());
            byte[] bytes={0,1,-1};
            operations.stream(id,t.id(),new ByteArrayInputStream(bytes),null);
            assertArrayEquals(bytes,Files.readAllBytes(root.resolve("sample")));
            assertThrows(FortressException.class,()->operations.stream(id,t.id(),new ByteArrayInputStream(bytes),null));
            var download=new SftpOperations.Request(7,Action.DOWNLOAD,"/sample",null,null,null);
            var readTicket=operations.prepare(id,s,download);
            var response=new MockHttpServletResponse();
            operations.stream(id,readTicket.id(),null,response);
            assertArrayEquals(bytes,response.getContentAsByteArray());
            assertEquals(64,history.getLast().getSha256().length());
            assertEquals(history.getFirst().getSha256(),history.getLast().getSha256());
            var cancelled=operations.prepare(id,s,download);
            operations.cancel(id,cancelled.id());
            assertEquals("CANCELLED",history.getLast().getStatus());
            var oversized=new SftpOperations.Request(7,Action.UPLOAD,"/large",null,4097L,false);
            assertEquals(413,assertThrows(FortressException.class,()->operations.prepare(id,s,oversized)).status());
            var interrupted=new SftpOperations.Request(7,Action.UPLOAD,"/unfinished",null,3L,false);
            var inFlight=operations.prepare(id,s,interrupted);
            var input=new ByteArrayInputStream(bytes) {
                @Override public int read(byte[] b,int off,int len) {
                    operations.cancel(id,inFlight.id());
                    return super.read(b,off,len);
                }
            };
            assertThrows(FortressException.class,()->operations.stream(id,inFlight.id(),input,null));
            assertEquals("CANCELLED",history.getLast().getStatus());
            assertFalse(Files.exists(root.resolve("unfinished")));
            try(var listing=Files.list(root)) {assertEquals(1,listing.count());}
            var pending=operations.prepare(id,s,download);
            when(access.fileGrants(grant)).thenReturn(List.of());
            assertThrows(FortressException.class,()->operations.stream(id,pending.id(),null,new MockHttpServletResponse()));
            assertEquals("DENIED",history.getLast().getStatus());
            sessions.terminate(id,2L,false);
            assertThrows(FortressException.class,()->sessions.files(id,2L,"login","127.0.0.1"));
            verifyNoInteractions(recorder);
        } finally { sessions.shutdown(); }
    }
}
