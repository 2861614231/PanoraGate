package com.panora.gate.fortress.spi.browser;

/** WebRTC 非 Trickle ICE 信令响应。 */
public class BrowserWebRtcAnswer {

    private final String type;
    private final String sdp;

    public BrowserWebRtcAnswer(String sdp) {
        this.type = "answer";
        this.sdp = sdp;
    }

    public String getType() {
        return type;
    }

    public String getSdp() {
        return sdp;
    }
}
