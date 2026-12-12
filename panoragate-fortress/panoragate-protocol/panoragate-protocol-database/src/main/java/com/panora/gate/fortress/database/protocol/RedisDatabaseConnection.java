package com.panora.gate.fortress.database.protocol;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded RESP2 reader: oversized/streaming replies fail the connection, never skip unread bytes. */
public final class RedisDatabaseConnection implements DatabaseConnection {
    private final Socket socket;
    private final InputStream input;
    private final OutputStream output;
    private int budget,nodes;
    public RedisDatabaseConnection(Socket socket) throws IOException {this.socket=socket;input=new BufferedInputStream(socket.getInputStream());output=new BufferedOutputStream(socket.getOutputStream());}
    public void initialize(String username,String password,int database) throws IOException {
        if(password!=null && !password.isEmpty()) {
            if(username==null || username.isBlank() || "default".equals(username))send(List.of("AUTH",password));
            else send(List.of("AUTH",username,password));
            if(!"OK".equals(receive()))throw new IOException("Redis authentication failed");
        }
        if(database!=0){send(List.of("SELECT",Integer.toString(database)));if(!"OK".equals(receive()))throw new IOException("Redis database selection failed");}
        send(List.of("PING"));if(!"PONG".equals(receive()))throw new IOException("Redis target did not acknowledge");
    }
    @Override public Reply execute(String command) throws IOException {
        var args=DatabaseCommand.redis(command);send(args);String value=receive();
        return new Reply(List.of("结果"),List.of(List.of(value)),-1,false,"Redis 响应");
    }
    private void send(List<String> args) throws IOException {
        output.write(("*"+args.size()+"\r\n").getBytes(StandardCharsets.US_ASCII));
        for(String arg:args){byte[] bytes=arg.getBytes(StandardCharsets.UTF_8);output.write(("$"+bytes.length+"\r\n").getBytes(StandardCharsets.US_ASCII));output.write(bytes);output.write('\r');output.write('\n');}
        output.flush();
    }
    private String receive() throws IOException {budget=24000;nodes=0;return read(0);}
    private String read(int depth) throws IOException {
        if(depth>16 || ++nodes>1000 || --budget<0)throw new IOException("Redis response exceeds limit");
        int type=input.read();if(type<0)throw new EOFException();String size;
        return switch(type) {
            case '+'->line();
            case '-'->{line();throw new IOException("Redis target rejected command");}
            case ':'->"(integer) "+line();
            case '$'->{int length=number(line());if(length==-1)yield "(nil)";if(length<0 || length>budget)throw new IOException("Redis bulk reply exceeds limit");
                byte[] bytes=input.readNBytes(length);if(bytes.length!=length || input.read()!='\r' || input.read()!='\n')throw new IOException("Invalid Redis bulk frame");budget-=length;yield new String(bytes,StandardCharsets.UTF_8);}
            case '*'->{int count=number(line());if(count==-1)yield "(nil)";if(count<0 || count>1000)throw new IOException("Redis array exceeds limit");
                var values=new ArrayList<String>();for(int i=0;i<count;i++)values.add(read(depth+1));yield "["+String.join(", ",values)+"]";}
            default->throw new IOException("Unsupported Redis response");
        };
    }
    private String line() throws IOException {
        var bytes=new ByteArrayOutputStream();int value;
        while((value=input.read())!='\r'){if(value<0)throw new EOFException();if(--budget<0 || bytes.size()>=8192)throw new IOException("Redis line exceeds limit");bytes.write(value);}
        if(input.read()!='\n')throw new IOException("Invalid Redis line");return bytes.toString(StandardCharsets.UTF_8);
    }
    private static int number(String raw) throws IOException {try{return Integer.parseInt(raw);}catch(NumberFormatException ex){throw new IOException("Invalid Redis length");}}
    @Override public void close() {try{socket.close();}catch(IOException ignored){}}
}
