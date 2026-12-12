package com.panora.gate.fortress.desktop;

import com.panora.gate.fortress.spi.*;
import org.springframework.stereotype.Component;
import java.time.Instant;

/** Discrete protocol metadata uses the existing MySQL desktop audit, without clipboard text. */
@Component
public final class DesktopProtocolAuditSink implements ProtocolAuditSink {
    private final DesktopAuditService audit;
    public DesktopProtocolAuditSink(DesktopAuditService audit){this.audit=audit;}
    private String protocol(Long user,String id,String value){
        var session=audit.requireSession(id,user,false);
        if(value==null||!value.toLowerCase(java.util.Locale.ROOT).startsWith(session.getProtocol()))throw new AuditPersistenceException("Invalid desktop audit protocol");
        return session.getProtocol();
    }
    private static String metadata(String protocol) {
        return protocol!=null && protocol.matches("(RDP|VNC)-CLIPBOARD-(UPLOAD|DOWNLOAD|BLOCKED)") ? protocol : "PROTOCOL_METADATA";
    }
    @Override public AuditReceipt auditAttempt(Long user,String id,String p,String command){
        long event=audit.attempt(id,protocol(user,id,p),metadata(p));
        return new AuditReceipt(event,id,Instant.now().toString(),AuditEventPhase.ATTEMPT);
    }
    @Override public AuditReceipt auditAttemptWithOffset(Long u,String s,String p,String c,Long t){return auditAttempt(u,s,p,c);}
    @Override public AuditReceipt auditCommand(Long u,String s,String p,String c,String r){
        var receipt=auditAttempt(u,s,p,c);return auditResult(receipt.eventId(),u,s,p,c,AuditEventOutcome.SUCCEEDED,r);
    }
    @Override public AuditReceipt auditCommand(Long u,String s,String p,String c,String r,Long command){return auditCommand(u,s,p,c,r);}
    @Override public AuditReceipt auditCommandWithOffset(Long u,String s,String p,String c,String r,Long t){return auditCommand(u,s,p,c,r);}
    @Override public AuditReceipt auditCommandWithOffset(Long u,String s,String p,String c,String r,Long t,Long command){return auditCommand(u,s,p,c,r);}
    @Override public AuditReceipt auditResult(long event,Long user,String id,String p,String command,AuditEventOutcome outcome,String reply){
        audit.result(id,protocol(user,id,p),metadata(p),event,p.endsWith("-BLOCKED") ? "DENIED" : outcome.name(),"",false);
        return new AuditReceipt(event,id,Instant.now().toString(),AuditEventPhase.RESULT);
    }
    @Override public AuditReceipt auditResultWithOffset(long e,Long u,String s,String p,String c,AuditEventOutcome o,String r,Long t){return auditResult(e,u,s,p,c,o,r);}
    @Override public void auditOutput(String id,String output){throw new AuditPersistenceException("Desktop output requires a durable journal");}
}
