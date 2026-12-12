package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParamField;
import com.panora.gate.fortress.spi.AccountParamSchema;
import com.panora.gate.fortress.spi.AccountParams;
import java.util.List;
import java.util.Properties;
import org.springframework.stereotype.Component;

@Component
public class MySqlPlugin extends AbstractJdbcPlugin {
    @Override public String protocol() {return "mysql";}

    @Override public AccountParamSchema schema() {
        return AccountParamSchema.of(protocol(),List.of(DatabaseConnector.tlsField(),
                AccountParamField.requiredText("database","默认数据库","如 app_db"),
                AccountParamField.select("charset","字符集","utf8mb4",List.of(
                        AccountParamField.option("utf8mb4","utf8mb4"),AccountParamField.option("utf8","utf8"),
                        AccountParamField.option("gbk","gbk"),AccountParamField.option("latin1","latin1"))),
                AccountParamField.text("allowDatabases","允许切换的库（逗号分隔）")));
    }

    @Override protected void configure(Properties properties,AccountParams params,String tls) {
        properties.setProperty("sslMode","disable".equals(tls)?"DISABLED":"VERIFY_IDENTITY");
        properties.setProperty("connectTimeout","5000");properties.setProperty("socketTimeout","20000");
        properties.setProperty("allowMultiQueries","false");properties.setProperty("allowLoadLocalInfile","false");
        properties.setProperty("allowUrlInLocalInfile","false");properties.setProperty("allowPublicKeyRetrieval","false");
        properties.setProperty("autoDeserialize","false");properties.setProperty("allowLocalInfileInPath","");
        properties.setProperty("useInformationSchema","true");properties.setProperty("maxAllowedPacket","1048576");
        String charset=switch(params.getString("charset","utf8mb4")) {
            case "utf8mb4","utf8" -> "UTF-8";
            case "gbk" -> "GBK";
            case "latin1" -> "ISO-8859-1";
            default -> throw new IllegalArgumentException("字符集不受支持");
        };
        properties.setProperty("characterEncoding",charset);
    }

    @Override protected boolean usesMysqlStreaming() {return true;}
}
