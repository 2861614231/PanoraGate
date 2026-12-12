package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParams;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Objects;
import java.util.Properties;

public abstract class AbstractJdbcPlugin implements DatabasePlugin {
    @Override public final DatabaseConnection open(String host,int port,String username,String password,AccountParams params) throws Exception {
        DatabaseConnector.validateAddress(host,port);
        String tls=DatabaseConnector.tlsMode(params);
        String database=params.getString("database",null);
        if(database==null || database.length()>128 || database.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("请配置目标数据库");
        var properties=new Properties();
        properties.setProperty("user",Objects.toString(username,""));
        properties.setProperty("password",Objects.toString(password,""));
        Connection connection;
        try {
            configure(properties,params,tls);
            String address=host.contains(":")?"["+host+"]":host;
            String encoded=URLEncoder.encode(database,StandardCharsets.UTF_8).replace("+","%20");
            connection=DriverManager.getConnection(jdbcUrl(address,port,encoded),properties);
        } finally {properties.clear();}
        try {
            connection.setNetworkTimeout(Runnable::run,20000);
            return new JdbcDatabaseConnection(connection,usesMysqlStreaming());
        } catch(Exception ex) {
            try {connection.close();} catch(Exception closeError) {ex.addSuppressed(closeError);}
            throw ex;
        }
    }

    @Override public void validateCommand(String command) {DatabaseCommand.sql(command);}

    @Override public boolean requiresDatabaseName() {return true;}

    protected String jdbcUrl(String host,int port,String database) {
        return "jdbc:"+protocol()+"://"+host+":"+port+"/"+database;
    }

    protected abstract void configure(Properties properties,AccountParams params,String tls);

    protected boolean usesMysqlStreaming() {return false;}
}
