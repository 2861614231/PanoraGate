package com.panora.gate.fortress.rules;

import com.panora.gate.fortress.mapper.FortressRuleMapper;
import com.panora.gate.fortress.rules.RuleModels.CommandApproval;
import com.panora.gate.fortress.rules.RuleModels.PendingCommandApproval;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.SshModels.Grant;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CommandApprovalServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-16T04:00:00Z");
    private final FortressRuleMapper mapper = mock(FortressRuleMapper.class);
    private final FortressRuleService rules = mock(FortressRuleService.class);
    private final CommandApprovalService service = new CommandApprovalService(mapper, rules, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void sshCreatesPendingApprovalAndDoesNotExecuteCommand() {
        Grant grant = grant();
        CommandRuleDecision decision = approvalDecision();
        when(rules.auditors(decision.getRuleContent())).thenReturn(List.of(2L));
        when(rules.currentRuleRevision(7L, "ssh")).thenReturn("revision-1");
        when(mapper.commandApprovalForKey(anyString(), eq(NOW))).thenReturn(null);
        when(mapper.insertCommandApproval(any())).thenAnswer(invocation -> 1);

        CommandRuleDecision result = service.ssh(7L, "operator", "session-1", grant, "sudo systemctl restart app", decision);

        assertEquals(CommandRuleDecision.Outcome.DENY, result.getOutcome());
        verify(mapper).insertCommandApproval(any(CommandApproval.class));
    }

    @Test
    void approvedSshRequestIsConsumedExactlyOnce() {
        Grant grant = grant();
        CommandRuleDecision decision = approvalDecision();
        CommandApproval approved = approval("approval-1", "APPROVED");
        when(rules.auditors(decision.getRuleContent())).thenReturn(List.of(2L));
        when(rules.currentRuleRevision(7L, "ssh")).thenReturn("revision-1");
        when(mapper.commandApprovalForKey(anyString(), eq(NOW))).thenReturn(approved);
        when(mapper.consumeCommandApproval(eq("approval-1"), anyString(), eq(7L), eq("session-1"), eq(NOW))).thenReturn(1);

        assertTrue(service.ssh(7L, "operator", "session-1", grant, "sudo systemctl restart app", decision).isAllowed());
        verify(mapper).consumeCommandApproval(eq("approval-1"), anyString(), eq(7L), eq("session-1"), eq(NOW));
    }

    @Test
    void consumedApprovalCannotBeReplayed() {
        Grant grant = grant();
        CommandRuleDecision decision = approvalDecision();
        CommandApproval approved = approval("approval-1", "APPROVED");
        when(rules.auditors(decision.getRuleContent())).thenReturn(List.of(2L));
        when(rules.currentRuleRevision(7L, "ssh")).thenReturn("revision-1");
        when(mapper.commandApprovalForKey(anyString(), eq(NOW))).thenReturn(approved);
        when(mapper.consumeCommandApproval(anyString(), anyString(), eq(7L), eq("session-1"), eq(NOW))).thenReturn(0);

        assertThrows(FortressException.class, () -> service.ssh(7L, "operator", "session-1", grant, "sudo systemctl restart app", decision));
    }

    @Test
    void revokedReviewerIsFilteredFromApprovalListAndCannotDecide() {
        CommandApproval pending = approval("approval-1", "PENDING");
        when(mapper.commandApprovalsForReviewer(2L, NOW)).thenReturn(List.of(pending));
        when(rules.authorizedTarget(7L, "endpoint-1", "ip-1", "account-1")).thenReturn(true);
        when(rules.isCurrentCommandReviewer(7L, "ssh", "sudo systemctl restart app", "sensitive", 2L)).thenReturn(false);

        assertTrue(service.forReviewer(2L, false).isEmpty());
        assertThrows(FortressException.class, () -> service.decide("approval-1", 2L, true, false));
    }

    @Test
    void expiredApprovalCannotBeConsumed() {
        Grant grant = grant();
        CommandRuleDecision decision = approvalDecision();
        CommandApproval expired = approval("approval-1", "APPROVED");
        expired.setExpiresAt(NOW.minusSeconds(1));
        when(rules.auditors(decision.getRuleContent())).thenReturn(List.of(2L));
        when(rules.currentRuleRevision(7L, "ssh")).thenReturn("revision-1");
        when(mapper.commandApprovalForKey(anyString(), eq(NOW))).thenReturn(expired);

        assertThrows(FortressException.class, () -> service.ssh(7L, "operator", "session-1", grant, "sudo systemctl restart app", decision));
    }

    private static CommandRuleDecision approvalDecision() {
        return CommandRuleDecision.approvalRequired("approval required", "sensitive", "{\"auditorIds\":[2],\"timeoutMinutes\":10}");
    }

    private static CommandApproval approval(String id, String status) {
        CommandApproval a = new CommandApproval();
        a.setId(id);
        a.setStatus(status);
        a.setApplicantId(7L);
        a.setSessionId("session-1");
        a.setEndpointId("endpoint-1");
        a.setAssetIpId("ip-1");
        a.setAccountId("account-1");
        a.setProtocol("ssh");
        a.setCommandText("sudo systemctl restart app");
        a.setRuleName("sensitive");
        a.setExpiresAt(NOW.plusSeconds(600));
        return a;
    }

    private static Grant grant() {
        AuthorizedConnectionTarget target = new AuthorizedConnectionTarget();
        target.setFortressEndpointId("endpoint-1");
        target.setFortressAssetIpId("ip-1");
        target.setAssetName("server");
        target.setIpAddress("192.0.2.10");
        target.setPort(22);
        target.setProtocol("ssh");
        return new Grant(7L, "account-1", "root", target, "fingerprint", 1L, "credential-1");
    }
}
