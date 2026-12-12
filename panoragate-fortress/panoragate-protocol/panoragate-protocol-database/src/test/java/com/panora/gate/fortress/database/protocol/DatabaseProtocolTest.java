package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParams;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import com.panora.gate.fortress.spi.AccountParamSchema;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseProtocolTest {
    @Test void discoversNewJdbcPluginWithoutEditingConnector() throws Exception {
        try(var context=new AnnotationConfigApplicationContext(DatabaseConnector.class,TestJdbcPlugin.class)) {
            var connector=context.getBean(DatabaseConnector.class);
            assertTrue(connector.requiresDatabaseName("test-jdbc"));
            assertThrows(IllegalArgumentException.class,()->connector.validateCommand("unregistered","select 1"));
            assertThrows(IllegalArgumentException.class,()->connector.validateCommand("test-jdbc","select 1; select 2"));
            try(var connection=connector.open("test-jdbc","127.0.0.1",1234,"sa","",AccountParams.of(Map.of("database","test")))) {
                assertEquals(List.of(List.of("7")),connection.execute("select 7").rows());
            }
        }
        assertThrows(IllegalStateException.class,()->new DatabaseConnector(List.of(new MySqlPlugin(),new MySqlPlugin())));
    }

    static class TestJdbcPlugin extends AbstractJdbcPlugin {
        @Override public String protocol() {return "test-jdbc";}
        @Override public AccountParamSchema schema() {return AccountParamSchema.of(protocol(),List.of());}
        @Override protected String jdbcUrl(String host,int port,String database) {return "jdbc:h2:mem:plugin-discovery";}
        @Override protected void configure(Properties properties,AccountParams params,String tls) { }
    }

    @ParameterizedTest @ValueSource(strings={"select 1; select 2","select 'unterminated","/* unfinished","select 1; /* x */ delete from x","/*!select 1;delete from x*/","select $$x$$","select E'a\\'b'; delete from x","select 1 /* /* nested */ */"})
    void rejectsAmbiguousSqlAndBatches(String command){assertThrows(IllegalArgumentException.class,()->DatabaseCommand.sql(command));}
    @ParameterizedTest @ValueSource(strings={"select 'a;b'","select 1; -- trailing comment","/* leading */ select \"semi;colon\";","select 'it''s safe';"})
    void acceptsSingleStandardSql(String command){assertEquals(command,DatabaseCommand.sql(command));}
    @Test void parsesQuotedRedisValuesAndRejectsConnectionStateChanges(){
        assertEquals(List.of("SET","spaced key","line\nvalue"),DatabaseCommand.redis("set 'spaced key' \"line\\nvalue\""));
        assertEquals(List.of("SET","empty",""),DatabaseCommand.redis("set empty ''"));
        for(String command:List.of("AUTH secret","select 1","CLIENT REPLY OFF","MULTI","MONITOR","subscribe x","set 'broken","set x \\"))
            assertThrows(IllegalArgumentException.class,()->DatabaseCommand.redis(command));
    }
    @Test void jdbcReadsNullsUpdatesAndBoundsRowsColumnsAndCells() throws Exception {
        try(var c=DriverManager.getConnection("jdbc:h2:mem:database_protocol;DB_CLOSE_DELAY=-1")) {
            var client=new JdbcDatabaseConnection(c,false);
            client.execute("create table sample(id int, value_text varchar)");
            assertEquals(1,client.execute("insert into sample values(1, null)").affectedRows());
            assertNull(client.execute("select value_text from sample").rows().getFirst().getFirst());
            var many=client.execute("select X, repeat('a',3000) as text_value from system_range(1,400)");
            assertTrue(many.truncated());assertTrue(many.rows().size()<=200);assertEquals(2048,many.rows().getFirst().get(1).length());
            var total=many.rows().stream().flatMap(Collection::stream).filter(Objects::nonNull).mapToInt(String::length).sum();assertTrue(total<=24000);
            client.close();assertTrue(c.isClosed());
        }
    }
    @Test void redisWireAuthenticatesAclSelectsConfiguredDatabaseAndPreservesSpaces() throws Exception {
        var received=new CopyOnWriteArrayList<String>();
        try(var server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var target=pool.submit(()->{try(var socket=server.accept()) {var in=socket.getInputStream();var out=socket.getOutputStream();
                for(int turn=0;turn<4;turn++) {var args=readCommand(in);received.add(String.join("|",args));
                    out.write((turn==2?"+PONG\r\n":turn==3?"$11\r\nhello world\r\n":"+OK\r\n").getBytes(StandardCharsets.UTF_8));out.flush();}
            }return true;});
            try(var connection=new DatabaseConnector(List.of(new MySqlPlugin(),new PostgreSqlPlugin(),new RedisPlugin())).open("redis","127.0.0.1",server.getLocalPort(),"operator","synthetic-secret",AccountParams.of(Map.of("tlsMode","disable","database",2)))){
                assertEquals("hello world",connection.execute("GET 'spaced key'").rows().getFirst().getFirst());
            }
            assertTrue(target.get(5,TimeUnit.SECONDS));
        }
        assertEquals(List.of("AUTH|operator|synthetic-secret","SELECT|2","PING","GET|spaced key"),received);
    }
    @ParameterizedTest @ValueSource(strings={"$99999999\r\n","*9999999\r\n","*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n*1\r\n", "$4\r\nabc", "?unexpected\r\n"})
    void redisRejectsOversizedNestedAndIncompleteReplies(String response) throws Exception {
        try(var server=new ServerSocket(0,1,InetAddress.getLoopbackAddress());var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var target=pool.submit(()->{try(var socket=server.accept()){readCommand(socket.getInputStream());socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));}return true;});
            try(var socket=new Socket("127.0.0.1",server.getLocalPort());var client=new RedisDatabaseConnection(socket)){
                socket.setSoTimeout(1000);assertThrows(IOException.class,()->client.execute("GET sample"));
            }assertTrue(target.get(5,TimeUnit.SECONDS));
        }
    }
    @Test void invalidConfigurationCannotBecomeJdbcPropertiesOrNetworkRedirects(){
        var connector=new DatabaseConnector(List.of(new MySqlPlugin(),new PostgreSqlPlugin(),new RedisPlugin()));
        for(String host:List.of("127.0.0.1/db?password=x","host,another","host@other","host\\path"))
            assertThrows(IllegalArgumentException.class,()->connector.open("mysql",host,3306,"u","p",AccountParams.empty()));
        assertThrows(IllegalArgumentException.class,()->connector.open("redis","127.0.0.1",6379,"u","p",AccountParams.of(Map.of("mode","cluster"))));
        assertThrows(IllegalArgumentException.class,()->connector.open("redis","127.0.0.1",6379,"u","p",AccountParams.of(Map.of("database",-1))));
        assertThrows(IllegalArgumentException.class,()->connector.open("postgresql","127.0.0.1",5432,"u","p",AccountParams.of(Map.of("database","db","schema","public?sslmode=disable"))));
    }
    @Test void jdbcTlsUsesVerifiedDefaultsAndCannotBeChangedByDatabaseText() throws Exception {
        var urls=new ArrayList<String>();var options=new ArrayList<Properties>();var connection=mock(Connection.class);
        try(var driver=mockStatic(DriverManager.class)) {
            driver.when(()->DriverManager.getConnection(anyString(),any(Properties.class))).thenAnswer(call->{
                urls.add(call.getArgument(0));var copy=new Properties();copy.putAll((Properties)call.getArgument(1));options.add(copy);return connection;
            });
            var connector=new DatabaseConnector(List.of(new MySqlPlugin(),new PostgreSqlPlugin(),new RedisPlugin()));
            try(var mysql=connector.open("mysql","127.0.0.1",3306,"operator","synthetic",AccountParams.of(Map.of("database","db?sslMode=DISABLED")));
                var postgres=connector.open("postgresql","127.0.0.1",5432,"operator","synthetic",AccountParams.of(Map.of("database","example")))) {
                assertTrue(urls.getFirst().endsWith("/db%3FsslMode%3DDISABLED"));
                assertEquals("VERIFY_IDENTITY",options.getFirst().getProperty("sslMode"));
                assertEquals("false",options.getFirst().getProperty("allowMultiQueries"));
                assertEquals("false",options.getFirst().getProperty("allowLoadLocalInfile"));
                assertEquals("false",options.getFirst().getProperty("allowPublicKeyRetrieval"));
                assertEquals("verify-full",options.getLast().getProperty("sslmode"));
                assertEquals("org.postgresql.ssl.DefaultJavaSSLFactory",options.getLast().getProperty("sslfactory"));
                assertEquals("1048576",options.getLast().getProperty("maxResultBuffer"));
            }
        }
    }
    private static List<String> readCommand(InputStream in) throws IOException {
        int count=Integer.parseInt(line(in).substring(1));var values=new ArrayList<String>();
        for(int i=0;i<count;i++){int size=Integer.parseInt(line(in).substring(1));values.add(new String(in.readNBytes(size),StandardCharsets.UTF_8));if(in.read()!='\r' || in.read()!='\n')throw new IOException();}
        return values;
    }
    private static String line(InputStream in) throws IOException {var b=new ByteArrayOutputStream();int c;while((c=in.read())!='\r'){if(c<0)throw new EOFException();b.write(c);}if(in.read()!='\n')throw new IOException();return b.toString(StandardCharsets.UTF_8);}
}
