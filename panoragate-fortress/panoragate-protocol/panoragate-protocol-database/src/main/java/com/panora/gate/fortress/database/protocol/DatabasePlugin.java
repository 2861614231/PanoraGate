package com.panora.gate.fortress.database.protocol;

import com.panora.gate.fortress.spi.AccountParams;
import com.panora.gate.fortress.spi.FortressProtocol;

public interface DatabasePlugin extends FortressProtocol {
    @Override default Family family() {return Family.DATABASE;}

    DatabaseConnection open(String host,int port,String username,String password,AccountParams params) throws Exception;

    void validateCommand(String command);

    default boolean requiresDatabaseName() {return false;}
}
