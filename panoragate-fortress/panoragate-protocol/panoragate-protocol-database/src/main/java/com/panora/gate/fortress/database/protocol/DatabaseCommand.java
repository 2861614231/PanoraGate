package com.panora.gate.fortress.database.protocol;

import java.util.*;

/** Conservative framing checks, not a SQL semantic firewall. Target account privileges remain authoritative. */
public final class DatabaseCommand {
    private DatabaseCommand() { }
    public static String sql(String text) {
        requireSize(text);
        char quote=0; boolean ended=false,meaningful=false;
        for(int i=0;i<text.length();i++) {
            char c=text.charAt(i),next=i+1<text.length()?text.charAt(i+1):0;
            if(quote!=0) {
                // Reject dialect-dependent backslash escaping instead of ambiguously framing a batch.
                if(c=='\\')throw new IllegalArgumentException("SQL 字符串请使用标准引号转义，不支持反斜杠转义");
                if(c==quote) {if(next==quote)i++;else quote=0;} continue;
            }
            if(Character.isWhitespace(c))continue;
            if(c=='-' && next=='-') {while(i<text.length() && text.charAt(i)!='\n')i++;continue;}
            if(c=='#')throw new IllegalArgumentException("请使用标准 SQL 注释");
            if(c=='/' && next=='*') {
                int end=text.indexOf("*/",i+2);
                if(end<0 || text.substring(i+2,end).contains("/*") || i+2<text.length() && text.charAt(i+2)=='!')
                    throw new IllegalArgumentException("不支持嵌套或可执行 SQL 注释");
                i=end+1;continue;
            }
            if(ended)throw new IllegalArgumentException("每次只能提交一条 SQL 语句");
            if(c==';') {ended=true;continue;}
            if(c=='$' || c=='\\')throw new IllegalArgumentException("不支持 dollar 引号或客户端转义指令");
            meaningful=true;
            if(c=='\'' || c=='"' || c=='`')quote=c;
        }
        if(quote!=0 || !meaningful)throw new IllegalArgumentException("SQL 语句为空或引号不完整");
        return text.trim();
    }
    private static final Set<String> REDIS_STATE=Set.of("AUTH","HELLO","QUIT","SELECT","RESET","CLIENT","MONITOR",
        "SUBSCRIBE","PSUBSCRIBE","SSUBSCRIBE","UNSUBSCRIBE","PUNSUBSCRIBE","SUNSUBSCRIBE","SYNC","PSYNC","REPLCONF",
        "MULTI","EXEC","DISCARD","WATCH","UNWATCH");
    public static List<String> redis(String text) {
        requireSize(text);
        var parts=new ArrayList<String>();var part=new StringBuilder();char quote=0;boolean present=false;
        for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if(c=='\\') {
                if(++i==text.length())throw new IllegalArgumentException("命令转义不完整");
                char escaped=text.charAt(i);part.append(switch(escaped){case 'n'->'\n';case 'r'->'\r';case 't'->'\t';default->escaped;});present=true;
            } else if(quote!=0) {if(c==quote)quote=0;else part.append(c);}
            else if(c=='\'' || c=='"') {quote=c;present=true;}
            else if(Character.isWhitespace(c)) {if(present){parts.add(part.toString());part.setLength(0);present=false;}}
            else {part.append(c);present=true;}
        }
        if(quote!=0)throw new IllegalArgumentException("命令引号不完整");
        if(present)parts.add(part.toString());
        if(parts.isEmpty() || parts.size()>256 || !parts.getFirst().matches("[A-Za-z]+"))throw new IllegalArgumentException("Redis 命令格式错误");
        parts.set(0,parts.getFirst().toUpperCase(Locale.ROOT));
        if(REDIS_STATE.contains(parts.getFirst()))throw new IllegalArgumentException("网页控制台不支持切换认证、库、事务或流式订阅命令");
        return List.copyOf(parts);
    }
    private static void requireSize(String text) {
        if(text==null || text.isBlank() || text.length()>16384 || text.indexOf(0)>=0)throw new IllegalArgumentException("请输入不超过 16384 字符的命令");
    }
}
