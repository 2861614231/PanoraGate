package com.panora.gate.fortress.spi.browser;

import java.util.List;

/** 浏览器端与服务端共用的 WebRTC ICE 服务器配置。 */
public class BrowserIceServer {

    private final List<String> urls;
    private final String username;
    private final String credential;

    public BrowserIceServer(List<String> urls, String username, String credential) {
        this.urls = urls == null ? List.of() : List.copyOf(urls);
        this.username = username;
        this.credential = credential;
    }

    public List<String> getUrls() {
        return urls;
    }

    public String getUsername() {
        return username;
    }

    public String getCredential() {
        return credential;
    }
}
