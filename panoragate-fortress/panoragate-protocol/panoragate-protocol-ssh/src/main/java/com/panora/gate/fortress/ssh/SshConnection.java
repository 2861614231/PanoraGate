package com.panora.gate.fortress.ssh;

import java.io.IOException;
import java.time.Duration;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.sftp.client.SftpClientFactory;

/** Authenticated transport. A files-only login never requests a PTY, shell or exec. */
public final class SshConnection implements AutoCloseable {
    private final SshClient client;
    final ClientSession session;
    private final boolean verified;

    private SshConnection(SshClient client,ClientSession session,boolean verified) {
        this.client=client; this.session=session; this.verified=verified;
    }
    public static SshConnection connect(String host,int port,String username,String password,String fingerprint) throws IOException {
        if(password==null || password.isEmpty()) throw new IOException("SSH connection prerequisites missing");
        var client=SshClient.setUpDefaultClient();
        org.apache.sshd.core.CoreModuleProperties.NIO_WORKERS.set(client,2);
        org.apache.sshd.core.CoreModuleProperties.HEARTBEAT_INTERVAL.set(client,Duration.ofSeconds(30));
        org.apache.sshd.core.CoreModuleProperties.HEARTBEAT_NO_REPLY_MAX.set(client,3);
        client.setServerKeyVerifier((connection,address,key) -> fingerprint == null ||
                fingerprint.equals(KeyUtils.getFingerPrint(BuiltinDigests.sha256,key)));
        client.setUserAuthFactories(java.util.List.of(org.apache.sshd.client.auth.password.UserAuthPasswordFactory.INSTANCE));
        client.setForwardingFilter(org.apache.sshd.server.forward.RejectAllForwardingFilter.INSTANCE);
        try {
            client.start();
            var session=client.connect(username,host,port).verify(Duration.ofSeconds(5)).getSession();
            session.addPasswordIdentity(password);
            try { session.auth().verify(Duration.ofSeconds(8)); }
            finally { session.removePasswordIdentity(password); }
            return new SshConnection(client,session,fingerprint!=null);
        } catch(Exception ex) {
            client.close(true);
            throw new IOException("SSH connection could not be established");
        }
    }
    public boolean isOpen() { return session.isOpen() && session.isAuthenticated(); }
    public SftpFiles files() throws IOException {
        if(!verified || !isOpen()) throw new IOException("Verified SSH session required");
        return new SftpFiles(SftpClientFactory.instance().createSftpClient(session));
    }
    @Override public void close() { session.close(true); client.close(true); }
}
