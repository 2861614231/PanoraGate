package com.panora.gate.fortress.ssh;

import java.util.regex.Pattern;

/** Passive prompt recognition; never identifies a device by its address or vendor. */
public final class ShellPrompt {
    private static final Pattern CLI = Pattern.compile(
            "(?:<[^<>\\r\\n]{1,160}>|\\[[^\\[\\]\\r\\n]{1,160}\\]|"
                    + "[\\p{L}\\p{N}_./:@~-]+(?:\\([^()\\r\\n]{1,100}\\))?[>#])");
    private static final Pattern POSIX = Pattern.compile(
            "(?:.*[\\w.-]+@[\\w.-]+.*[$#]|\\[[^\\r\\n]+@[^\\r\\n]+\\].*[$#]|"
                    + "(?:bash|sh|zsh|ksh)(?:-[\\d.]+)?[$#]|.*(?:~|/)[^\\r\\n]*[$#]|[$#])");
    private static final String SHELL_ID = "[\\p{L}\\p{N}_.-]+@[\\p{L}\\p{N}_.-]+";
    private static final Pattern SHELL_PRIMARY = Pattern.compile(
            "(?:\\[" + SHELL_ID + " [^\\[\\]\\r\\n]+\\]|"
                    + SHELL_ID + ":[^\\r\\n]+|(?:bash|sh|zsh|ksh)(?:-[\\d.]+)?)[$#]");

    private ShellPrompt() { }

    public static boolean isPosix(String text) {
        return text != null && POSIX.matcher(text.strip()).matches();
    }

    public static boolean isCli(String text) {
        return text != null && !isPosix(text) && CLI.matcher(text.strip()).matches();
    }

    public static boolean isCommandPrompt(String text) { return isCli(text) || isPosix(text); }

    public static boolean isShellPrimary(String text) { return SHELL_PRIMARY.matcher(text).matches(); }
}
