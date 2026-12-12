package com.panora.gate.fortress.database.protocol;

import java.io.*;
import java.sql.*;
import java.util.*;

public final class JdbcDatabaseConnection implements DatabaseConnection {
    private final Connection connection;
    private final boolean mysql;
    public JdbcDatabaseConnection(Connection connection,boolean mysql) {this.connection=connection;this.mysql=mysql;}
    @Override public Reply execute(String command) throws Exception {
        DatabaseCommand.sql(command);
        try(var statement=connection.createStatement(ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY)) {
            statement.setQueryTimeout(15);statement.setMaxRows(201);statement.setMaxFieldSize(8192);
            if(mysql)statement.setFetchSize(Integer.MIN_VALUE);
            if(!statement.execute(command))return new Reply(List.of(),List.of(),statement.getLargeUpdateCount(),false,"语句已执行");
            try(var result=statement.getResultSet()) {
                var metadata=result.getMetaData();int count=metadata.getColumnCount(),columns=Math.min(count,50),remaining=24000;
                boolean truncated=count>columns;
                var names=new ArrayList<String>();
                for(int c=1;c<=columns;c++)names.add(bound(metadata.getColumnLabel(c),128));
                var rows=new ArrayList<List<String>>();
                while(result.next()) {
                    if(rows.size()>=200 || remaining<=0) {truncated=true;break;}
                    var row=new ArrayList<String>();
                    for(int c=1;c<=columns;c++) {
                        String value;
                        int type=metadata.getColumnType(c);
                        if(Set.of(Types.BINARY,Types.VARBINARY,Types.LONGVARBINARY,Types.BLOB).contains(type)) {
                            var stream=result.getBinaryStream(c);
                            if(stream==null)value=null;
                            else try(stream) {int limit=Math.min(512,Math.max(0,remaining/2));byte[] bytes=stream.readNBytes(limit+1);
                                if(bytes.length>limit)truncated=true;
                                value=HexFormat.of().formatHex(bytes,0,Math.min(limit,bytes.length));}
                        } else {
                            var reader=result.getCharacterStream(c);
                            if(reader==null)value=null;
                            else try(reader) {int limit=Math.min(2048,Math.max(0,remaining));char[] chars=new char[limit+1];int read=0,n;
                                while(read<chars.length && (n=reader.read(chars,read,chars.length-read))>0)read+=n;
                                if(read>limit)truncated=true;
                                value=new String(chars,0,Math.min(read,limit));}
                        }
                        if(value!=null)remaining-=value.length();row.add(value);
                    }
                    rows.add(Collections.unmodifiableList(row));
                }
                return new Reply(List.copyOf(names),List.copyOf(rows),-1,truncated,"返回 "+rows.size()+" 行");
            }
        }
    }
    private static String bound(String s,int max) {return s==null?"":s.substring(0,Math.min(s.length(),max));}
    @Override public void close() {try {connection.abort(Runnable::run);}catch(Exception ignored){}finally{try{connection.close();}catch(SQLException ignored){}}}
}
