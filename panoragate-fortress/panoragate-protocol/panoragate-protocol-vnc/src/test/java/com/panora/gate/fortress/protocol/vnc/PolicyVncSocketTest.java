package com.panora.gate.fortress.protocol.vnc;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PolicyVncSocketTest {

    private static final byte[] RFB_33 = "RFB 003.003\n".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RFB_38 = "RFB 003.008\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    void removesNoneAndRetainsVncAuthenticationForRfb38() throws Exception {
        try (SocketPair pair = new SocketPair()) {
            writeServerBytes(pair.server, RFB_38, new byte[]{2, 1, 2});

            try (PolicyVncSocket socket = new PolicyVncSocket(pair.client, false, ignored -> { })) {
                DataInputStream input = new DataInputStream(socket.getInputStream());
                assertArrayEquals(RFB_38, input.readNBytes(RFB_38.length));
                assertEquals(1, input.readUnsignedByte());
                assertEquals(2, input.readUnsignedByte());
            }
        }
    }

    @Test
    void rejectsNoneOnlyForRfb38() throws Exception {
        try (SocketPair pair = new SocketPair()) {
            writeServerBytes(pair.server, RFB_38, new byte[]{1, 1});

            try (PolicyVncSocket socket = new PolicyVncSocket(pair.client, false, ignored -> { })) {
                DataInputStream input = new DataInputStream(socket.getInputStream());
                assertArrayEquals(RFB_38, input.readNBytes(RFB_38.length));
                assertEquals(0, input.readUnsignedByte());
                assertEquals("VNC SecurityType None is disabled by fortress policy", readReason(input));
            }
        }
    }

    @Test
    void rejectsNoneOnlyForRfb33() throws Exception {
        try (SocketPair pair = new SocketPair()) {
            writeServerBytes(pair.server, RFB_33, new byte[]{0, 0, 0, 1});

            try (PolicyVncSocket socket = new PolicyVncSocket(pair.client, false, ignored -> { })) {
                DataInputStream input = new DataInputStream(socket.getInputStream());
                assertArrayEquals(RFB_33, input.readNBytes(RFB_33.length));
                assertEquals(0, input.readInt());
                assertEquals("VNC SecurityType None is disabled by fortress policy", readReason(input));
            }
        }
    }

    @Test
    void leavesNoneAvailableWhenExplicitlyAllowed() throws Exception {
        try (SocketPair pair = new SocketPair()) {
            byte[] securityTypes = {2, 1, 2};
            writeServerBytes(pair.server, RFB_38, securityTypes);

            try (PolicyVncSocket socket = new PolicyVncSocket(pair.client, true, ignored -> { })) {
                DataInputStream input = new DataInputStream(socket.getInputStream());
                assertArrayEquals(RFB_38, input.readNBytes(RFB_38.length));
                assertArrayEquals(securityTypes, input.readNBytes(securityTypes.length));
            }
        }
    }

    private static String readReason(DataInputStream input) throws IOException {
        int length = input.readInt();
        return new String(input.readNBytes(length), StandardCharsets.UTF_8);
    }

    private static void writeServerBytes(Socket server, byte[]... blocks) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (byte[] block : blocks) bytes.write(block);
        server.getOutputStream().write(bytes.toByteArray());
        server.getOutputStream().flush();
    }

    private static final class SocketPair implements AutoCloseable {
        private final ServerSocket listener;
        private final Socket client;
        private final Socket server;

        private SocketPair() throws IOException {
            listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            client = new Socket(listener.getInetAddress(), listener.getLocalPort());
            server = listener.accept();
        }

        @Override
        public void close() throws IOException {
            try {
                client.close();
            } finally {
                try {
                    server.close();
                } finally {
                    listener.close();
                }
            }
        }
    }
}
