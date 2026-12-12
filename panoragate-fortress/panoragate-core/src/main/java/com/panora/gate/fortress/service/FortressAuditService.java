package com.panora.gate.fortress.service;

import com.panora.gate.fortress.mapper.FortressAuditMapper;
import com.panora.gate.fortress.spi.AuditEventPhase;
import com.panora.gate.fortress.spi.AuditPersistenceException;
import com.panora.gate.fortress.spi.AuditReceipt;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FortressAuditService {
    public enum Source { SSH, DATABASE, DESKTOP }
    public enum Phase { ATTEMPT, RESULT, RECORDED, BLOCKED, LIFECYCLE }

    private final FortressAuditMapper mapper;

    public FortressAuditService(FortressAuditMapper mapper) {
        this.mapper=mapper;
    }

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public AuditReceipt persist(Source source,Long owner,String sessionId,String protocol,String command,String reply,
                                Long timeOffset,Long attemptId,Phase phase,String outcome,String commandSource,
                                String contentType,boolean truncated) {
        var event=new FortressAuditEvent();
        event.setSessionId(sessionId);
        event.setAttemptId(attemptId);
        event.setPhase(phase.name());
        event.setProtocol(protocol);
        event.setCommandText(bound(command,16384));
        event.setReplyText(bound(reply,32768));
        event.setOutcome(outcome);
        event.setCommandSource(commandSource);
        event.setContentType(contentType);
        event.setContentTruncated(truncated || command!=null && command.length()>16384 || reply!=null && reply.length()>32768);
        event.setTimeOffset(timeOffset==null?0:Math.max(0,timeOffset));
        try {
            if(mapper.insertEvent(source.name(),owner,event)!=1 || event.getId()==null)
                throw new AuditPersistenceException("Audit event was not persisted");
        } catch(AuditPersistenceException ex) {
            throw ex;
        } catch(RuntimeException ex) {
            throw new AuditPersistenceException("Audit event persistence unavailable",ex);
        }
        var receiptPhase=switch(phase) {
            case ATTEMPT -> AuditEventPhase.ATTEMPT;
            case RESULT -> AuditEventPhase.RESULT;
            default -> AuditEventPhase.RECORDED;
        };
        long commandId=attemptId==null?event.getId():attemptId;
        return new AuditReceipt(commandId,event.getId().toString(),Instant.now().toString(),receiptPhase);
    }

    public List<FortressAuditEvent> events(Source source,String sessionId,long afterId) {
        return mapper.events(source.name(),sessionId,Math.max(0,afterId));
    }

    private static final int COMMAND_PAGE_SIZE=20;
    private static final int COMMAND_EVENT_LIMIT=200;
    private static final int COMMAND_OUTPUT_LIMIT=128*1024;

    public record CommandRow(String id,String commandText,String replyText,String phase,String outcome,
                             boolean contentTruncated,long timeOffset) { }
    public record CommandPage(List<CommandRow> items,boolean hasMore) { }

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CommandPage commands(Source source,String sessionId,long afterId) {
        var heads=mapper.commandHeads(source.name(),sessionId,Math.max(0,afterId),COMMAND_PAGE_SIZE+1);
        var items=heads.stream().limit(COMMAND_PAGE_SIZE).map(head -> {
            var events="ATTEMPT".equals(head.getPhase())
                    ?mapper.commandEvents(source.name(),sessionId,head.getId(),COMMAND_EVENT_LIMIT+1)
                    :List.<FortressAuditEvent>of();
            return mergeCommand(head,events);
        }).toList();
        return new CommandPage(items,heads.size()>COMMAND_PAGE_SIZE);
    }

    private static CommandRow mergeCommand(FortressAuditEvent head,List<FortressAuditEvent> events) {
        var ordered=new ArrayList<FortressAuditEvent>();
        ordered.add(head);
        ordered.addAll(events.stream().limit(COMMAND_EVENT_LIMIT).sorted(Comparator.comparing(FortressAuditEvent::getId)).toList());
        var output=new StringBuilder();
        var best=head;
        var status=head;
        boolean truncated=events.size()>COMMAND_EVENT_LIMIT;
        for(var event:ordered) {
            boolean result="RESULT".equals(event.getPhase());
            if(result)status=event;
            if(event.getCommandText()!=null && !event.getCommandText().isBlank()
                    && (sourceRank(event)>sourceRank(best) || result && sourceRank(event)==sourceRank(best)))best=event;
            truncated|=event.isContentTruncated();
            if(!"PROMPT".equals(event.getContentType()) && event.getReplyText()!=null) {
                int remaining=COMMAND_OUTPUT_LIMIT-output.length();
                if(event.getReplyText().length()>remaining)truncated=true;
                output.append(bound(event.getReplyText(),remaining));
            }
        }
        return new CommandRow(head.getId().toString(),best.getCommandText(),output.toString(),status.getPhase(),status.getOutcome(),
                truncated,head.getTimeOffset());
    }

    private static int sourceRank(FortressAuditEvent event) {
        String source=event.getCommandSource();
        if(source==null)return 0;
        return switch(source) {
            case "TERMINAL_ECHO" -> 3;
            case "SHELL_REPORT" -> 2;
            case "INPUT_BUFFER" -> 1;
            default -> 0;
        };
    }

    private static String bound(String value,int length) {
        if(value==null || length==0)return "";
        if(value.length()<=length)return value;
        int end=Character.isHighSurrogate(value.charAt(length-1))?length-1:length;
        return value.substring(0,end);
    }
}
