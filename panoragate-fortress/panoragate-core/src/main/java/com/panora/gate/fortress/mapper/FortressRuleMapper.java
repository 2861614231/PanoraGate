package com.panora.gate.fortress.mapper;

import com.panora.gate.fortress.rules.RuleModels.*;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface FortressRuleMapper {
    List<Group> groups();
    Group group(String id);
    int insertGroup(Group group);
    int updateGroup(Group group);
    int updateGroupRevision(String id);
    int deleteGroup(String id);
    List<Rule> rules(@Param("groupId") String groupId);
    Rule rule(String id);
    int insertRule(Rule rule);
    int updateRule(Rule rule);
    int deleteRule(@Param("id") String id, @Param("groupId") String groupId);
    List<GlobalRule> globalRules();
    int deleteAllGlobalRules();
    int insertGlobalRule(GlobalRule rule);
    List<Binding> bindings(Long roleId);
    int deleteBindings(Long roleId);
    int deleteBinding(@Param("roleId") Long roleId, @Param("groupId") String groupId);
    Long lockRole(Long roleId);
    int insertBinding(Binding binding);
    int roleExists(Long roleId);
    List<Rule> rulesForUser(@Param("userId") Long userId);
    List<Rule> rulesForUserTarget(@Param("userId") Long userId, @Param("endpointId") String endpointId,
            @Param("ipId") String ipId);
    List<Rule> enabledGlobalRules();
    List<Long> roleIdsForUser(@Param("userId") Long userId);
    int activeUser(@Param("userId") Long userId);
    int authorizedTarget(@Param("userId") Long userId,@Param("endpointId") String endpointId,
            @Param("ipId") String ipId,@Param("accountId") String accountId);
    CommandApproval commandApproval(String id);
    CommandApproval pendingCommand(@Param("requestKey") String requestKey,@Param("now") Instant now);
    CommandApproval commandApprovalForKey(@Param("requestKey") String requestKey,@Param("now") Instant now);
    CommandApproval commandApprovalByIdAndKey(@Param("id") String id,@Param("requestKey") String requestKey);
    int insertCommandApproval(CommandApproval approval);
    List<CommandApproval> commandApprovalsForAdmin(@Param("now") Instant now);
    List<CommandApproval> commandApprovalsForReviewer(@Param("reviewerId") Long reviewerId,@Param("now") Instant now);
    List<CommandApproval> commandApprovalsForApplicant(@Param("applicantId") Long applicantId);
    int decideCommandApproval(@Param("id") String id,@Param("reviewerId") Long reviewerId,
            @Param("status") String status,@Param("now") Instant now);
    int consumeCommandApproval(@Param("id") String id,@Param("requestKey") String requestKey,
            @Param("applicantId") Long applicantId,@Param("sessionId") String sessionId,@Param("now") Instant now);
}
