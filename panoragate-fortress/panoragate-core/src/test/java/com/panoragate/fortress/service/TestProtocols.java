package com.panoragate.fortress.service;

import com.panoragate.fortress.database.protocol.MySqlPlugin;
import com.panoragate.fortress.database.protocol.PostgreSqlPlugin;
import com.panoragate.fortress.database.protocol.RedisPlugin;
import com.panoragate.fortress.protocol.rdp.RdpProtocol;
import com.panoragate.fortress.protocol.vnc.VncProtocol;
import com.panoragate.fortress.ssh.SshProtocol;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods=false)
@Import({ProtocolRegistry.class,MySqlPlugin.class,PostgreSqlPlugin.class,RedisPlugin.class,SshProtocol.class,RdpProtocol.class,VncProtocol.class})
public class TestProtocols {
    public static ProtocolRegistry registry() {
        return new ProtocolRegistry(List.of(new MySqlPlugin(),new PostgreSqlPlugin(),new RedisPlugin(),
                new SshProtocol(),new RdpProtocol(),new VncProtocol()));
    }
}
