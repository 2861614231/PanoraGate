package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParamField;
import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.AccountParams;
import java.util.List;
import java.util.Properties;
import org.springframework.stereotype.Component;

@Component
public class PostgreSqlPlugin extends AbstractJdbcPlugin {
    @Override public String protocol() {return "postgresql";}

    @Override public AccountParamSchema schema() {
        return AccountParamSchema.of(protocol(),List.of(DatabaseConnector.tlsField(),
                AccountParamField.requiredText("database","初始数据库","如 postgres"),
                AccountParamField.text("schema","默认 Schema（可空）")));
    }

    @Override protected void configure(Properties properties,AccountParams params,String tls) {
        properties.setProperty("sslmode",tls);properties.setProperty("connectTimeout","5");properties.setProperty("socketTimeout","20");
        properties.setProperty("sslfactory","org.postgresql.ssl.DefaultJavaSSLFactory");
        properties.setProperty("cancelSignalTimeout","2");properties.setProperty("ApplicationName","PanoraGate");
        properties.setProperty("maxResultBuffer","1048576");
        String schema=params.getString("schema",null);
        if(schema!=null) {
            if(schema.length()>128 || !schema.matches("[A-Za-z_][A-Za-z0-9_]*"))
                throw new IllegalArgumentException("Schema 名称不受支持");
            properties.setProperty("currentSchema",schema);
        }
    }
}
