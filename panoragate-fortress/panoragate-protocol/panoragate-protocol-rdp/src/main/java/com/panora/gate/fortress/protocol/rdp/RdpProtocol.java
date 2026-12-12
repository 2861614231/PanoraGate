package com.panora.gate.fortress.protocol.rdp;

import com.panora.gate.fortress.spi.AccountParamField;
import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.FortressProtocol;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class RdpProtocol implements FortressProtocol {
    @Override public String protocol() {return "rdp";}
    @Override public Family family() {return Family.DESKTOP;}
    @Override public AccountParamSchema schema() {
        return AccountParamSchema.of(protocol(),List.of(AccountParamField.text("domain","Windows 域（可空）")));
    }
}
