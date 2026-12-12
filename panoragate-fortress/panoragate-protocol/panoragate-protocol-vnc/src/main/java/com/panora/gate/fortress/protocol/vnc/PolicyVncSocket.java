package com.panora.gate.fortress.protocol.vnc;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Socket facade that observes remote closure and removes RFB SecurityType None
 * before Vernacular performs its fixed security-type preference selection.
 */
final class PolicyVncSocket extends Socket {

    private static final byte SECURITY_NONE = 1;
    private static final byte[] POLICY_MESSAGE =
            "VNC SecurityType None is disabled by fortress policy".getBytes(StandardCharsets.UTF_8);

    private final Socket delegate;
    private final InputStream input;

    PolicyVncSocket(Socket delegate, boolean allowInsecureNoAuth,
                    Consumer<IOException> terminationListener) throws IOException {
        this.delegate = delegate;
        this.input = new PolicyInputStream(delegate.getInputStream(), allowInsecureNoAuth,
                terminationListener == null ? ignored -> { } : terminationListener);
    }

    @Override public InputStream getInputStream() { return input; }
    @Override public OutputStream getOutputStream() throws IOException { return delegate.getOutputStream(); }
    @Override public synchronized void close() throws IOException { delegate.close(); }
    @Override public boolean isClosed() { return delegate.isClosed(); }
    @Override public boolean isConnected() { return delegate.isConnected(); }
    @Override public SocketAddress getRemoteSocketAddress() { return delegate.getRemoteSocketAddress(); }
    @Override public void setSoTimeout(int timeout) throws java.net.SocketException { delegate.setSoTimeout(timeout); }
    @Override public int getSoTimeout() throws java.net.SocketException { return delegate.getSoTimeout(); }

    private static final class PolicyInputStream extends InputStream {
        private enum State { BANNER, SECURITY, PASSTHROUGH }

        private final InputStream delegate;
        private final boolean allowInsecureNoAuth;
        private final Consumer<IOException> terminationListener;
        private final AtomicBoolean terminationReported = new AtomicBoolean();
        private State state = State.BANNER;
        private byte[] pending = new byte[0];
        private int pendingOffset;
        private int negotiatedMinor;

        private PolicyInputStream(InputStream delegate, boolean allowInsecureNoAuth,
                                  Consumer<IOException> terminationListener) {
            this.delegate = delegate;
            this.allowInsecureNoAuth = allowInsecureNoAuth;
            this.terminationListener = terminationListener;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int count = read(one, 0, 1);
            return count < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (target == null) throw new NullPointerException("target");
            if (offset < 0 || length < 0 || length > target.length - offset) {
                throw new IndexOutOfBoundsException();
            }
            if (length == 0) return 0;
            try {
                while (pendingOffset >= pending.length && state != State.PASSTHROUGH) {
                    prepareNextBlock();
                }
                if (pendingOffset < pending.length) {
                    int count = Math.min(length, pending.length - pendingOffset);
                    System.arraycopy(pending, pendingOffset, target, offset, count);
                    pendingOffset += count;
                    return count;
                }
                int count = delegate.read(target, offset, length);
                if (count < 0) reportTermination(null);
                return count;
            } catch (IOException failure) {
                reportTermination(failure);
                throw failure;
            }
        }

        @Override public int available() throws IOException {
            return Math.max(0, pending.length - pendingOffset) + delegate.available();
        }

        @Override public void close() throws IOException { delegate.close(); }

        private void prepareNextBlock() throws IOException {
            if (state == State.BANNER) {
                byte[] banner = readFully(12);
                String value = new String(banner, StandardCharsets.US_ASCII);
                if (!value.matches("RFB \\d{3}\\.\\d{3}\\n")) {
                    throw new IOException("Invalid RFB protocol banner");
                }
                negotiatedMinor = Math.min(Integer.parseInt(value.substring(8, 11)), 8);
                setPending(banner);
                state = allowInsecureNoAuth ? State.PASSTHROUGH : State.SECURITY;
                return;
            }
            if (negotiatedMinor <= 6) prepareRfb33Security();
            else prepareRfb37Security();
            state = State.PASSTHROUGH;
        }

        private void prepareRfb33Security() throws IOException {
            byte[] type = readFully(4);
            int value = ((type[0] & 0xff) << 24) | ((type[1] & 0xff) << 16)
                    | ((type[2] & 0xff) << 8) | (type[3] & 0xff);
            setPending(value == SECURITY_NONE ? rejectedRfb33() : type);
        }

        private void prepareRfb37Security() throws IOException {
            int count = readRequiredByte();
            if (count == 0) {
                setPending(new byte[]{0});
                return;
            }
            byte[] advertised = readFully(count);
            byte[] filtered = new byte[count];
            int filteredCount = 0;
            for (byte type : advertised) {
                if (type != SECURITY_NONE) filtered[filteredCount++] = type;
            }
            if (filteredCount == 0) {
                setPending(rejectedRfb37());
                return;
            }
            byte[] result = new byte[filteredCount + 1];
            result[0] = (byte) filteredCount;
            System.arraycopy(filtered, 0, result, 1, filteredCount);
            setPending(result);
        }

        private byte[] rejectedRfb33() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeInt(0);
            data.writeInt(POLICY_MESSAGE.length);
            data.write(POLICY_MESSAGE);
            return bytes.toByteArray();
        }

        private byte[] rejectedRfb37() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream data = new DataOutputStream(bytes);
            data.writeByte(0);
            data.writeInt(POLICY_MESSAGE.length);
            data.write(POLICY_MESSAGE);
            return bytes.toByteArray();
        }

        private int readRequiredByte() throws IOException {
            int value = delegate.read();
            if (value < 0) throw new EOFException("VNC server closed during RFB handshake");
            return value;
        }

        private byte[] readFully(int length) throws IOException {
            byte[] result = new byte[length];
            int offset = 0;
            while (offset < length) {
                int count = delegate.read(result, offset, length - offset);
                if (count < 0) throw new EOFException("VNC server closed during RFB handshake");
                offset += count;
            }
            return result;
        }

        private void setPending(byte[] value) {
            pending = Arrays.copyOf(value, value.length);
            pendingOffset = 0;
        }

        private void reportTermination(IOException failure) {
            if (terminationReported.compareAndSet(false, true)) terminationListener.accept(failure);
        }
    }
}
