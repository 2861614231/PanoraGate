package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.FortressProtocol;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class SshProtocol implements FortressProtocol {
    @Override public String protocol() {return "ssh";}
    @Override public Family family() {return Family.SSH;}
    @Override public AccountParamSchema schema() {return AccountParamSchema.of(protocol(),List.of());}
}
