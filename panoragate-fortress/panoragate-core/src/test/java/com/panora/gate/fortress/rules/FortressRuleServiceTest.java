package com.panora.gate.fortress.rules;

import com.panora.gate.fortress.mapper.FortressRuleMapper;
import com.panora.gate.fortress.rules.RuleModels.Rule;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FortressRuleServiceTest {
    private final FortressRuleMapper mapper = mock(FortressRuleMapper.class);
    private final FortressRuleService service = new FortressRuleService(mapper,com.panora.gate.fortress.service.TestProtocols.registry());

    @Test
    void unconfirmedInputOnlyRequiresAConfirmedLineWhenCommandRulesApply() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("database-only", "COMMAND_BLACKLIST", "{\"protocols\":[\"mysql\"]}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of());
        assertTrue(service.checkUnconfirmed(2L,"ssh").isAllowed());

        when(mapper.enabledGlobalRules()).thenReturn(List.of(
                rule("ssh-approval", "COMMAND_APPROVAL", "{\"protocols\":[\"ssh\"]}")));
        assertEquals("ssh-approval",service.checkUnconfirmed(2L,"ssh").getRuleName());
        assertFalse(service.checkUnconfirmed(2L,"ssh").isAllowed());
    }

    @Test
    void blacklistWinsBeforeWhitelistAndApproval() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("black", "COMMAND_BLACKLIST", "{\"matchMode\":\"contains\",\"patterns\":[\"rm -rf\"],\"protocols\":[\"ssh\"]}"),
                rule("white", "COMMAND_WHITELIST", "{\"matchMode\":\"contains\",\"patterns\":[\"rm\"],\"protocols\":[\"ssh\"]}"),
                rule("approval", "COMMAND_APPROVAL", "{\"matchMode\":\"contains\",\"patterns\":[\"rm\"],\"protocols\":[\"ssh\"],\"auditorIds\":[1],\"timeoutMinutes\":10}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of());

        CommandRuleDecision result = service.checkCommand(2L, "ssh", "rm -rf /tmp/data");

        assertEquals(CommandRuleDecision.Outcome.DENY, result.getOutcome());
        assertEquals("black", result.getRuleName());
    }

    @Test
    void whitelistMissIsDeniedAndMatchingCommandIsAllowed() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("white", "COMMAND_WHITELIST", "{\"matchMode\":\"prefix\",\"patterns\":[\"show\"],\"protocols\":[\"mysql\"]}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of());

        assertEquals(CommandRuleDecision.Outcome.DENY, service.checkCommand(2L, "mysql", "select 1").getOutcome());
        assertTrue(service.checkCommand(2L, "mysql", "show databases").isAllowed());
    }

    @Test
    void globalBlacklistAndRoleApprovalAreBothApplied() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("role-approval", "COMMAND_APPROVAL", "{\"matchMode\":\"contains\",\"patterns\":[\"sudo\"],\"protocols\":[\"ssh\"],\"auditorIds\":[1],\"timeoutMinutes\":10}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of(
                rule("global-black", "COMMAND_BLACKLIST", "{\"matchMode\":\"contains\",\"patterns\":[\"DROP\"],\"protocols\":[\"mysql\"]}")));

        assertEquals(CommandRuleDecision.Outcome.DENY, service.checkCommand(2L, "mysql", "DROP TABLE audit_log").getOutcome());
        assertEquals(CommandRuleDecision.Outcome.REQUIRE_APPROVAL, service.checkCommand(2L, "ssh", "sudo systemctl restart app").getOutcome());
    }

    @Test
    void protocolScopePreventsRuleLeakAcrossEntries() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("ssh-black", "COMMAND_BLACKLIST", "{\"matchMode\":\"contains\",\"patterns\":[\"shutdown\"],\"protocols\":[\"ssh\"]}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of());

        assertTrue(service.checkCommand(2L, "mysql", "shutdown").isAllowed());
        assertEquals(CommandRuleDecision.Outcome.DENY, service.checkCommand(2L, "ssh", "shutdown now").getOutcome());
    }

    @Test
    void malformedRuleFailsClosed() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("broken", "COMMAND_BLACKLIST", "{\"matchMode\":\"regex\",\"patterns\":[\"[\"]}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of());

        CommandRuleDecision result = service.checkCommand(2L, "ssh", "echo safe");

        assertTrue(result.isErrorDeny());
    }

    @Test
    void disabledReviewerCannotApproveCurrentCommand() {
        when(mapper.rulesForUser(2L)).thenReturn(List.of(
                rule("approval", "COMMAND_APPROVAL", "{\"matchMode\":\"contains\",\"patterns\":[\"passwd\"],\"protocols\":[\"ssh\"],\"auditorIds\":[9],\"timeoutMinutes\":10}")));
        when(mapper.enabledGlobalRules()).thenReturn(List.of());
        when(mapper.activeUser(9L)).thenReturn(0);

        assertFalse(service.isCurrentCommandReviewer(2L, "ssh", "passwd", "approval", 9L));
    }

    @Test
    void approvalRuleWithInactiveAuditorCannotBeUsed() {
        when(mapper.activeUser(9L)).thenReturn(0);

        assertThrows(RuntimeException.class, () -> service.auditors("{\"auditorIds\":[9],\"timeoutMinutes\":10}"));
    }

    @Test
    void ruleFailureDoesNotBecomeAllow() {
        when(mapper.rulesForUser(2L)).thenThrow(new IllegalStateException("mapper unavailable"));

        assertTrue(service.checkCommand(2L, "ssh", "echo safe").isErrorDeny());
    }

    private static Rule rule(String name, String type, String content) {
        Rule r = new Rule();
        r.setId(name);
        r.setRuleName(name);
        r.setRuleType(type);
        r.setRuleContent(content);
        r.setEnabled(true);
        return r;
    }
}
