package com.panora.gate.bootstrap.keys;

/** Only fixed, operator-safe messages; never include secret values or JDBC parameters. */
final class KeyManagementException extends IllegalStateException {
    KeyManagementException(String message) { super(message); }
}
