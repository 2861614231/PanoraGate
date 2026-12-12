package com.panora.gate.fortress.protocol.vnc;

import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.FortressProtocol;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class VncProtocol implements FortressProtocol {
    @Override public String protocol() {return "vnc";}
    @Override public Family family() {return Family.DESKTOP;}
    @Override public AccountParamSchema schema() {return AccountParamSchema.of(protocol(),List.of());}
}
