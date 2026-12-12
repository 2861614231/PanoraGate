package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.account.*;
import com.panora.gate.fortress.desktop.*;
import com.panora.gate.fortress.desktop.DesktopModels.*;
import com.panora.gate.fortress.protocol.rdp.FreeRdpSessionRuntimeFactory;
import com.panora.gate.fortress.protocol.vnc.VernacularSessionRuntimeFactory;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.*;
import com.panora.gate.fortress.spi.desktop.*;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import com.panora.gate.web.fortress.ssh.SshLoginSessions;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.web.socket.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DesktopSessionsTest {
    FreeRdpSessionRuntimeFactory rdp=mock(FreeRdpSessionRuntimeFactory.class);
    VernacularSessionRuntimeFactory vnc=mock(VernacularSessionRuntimeFactory.class);
    DesktopAccessService access=mock(DesktopAccessService.class);
    DesktopAuditService audit=mock(DesktopAuditService.class);
    ManagedCredentialService credentials=mock(ManagedCredentialService.class);
    LocalDesktopRecordings recordings=mock(LocalDesktopRecordings.class);
    SshLoginSessions logins=mock(SshLoginSessions.class);
    DesktopSessions sessions;
    Grant grant;
    DesktopTickets.Handshake auth;
    WebSocketSession socket;
    volatile Fake runtime;
    DesktopClientChannel protocolChannel;
    @BeforeEach void setup() {
        sessions=new DesktopSessions(rdp,vnc,access,audit,credentials,recordings,logins,new com.panora.gate.fortress.protocol.rdp.RdpProperties());
        var target=new AuthorizedConnectionTarget();target.setFortressEndpointId("endpoint");target.setFortressAssetIpId("ip");target.setProtocol("rdp");target.setIpAddress("127.0.0.1");target.setPort(3389);target.setAssetName("synthetic");
        grant=new Grant(2L,"account","operator",target,"synthetic-version",1);
        auth=new DesktopTickets.Handshake(grant,"server-login","http://localhost:5173","127.0.0.1",new ConnectRequest("endpoint","ip","account",null,1280,720),Instant.now().plusSeconds(30));
        socket=mock(WebSocketSession.class);when(socket.getId()).thenReturn(UUID.randomUUID().toString());when(socket.isOpen()).thenReturn(true);
        var resolved=mock(ResolvedCredential.class);when(resolved.username()).thenReturn("operator");when(resolved.password()).thenReturn("synthetic-secret");when(resolved.params()).thenReturn(AccountParams.empty());
        when(credentials.resolve(any(),isNull())).thenReturn(resolved);
        when(rdp.create(anyString(),any(),anyLong(),any(),any(),any())).thenAnswer(call->{protocolChannel=call.getArgument(4);runtime=new Fake(call.getArgument(0),call.getArgument(5));return runtime;});
    }
    @AfterEach void shutdown(){sessions.shutdown();}
    void open() throws Exception {sessions.register(socket,auth);await(()->runtime!=null && runtime.started.getCount()==0);}
    static void await(java.util.function.BooleanSupplier condition) throws Exception {long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(10);assertTrue(condition.getAsBoolean());}
    @Test void auditAndRecordingPrecedeTargetConnectionAndNeverLogKeyText() throws Exception {
        open();var order=inOrder(audit,recordings,credentials,rdp);
        order.verify(audit).create(anyString(),eq(grant),eq("127.0.0.1"));order.verify(recordings).reserveNative(anyString(),eq("rdp"));order.verify(credentials).resolve(any(),isNull());order.verify(rdp).create(anyString(),any(),eq(2L),any(),any(),any());
        sessions.message(socket,"{\"type\":\"key\",\"action\":\"down\",\"code\":\"KeyS\",\"key\":\"s\"}");assertEquals(1,runtime.inputs.size());
        sessions.disconnected(socket);await(()->runtime.stopped.getCount()==0);
        verify(audit,timeout(5000)).finish(runtime.id,false,"CLIENT_CLOSED");
        verify(audit).event(runtime.id,"rdp","INPUT_COUNT=1");verify(credentials).issue(2L,"endpoint","ip","account","rdp");
    }
    @Test void managedVncRootUsesTheServerCredentialAndOnlyReturnsAccountMetadata() throws Exception {
        var target=grant.target();target.setProtocol("vnc");target.setPort(5900);
        grant=new Grant(2L,"vnc-root","root",target,"synthetic-version",1);
        auth=new DesktopTickets.Handshake(grant,"server-login","http://localhost:5173","127.0.0.1",
                new ConnectRequest("endpoint","ip","vnc-root",null,1280,720),Instant.now().plusSeconds(30));
        var resolved=mock(ResolvedCredential.class);when(resolved.username()).thenReturn("root");
        when(resolved.password()).thenReturn("fixture-vnc-secret");when(resolved.params()).thenReturn(AccountParams.empty());
        when(credentials.resolve(any(),isNull())).thenReturn(resolved);
        when(vnc.create(anyString(),any(),eq(2L),any(),any(),any())).thenAnswer(call->{runtime=new Fake(call.getArgument(0),call.getArgument(5));return runtime;});
        open();
        var launch=org.mockito.ArgumentCaptor.forClass(DesktopLaunchRequest.class);
        verify(credentials).issue(2L,"endpoint","ip","vnc-root","vnc");
        verify(credentials).resolve(any(),isNull());
        verify(vnc).create(anyString(),isNull(),eq(2L),launch.capture(),any(),any());
        assertEquals("root",launch.getValue().getUsername());
        assertEquals("fixture-vnc-secret",launch.getValue().getPassword());
        var messages=org.mockito.ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(socket,atLeastOnce()).sendMessage(messages.capture());
        assertEquals(1,messages.getAllValues().size());
        var metadata=com.alibaba.fastjson2.JSON.parseObject((String)messages.getValue().getPayload());
        assertEquals(Map.of("type","session","sessionId",runtime.id,"protocol","vnc","accountName","root","manualLogin",false),metadata);
    }
    @Test void auditFailurePreventsCredentialResolutionAndAnyTargetConnection() throws Exception {
        doThrow(new AuditPersistenceException("synthetic")).when(audit).create(anyString(),any(),anyString());
        sessions.register(socket,auth);verify(socket,timeout(5000)).close(any());verifyNoInteractions(credentials);verify(rdp,never()).create(anyString(),any(),anyLong(),any(),any(),any());
    }
    @Test void recordingFailurePreventsConnection() throws Exception {
        doThrow(new AuditPersistenceException("synthetic")).when(recordings).reserveNative(anyString(),anyString());
        sessions.register(socket,auth);verify(audit,timeout(5000)).finish(anyString(),eq(true),eq("CONNECT_FAILED"));verifyNoInteractions(credentials);
    }
    @Test void registeredRdpRuntimeUsesGatewaySizedCompleteMessages() throws Exception {
        open();
        byte[] payload=new byte[200_003];
        for(int i=0;i<payload.length;i++)payload[i]=(byte)(i*17);
        protocolChannel.sendBinary(payload);
        var messages=org.mockito.ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(socket,atLeastOnce()).sendMessage(messages.capture());
        var restored=new java.io.ByteArrayOutputStream();int chunks=0;
        for(var message:messages.getAllValues())if(message instanceof BinaryMessage binary){
            chunks++;assertTrue(binary.isLast());assertTrue(binary.getPayloadLength()<=65_536);
            var bytes=binary.getPayload().duplicate();byte[] chunk=new byte[bytes.remaining()];bytes.get(chunk);restored.write(chunk);
        }
        assertEquals(4,chunks);assertArrayEquals(payload,restored.toByteArray());
        sessions.disconnected(socket);await(()->runtime.stopped.getCount()==0);
        assertThrows(java.io.IOException.class,()->protocolChannel.sendBinary(new byte[10]));
    }
    @Test void roleRevocationStopsOnlineRuntime() throws Exception {
        open();doThrow(FortressException.denied()).when(access).revalidate(grant);sessions.revalidate();
        verify(audit,timeout(5000)).finish(runtime.id,true,"ACCESS_RECORDING_OR_TIMEOUT");
    }
    @Test void explicitCloseStopsOnlyItsOwnRuntimeEvenIfGrantExpiredAndReopenGetsANewSession() throws Exception {
        open();
        var first=runtime;var firstSocket=socket;var firstChannel=protocolChannel;
        doThrow(FortressException.denied()).when(access).revalidate(grant);
        sessions.message(firstSocket,"{\"type\":\"close\"}");
        verify(firstSocket).close(CloseStatus.NORMAL);
        verify(audit,timeout(5000)).finish(first.id,false,"CLIENT_CLOSED");
        assertTrue(first.isStopped());assertFalse(firstChannel.isOpen());

        doNothing().when(access).revalidate(grant);
        socket=mock(WebSocketSession.class);when(socket.getId()).thenReturn(UUID.randomUUID().toString());when(socket.isOpen()).thenReturn(true);
        auth=new DesktopTickets.Handshake(grant,"server-login","http://localhost:5173","127.0.0.1",
                new ConnectRequest("endpoint","ip","account",null,1280,720),Instant.now().plusSeconds(30));
        runtime=null;open();
        assertNotEquals(first.id,runtime.id);
        sessions.message(firstSocket,"{\"type\":\"close\"}");
        assertFalse(runtime.isStopped());
        verify(rdp,times(2)).create(anyString(),any(),eq(2L),any(),any(),any());
    }
    @Test void webSocketCloseCallbackStopsTheRuntimeWithoutSendingAnotherCloseFrame() throws Exception {
        open();
        when(socket.isOpen()).thenReturn(false);
        new DesktopWebSocketConfiguration.TerminalHandler(sessions).afterConnectionClosed(socket,CloseStatus.NORMAL);
        verify(audit,timeout(5000)).finish(runtime.id,false,"CLIENT_CLOSED");
        assertTrue(runtime.isStopped());
        verify(socket,never()).close(any(CloseStatus.class));
    }
    @Test void sweeperStopsRuntimeWhenTransportIsClosedWithoutCallback() throws Exception {
        open();
        when(socket.isOpen()).thenReturn(false);
        sessions.revalidate();
        verify(audit,timeout(5000)).finish(runtime.id,false,"CLIENT_CLOSED");
        assertTrue(runtime.isStopped());
    }
    @Test void transportErrorStopsTheRuntimeAndClosesTheWebSocket() throws Exception {
        open();
        new DesktopWebSocketConfiguration.TerminalHandler(sessions).handleTransportError(socket,new java.io.IOException("fixture"));
        verify(socket).close(CloseStatus.NORMAL);
        verify(audit,timeout(5000)).finish(runtime.id,false,"CLIENT_CLOSED");
        assertTrue(runtime.isStopped());
    }
    @Test void exchangeRequiresBothGrantAndServerPolicyAndBindsHttpOwner(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        sessions.shutdown();
        var config=new com.panora.gate.fortress.protocol.rdp.RdpProperties();
        config.setClipboardEnabled(true);config.setClipboardUploadEnabled(true);
        config.setFileTransferDirectory(root.toString());config.setFileTransferEnabled(true);config.setFileTransferUploadEnabled(true);
        sessions=new DesktopSessions(rdp,vnc,access,audit,credentials,recordings,logins,config);
        grant=new Grant(2L,"account","operator",grant.target(),"version",1,false,new Exchange(true,false,true));
        auth=new DesktopTickets.Handshake(grant,"server-login","http://localhost:5173","127.0.0.1",new ConnectRequest("endpoint","ip","account",null,1280,720),Instant.now().plusSeconds(30));
        open();
        var request=org.mockito.ArgumentCaptor.forClass(DesktopLaunchRequest.class);
        verify(rdp).create(anyString(),any(),anyLong(),request.capture(),any(),any());
        assertTrue(request.getValue().isClipboardUpload()); assertFalse(request.getValue().isClipboardDownload());
        var drive=java.nio.file.Path.of(request.getValue().getTransferDirectory());
        assertTrue(java.nio.file.Files.isDirectory(drive));
        assertThrows(FortressException.class,()->sessions.drive(runtime.id,2L,"wrong-login","127.0.0.1"));
        assertThrows(FortressException.class,()->sessions.drive(runtime.id,3L,"server-login","127.0.0.1"));
        assertThrows(FortressException.class,()->sessions.drive(runtime.id,2L,"server-login","192.0.2.1"));
        assertEquals(drive.toString(),sessions.drive(runtime.id,2L,"server-login","127.0.0.1").drive().directory());
        sessions.message(socket,"""
            {"type":"clipboard","text":"中文文本","paste":true,"untrusted":123}
        """);
        assertEquals(1,runtime.inputs.size()); assertTrue(runtime.inputs.getFirst().contains("中文文本"));
        assertFalse(runtime.inputs.getFirst().contains("untrusted"));
        sessions.disconnected(socket);await(()->!java.nio.file.Files.exists(drive));
    }
    @Test void invalidInputClipboardAndFilesCannotBypassServerPolicy() throws Exception {
        open();sessions.message(socket,"{\"type\":\"clipboard\",\"text\":\"synthetic-sensitive-text\"}");
        verify(audit,timeout(5000)).finish(runtime.id,true,"ACCESS_OR_INPUT_REJECTED");assertTrue(runtime.inputs.isEmpty());
    }
    @Test void mediaOrProtocolFailureLeavesIncompleteRecordingAndClosesSession() throws Exception {
        open();runtime.failure=new IllegalStateException("synthetic");runtime.stop();
        verify(audit,timeout(5000)).finish(runtime.id,true,"PROTOCOL_OR_RECORDING_FAILED");verify(recordings).finish(runtime.id,true);
    }
    @Test void terminationUsesAuditOwnershipBeforeLookingUpOnlineSessions() throws Exception {
        doThrow(FortressException.denied()).when(audit).requireSession("foreign",3L,false);
        assertThrows(FortressException.class,()->sessions.terminate("foreign",3L,false));
    }
    @Test void decodeAcknowledgementsUseTheirOwnBudgetAndNeverCountAsUserActivity() throws Exception {
        open();
        for(int i=1;i<=400;i++)sessions.message(socket,"{\"type\":\"frame-ack\",\"frameId\":"+i+",\"totalFramesDecoded\":"+i+"}");
        assertEquals(400,runtime.inputs.size());
        sessions.message(socket,"{\"type\":\"mouse\",\"action\":\"move\",\"x\":5,\"y\":6,\"button\":0,\"buttons\":5}");
        assertEquals(401,runtime.inputs.size());assertTrue(runtime.inputs.getLast().contains("\"buttons\":5"));
        sessions.disconnected(socket);verify(audit,timeout(5000)).event(runtime.id,"rdp","INPUT_COUNT=1");
    }
    @Test void fractionalAcknowledgementsAreRejected() throws Exception {
        open();sessions.message(socket,"{\"type\":\"frame-ack\",\"frameId\":1.5,\"totalFramesDecoded\":1}");
        verify(audit,timeout(5000)).finish(runtime.id,true,"ACCESS_OR_INPUT_REJECTED");assertTrue(runtime.inputs.isEmpty());
    }
    @Test void vncAcknowledgementCannotEnterRdpRuntime() throws Exception {
        open();sessions.message(socket,"{\"type\":\"vnc-ack\",\"sequence\":\"3\"}");
        verify(audit,timeout(5000)).finish(runtime.id,true,"ACCESS_OR_INPUT_REJECTED");assertTrue(runtime.inputs.isEmpty());
    }
    static class Fake implements DesktopSessionRuntime {
        final String id;final DesktopSessionLifecycleListener listener;
        final CountDownLatch started=new CountDownLatch(1),stopped=new CountDownLatch(1);
        final List<String> inputs=new CopyOnWriteArrayList<>();volatile Throwable failure;
        Fake(String id,DesktopSessionLifecycleListener listener){this.id=id;this.listener=listener;}
        @Override public void run(){try{listener.onStarted(this);started.countDown();stopped.await();}catch(Throwable ex){failure=ex;}finally{listener.onTerminated(this,failure);}}
        @Override public void dispatch(String input){inputs.add(input);}
        @Override public void stop(){stopped.countDown();}
        @Override public boolean isStopped(){return stopped.getCount()==0;}
        @Override public String getSessionId(){return id;}
        @Override public Long getUserId(){return 2L;}
        @Override public Long getLogId(){return null;}
    }
}
