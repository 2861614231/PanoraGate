package com.panora.gate.fortress.audit.process;
/** Packaged runtime check. Does not start Spring or connect to any target. */
public final class AuditRuntimeCheck {
    public static void main(String[] arguments) throws Exception {
        NativeRdpRecorder.load();NativeVncRecorder.load();
        System.out.println("PanoraGate audit: RDP/VNC ABI 2 loaded in isolated workers and exited successfully");
    }
}
