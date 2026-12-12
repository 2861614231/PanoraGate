package com.panora.gate.fortress.media;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class MediaSettingsTest {
    @ParameterizedTest
    @ValueSource(ints = {30, 60})
    void acceptsSupportedFrameRatesForInitializationAndUpdates(int fps) {
        MediaSettings settings = new MediaSettings();
        settings.setFramesPerSecond(fps);

        assertDoesNotThrow(settings::validate);
        assertEquals(fps, settings.command().getIntValue("fps"));
        assertDoesNotThrow(() -> MediaSettings.validateVideoFormat(1280, 720, fps));
    }

    @ParameterizedTest
    @ValueSource(ints = {Integer.MIN_VALUE, -1, 0, 1, 15, 20, 25, 29, 31, 59, 61, 120, Integer.MAX_VALUE})
    void rejectsOtherFrameRatesForInitializationAndUpdates(int fps) {
        MediaSettings settings = new MediaSettings();
        settings.setFramesPerSecond(fps);

        assertThrows(IllegalArgumentException.class, settings::validate);
        assertThrows(IllegalArgumentException.class, settings::command);
        assertThrows(IllegalArgumentException.class,
                () -> MediaSettings.validateVideoFormat(1280, 720, fps));
    }
}
