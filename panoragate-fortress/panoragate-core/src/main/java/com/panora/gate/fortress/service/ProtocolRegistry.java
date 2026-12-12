package com.panora.gate.fortress.service;

import com.panora.gate.fortress.spi.FortressProtocol;
import com.panora.gate.fortress.spi.FortressProtocol.Family;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class ProtocolRegistry {
    private final Map<String,FortressProtocol> protocols;

    public ProtocolRegistry(List<FortressProtocol> providers) {
        var registry=new LinkedHashMap<String,FortressProtocol>();
        for(var provider:providers) {
            String protocol=provider.protocol();
            if(!validName(protocol) || List.of("database","desktop").contains(protocol)
                    || provider.family()==null || !protocol.equals(provider.schema().protocol()))
                throw new IllegalStateException("Invalid fortress protocol declaration: "+protocol);
            if(registry.putIfAbsent(protocol,provider)!=null)
                throw new IllegalStateException("Duplicate fortress protocol: "+protocol);
        }
        protocols=Map.copyOf(registry);
    }

    public boolean supports(String protocol) {return protocol!=null && protocols.containsKey(protocol);}

    static boolean validName(String protocol) {return protocol!=null && protocol.matches("[a-z][a-z0-9_-]{0,31}");}

    public boolean supports(String protocol,Family family) {
        return supports(protocol) && protocols.get(protocol).family()==family;
    }

    public boolean supportsCommands(String protocol) {
        return supports(protocol,Family.SSH) || supports(protocol,Family.DATABASE);
    }

    public FortressProtocol require(String protocol) {
        if(!supports(protocol))throw FortressException.invalid("不支持的协议");
        return protocols.get(protocol);
    }

    public List<String> protocols(Family family) {
        return protocols.values().stream().filter(provider->provider.family()==family)
                .map(FortressProtocol::protocol).sorted().toList();
    }

    public List<String> protocols() {return protocols.keySet().stream().sorted().toList();}
}
