package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.mapper.*;
import com.panora.gate.fortress.model.ResourceGrant;
import com.panora.gate.fortress.account.ManualLogin;
import com.panora.gate.fortress.service.*;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import com.panora.gate.fortress.rules.FortressRuleService;
import com.panora.gate.fortress.ssh.SshModels.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Endpoint-wide policy always accompanies an exact role/endpoint/IP/account grant. */
@Service
public class SshAccessService {
    @Autowired(required=false) private FortressRuleService fortressRules;
    private final FortressAccessService access;
    private final FortressAccessMapper resources;
    private final FortressAssetService assets;
    private final SshMapper mapper;
    private final Clock clock;
    private final JsonMapper json=JsonMapper.builder().build();
    @Autowired public SshAccessService(FortressAccessService access,FortressAccessMapper resources,FortressAssetService assets,SshMapper mapper) {
        this(access,resources,assets,mapper,Clock.systemUTC());
    }
    public SshAccessService(FortressAccessService access,FortressAccessMapper resources,FortressAssetService assets,SshMapper mapper,Clock clock) {
        this.access=access; this.resources=resources; this.assets=assets; this.mapper=mapper; this.clock=clock;
    }
    public Grant authorize(Long userId,String endpointId,String ipId,String accountId) {
        return authorize(userId,endpointId,ipId,accountId,null);
    }
    public Grant authorizeLogin(Long userId,String endpointId,String ipId,String accountId,String manualUsername) {
        if (manualUsername == null) return authorize(userId,endpointId,ipId,accountId);
        if (accountId != null) throw FortressException.invalid("请选择一种登录方式");
        return authorize(userId,endpointId,ipId,ManualLogin.ACCOUNT_ID,manualUsername);
    }
    private Grant reauthorize(Long userId,String endpointId,String ipId,String accountId,String accountName) {
        return ManualLogin.ACCOUNT_ID.equals(accountId) ? authorizeLogin(userId,endpointId,ipId,null,accountName)
                : authorize(userId,endpointId,ipId,accountId);
    }
    public Grant authorizeForConnection(Long userId,String endpointId,String ipId,String accountId,String manualUsername,String approvalId) {
        if(manualUsername!=null && accountId!=null) throw FortressException.invalid("请选择一种登录方式");
        var approval=approvalId==null?null:mapper.approval(approvalId);
        if(approval==null || approval.getWindowStart()==null || !loginApprovalRequired(userId,endpointId,ipId))
            return authorizeLogin(userId,endpointId,ipId,accountId,manualUsername);
        var grant=authorize(userId,endpointId,ipId,manualUsername==null?accountId:ManualLogin.ACCOUNT_ID,manualUsername,true);
        checkApproval(grant,approvalId,false);
        return grant;
    }
    private Grant authorize(Long userId,String endpointId,String ipId,String accountId,String manualUsername) {
        return authorize(userId,endpointId,ipId,accountId,manualUsername,false);
    }
    private Grant authorize(Long userId,String endpointId,String ipId,String accountId,String manualUsername,boolean approvedWindow) {
        var target=access.resolve(userId,endpointId,ipId);
        if (!"ssh".equals(target.getProtocol())) throw FortressException.invalid("此入口不是 SSH 协议");
        String accountName, credentialVersion;
        if (manualUsername != null) {
            ManualLogin.validateUsername(manualUsername,target.getProtocol());
            Long manualGrant=resources.manualGrant(userId,endpointId,target.getFortressAssetIpId());
            if (manualGrant==null) throw FortressException.denied();
            accountName=manualUsername;
            credentialVersion=ManualLogin.ACCOUNT_ID + ":" + manualGrant;
        } else {
            if (accountId==null || ManualLogin.ACCOUNT_ID.equals(accountId)) throw FortressException.denied();
            var account=resources.credential(userId,endpointId,target.getFortressAssetIpId(),accountId,"ssh");
            if (account==null) throw FortressException.denied();
            accountName=account.getAccount();
            credentialVersion=com.panora.gate.fortress.account.CredentialVersion.of(account);
        }
        var policy=policy(endpointId); if(!approvedWindow) { checkWindow(policy); if(fortressRules!=null)fortressRules.checkLoginWindow(userId,"ssh"); }
        var hostKey=mapper.hostKey(endpointId,target.getFortressAssetIpId());
        String fingerprint=hostKey!=null && Objects.equals(hostKey.getHostAddress(),target.getIpAddress()) && hostKey.getPort()==target.getPort()
                ? hostKey.getFingerprint() : SshModels.UNVERIFIED_HOST_FINGERPRINT;
        return new Grant(userId,accountId,accountName,target,fingerprint,revision(userId,policy),credentialVersion,approvedWindow);
    }
    public void revalidate(Grant previous) {
        var t=previous.target();
        var current=authorize(previous.userId(),t.getFortressEndpointId(),t.getFortressAssetIpId(),previous.accountId(),
                ManualLogin.ACCOUNT_ID.equals(previous.accountId())?previous.accountName():null,previous.approvedWindow());
        if (!current.target().getIpAddress().equals(t.getIpAddress()) || !current.target().getPort().equals(t.getPort())
                || !current.accountName().equals(previous.accountName()) || !Objects.equals(current.fingerprint(),previous.fingerprint())
                || !current.credentialVersion().equals(previous.credentialVersion()) || current.policyRevision()!=previous.policyRevision()) throw FortressException.denied();
    }
    public List<ResourceGrant> fileGrants(Grant grant) {
        if (SshModels.UNVERIFIED_HOST_FINGERPRINT.equals(grant.fingerprint())) return List.of();
        var t=grant.target();
        return resources.sftpGrants(grant.userId(),t.getFortressEndpointId(),t.getFortressAssetIpId(),
                ManualLogin.ACCOUNT_ID.equals(grant.accountId()) ? null : grant.accountId());
    }
    public void requireSftp(Grant grant) {
        if (SshModels.UNVERIFIED_HOST_FINGERPRINT.equals(grant.fingerprint()))
            throw FortressException.invalid("请先在主机的 SSH 设置中登记当前 IP 和端口的可信 SHA256 指纹");
        if (fileGrants(grant).isEmpty()) throw new FortressException(403,"当前账号未获 SFTP 文件授权");
    }
    public CommandRuleDecision checkCommand(Grant grant,String command) {
        revalidate(grant);
        if (command==null || command.length()>16384) return CommandRuleDecision.deny("无法确认命令或命令过长","endpoint");
        var p=policy(grant.target().getFortressEndpointId());
        var rules=commands(p);
        boolean allowed="ALLOWLIST".equals(p.getMode()) ? rules.contains(command.trim())
                : rules.stream().noneMatch(command::contains);
        if(!allowed)return CommandRuleDecision.deny("命令不符合此入口的命令规则","endpoint");
        return fortressRules==null?CommandRuleDecision.allow():fortressRules.checkCommand(grant.userId(),"ssh",command);
    }
    public CommandRuleDecision checkUnconfirmedCommand(Grant grant) {
        revalidate(grant);
        var policy=policy(grant.target().getFortressEndpointId());
        if("ALLOWLIST".equals(policy.getMode()) || !commands(policy).isEmpty())
            return CommandRuleDecision.deny("此资产入口配置了命令规则，需确认完整命令后才能提交","endpoint");
        return fortressRules==null?CommandRuleDecision.allow():fortressRules.checkUnconfirmed(grant.userId(),"ssh");
    }
    public CommandRuleDecision checkExecCommand(Grant grant,String command){revalidate(grant);var p=policy(grant.target().getFortressEndpointId());if("DENYLIST".equals(p.getMode())&&commands(p).stream().anyMatch(command::contains))return CommandRuleDecision.deny("命令命中入口黑名单","endpoint");return fortressRules==null?CommandRuleDecision.allow():fortressRules.checkExec(grant.userId(),"ssh",command);}
    public List<HostKey> hostKeys(String endpointId) { requireSsh(endpointId); return mapper.hostKeys(endpointId); }
    @Transactional public void saveHostKey(String endpointId,HostKeyWrite request,String actor) {
        var endpoint=requireSsh(endpointId); var ip=assets.requireIp(endpoint.getFortressAssetId(),request.ipId());
        String fingerprint=request.fingerprint().trim();
        if (!fingerprint.matches("SHA256:[A-Za-z0-9+/]{43}")) throw FortressException.invalid("请输入 OpenSSH SHA256 指纹（不含末尾等号）");
        var key=new HostKey(); key.setEndpointId(endpointId); key.setAssetIpId(ip.getId()); key.setHostAddress(ip.getIpAddress());
        key.setPort(endpoint.getOverridePort()==null?endpoint.getSourcePort():endpoint.getOverridePort());
        key.setFingerprint(fingerprint); key.setUpdatedBy(actor);
        mapper.deleteHostKey(endpointId,ip.getId()); mapper.insertHostKey(key);
    }
    @Transactional public void deleteHostKey(String endpointId,String ipId) { requireSsh(endpointId); mapper.deleteHostKey(endpointId,ipId); }
    public Policy policy(String endpointId) {
        var p=mapper.policy(endpointId); if(p!=null) return p;
        p=new Policy(); p.setEndpointId(endpointId); p.setMode("DENYLIST"); p.setCommandsJson("[]"); p.setZoneId("Asia/Shanghai");
        p.setWeekdays("1,2,3,4,5,6,7"); p.setTimeStart("00:00"); p.setTimeEnd("23:59"); return p;
    }
    public Policy getPolicy(String endpointId) { requireSsh(endpointId); return policy(endpointId); }
    @Transactional public void savePolicy(String endpointId,PolicyWrite r,String actor) {
        requireSsh(endpointId);
        try {
            if (!Set.of("DENYLIST","ALLOWLIST").contains(r.mode()) || r.commands()==null || r.commands().size()>200) throw new IllegalArgumentException();
            for(String line:r.commands()) if(line==null || line.isBlank() || line.length()>2048 || line.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
            ZoneId.of(r.zoneId());
            if(!r.weekdays().matches("[1-7](,[1-7])*")) throw new IllegalArgumentException();
            if(!r.timeStart().matches("\\d{2}:\\d{2}") || !r.timeEnd().matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException();
            if(LocalTime.parse(r.timeStart()).isAfter(LocalTime.parse(r.timeEnd()))) throw new IllegalArgumentException();
            LocalDate from=date(r.dateFrom()),to=date(r.dateTo()); if(from!=null && to!=null && from.isAfter(to)) throw new IllegalArgumentException();
            var p=new Policy(); p.setEndpointId(endpointId); p.setMode(r.mode());
            p.setCommandsJson(json.writeValueAsString(r.commands().stream().map(String::trim).distinct().toList()));
            p.setZoneId(r.zoneId()); p.setWeekdays(r.weekdays()); p.setTimeStart(r.timeStart()); p.setTimeEnd(r.timeEnd());
            p.setDateFrom(from==null?null:from.toString()); p.setDateTo(to==null?null:to.toString()); p.setApprovalRequired(r.approvalRequired()); p.setUpdatedBy(actor);
            if(mapper.updatePolicy(p)==0) mapper.insertPolicy(p);
        } catch(IllegalArgumentException | DateTimeException ex) { throw FortressException.invalid("策略格式错误：请检查命令列表、时区、日期与同日时间段"); }
    }
    private static LocalDate date(String value) { return value==null || value.isBlank()?null:LocalDate.parse(value); }
    private void checkWindow(Policy policy) {
        try {
            var now=clock.instant().atZone(ZoneId.of(policy.getZoneId()));
            var from=date(policy.getDateFrom()); var to=date(policy.getDateTo());
            var minute=now.toLocalTime().withSecond(0).withNano(0);
            if(!Arrays.asList(policy.getWeekdays().split(",")).contains(Integer.toString(now.getDayOfWeek().getValue()))
                    || minute.isBefore(LocalTime.parse(policy.getTimeStart())) || minute.isAfter(LocalTime.parse(policy.getTimeEnd()))
                    || from!=null && now.toLocalDate().isBefore(from) || to!=null && now.toLocalDate().isAfter(to))
                throw new FortressException(403,"当前时间不在此入口允许的运维时段内");
        } catch(DateTimeException ex) { throw new FortressException(503,"SSH 登录时段配置不可用"); }
    }
    private List<String> commands(Policy p) {
        var node=json.readTree(p.getCommandsJson());
        if(!node.isArray()) throw new FortressException(503,"命令策略不可用");
        var result=new ArrayList<String>(); node.forEach(n->{if(!n.isString()) throw new FortressException(503,"命令策略不可用");result.add(n.asString());}); return result;
    }
    private com.panora.gate.fortress.domain.BusFortressEndpoint requireSsh(String endpointId) {
        var endpoint=assets.requireEndpoint(endpointId); if(!"ssh".equals(endpoint.getProtocol())) throw FortressException.invalid("此入口不是 SSH 协议"); return endpoint;
    }
    @Transactional public Approval requestApproval(Long userId,ApprovalRequest r) {
        var window=ApprovalWindow.resolve(r.usageMode(),r.windowStart(),r.windowEnd(),utcNow());
        if(r.manualUsername()!=null && r.accountId()!=null) throw FortressException.invalid("请选择一种登录方式");
        var target=access.resolve(userId,r.endpointId(),r.ipId());
        requireSsh(r.endpointId());
        if(!loginApprovalRequired(userId,r.endpointId(),target.getFortressAssetIpId())) throw FortressException.invalid("此入口不需要登录审批");
        var a=new Approval(); a.setId(UUID.randomUUID().toString()); a.setUserId(userId); a.setEndpointId(r.endpointId());
        a.setAssetIpId(target.getFortressAssetIpId()); a.setReason(Objects.toString(r.reason(),"").trim());
        a.setAssetName(target.getAssetName()); a.setHostAddress(target.getIpAddress());
        if(r.accountId()==null && r.manualUsername()==null && window.start()!=null) {
            a.setAccountId(ApprovalWindow.ANY_ACCOUNT); a.setAccountName("不指定账号");
            a.setPolicyRevision(revision(userId,policy(r.endpointId()))); a.setTargetVersion(ApprovalWindow.targetVersion(target));
        } else {
            var grant=authorize(userId,r.endpointId(),r.ipId(),r.manualUsername()==null?r.accountId():ManualLogin.ACCOUNT_ID,r.manualUsername(),window.start()!=null);
            a.setAccountId(grant.accountId()); a.setAccountName(grant.accountName());
            a.setPolicyRevision(grant.policyRevision()); a.setTargetVersion(approvalVersion(grant));
        }
        a.setUsageMode(window.usageMode()); a.setWindowStart(window.start()); a.setWindowEnd(window.end());
        a.setReviewerIds(loginAuditors(userId,a.getEndpointId(),a.getAssetIpId()));
        if(fortressRules!=null && a.getReviewerIds()==null) throw FortressException.invalid("此入口要求登录审批，但没有可用审批人，请联系管理员配置规则");
        int timeout=fortressRules==null?10:fortressRules.loginApprovalTimeout(userId,target.getProtocol(),a.getEndpointId(),a.getAssetIpId());
        if(window.start()!=null) {
            if(mapper.lockApprovalApplicant(userId)==null) throw FortressException.denied();
            var pending=mapper.matchingPending(a,utcNow());
            if(pending!=null) return pending;
        }
        a.setExpiresAt(utcNow().plus(Duration.ofMinutes(timeout))); mapper.insertApproval(a); return mapper.approval(a.getId());
    }
    public List<Approval> approvals(Long userId) { return mapper.approvals(userId,null); }
    public List<Approval> approvalsForReviewer(Long reviewer,boolean admin) {
        return mapper.approvals(null,admin?null:reviewer).stream()
                .filter(a -> visibleToReviewer(a,reviewer,admin)).toList();
    }
    /** Reused by the unified list before counting or returning any approval. */
    public boolean visibleToReviewer(Approval a,Long reviewer,boolean admin) {
        return currentGrant(a.getUserId(),a.getEndpointId(),a.getAssetIpId(),a.getAccountId()) && (admin || (a.getReviewerIds()!=null && !a.getReviewerIds().isBlank()
                && fortressRules!=null && fortressRules.isCurrentSessionReviewer(a.getUserId(),"ssh",a.getEndpointId(),a.getAssetIpId(),reviewer)));
    }
    public void decideApproval(String id,Long reviewer,boolean approved) { decideApproval(id,reviewer,approved,null); }
    @Transactional public void decideApproval(String id,Long reviewer,boolean approved,String reason) {
        var a=mapper.approval(id); if(a==null) throw FortressException.missing();
        if(fortressRules==null && a.getUserId().equals(reviewer)) throw FortressException.denied();
        if(!currentGrant(a.getUserId(),a.getEndpointId(),a.getAssetIpId(),a.getAccountId())) throw new FortressException(409,"申请人的资产或账号授权已撤销");
        if(fortressRules!=null && !fortressRules.isCurrentSessionReviewer(a.getUserId(),"ssh",a.getEndpointId(),a.getAssetIpId(),reviewer)) throw FortressException.denied();
        if(approved) {
            if(ApprovalWindow.ANY_ACCOUNT.equals(a.getAccountId())) {
                var target=access.resolve(a.getUserId(),a.getEndpointId(),a.getAssetIpId());
                if(a.getPolicyRevision()!=revision(a.getUserId(),policy(a.getEndpointId())) || !ApprovalWindow.targetVersion(target).equals(a.getTargetVersion())) throw new FortressException(409,"目标或策略已变更，请重新申请");
            } else {
                var grant=authorize(a.getUserId(),a.getEndpointId(),a.getAssetIpId(),a.getAccountId(),
                        ManualLogin.ACCOUNT_ID.equals(a.getAccountId())?a.getAccountName():null,a.getWindowStart()!=null);
                if(grant.policyRevision()!=a.getPolicyRevision() || !approvalVersion(grant).equals(a.getTargetVersion())) throw new FortressException(409,"目标、凭据或策略已变更，请重新申请");
            }
        }
        if(mapper.decideApproval(id,reviewer,approved?"APPROVED":"REJECTED",utcNow(),approved||reason==null?null:reason.strip())!=1)
            throw new FortressException(409,"申请已处理或已过期");
    }
    public void cancelApproval(String id,Long userId) {
        var now=utcNow();
        if(mapper.cancelApproval(id,userId,now)==1) return;
        var approval=mapper.approval(id);
        if(approval==null || !approval.getUserId().equals(userId)) throw FortressException.missing();
        throw ApprovalWindow.cancellationConflict(approval.getStatus(),approval.getCancelledAt()!=null,approval.getExpiresAt(),approval.getWindowEnd(),now);
    }
    public void checkApproval(Grant grant,String approvalId,boolean consume) {
        if(!loginApprovalRequired(grant.userId(),grant.target().getFortressEndpointId(),grant.target().getFortressAssetIpId())) { if(grant.approvedWindow()) throw FortressException.denied(); return; }
        Approval a=approvalId==null?null:mapper.approval(approvalId);
        if(a==null || !"APPROVED".equals(a.getStatus()) || !a.getUserId().equals(grant.userId())
                || !a.getEndpointId().equals(grant.target().getFortressEndpointId()) || !a.getAssetIpId().equals(grant.target().getFortressAssetIpId())
                || a.getPolicyRevision()!=grant.policyRevision()
                || !(ApprovalWindow.ANY_ACCOUNT.equals(a.getAccountId()) ? ApprovalWindow.targetVersion(grant.target()).equals(a.getTargetVersion())
                    : a.getAccountId().equals(grant.accountId()) && approvalVersion(grant).equals(a.getTargetVersion()))
                || !ApprovalWindow.usable(a.getWindowStart(),a.getWindowEnd(),a.getExpiresAt(),utcNow()))
            throw new FortressException(403,"此入口需要有效的登录审批，请先申请并等待审批通过");
        if(consume && mapper.consumeApproval(a.getId(),utcNow())!=1) throw FortressException.denied();
    }
    private static String approvalVersion(Grant g) {
        try {String s=g.target().getIpAddress()+"|"+g.target().getPort()+"|"+g.accountName()+"|"+g.fingerprint()+"|"+g.credentialVersion();
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private Instant utcNow() { return clock.instant(); }
    public boolean loginApprovalRequired(Long userId,String endpointId,String ipId){var endpoint=assets.requireEndpoint(endpointId);return policy(endpointId).isApprovalRequired()||fortressRules!=null&&fortressRules.requiresLoginApproval(userId,"ssh",endpointId,ipId);}
    private String loginAuditors(Long userId,String endpointId,String ipId){var ids=fortressRules==null?List.<Long>of():fortressRules.sessionAuditors(userId,"ssh",endpointId,ipId);return ids.isEmpty()?null:ids.stream().map(String::valueOf).reduce((a,b)->a+","+b).orElse(null);}
    private boolean currentGrant(Long user,String endpoint,String ip,String account){try{var target=access.resolve(user,endpoint,ip);if(ApprovalWindow.ANY_ACCOUNT.equals(account)) return true;return ManualLogin.ACCOUNT_ID.equals(account) ? resources.manualGrant(user,endpoint,target.getFortressAssetIpId())!=null : resources.credential(user,endpoint,target.getFortressAssetIpId(),account,"ssh")!=null;}catch(RuntimeException ex){return false;}}
    private long revision(Long userId,Policy p){if(fortressRules==null)return p.getRevision();try{String value=p.getRevision()+"|"+fortressRules.currentRuleRevision(userId,"ssh");String digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));return Long.parseUnsignedLong(digest.substring(0,15),16);}catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}}
}
