package com.panora.gate.fortress.rules;

import com.panora.gate.fortress.mapper.FortressRuleMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CommandApprovalServiceContextTest {
    @Test
    void springCreatesApprovalServiceUsingProductionDependencies() {
        FortressRuleMapper mapper = mock(FortressRuleMapper.class);
        FortressRuleService rules = mock(FortressRuleService.class);
        when(mapper.commandApprovalsForApplicant(7L)).thenReturn(List.of());
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(FortressRuleMapper.class, () -> mapper);
            context.registerBean(FortressRuleService.class, () -> rules);
            context.register(CommandApprovalService.class);
            context.refresh();
            var service = context.getBean(CommandApprovalService.class);
            assertTrue(service.forApplicant(7L).isEmpty());
            verify(mapper).commandApprovalsForApplicant(7L);
        }
    }
}
