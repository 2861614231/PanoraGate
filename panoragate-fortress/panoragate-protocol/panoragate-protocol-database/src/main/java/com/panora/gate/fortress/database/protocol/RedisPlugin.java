package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParamField;
import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.AccountParams;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.springframework.stereotype.Component;

@Component
public class RedisPlugin implements DatabasePlugin {
    @Override public String protocol() {return "redis";}

    @Override public AccountParamSchema schema() {
        return AccountParamSchema.of(protocol(),List.of(DatabaseConnector.tlsField(),
                AccountParamField.select("mode","部署模式","standalone",List.of(
                        AccountParamField.option("standalone","单机"),AccountParamField.option("cluster","集群"),
                        AccountParamField.option("sentinel","哨兵"))),
                AccountParamField.numberWhen("database","库序号",0,"mode=standalone"),
                AccountParamField.requiredTextWhen("sentinelMaster","哨兵主节点名","如 mymaster","mode=sentinel"),
                AccountParamField.text("nodes","集群/哨兵节点（host:port，逗号分隔）")));
    }

    @Override public void validateCommand(String command) {DatabaseCommand.redis(command);}

    @Override public DatabaseConnection open(String host,int port,String user,String password,AccountParams params) throws Exception {
        DatabaseConnector.validateAddress(host,port);
        String tls=DatabaseConnector.tlsMode(params);
        if(!"standalone".equals(params.getString("mode","standalone")))
            throw new IllegalArgumentException("Redis 网页运维当前仅支持单机；集群和哨兵尚未迁移");
        int database=params.getInt("database",0);
        if(database<0 || database>65535)throw new IllegalArgumentException("Redis 库序号必须在 0 至 65535 之间");
        Socket socket="verify-full".equals(tls)?SSLSocketFactory.getDefault().createSocket():new Socket();
        try {
            socket.connect(new InetSocketAddress(host,port),5000);socket.setSoTimeout(20000);
            if(socket instanceof SSLSocket ssl) {
                var config=ssl.getSSLParameters();config.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(config);ssl.startHandshake();
            }
            var connection=new RedisDatabaseConnection(socket);
            connection.initialize(user,password,database);
            return connection;
        } catch(Exception ex) {
            try {socket.close();} catch(Exception closeError) {ex.addSuppressed(closeError);}
            throw ex;
        }
    }
}
