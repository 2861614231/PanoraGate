package com.panora.gate.fortress.account;

import com.panora.gate.fortress.mapper.FortressAccessMapper;
import com.panora.gate.fortress.service.*;
import com.panora.gate.fortress.spi.AccountParams;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Server-local, short-lived one-use capabilities. This service has no HTTP issuance/decryption endpoint. */
@Service
public final class ManagedCredentialService {
    private record Issued(CredentialExecutionContext context,String accountId) { }
    private final Map<String,Issued> issued=new ConcurrentHashMap<>();
    private final FortressAccessService access;
    private final FortressAccessMapper mapper;
    private final AccountCrypto crypto;
    private final AccountParamJsonCodec codec;
    private final AccountParamSchemaRegistry schemas;
    private final Clock clock;
    @Autowired public ManagedCredentialService(FortressAccessService access,FortressAccessMapper mapper,
            AccountCrypto crypto,AccountParamJsonCodec codec,AccountParamSchemaRegistry schemas) {
        this(access,mapper,crypto,codec,schemas,Clock.systemUTC());
    }
    ManagedCredentialService(FortressAccessService access,FortressAccessMapper mapper,AccountCrypto crypto,
            AccountParamJsonCodec codec,AccountParamSchemaRegistry schemas,Clock clock) {
        this.access=access; this.mapper=mapper; this.crypto=crypto; this.codec=codec; this.schemas=schemas; this.clock=clock;
    }
    /** userId must come from a verified server authentication context, never from client identity headers. */
    public synchronized CredentialExecutionContext issue(Long userId,String endpointId,String ipId,String accountId,String protocol) {
        var target=access.resolve(userId,endpointId,ipId);
        if (!target.getProtocol().equals(protocol) || mapper.credential(userId,endpointId,target.getFortressAssetIpId(),accountId,protocol)==null)
            throw FortressException.denied();
        Instant now=clock.instant(); issued.values().removeIf(v -> !now.isBefore(v.context().expiresAt()));
        if (issued.size()>=10000) throw new FortressException(503,"凭据执行请求过多，请稍后重试");
        var context=new CredentialExecutionContext(UUID.randomUUID().toString(),userId,endpointId,target.getFortressAssetIpId(),protocol,null,"local",now,now.plusSeconds(30));
        issued.put(context.executionId(),new Issued(context,accountId)); return context;
    }
    public ResolvedCredential resolve(CredentialExecutionContext context) {
        return resolve(context,null);
    }
    public ResolvedCredential resolve(CredentialExecutionContext context,String accountPassword) {
        if (context==null) throw FortressException.denied();
        Issued ticket=issued.remove(context.executionId());
        if (ticket==null || ticket.context()!=context || !clock.instant().isBefore(context.expiresAt())) throw FortressException.denied();
        // Always re-read current grants and current user/resource status after consuming the ticket.
        var account=mapper.credential(context.userId(),context.endpointId(),context.assetIpId(),ticket.accountId(),context.protocol());
        if (account==null) throw FortressException.denied();
        boolean storedPassword=account.getPassword()!=null && !account.getPassword().isEmpty();
        if (accountPassword!=null && (storedPassword || accountPassword.isEmpty() || accountPassword.length()>8192))
            throw FortressException.invalid("此账号不接受此次输入的密码，请刷新授权后重试");
        if ("vnc".equals(context.protocol()) && !storedPassword && accountPassword==null)
            throw FortressException.invalid("所选授权账号未保存 VNC 密码，请输入本次连接的 VNC 密码，或由管理员配置托管密码");
        byte[] key=crypto.unwrap(account.getId(),account.getSecretKey());
        try {
            String password=storedPassword?crypto.open(account.getId(),"password",account.getPassword(),key):accountPassword;
            var schema=schemas.schemaFor(context.protocol());
            var params=account.getParamJson()==null?AccountParams.empty():codec.decodeStored(crypto.open(account.getId(),"params",account.getParamJson(),key),schema);
            if (!params.validate(schema).isEmpty()) throw new FortressException(503,"托管账号参数不可用");
            return new ResolvedCredential(account.getAccount(),password,params);
        } finally { Arrays.fill(key,(byte)0); }
    }
}
