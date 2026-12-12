package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParamField;
import com.panora.gate.fortress.spi.AccountParams;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class DatabaseConnector {
    private final Map<String,DatabasePlugin> plugins;

    public DatabaseConnector(List<DatabasePlugin> providers) {
        var registry=new LinkedHashMap<String,DatabasePlugin>();
        for(var provider:providers) {
            if(registry.putIfAbsent(provider.protocol(),provider)!=null)
                throw new IllegalStateException("Duplicate database plugin: "+provider.protocol());
        }
        plugins=Map.copyOf(registry);
    }

    public DatabaseConnection open(String protocol,String host,int port,String username,String password,AccountParams params) throws Exception {
        return plugin(protocol).open(host,port,username,password,params);
    }

    public void validateCommand(String protocol,String command) {plugin(protocol).validateCommand(command);}

    public boolean requiresDatabaseName(String protocol) {return plugin(protocol).requiresDatabaseName();}

    private DatabasePlugin plugin(String protocol) {
        var plugin=protocol==null?null:plugins.get(protocol);
        if(plugin==null)throw new IllegalArgumentException("协议不受支持");
        return plugin;
    }

    static void validateAddress(String host,int port) {
        if(host==null || !host.matches("[A-Za-z0-9.:%_-]+") || port<1 || port>65535)
            throw new IllegalArgumentException("目标地址或端口不受支持");
    }

    static String tlsMode(AccountParams params) {
        String tls=params.getString("tlsMode","verify-full");
        if(!Set.of("verify-full","disable").contains(tls))throw new IllegalArgumentException("目标 TLS 配置不受支持");
        return tls;
    }

    static AccountParamField tlsField() {
        return AccountParamField.select("tlsMode","目标 TLS","verify-full",List.of(
                AccountParamField.option("verify-full","校验证书与主机名"),AccountParamField.option("disable","关闭（仅受信网络）")));
    }
}
