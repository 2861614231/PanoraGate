/*
 * Derived from Termux terminal-emulator, Apache License 2.0.
 * https://github.com/termux/termux-app
 * Upstream: 8629e632fcb95da272221be327db653fb24befe9 (2026-09-26).
 * Copyright (C) 2011-2023 Jack Palevich and Termux contributors.
 * Modified: discard parser diagnostics, which may contain private terminal data.
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package com.panora.gate.fortress.ssh.vt;

final class Logger {
    private Logger() { }
    static void logError(TerminalSessionClient client, String tag, String message) { }
    static void logWarn(TerminalSessionClient client, String tag, String message) { }
    static void logStackTraceWithMessage(TerminalSessionClient client, String tag, String message, Throwable error) { }
}
