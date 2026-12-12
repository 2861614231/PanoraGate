package com.panora.gate.fortress.protocol.rdp;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RdpWebSocketPropertiesTest {
    @Test
    void defaultsToGatewayCompatible64KiBEvenWhenOtherPropertiesAreBound() {
        assertEquals(65536, new RdpProperties().getWebsocketBinaryChunkBytes());
        RdpProperties properties = new Binder(new MapConfigurationPropertySource(Map.of(
                "fortress.management.rdp.native-library", "bound-library"
        ))).bind("fortress.management.rdp", RdpProperties.class).get();

        assertEquals("bound-library", properties.getNativeLibrary());
        assertEquals(65536, properties.getWebsocketBinaryChunkBytes());
    }

    @Test
    void bindsChunkSizeAtBothBoundariesAndCommonGatewayLimits() {
        for (int value : new int[]{1024, 65536, 131072, 64 * 1024 * 1024}) {
            assertEquals(value, bind(value).getWebsocketBinaryChunkBytes(), "Chunk size " + value);
        }
    }

    @Test
    void bindingRejectsChunkSizesOutsideTheSupportedRange() {
        for (int value : new int[]{Integer.MIN_VALUE, -1, 0, 1023, 64 * 1024 * 1024 + 1, Integer.MAX_VALUE}) {
            assertThrows(BindException.class, () -> bind(value), "Chunk size " + value);
        }
    }

    @Test
    void setterFailsImmediatelyAndPreservesThePreviousAcceptedValue() {
        RdpProperties properties = new RdpProperties();
        properties.setWebsocketBinaryChunkBytes(131072);

        for (int value : new int[]{-1, 0, 1023, 64 * 1024 * 1024 + 1}) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> properties.setWebsocketBinaryChunkBytes(value));
            assertEquals("fortress.management.rdp.websocket-binary-chunk-bytes must be in 1024..67108864",
                    failure.getMessage());
            assertEquals(131072, properties.getWebsocketBinaryChunkBytes());
        }
    }

    private static RdpProperties bind(int binaryChunkBytes) {
        return new Binder(new MapConfigurationPropertySource(Map.of(
                "fortress.management.rdp.websocket-binary-chunk-bytes", String.valueOf(binaryChunkBytes)
        ))).bind("fortress.management.rdp", RdpProperties.class).get();
    }
}
