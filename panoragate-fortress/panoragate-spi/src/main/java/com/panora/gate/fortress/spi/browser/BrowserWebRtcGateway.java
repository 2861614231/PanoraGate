package com.panora.gate.fortress.spi.browser;

import java.util.List;

/** HTTP/HTTPS 云浏览器专用的 WebRTC 媒体与控制传输。 */
public interface BrowserWebRtcGateway {

    boolean isEnabled();

    List<BrowserIceServer> getClientIceServers();

    BrowserWebRtcAnswer acceptOffer(String sessionId, String offerSdp,
                                    BrowserWebRtcListener listener) throws Exception;

    void close(String sessionId);
}
