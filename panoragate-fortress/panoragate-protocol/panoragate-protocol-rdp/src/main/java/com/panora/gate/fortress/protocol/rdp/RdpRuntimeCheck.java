package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.protocol.rdp.FreeRdpNative;

/** Offline native ABI check. Creates no network connection. */
public final class RdpRuntimeCheck {
    private RdpRuntimeCheck() { }
    public static void main(String[] arguments) throws Exception {
        String error=FreeRdpNativeLibrary.readinessError("");
        if(error!=null)throw new IllegalStateException(error);
        if(FreeRdpNative.nativeGraphicsAbi() != 2
                || FreeRdpNative.nativeProtocolReplayAbi() != FreeRdpNative.PROTOCOL_AUDIT_ABI)throw new IllegalStateException("Unsupported graphics ABI");
        long handle=FreeRdpNative.nativeCreate(new FreeRdpNative.Callback() {
            @Override public boolean onNativeReady(int w,int h){return true;}
            @Override public boolean onNativeGraphics(byte[] command,int frameId,boolean endFrame){return true;}
            @Override public void onNativeClipboard(String text) { }
            @Override public void onNativeStatus(String text) { }
            @Override public void onNativeError(String text) { }
        });
        if(handle==0)throw new IllegalStateException("RDP native context unavailable");
        FreeRdpNative.nativeDestroy(handle);
        try (var process = RdpReplayWorker.process()) {
            var request = new com.alibaba.fastjson2.JSONObject();
            request.put("action", "check");
            process.execute(request, () -> { }, 30);
        }
        System.out.println("PanoraGate RDP: bundled graphics JNI, SMRP capture ABI and offline replay OK");
    }
}
