/*
 * Derived from Termux terminal-emulator, Apache License 2.0.
 * https://github.com/termux/termux-app
 * Upstream: 8629e632fcb95da272221be327db653fb24befe9 (2026-09-26).
 * Copyright (C) 2011-2023 Jack Palevich and Termux contributors.
 * Modified: headless callbacks; Android session and UI dependencies removed.
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package com.panora.gate.fortress.ssh.vt;

public interface TerminalSessionClient {
    default Integer getTerminalCursorStyle() { return null; }
    default void onTerminalCursorStateChange(boolean state) { }
}
