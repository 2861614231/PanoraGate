package com.panora.gate.fortress.service;

import com.panora.gate.fortress.domain.*;
import com.panora.gate.fortress.mapper.FortressAssetMapper;
import com.panora.gate.fortress.model.FortressRequests.*;
import com.panora.gate.fortress.spi.FortressProtocol.Family;
import java.net.InetAddress;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FortressAssetService {
    private final FortressAssetMapper mapper;
    private final ProtocolRegistry protocols;
    public FortressAssetService(FortressAssetMapper mapper,ProtocolRegistry protocols) { this.mapper=mapper;this.protocols=protocols; }
    public List<HostGroup> hostGroups() { return mapper.hostGroups(); }
    @Transactional public HostGroup createHostGroup(GroupCreate request) {
        String parentId = groupId(request.parentId());
        String ancestor = parentId;
        for (int depth = 1; ancestor != null; depth++) {
            if (depth >= 8) throw FortressException.invalid("主机分组最多 8 级");
            ancestor = requireHostGroup(ancestor).parentId();
        }
        var group = new HostGroup(UUID.randomUUID().toString(), parentId, request.groupName().trim());
        mapper.insertHostGroup(group);
        return group;
    }
    @Transactional public void renameHostGroup(String id, GroupRename request) {
        requireHostGroup(id);
        mapper.renameHostGroup(id, request.groupName().trim());
    }
    @Transactional public void deleteHostGroup(String id) {
        requireHostGroup(id);
        if (mapper.countGroupContents(id) > 0) throw new FortressException(409, "请先移出组内主机并删除子分组");
        mapper.deleteHostGroup(id);
    }
    private HostGroup requireHostGroup(String id) {
        var group = mapper.hostGroup(id);
        if (group == null) throw FortressException.missing();
        return group;
    }
    private String groupId(String id) { return id == null || id.isBlank() ? null : requireHostGroup(id).id(); }
    public HostSpec hostSpec(String id) { requireAsset(id); return mapper.hostSpec(id); }
    @Transactional public void saveHostSpec(String id, HostSpec spec) {
        if (mapper.lockAsset(id) == null) throw FortressException.missing();
        if (spec.provisionedOn() != null && spec.expiresOn() != null && spec.expiresOn().isBefore(spec.provisionedOn())) {
            throw FortressException.invalid("到期时间不能早于创建时间");
        }
        mapper.deleteHostSpec(id);
        mapper.insertHostSpec(id, spec);
    }
    public List<BusFortressAsset> list(String keyword) { return mapper.list(keyword); }
    public record AccountAsset(String id, String assetName, String assetGroupName, boolean enabled, String systemType, List<String> addresses) { }
    public record AccountAssetPage(List<AccountAsset> items, long total, long enabledCount, long disabledCount) { }
    @Transactional(readOnly=true)
    public AccountAssetPage accountAssets(String keyword, String group, Boolean enabled, int pageNum, int pageSize) {
        var query = new FortressListService.Query(pageNum, pageSize, null, null, keyword);
        boolean ungrouped = "ungrouped".equals(group);
        Set<String> groupIds = ungrouped || group == null || group.isBlank() ? null : descendantGroupIds(group);
        long enabledCount = mapper.accountAssetEnabledCount(query.keyword(), groupIds, ungrouped, true);
        long disabledCount = mapper.accountAssetEnabledCount(query.keyword(), groupIds, ungrouped, false);
        long total = enabled == null ? enabledCount + disabledCount : enabled ? enabledCount : disabledCount;
        if (query.offset() >= total) return new AccountAssetPage(List.of(), total, enabledCount, disabledCount);
        var assets = mapper.accountAssetPage(query.keyword(), groupIds, ungrouped, enabled, query.pageSize(), query.offset());
        if (assets.isEmpty()) return new AccountAssetPage(List.of(), total, enabledCount, disabledCount);
        var ids = assets.stream().map(BusFortressAsset::getId).toList();
        Map<String, List<String>> addresses = new HashMap<>();
        for (var ip : mapper.accountAssetIps(ids))
            addresses.computeIfAbsent(ip.getFortressAssetId(), ignored -> new ArrayList<>()).add(ip.getIpAddress());
        return new AccountAssetPage(assets.stream().map(asset -> new AccountAsset(asset.getId(), asset.getAssetName(),
                asset.getAssetGroupName(), Boolean.TRUE.equals(asset.getEnabled()), asset.getSystemType(),
                addresses.getOrDefault(asset.getId(), List.of()))).toList(), total, enabledCount, disabledCount);
    }
    public record GrantCandidate(String id, String assetName, String assetGroupName,
            List<String> addresses, List<String> protocols) { }
    public record GrantCandidatePage(List<GrantCandidate> items, long total) { }
    @Transactional(readOnly=true)
    public GrantCandidatePage grantCandidates(String keyword, String protocol, String group, int pageNum, int pageSize) {
        var query = new FortressListService.Query(pageNum, pageSize, protocol, null, keyword);
        if (!query.protocol().isEmpty() && !protocols.supports(query.protocol())) throw FortressException.invalid("协议筛选无效");
        boolean ungrouped = "ungrouped".equals(group);
        Set<String> groupIds = ungrouped || group == null || group.isBlank() ? null : descendantGroupIds(group);
        var assets = mapper.grantCandidatePage(query.keyword(), query.protocol(), groupIds, ungrouped, query.pageSize(), query.offset());
        long total = mapper.grantCandidateCount(query.keyword(), query.protocol(), groupIds, ungrouped);
        if (assets.isEmpty()) return new GrantCandidatePage(List.of(), total);
        var ids = assets.stream().map(BusFortressAsset::getId).toList();
        Map<String, List<String>> addresses = new HashMap<>(), protocols = new HashMap<>();
        for (var ip : mapper.grantCandidateIps(ids))
            addresses.computeIfAbsent(ip.getFortressAssetId(), ignored -> new ArrayList<>()).add(ip.getIpAddress());
        for (var endpoint : mapper.grantCandidateProtocols(ids))
            protocols.computeIfAbsent(endpoint.getFortressAssetId(), ignored -> new ArrayList<>()).add(endpoint.getProtocol());
        return new GrantCandidatePage(assets.stream().map(asset -> new GrantCandidate(asset.getId(), asset.getAssetName(),
                asset.getAssetGroupName(), addresses.getOrDefault(asset.getId(), List.of()),
                protocols.getOrDefault(asset.getId(), List.of()))).toList(), total);
    }
    private Set<String> descendantGroupIds(String groupId) {
        if (groupId.length() > 36) throw FortressException.invalid("主机分组筛选无效");
        Map<String, List<String>> children = new HashMap<>();
        for (var group : mapper.hostGroups())
            children.computeIfAbsent(group.parentId(), ignored -> new ArrayList<>()).add(group.id());
        Set<String> ids = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>();
        pending.add(groupId);
        while (!pending.isEmpty()) {
            var id = pending.removeFirst();
            if (ids.add(id)) pending.addAll(children.getOrDefault(id, List.of()));
        }
        return ids;
    }
    public BusFortressAsset detail(String id) {
        var asset = requireAsset(id);
        asset.setIps(mapper.ips(id)); asset.setEndpoints(mapper.endpoints(id)); return asset;
    }
    public BusFortressAsset requireAsset(String id) {
        var result = mapper.findAsset(id); if (result == null) throw FortressException.missing(); return result;
    }
    public BusFortressEndpoint requireEndpoint(String id) {
        var result = mapper.findEndpoint(id); if (result == null) throw FortressException.missing(); return result;
    }
    public BusFortressAssetIp requireIp(String assetId, String ipId) {
        var ip = mapper.findIp(ipId);
        if (ip == null || !assetId.equals(ip.getFortressAssetId())) throw FortressException.invalid("IP 不属于此资产");
        return ip;
    }
    @Transactional public BusFortressAsset create(AssetCreate request, String actor) {
        var endpoints = request.endpoints();
        if (endpoints == null) {
            if (request.port() == null) throw FortressException.invalid("请填写初始协议端口");
            endpoints = List.of(new InitialEndpoint(request.protocol(), request.port()));
        }
        var ports = protocolPorts(endpoints);
        var asset = new BusFortressAsset(); asset.setId(UUID.randomUUID().toString());
        asset.setAssetName(request.assetName().trim()); asset.setSystemType(request.systemType());
        asset.setAssetGroupId(groupId(request.assetGroupId()));
        asset.setEnabled(!Boolean.FALSE.equals(request.enabled())); asset.setCreateBy(actor); asset.setRemark(request.remark()); mapper.insertAsset(asset);
        var ip = addIp(asset.getId(), new IpCreate(request.address()));
        ports.forEach((protocol, port) -> addHostEndpoint(asset.getId(), ip.getId(), protocol, port));
        return detail(asset.getId());
    }
    @Transactional public void update(String id, AssetUpdate request, String actor) {
        if (mapper.lockAsset(id) == null) throw FortressException.missing();
        var asset = requireAsset(id); asset.setAssetName(request.assetName().trim());
        asset.setSystemType(request.systemType()); asset.setEnabled(request.enabled());
        if (request.assetGroupId() != null) asset.setAssetGroupId(groupId(request.assetGroupId()));
        asset.setRemark(request.remark()); asset.setUpdateBy(actor); mapper.updateAsset(asset);
        if (request.address() != null || request.endpoints() != null) {
            updateHostConnections(id, request);
        }
    }
    private void updateHostConnections(String assetId, AssetUpdate request) {
        var endpoints = mapper.endpoints(assetId);
        var ips = mapper.ips(assetId);
        var primaryIp = endpoints.isEmpty() ? (ips.isEmpty() ? null : ips.getFirst())
                : requireIp(assetId, endpoints.getFirst().getDefaultIpId());
        if (request.address() != null) {
            String address = normalizeIp(request.address());
            if (primaryIp == null || !address.equals(primaryIp.getIpAddress())) {
                var replacement = ips.stream().filter(ip -> address.equals(ip.getIpAddress())).findFirst().orElse(null);
                if (replacement == null) replacement = addIp(assetId, new IpCreate(address));
                if (!Boolean.TRUE.equals(replacement.getEnabled())) throw FortressException.invalid("请选择已启用的主机 IP");
                if (primaryIp != null) {
                    mapper.replaceDefaultIp(assetId, primaryIp.getId(), replacement.getId());
                    // Retire the old address when changing the host's primary IP.
                    mapper.setIpEnabled(primaryIp.getId(), false);
                }
                primaryIp = replacement;
            }
        }
        if (request.endpoints() == null) return;
        if (primaryIp == null) throw FortressException.invalid("请填写主机 IP");

        var ports = protocolPorts(request.endpoints());
        var retained = new HashSet<String>();
        for (var endpoint : endpoints) {
            String protocol = endpoint.getProtocol();
            Integer port = ports.get(protocol);
            if (port == null) {
                deleteEndpoint(assetId, endpoint.getId());
            } else if (retained.add(protocol)) {
                int currentPort = endpoint.getOverridePort() == null ? endpoint.getSourcePort() : endpoint.getOverridePort();
                if (port != currentPort) mapper.updateEndpointPort(endpoint.getId(), port);
            }
        }
        for (var entry : ports.entrySet()) {
            if (!retained.contains(entry.getKey())) addHostEndpoint(assetId, primaryIp.getId(), entry.getKey(), entry.getValue());
        }
    }
    private Map<String, Integer> protocolPorts(List<InitialEndpoint> endpoints) {
        if (endpoints.isEmpty()) throw FortressException.invalid("请至少选择一个主机协议");
        var ports = new LinkedHashMap<String, Integer>();
        for (var endpoint : endpoints) {
            validateProtocol(endpoint.protocol());
            if (endpoint.port() < 1 || endpoint.port() > 65535) throw FortressException.invalid("端口必须为 1 至 65535");
            if (ports.putIfAbsent(endpoint.protocol(), endpoint.port()) != null) throw FortressException.invalid("主机协议不能重复");
        }
        return ports;
    }
    private void addHostEndpoint(String assetId, String ipId, String protocol, int port) {
        addEndpoint(assetId, new EndpointWrite(protocol.toUpperCase(Locale.ROOT), protocol, port, ipId, true));
    }
    @Transactional public BusFortressAssetIp addIp(String assetId, IpCreate request) {
        requireAsset(assetId); var ip = new BusFortressAssetIp(); ip.setId(UUID.randomUUID().toString());
        ip.setFortressAssetId(assetId); ip.setIpAddress(normalizeIp(request.address())); mapper.insertIp(ip);
        return mapper.findIp(ip.getId());
    }
    @Transactional public void setIpEnabled(String assetId, String ipId, boolean enabled) {
        requireIp(assetId, ipId); mapper.setIpEnabled(ipId, enabled);
    }
    @Transactional public void deleteIp(String assetId, String ipId) {
        requireIp(assetId, ipId);
        if (mapper.countDefaultIpReferences(ipId) > 0) throw new FortressException(409, "请先更换使用此 IP 的入口默认 IP");
        mapper.deleteIp(ipId);
    }
    @Transactional public BusFortressEndpoint addEndpoint(String assetId, EndpointWrite request) {
        requireAsset(assetId); requireIp(assetId, request.defaultIpId()); validateProtocol(request.protocol());
        var endpoint = new BusFortressEndpoint(); endpoint.setId(UUID.randomUUID().toString());
        endpoint.setFortressAssetId(assetId); apply(endpoint, request); mapper.insertEndpoint(endpoint);
        return requireEndpoint(endpoint.getId());
    }
    @Transactional public void updateEndpoint(String assetId, String endpointId, EndpointWrite request) {
        var endpoint = requireEndpoint(endpointId); sameAsset(assetId, endpoint);
        if (!endpoint.getProtocol().equals(request.protocol())) throw FortressException.invalid("已有入口的协议不能更改，请新建入口");
        requireIp(assetId, request.defaultIpId()); apply(endpoint, request); mapper.updateEndpoint(endpoint);
    }
    @Transactional public void deleteEndpoint(String assetId, String endpointId) {
        sameAsset(assetId, requireEndpoint(endpointId));
        if (mapper.lockEndpoint(endpointId) == null) throw FortressException.missing();
        if (mapper.lockFirstEndpointAccount(endpointId) != null) throw new FortressException(409, "请先在账号配置中删除该协议入口的托管账号");
        mapper.deleteEndpoint(endpointId);
    }
    @Transactional public void delete(String id) {
        requireAsset(id); mapper.deleteAssetEndpoints(id); mapper.deleteAsset(id);
    }
    private void sameAsset(String assetId, BusFortressEndpoint endpoint) {
        if (!assetId.equals(endpoint.getFortressAssetId())) throw FortressException.missing();
    }
    private void apply(BusFortressEndpoint e, EndpointWrite r) {
        e.setComponentName(r.name().trim()); e.setProtocol(r.protocol()); e.setSourcePort(r.port());
        e.setDefaultIpId(r.defaultIpId()); e.setEnabled(r.enabled());
    }
    public void validateProtocol(String protocol) {protocols.require(protocol);}

    public boolean supportsProtocol(String protocol,Family family) {return protocols.supports(protocol,family);}
    /** Literal addresses only: no DNS lookup and no machine-specific IPv6 zone identifiers. */
    static String normalizeIp(String address) {
        if (address == null) throw FortressException.invalid("IP 地址格式错误");
        String text = address.trim();
        try {
            if (text.contains(":")) {
                if (!text.matches("[0-9a-fA-F:.]+")) throw new IllegalArgumentException();
                return InetAddress.getByName(text).getHostAddress();
            }
            String[] parts = text.split("\\.", -1);
            if (parts.length != 4) throw new IllegalArgumentException();
            var normalized = new ArrayList<String>();
            for (String part : parts) {
                if (!part.matches("0|[1-9][0-9]{0,2}")) throw new IllegalArgumentException();
                int octet = Integer.parseInt(part); if (octet > 255) throw new IllegalArgumentException();
                normalized.add(Integer.toString(octet));
            }
            return String.join(".", normalized);
        } catch (Exception ex) { throw FortressException.invalid("请输入有效的 IPv4 或 IPv6 字面地址"); }
    }
}
