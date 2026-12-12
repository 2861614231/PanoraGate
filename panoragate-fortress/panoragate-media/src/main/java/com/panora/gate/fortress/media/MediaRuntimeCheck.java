package com.panora.gate.fortress.media;

import java.util.*;

/** Offline readiness check. Starts and disposes one native media worker without contacting a target. */
public final class MediaRuntimeCheck {
    private MediaRuntimeCheck() { }
    public static void main(String[] arguments) throws Exception {
        var settings=new MediaSettings();settings.setExternalFrames(true);
        try(var process=VideoMediaProcess.open(UUID.randomUUID().toString(),settings,Map.of(),new VideoMediaProcess.Listener() {
            @Override public void onOpen(VideoMediaProcess process) { }
            @Override public void onMessage(String payload) { }
            @Override public void onClosed() { }
        })) {
            System.out.println("PanoraGate media worker: native initialization and packaged child launcher OK");
        }
    }
}
