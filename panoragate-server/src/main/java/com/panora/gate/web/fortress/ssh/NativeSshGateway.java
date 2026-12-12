package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.*;
import com.panora.gate.fortress.ssh.SshModels.ConnectRequest;
import com.panora.gate.common.core.domain.model.LoginUser;
import jakarta.annotation.*;
import java.nio.file.Path;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.DependsOn;

/** Single-process composition: protocol module has no dependency on core or platform identity. */
@Component
@DependsOn("credentialKeyGuard")
public class NativeSshGateway {
    public record Issued(String credential,String username,String host,int port,String fingerprint,int expiresInSeconds) {
        @Override public String toString() {return "NativeSshCredential[redacted]";}
    }
    private final NativeSshTokens tokens;
    private final SshSessions sessions;
    private final boolean enabled;
    private final String bindHost,advertisedHost,keyFile,publicFiles;
    private final int port,advertisedPort;
    private volatile NativeSshServer server;
    private String fingerprint;
    public NativeSshGateway(NativeSshTokens tokens,SshSessions sessions,
            @Value("${panoragate.ssh.native.enabled:false}") boolean enabled,
            @Value("${panoragate.ssh.native.bind-host:127.0.0.1}") String bindHost,
            @Value("${panoragate.ssh.native.port:2222}") int port,
            @Value("${panoragate.ssh.native.advertised-host:}") String advertisedHost,
            @Value("${panoragate.ssh.native.advertised-port:2222}") int advertisedPort,
            @Value("${panoragate.ssh.native.host-key:./keys/ssh_host_ecdsa_key}") String keyFile,
            @Value("${ruoyi.profile:./data}") String publicFiles) {
        this.tokens=tokens;this.sessions=sessions;this.enabled=enabled;this.bindHost=bindHost;this.port=port;
        this.advertisedHost=advertisedHost;this.advertisedPort=advertisedPort;this.keyFile=keyFile;this.publicFiles=publicFiles;
    }
    @PostConstruct public void start() throws Exception {
        if(!enabled)return;
        if(!advertisedHost.matches("[A-Za-z0-9][A-Za-z0-9.:-]{0,252}") || advertisedPort<1 || advertisedPort>65535 || port<0 || port>65535)
            throw new IllegalArgumentException("Native SSH advertised host and port are required");
        Path key=Path.of(keyFile).toAbsolutePath().normalize(),publicRoot=Path.of(publicFiles).toAbsolutePath().normalize();
        if(key.startsWith(publicRoot))throw new IllegalArgumentException("Native SSH host key must be outside public file storage");
        var pair=NativeHostKey.load(key);fingerprint=KeyUtils.getFingerPrint(pair.getPublic());
        var listener=new NativeSshServer(bindHost,port,pair,secret->{
            var auth=tokens.consume(secret);
            return (transport,peer,columns,rows)->sessions.register(transport,tokens.open(auth,peer,columns,rows));
        });
        try {listener.start();server=listener;}
        catch(Exception ex) {listener.close();throw ex;}
    }
    public Issued issue(LoginUser login,ConnectRequest request,String origin) {
        if(server==null)throw new FortressException(409,"原生 SSH 入口未启用");
        var issued=tokens.issue(login,request,origin);
        return new Issued(issued.credential(),"panoragate",advertisedHost,advertisedPort,fingerprint,issued.expiresInSeconds());
    }
    public int boundPort() {if(server==null)throw new IllegalStateException("Native SSH disabled");return server.port();}
    @PreDestroy public void stop() throws Exception {var current=server;server=null;if(current!=null)current.close();}
}
