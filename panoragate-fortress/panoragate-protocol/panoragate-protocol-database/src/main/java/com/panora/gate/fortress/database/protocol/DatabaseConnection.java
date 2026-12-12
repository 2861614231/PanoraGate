package com.panora.gate.fortress.database.protocol;

import java.util.List;

/** A single target connection; lifecycle and serialized execution are owned by the server. */
public interface DatabaseConnection extends AutoCloseable {
    record Reply(List<String> columns,List<List<String>> rows,long affectedRows,boolean truncated,String message) { }
    Reply execute(String command) throws Exception;
    /** Must interrupt outstanding IO without waiting for the execute lock. */
    @Override void close();
}
