package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.service.FortressException;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeSshGatewayTest {
    NativeSshTokens tokens=mock(NativeSshTokens.class);
    SshSessions sessions=mock(SshSessions.class);
    @Test void disabledGatewayNeverLoadsKeysOrIssuesCredentials() throws Exception {
        var gateway=new NativeSshGateway(tokens,sessions,false,"127.0.0.1",2222,"",2222,"missing","./data");gateway.start();
        assertThrows(FortressException.class,()->gateway.issue(null,null,null));verifyNoInteractions(tokens,sessions);gateway.stop();
    }
    @Test void enablingWithoutKeyFailsWithoutGeneratingOne() throws Exception {
        Files.createDirectories(Path.of("target","test-native"));var missing=Files.createTempDirectory(Path.of("target","test-native"),"missing-").resolve("key");
        var gateway=new NativeSshGateway(tokens,sessions,true,"127.0.0.1",0,"localhost",2222,missing.toString(),"./data");
        assertThrows(Exception.class,gateway::start);assertFalse(Files.exists(missing));verifyNoInteractions(tokens,sessions);
    }
    @Test void keyCannotBePlacedInsidePlatformFileStorage() {
        var gateway=new NativeSshGateway(tokens,sessions,true,"127.0.0.1",0,"localhost",2222,"./data/ssh.key","./data");
        assertThrows(IllegalArgumentException.class,gateway::start);verifyNoInteractions(tokens,sessions);
    }
    @Test void advertisedEndpointRejectsShellMetacharactersAndMissingHost() {
        for(String host:new String[]{"","-unsafe","localhost;echo unsafe","host name","host/path"}) {
            var gateway=new NativeSshGateway(tokens,sessions,true,"127.0.0.1",0,host,2222,"missing","./data");assertThrows(IllegalArgumentException.class,gateway::start);
        }
    }
}
