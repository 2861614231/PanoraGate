package com.panora.gate.fortress.spi;

public interface FortressProtocol extends AccountParamSchemaProvider {
    enum Family { SSH, DATABASE, DESKTOP }

    Family family();
}
