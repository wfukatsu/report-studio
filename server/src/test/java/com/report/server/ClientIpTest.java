package com.report.server;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link ClientIp} trusted-proxy IP resolution (#552). */
class ClientIpTest {

    @Test
    void untrustedDirectConnection_ignoresSpoofedForwardedHeaders() {
        List<ClientIp.Cidr> trusted = ClientIp.parseTrustedProxies("127.0.0.1,172.16.0.0/12");
        assertEquals("203.0.113.5", ClientIp.resolve("203.0.113.5", "1.2.3.4", "5.6.7.8", trusted));
    }

    @Test
    void emptyTrustedList_ignoresForwardedHeaders() {
        assertEquals(
                "172.18.0.2",
                ClientIp.resolve("172.18.0.2", "203.0.113.9", "203.0.113.9", List.of()));
    }

    @Test
    void trustedProxy_extractsRightmostUntrustedHopFromXff() {
        List<ClientIp.Cidr> trusted = ClientIp.parseTrustedProxies("172.16.0.0/12,10.0.0.0/8");
        // Client spoofed 1.1.1.1; outer edge added real client 198.51.100.42; internal proxy added
        // 10.0.0.5
        String resolved =
                ClientIp.resolve("172.18.0.3", "1.1.1.1, 198.51.100.42, 10.0.0.5", null, trusted);
        assertEquals("198.51.100.42", resolved);
    }

    @Test
    void trustedProxy_fallsBackToXRealIpWhenXffMissing() {
        List<ClientIp.Cidr> trusted = ClientIp.parseTrustedProxies("172.16.0.0/12");
        assertEquals("198.51.100.7", ClientIp.resolve("172.18.0.2", null, "198.51.100.7", trusted));
    }

    @Test
    void trustedProxy_ignoresMalformedHostnamesInHeaders() {
        List<ClientIp.Cidr> trusted = ClientIp.parseTrustedProxies("127.0.0.1");
        assertEquals(
                "127.0.0.1",
                ClientIp.resolve("127.0.0.1", "evil.example.com", "not-an-ip", trusted));
    }

    @Test
    void ipv6TrustedProxy_supported() {
        List<ClientIp.Cidr> trusted = ClientIp.parseTrustedProxies("::1,fd00::/8");
        assertEquals("2001:db8::1", ClientIp.resolve("::1", "2001:db8::1", null, trusted));
    }
}
