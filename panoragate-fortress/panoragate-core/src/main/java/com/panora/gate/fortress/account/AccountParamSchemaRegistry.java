package com.panora.gate.fortress.account;

import com.panora.gate.fortress.service.ProtocolRegistry;
import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.AccountParams;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class AccountParamSchemaRegistry {
    private final ProtocolRegistry protocols;

    public AccountParamSchemaRegistry(ProtocolRegistry protocols) {this.protocols=protocols;}

    public AccountParamSchema schemaFor(String protocol) {return protocols.require(protocol).schema();}

    public AccountParams withDefaults(String protocol,AccountParams params) {
        Map<String,Object> values=new LinkedHashMap<>();
        for(var field:schemaFor(protocol).fields()) {
            if(field.defaultValue()!=null)values.put(field.key(),field.defaultValue());
        }
        values.putAll(params.asMap());
        return AccountParams.of(values);
    }

    public List<String> knownProtocols() {return protocols.protocols();}
}
