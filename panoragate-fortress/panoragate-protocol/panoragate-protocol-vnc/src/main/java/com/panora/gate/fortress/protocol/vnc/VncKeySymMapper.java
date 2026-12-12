package com.panora.gate.fortress.protocol.vnc;

import java.util.Map;

/** Browser KeyboardEvent key/code to X11 KeySym mapping used by RFB key events. */
final class VncKeySymMapper {

    private static final Map<String, Integer> NAMED_KEYS = Map.ofEntries(
            Map.entry("Backspace", 0xff08), Map.entry("Tab", 0xff09),
            Map.entry("Enter", 0xff0d), Map.entry("Escape", 0xff1b),
            Map.entry("Delete", 0xffff), Map.entry("Insert", 0xff63),
            Map.entry("Home", 0xff50), Map.entry("End", 0xff57),
            Map.entry("PageUp", 0xff55), Map.entry("PageDown", 0xff56),
            Map.entry("ArrowLeft", 0xff51), Map.entry("ArrowUp", 0xff52),
            Map.entry("ArrowRight", 0xff53), Map.entry("ArrowDown", 0xff54),
            Map.entry("CapsLock", 0xffe5), Map.entry("NumLock", 0xff7f),
            Map.entry("ScrollLock", 0xff14), Map.entry("PrintScreen", 0xff61),
            Map.entry("Pause", 0xff13), Map.entry("ContextMenu", 0xff67),
            Map.entry("Clear", 0xff0b)
    );

    private VncKeySymMapper() {
    }

    static int map(String key, String code) {
        if (key == null || key.isEmpty() || "Unidentified".equals(key)
                || "Process".equals(key) || "Dead".equals(key)) return 0;
        Integer named = NAMED_KEYS.get(key);
        if (named != null) return named;
        if (key.startsWith("F") && key.length() <= 3) {
            try {
                int number = Integer.parseInt(key.substring(1));
                if (number >= 1 && number <= 35) return 0xffbe + number - 1;
            } catch (NumberFormatException ignored) {
            }
        }
        switch (key) {
            case "Shift": return "ShiftRight".equals(code) ? 0xffe2 : 0xffe1;
            case "Control": return "ControlRight".equals(code) ? 0xffe4 : 0xffe3;
            case "Alt": return "AltRight".equals(code) ? 0xffea : 0xffe9;
            case "Meta": return "MetaRight".equals(code) ? 0xffec : 0xffeb;
            default: break;
        }
        if (key.codePointCount(0, key.length()) != 1) return 0;
        return unicodeKeySym(key.codePointAt(0));
    }

    static int unicodeKeySym(int codePoint) {
        if (!Character.isValidCodePoint(codePoint)) return 0;
        if (codePoint <= 0xff) return codePoint;
        return 0x01000000 | codePoint;
    }
}
