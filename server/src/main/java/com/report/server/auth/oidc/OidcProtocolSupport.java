package com.report.server.auth.oidc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Low-level OIDC HTTP, PKCE, hashing, URL, and log-sanitization helpers extracted from {@link
 * OidcController}.
 */
final class OidcProtocolSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    /** One client for discovery and the token endpoint (connection reuse, one timeout policy). */
    private static final HttpClient HTTP =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private OidcProtocolSupport() {}

    /**
     * Appends {@code key=value} to a URL, keeping any {@code #fragment} at the end (SPA routes).
     */
    static String withQuery(String target, String param) {
        int hash = target.indexOf('#');
        String base = hash < 0 ? target : target.substring(0, hash);
        String fragment = hash < 0 ? "" : target.substring(hash);
        return base + (base.contains("?") ? "&" : "?") + param + fragment;
    }

    /**
     * Makes untrusted provider text safe for a single log line: control characters (incl. CR/LF —
     * log-line forgery) removed, length capped at 200.
     */
    static String sanitizeForLog(String s) {
        if (s == null) return "";
        String cleaned = s.replaceAll("[\\p{Cntrl}]", "");
        return cleaned.length() > 200 ? cleaned.substring(0, 200) : cleaned;
    }

    static String sha256(String input) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(input.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String randomToken(int bytes) {
        byte[] raw = new byte[bytes];
        RANDOM.nextBytes(raw);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    static String s256(String verifier) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String formEncode(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (var e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    static OidcController.MetadataSource defaultMetadataSource() {
        HttpClient http = HTTP;
        return c -> {
            try {
                return OidcMetadata.discover(http, c);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted during OIDC discovery", e);
            }
        };
    }

    static OidcController.VerifierFactory defaultVerifier() {
        return (c, md) -> new OidcTokenVerifier(c.issuer(), c.clientId(), md.jwksUri());
    }

    /** Authorization-code exchange over {@code java.net.http} (form-encoded POST). */
    static OidcController.TokenExchanger defaultExchanger(OidcConfig cfg) {
        HttpClient http = HTTP;
        return (md, code, codeVerifier) -> {
            Map<String, String> form = new LinkedHashMap<>();
            form.put("grant_type", "authorization_code");
            form.put("code", code);
            form.put("redirect_uri", cfg.redirectUri());
            form.put("client_id", cfg.clientId());
            form.put("code_verifier", codeVerifier);
            if (cfg.clientSecret() != null) form.put("client_secret", cfg.clientSecret());
            HttpRequest req =
                    HttpRequest.newBuilder(URI.create(md.tokenEndpoint()))
                            .timeout(Duration.ofSeconds(10))
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .header("Accept", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(formEncode(form)))
                            .build();
            HttpResponse<String> res;
            try {
                res = http.send(req, HttpResponse.BodyHandlers.ofString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted during token exchange", e);
            }
            int status = res.statusCode();
            JsonNode body;
            try {
                body = MAPPER.readTree(res.body() == null ? "" : res.body());
            } catch (IOException e) {
                body = MAPPER.createObjectNode();
            }
            String error = body.path("error").asText(null);
            if (status >= 400 && status < 500) {
                // The provider answered and refused: not an outage (M3)
                throw new OidcController.TokenExchangeException(
                        status, error == null ? "http_" + status : error);
            }
            if (status != 200) {
                throw new IOException("token endpoint returned HTTP " + status);
            }
            if (error != null) throw new OidcController.TokenExchangeException(status, error);
            return new OidcController.TokenResponse(
                    body.path("id_token").asText(null), body.path("access_token").asText(null));
        };
    }
}
