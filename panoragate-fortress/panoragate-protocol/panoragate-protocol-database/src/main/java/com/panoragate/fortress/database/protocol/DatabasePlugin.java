package com.panoragate.fortress.database.protocol;

import com.panoragate.fortress.spi.AccountParams;
import com.panoragate.fortress.spi.FortressProtocol;

public interface DatabasePlugin extends FortressProtocol {
    @Override default Family family() {return Family.DATABASE;}

    DatabaseConnection open(String host,int port,String username,String password,AccountParams params) throws Exception;

    void validateCommand(String command);

    default boolean requiresDatabaseName() {return false;}
}
