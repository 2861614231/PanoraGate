package com.panoragate.fortress.protocol.vnc;

import com.panoragate.fortress.spi.AccountParamSchema;
import com.panoragate.fortress.spi.FortressProtocol;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class VncProtocol implements FortressProtocol {
    @Override public String protocol() {return "vnc";}
    @Override public Family family() {return Family.DESKTOP;}
    @Override public AccountParamSchema schema() {return AccountParamSchema.of(protocol(),List.of());}
}
