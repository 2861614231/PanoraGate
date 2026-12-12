package com.panora.gate.fortress.rules;

import com.panora.gate.fortress.mapper.FortressRuleMapper;
import com.panora.gate.fortress.rules.RuleModels.*;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.SshModels.Grant;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One-use, reviewer-scoped command approvals shared by SSH and database sessions. */
@Service
public class CommandApprovalService {
    private final FortressRuleMapper mapper;
    private final FortressRuleService rules;
    private final Clock clock;
    @Autowired
    public CommandApprovalService(FortressRuleMapper mapper,FortressRuleService rules){this(mapper,rules,Clock.systemUTC());}
    CommandApprovalService(FortressRuleMapper mapper,FortressRuleService rules,Clock clock){this.mapper=mapper;this.rules=rules;this.clock=clock;}

    public CommandRuleDecision ssh(Long userId,String applicant,String sessionId,Grant grant,String command,CommandRuleDecision decision){
        if(!decision.isApprovalRequired())return decision;
        var result=authorize(userId,applicant,sessionId,grant.target().getFortressEndpointId(),grant.target().getFortressAssetIpId(),grant.accountId(),grant.target().getAssetName(),grant.target().getIpAddress(),grant.accountName(),"ssh",command,decision.getRuleName(),decision.getRuleContent(),null,true);
        return result==null?CommandRuleDecision.allow():CommandRuleDecision.deny(result.status()+" 命令审批单 "+result.id()+"，审批通过后请重新提交此命令",decision.getRuleName());
    }

    public PendingCommandApproval database(Long userId,String applicant,String sessionId,
            com.panora.gate.fortress.database.DatabaseModels.Grant grant,String command,
            CommandRuleDecision decision,String approvalId){
        if(!decision.isApprovalRequired())return null;
        return authorize(userId,applicant,sessionId,grant.target().getFortressEndpointId(),grant.target().getFortressAssetIpId(),grant.accountId(),grant.target().getAssetName(),grant.target().getIpAddress(),grant.accountName(),grant.target().getProtocol(),command,decision.getRuleName(),decision.getRuleContent(),approvalId,false);
    }

    @Transactional public synchronized PendingCommandApproval authorize(Long user,String applicant,String session,
            String endpoint,String ip,String account,String assetName,String host,String accountName,String protocol,
            String command,String ruleName,String content,String approvalId,boolean autoResume){
        List<Long> auditors=rules.auditors(content);if(auditors.size()>50)throw FortressException.invalid("审批审核人数量超过限制");
        String revision=rules.currentRuleRevision(user,protocol);String key=fingerprint(user,session,endpoint,ip,account,protocol,command,ruleName,revision);Instant now=clock.instant();
        CommandApproval existing=approvalId==null?mapper.commandApprovalForKey(key,now):mapper.commandApprovalByIdAndKey(approvalId,key);
        if(approvalId!=null){
            if(existing==null||!approvalId.equals(existing.getId())||!"APPROVED".equals(existing.getStatus())||mapper.consumeCommandApproval(approvalId,key,user,session,now)!=1)throw FortressException.denied();
            return null;
        }
        if(existing!=null){
            if("APPROVED".equals(existing.getStatus())&&autoResume){if(mapper.consumeCommandApproval(existing.getId(),key,user,session,now)!=1)throw FortressException.denied();return null;}
            return pending(existing);
        }
        String reason=command.length()>220?command.substring(0,220):command;
        CommandApproval a=new CommandApproval();a.setId(UUID.randomUUID().toString());a.setApplicantId(user);a.setApplicantName(safe(applicant));a.setReviewerIds(auditors.stream().map(String::valueOf).reduce((x,y)->x+","+y).orElseThrow());a.setSessionId(session);a.setEndpointId(endpoint);a.setAssetIpId(ip);a.setAccountId(account);a.setAssetName(assetName);a.setHostAddress(host);a.setAccountName(accountName);a.setProtocol(protocol);a.setCommandText(command);a.setRuleName(ruleName);a.setRuleRevision(revision);a.setReason(reason);a.setExpiresAt(now.plusSeconds(600));mapper.insertCommandApproval(a);
        return pending(a);
    }
    public List<CommandApproval> forReviewer(Long reviewer,boolean admin){var rows=admin?mapper.commandApprovalsForAdmin(clock.instant()):mapper.commandApprovalsForReviewer(reviewer,clock.instant());return rows.stream().filter(a->rules.authorizedTarget(a.getApplicantId(),a.getEndpointId(),a.getAssetIpId(),a.getAccountId())&&(admin||rules.isCurrentCommandReviewer(a.getApplicantId(),a.getProtocol(),a.getCommandText(),a.getRuleName(),reviewer))).toList();}
    public List<CommandApproval> forApplicant(Long applicant){return mapper.commandApprovalsForApplicant(applicant);}
    @Transactional public void decide(String id,Long reviewer,boolean approved,boolean admin){var a=mapper.commandApproval(id);if(a==null)throw FortressException.missing();if(a.getApplicantId().equals(reviewer)||!rules.authorizedTarget(a.getApplicantId(),a.getEndpointId(),a.getAssetIpId(),a.getAccountId())||!admin&&!rules.isCurrentCommandReviewer(a.getApplicantId(),a.getProtocol(),a.getCommandText(),a.getRuleName(),reviewer))throw FortressException.denied();if(mapper.decideCommandApproval(id,reviewer,approved?"APPROVED":"REJECTED",clock.instant())!=1)throw new FortressException(409,"审批已处理或已过期");}
    private PendingCommandApproval pending(CommandApproval a){return new PendingCommandApproval(a.getId(),a.getStatus(),a.getExpiresAt(),a.getRuleName());}
    private String safe(String s){return s==null?"":s.length()>64?s.substring(0,64):s;}
    private String fingerprint(Object... values){try{var digest=MessageDigest.getInstance("SHA-256");for(Object value:values){byte[] b=Objects.toString(value,"").getBytes(StandardCharsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());digest.update(b);}return HexFormat.of().formatHex(digest.digest());}catch(Exception e){throw new IllegalStateException(e);}}
}
