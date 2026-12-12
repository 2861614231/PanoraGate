package com.panora.gate.web;

import com.panora.gate.common.utils.ip.IpUtils;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientAddressTest {
    @Test
    void forwardingHeadersCannotOverrideTheServletPeer() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("X-Forwarded-For", "198.51.100.20");
        request.addHeader("X-Real-IP", "198.51.100.21");
        request.addHeader("Proxy-Client-IP", "198.51.100.22");
        request.addHeader("WL-Proxy-Client-IP", "198.51.100.23");
        assertEquals("192.0.2.10", IpUtils.getIpAddr(request));
    }
}
