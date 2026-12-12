package com.panora.gate.fortress.account;

import com.panora.gate.fortress.domain.BusFortressAccount;
import com.panora.gate.fortress.dto.FortressAccountView;
import com.panora.gate.fortress.mapper.FortressAccountMapper;
import com.panora.gate.fortress.model.FortressRequests.AccountWrite;
import com.panora.gate.fortress.service.*;
import com.panora.gate.fortress.spi.AccountParams;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FortressAccountService {
    private static final String TARGET_TLS_MODE = "tlsMode";
    private final FortressAccountMapper mapper;
    private final FortressAssetService assets;
    private final AccountCrypto crypto;
    private final AccountParamJsonCodec codec;
    private final AccountParamSchemaRegistry schemas;
    public FortressAccountService(FortressAccountMapper mapper, FortressAssetService assets, AccountCrypto crypto,
            AccountParamJsonCodec codec, AccountParamSchemaRegistry schemas) {
        this.mapper=mapper; this.assets=assets; this.crypto=crypto; this.codec=codec; this.schemas=schemas;
    }
    public List<FortressAccountView> list(String endpointId) { assets.requireEndpoint(endpointId); return mapper.views(endpointId); }
    public List<FortressAccountView> listForAsset(String assetId) {
        assets.requireAsset(assetId);
        return mapper.viewsForAsset(assetId);
    }
    @Transactional public FortressAccountView create(AccountWrite request) {
        var endpoint = assets.requireEndpoint(request.endpointId());
        var account = new BusFortressAccount(); account.setId(UUID.randomUUID().toString());
        account.setFortressEndpointId(endpoint.getId()); account.setFortressAssetId(endpoint.getFortressAssetId());
        account.setAccount(request.account().trim());
        byte[] key = crypto.newDataKey();
        try {
            account.setSecretKey(crypto.wrap(account.getId(), key));
            account.setPassword(request.password() == null || request.password().isEmpty() ? null : crypto.seal(account.getId(), "password", request.password(), key));
            account.setParamJson(encryptedParams(account.getId(), endpoint.getProtocol(), request.paramJson(), key, null));
            account.setParamSchemaVersion(schemas.schemaFor(endpoint.getProtocol()).version()); mapper.insert(account);
        } finally { Arrays.fill(key, (byte) 0); }
        return view(account.getFortressEndpointId(), account.getId());
    }
    @Transactional public FortressAccountView update(String id, AccountWrite request) {
        var existing = mapper.lockedStored(id); if (existing == null) throw FortressException.missing();
        if (!existing.getFortressEndpointId().equals(request.endpointId())) throw FortressException.invalid("托管账号不能跨入口移动");
        var patch = new BusFortressAccount(); patch.setId(id); patch.setFortressEndpointId(request.endpointId()); patch.setAccount(request.account().trim());
        byte[] key = crypto.unwrap(id, existing.getSecretKey());
        try {
            if (request.password() != null && !request.password().isEmpty()) patch.setPassword(crypto.seal(id, "password", request.password(), key));
            if (request.paramJson() != null && !request.paramJson().isBlank()) {
                patch.setParamJson(encryptedParams(id, existing.getProtocol(), request.paramJson(), key, existing.getParamJson()));
                patch.setParamSchemaVersion(schemas.schemaFor(existing.getProtocol()).version());
            }
            mapper.update(patch);
        } finally { Arrays.fill(key, (byte) 0); }
        return view(request.endpointId(), id);
    }
    @Transactional public void delete(String endpointId, String id) {
        if(mapper.lockedStored(id)==null) throw FortressException.missing();
        if (mapper.delete(id, endpointId) != 1) throw FortressException.missing();
    }
    private FortressAccountView view(String endpointId, String id) {
        return mapper.views(endpointId).stream().filter(v -> id.equals(v.getId())).findFirst().orElseThrow(FortressException::missing);
    }
    private String encryptedParams(String id, String protocol, String input, byte[] key, String previousEncryptedParams) {
        var schema = schemas.schemaFor(protocol);
        var incoming = codec.decode(input, schema);
        // A form without a TLS control must not reset the mode of an existing account.
        if (schema.field(TARGET_TLS_MODE) != null && !incoming.asMap().containsKey(TARGET_TLS_MODE) && previousEncryptedParams != null) {
            var previous = codec.decodeStored(crypto.open(id, "params", previousEncryptedParams, key), schema);
            if (previous.asMap().containsKey(TARGET_TLS_MODE)) {
                var values = new LinkedHashMap<>(incoming.asMap());
                values.put(TARGET_TLS_MODE, previous.asMap().get(TARGET_TLS_MODE));
                incoming = AccountParams.of(values);
            }
        }
        var params = schemas.withDefaults(protocol, incoming);
        var errors = params.validate(schema);
        if (!errors.isEmpty()) throw FortressException.invalid(String.join("；", errors));
        if ("redis".equals(protocol) && params.getInt("database", 0) < 0) throw FortressException.invalid("Redis 库序号不能为负数");
        return params.isEmpty() ? null : crypto.seal(id, "params", codec.encode(params), key);
    }
}
