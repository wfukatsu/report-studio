package com.report.server;

import io.javalin.http.Context;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves the real client IP address for rate limiting and audit logging (#552).
 *
 * <p>When the server sits behind a reverse proxy (such as the bundled nginx container), {@code
 * ctx.ip()} returns the proxy's address for every external user — collapsing IP-based rate limiters
 * into a single global bucket. At the same time, blindly trusting {@code X-Forwarded-For} would let
 * any direct client spoof its IP.
 *
 * <p>Set {@code TRUSTED_PROXIES} to a comma-separated list of IP addresses or CIDR ranges (e.g.
 * {@code 127.0.0.1,::1,172.16.0.0/12}). Only when {@code ctx.ip()} matches a trusted proxy will
 * {@code X-Forwarded-For} (walked right-to-left, skipping trusted hops) or {@code X-Real-IP} be
 * consulted. When unset/blank, proxy headers are never trusted.
 */
public final class ClientIp {

    private static final Logger log = LoggerFactory.getLogger(ClientIp.class);
    private static final List<Cidr> DEFAULT_TRUSTED =
            parseTrustedProxies(System.getenv("TRUSTED_PROXIES"));

    private ClientIp() {}

    /** Resolve client IP using the process-level {@code TRUSTED_PROXIES} configuration. */
    public static String resolve(Context ctx) {
        return resolve(
                ctx.ip(), ctx.header("X-Forwarded-For"), ctx.header("X-Real-IP"), DEFAULT_TRUSTED);
    }

    /** Testable overload with explicit trusted proxy list. */
    static String resolve(
            String remoteIp, String xForwardedFor, String xRealIp, List<Cidr> trustedProxies) {
        String peer = normalizeIp(remoteIp);
        if (peer == null || trustedProxies == null || trustedProxies.isEmpty()) {
            return peer != null ? peer : "";
        }
        if (!isTrusted(peer, trustedProxies)) {
            return peer;
        }
        if (xForwardedFor != null && !xForwardedFor.isBlank()) {
            String[] hops = xForwardedFor.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String candidate = normalizeIp(hops[i]);
                if (candidate == null) continue;
                if (!isTrusted(candidate, trustedProxies)) {
                    return candidate;
                }
            }
            // All hops were trusted proxies; fall back to the leftmost valid hop if any
            for (String hop : hops) {
                String candidate = normalizeIp(hop);
                if (candidate != null) return candidate;
            }
        }
        String real = normalizeIp(xRealIp);
        return real != null ? real : peer;
    }

    static List<Cidr> parseTrustedProxies(String env) {
        List<Cidr> result = new ArrayList<>();
        if (env == null || env.isBlank()) return result;
        for (String token : env.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) continue;
            Cidr cidr = Cidr.parse(trimmed);
            if (cidr != null) {
                result.add(cidr);
            } else {
                log.warn("Ignoring invalid TRUSTED_PROXIES entry: {}", trimmed);
            }
        }
        return List.copyOf(result);
    }

    private static boolean isTrusted(String ip, List<Cidr> trusted) {
        byte[] addr = parseIpLiteral(ip);
        if (addr == null) return false;
        for (Cidr cidr : trusted) {
            if (cidr.matches(addr)) return true;
        }
        return false;
    }

    private static String normalizeIp(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        // Strip IPv6 brackets if present, e.g. [::1]
        if (s.startsWith("[") && s.endsWith("]")) {
            s = s.substring(1, s.length() - 1);
        }
        // Strip IPv6 zone ID if present (e.g. fe80::1%eth0)
        int pct = s.indexOf('%');
        if (pct > 0) s = s.substring(0, pct);
        return parseIpLiteral(s) != null ? s : null;
    }

    /** Parse numeric IPv4 or IPv6 literal without performing DNS lookups. */
    private static byte[] parseIpLiteral(String literal) {
        if (literal == null || literal.isEmpty()) return null;
        // Reject hostnames: valid numeric IP literals only contain hex digits, dots, and colons
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            boolean ok =
                    (c >= '0' && c <= '9')
                            || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F')
                            || c == '.'
                            || c == ':';
            if (!ok) return null;
        }
        try {
            return InetAddress.getByName(literal).getAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }

    static final class Cidr {
        private final byte[] network;
        private final int prefixLen;

        private Cidr(byte[] network, int prefixLen) {
            this.network = network;
            this.prefixLen = prefixLen;
        }

        static Cidr parse(String spec) {
            int slash = spec.indexOf('/');
            String ipPart = slash >= 0 ? spec.substring(0, slash).trim() : spec.trim();
            byte[] addr = parseIpLiteral(ipPart);
            if (addr == null) return null;
            int maxBits = addr.length * 8;
            int prefix = maxBits;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(spec.substring(slash + 1).trim());
                } catch (NumberFormatException e) {
                    return null;
                }
                if (prefix < 0 || prefix > maxBits) return null;
            }
            return new Cidr(addr, prefix);
        }

        boolean matches(byte[] addr) {
            if (addr.length != network.length) return false;
            int fullBytes = prefixLen / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (addr[i] != network[i]) return false;
            }
            int remBits = prefixLen % 8;
            if (remBits == 0) return true;
            int mask = 0xFF << (8 - remBits);
            return (addr[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }
}
