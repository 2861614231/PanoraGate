package com.panora.gate.fortress.protocol.vnc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VncKeySymMapperTest {

    @Test
    void mapsBrowserNamedKeysAndModifiers() {
        assertEquals(0xff0d, VncKeySymMapper.map("Enter", "Enter"));
        assertEquals(0xffe4, VncKeySymMapper.map("Control", "ControlRight"));
        assertEquals(0xffc6, VncKeySymMapper.map("F9", "F9"));
    }

    @Test
    void mapsLatinOneAndUnicodeCodePoints() {
        assertEquals('A', VncKeySymMapper.map("A", "KeyA"));
        assertEquals(0x00e9, VncKeySymMapper.map("\u00e9", "KeyE"));
        assertEquals(0x01004e2d, VncKeySymMapper.map("\u4e2d", "KeyZ"));
    }

    @Test
    void ignoresUnsupportedBrowserKeyValues() {
        assertEquals(0, VncKeySymMapper.map("Unidentified", ""));
        assertEquals(0, VncKeySymMapper.map("Dead", "KeyE"));
        assertEquals(0, VncKeySymMapper.map("ab", "KeyA"));
        assertEquals(0, VncKeySymMapper.unicodeKeySym(0x110000));
    }
}
