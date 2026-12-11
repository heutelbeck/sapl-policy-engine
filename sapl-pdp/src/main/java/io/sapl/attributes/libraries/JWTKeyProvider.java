/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.attributes.libraries;

import com.heutelbeck.rustregex4j.IsMatch;
import com.heutelbeck.rustregex4j.Regex;
import io.sapl.api.SaplVersion;
import io.sapl.compiler.util.LinearRegex;
import lombok.experimental.StandardException;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.Serial;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Retrieves public keys from a remote JWT authorization server with
 * a TTL-bounded cache. Synchronous: a call to {@link #provide(String,
 * JsonNode)} blocks until the key is available or the request fails.
 * <p>
 * Cache entries are scoped to the (resolved key-server URL, kid) pair
 * so a key fetched for one key-server configuration is never served
 * under a different configuration that happens to reference the same
 * kid, and each entry expires by the TTL of the configuration that
 * cached it.
 */
@Slf4j
public class JWTKeyProvider {

    static final String ERROR_JWT_KEY_CACHING_CONFIGURATION = "The provided caching configuration was not understood: %s.";

    static final String WARN_JWT_KEY_SERVER_HTTP             = "JWT public-key server returned HTTP {} for kid '{}'. Token signatures cannot be verified.";
    static final String WARN_JWT_KEY_SERVER_INSECURE_ALLOWED = "Fetching JWT trust anchor for kid '{}' over an insecure scheme because 'allowInsecureTransport' is enabled in the key-server configuration. A network attacker on this hop can forge tokens this PIP will trust. Do not use in production.";
    static final String WARN_JWT_KEY_SERVER_INSECURE_SCHEME  = "JWT public-key server URL for kid '{}' does not use https. The trust anchor is not fetched over an unauthenticated channel. Token signatures cannot be verified. Enable 'allowInsecureTransport' in the key-server configuration only for local development.";
    static final String WARN_JWT_KEY_SERVER_IO               = "JWT public-key fetch failed for kid '{}': {}";
    static final String WARN_JWT_KEY_SERVER_OVERSIZE         = "JWT public-key response for kid '{}' exceeded the {}-byte limit and was rejected. Token signatures cannot be verified.";
    static final String WARN_JWT_KEY_SERVER_UNDECODABLE      = "JWT public-key response for kid '{}' could not be decoded as an X509 public key.";
    static final String WARN_JWT_KEY_SERVER_URL_NOT_TEXT     = "The 'url' of the JWT public-key server configuration is not a text. Token signatures cannot be verified.";
    static final String WARN_JWT_KEY_SERVER_URL_UNUSABLE     = "The URL of the JWT public-key server for kid '{}' is not a valid http or https URL with a host. Token signatures cannot be verified.";
    static final String WARN_JWT_KID_DOT_SEGMENT             = "JWT public-key fetch rejected: the key id is a dot segment of a path. Token signatures cannot be verified.";
    static final String WARN_JWT_KID_REJECTED                = "JWT public-key fetch rejected: the key id contains characters outside the permitted set [A-Za-z0-9._-]. Token signatures cannot be verified.";

    // The kid comes from an unverified JWT header and is interpolated into the
    // operator's key-server URL template. Restricting it to base64url-safe
    // characters prevents path, query, authority, or CRLF injection. A key id
    // that is a dot segment has only safe characters and would still change the
    // path of the request.
    private static final Regex       SAFE_KEY_ID              = LinearRegex.compileWholeTextOrRefuse("[A-Za-z0-9._-]+");
    private static final Set<String> DOT_SEGMENTS             = Set.of(".", "..");
    public static final String       PUBLIC_KEY_URL_KEY       = "url";
    public static final String       PUBLIC_KEY_METHOD_KEY    = "method";
    public static final String       KEY_CACHING_TTL_MILLIS   = "keyCachingTtlMillis";
    public static final String       ALLOW_INSECURE_TRANSPORT = "allowInsecureTransport";
    static final long                DEFAULT_CACHING_TTL      = 300_000L;
    private static final Duration    HTTP_REQUEST_TIMEOUT     = Duration.ofSeconds(10L);
    private static final String      HTTPS_SCHEME             = "https";
    // The response body is attacker-controllable on the key-server hop, so cap it
    // to keep an oversized reply from exhausting the heap.
    static final int MAX_KEY_RESPONSE_BYTES = 256 * 1024;

    /**
     * Exception indicating a caching error.
     */
    @StandardException
    public static class CachingException extends Exception {
        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;
    }

    private final Map<CacheKey, Key> keyCache;
    private final Queue<CacheEntry>  cachingTimes;
    private final HttpClient         httpClient;
    private final Clock              clock;

    private final JWTRateLimitedLog limitedLog = new JWTRateLimitedLog(log);

    /**
     * Creates a JWTKeyProvider backed by the given {@link HttpClient}
     * and reading the current time from {@code clock} for cache TTL
     * decisions.
     */
    public JWTKeyProvider(HttpClient httpClient, Clock clock) {
        this.httpClient   = httpClient;
        this.clock        = clock;
        this.keyCache     = new ConcurrentHashMap<>();
        this.cachingTimes = new ConcurrentLinkedQueue<>();
    }

    /**
     * Creates a JWTKeyProvider with no HTTP client. Intended for stub
     * subclasses in tests that override {@link #provide} and never
     * make HTTP calls.
     */
    protected JWTKeyProvider(Clock clock) {
        this.httpClient   = null;
        this.clock        = clock;
        this.keyCache     = new ConcurrentHashMap<>();
        this.cachingTimes = new ConcurrentLinkedQueue<>();
    }

    /**
     * Fetches the public key for the given key id. Returns
     * {@link Optional#empty()} if the key cannot be retrieved.
     *
     * @param kid the key id
     * @param jPublicKeyServer the key-server configuration node
     * @return the public key, or empty if not available
     * @throws CachingException if the caching configuration is invalid
     */
    public Optional<Key> provide(String kid, JsonNode jPublicKeyServer) throws CachingException {
        val jUrl = jPublicKeyServer.get(PUBLIC_KEY_URL_KEY);
        if (null == jUrl) {
            return Optional.empty();
        }
        if (!jUrl.isString()) {
            limitedLog.warn(WARN_JWT_KEY_SERVER_URL_NOT_TEXT);
            return Optional.empty();
        }

        val jMethod = jPublicKeyServer.get(PUBLIC_KEY_METHOD_KEY);
        var sMethod = "GET";
        if (null != jMethod && jMethod.isString()) {
            sMethod = jMethod.asString();
        }

        val jTtl = jPublicKeyServer.get(KEY_CACHING_TTL_MILLIS);
        if (null != jTtl && !jTtl.canConvertToLong()) {
            throw new CachingException(ERROR_JWT_KEY_CACHING_CONFIGURATION.formatted(jTtl));
        }

        val jInsecure              = jPublicKeyServer.get(ALLOW_INSECURE_TRANSPORT);
        val allowInsecureTransport = null != jInsecure && jInsecure.isBoolean() && jInsecure.booleanValue();

        return fetchPublicKey(kid, jUrl.asString(), sMethod, allowInsecureTransport);
    }

    /**
     * Resolves the key-server URL for the given key id by interpolating
     * the {@code {kid}} placeholder in the configured URL template. Used
     * as the URL component of the cache key so cached keys are scoped to
     * the configuration that fetched them.
     *
     * @param jPublicKeyServer the key-server configuration node
     * @param kid the key id
     * @return the resolved URL, or {@code null} if no URL is configured as a text
     */
    public static String resolveKeyServerUrl(JsonNode jPublicKeyServer, String kid) {
        val jUrl = jPublicKeyServer.get(PUBLIC_KEY_URL_KEY);
        if (null == jUrl || !jUrl.isString()) {
            return null;
        }
        return jUrl.asString().replace("{kid}", kid);
    }

    /**
     * Reads the configured cache TTL in milliseconds, falling back to
     * {@link #DEFAULT_CACHING_TTL} when the value is absent.
     *
     * @param jPublicKeyServer the key-server configuration node
     * @return the TTL in milliseconds
     * @throws CachingException if the configured TTL is not a number
     */
    public static long cachingTtlMillis(JsonNode jPublicKeyServer) throws CachingException {
        val jTtl = jPublicKeyServer.get(KEY_CACHING_TTL_MILLIS);
        if (null == jTtl) {
            return DEFAULT_CACHING_TTL;
        }
        if (!jTtl.canConvertToLong()) {
            throw new CachingException(ERROR_JWT_KEY_CACHING_CONFIGURATION.formatted(jTtl));
        }
        return jTtl.longValue();
    }

    /**
     * Inserts the key into the cache under the (resolved key-server URL,
     * kid) pair, ignoring duplicates. The entry expires after the given
     * TTL in milliseconds, independently of any other entry.
     *
     * @param keyServerUrl the resolved key-server URL the key was fetched from
     * @param kid the key id
     * @param key the public key to cache
     * @param ttlMillis the lifetime of this entry in milliseconds
     */
    public void cache(String keyServerUrl, String kid, Key key, long ttlMillis) {
        if (isCached(keyServerUrl, kid)) {
            return;
        }
        val cacheKey = new CacheKey(keyServerUrl, kid);
        keyCache.put(cacheKey, key);
        cachingTimes.add(new CacheEntry(cacheKey, clock.instant(), normalizeTtl(ttlMillis)));
    }

    /**
     * Returns {@code true} if the cache currently holds a key under the
     * given (resolved key-server URL, kid) pair (after pruning expired
     * entries).
     *
     * @param keyServerUrl the resolved key-server URL
     * @param kid the key id
     * @return whether a non-expired key is cached for this pair
     */
    public boolean isCached(String keyServerUrl, String kid) {
        pruneCache();
        return keyCache.containsKey(new CacheKey(keyServerUrl, kid));
    }

    private static long normalizeTtl(long ttlMillis) {
        return ttlMillis >= 0L ? ttlMillis : DEFAULT_CACHING_TTL;
    }

    private Optional<Key> fetchPublicKey(String kid, String publicKeyUrl, String publicKeyRequestMethod,
            boolean allowInsecureTransport) {
        // A key id the engine cannot search is not known to be safe.
        if (!(SAFE_KEY_ID.isMatch(kid) instanceof IsMatch(var safe) && safe)) {
            limitedLog.warn(WARN_JWT_KID_REJECTED);
            return Optional.empty();
        }
        if (DOT_SEGMENTS.contains(kid)) {
            limitedLog.warn(WARN_JWT_KID_DOT_SEGMENT);
            return Optional.empty();
        }

        val resolvedUrl = publicKeyUrl.replace("{kid}", kid);
        val request     = requestOf(resolvedUrl, publicKeyRequestMethod);
        if (request.isEmpty()) {
            limitedLog.warn(WARN_JWT_KEY_SERVER_URL_UNUSABLE, kid);
            return Optional.empty();
        }

        // The scheme is judged before the cache is read, so that a key that came
        // over an insecure scheme is not used once the opt-in is removed.
        if (!HTTPS_SCHEME.equalsIgnoreCase(request.get().uri().getScheme())) {
            if (!allowInsecureTransport) {
                limitedLog.warn(WARN_JWT_KEY_SERVER_INSECURE_SCHEME, kid);
                return Optional.empty();
            }
            limitedLog.warn(WARN_JWT_KEY_SERVER_INSECURE_ALLOWED, kid);
        }

        pruneCache();
        val cached = keyCache.get(new CacheKey(resolvedUrl, kid));
        if (null != cached) {
            return Optional.of(cached);
        }

        try {
            val response = httpClient.send(request.get(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 400) {
                limitedLog.warn(WARN_JWT_KEY_SERVER_HTTP, response.statusCode(), kid);
                return Optional.empty();
            }
            final byte[] body;
            try (val in = response.body()) {
                body = in.readNBytes(MAX_KEY_RESPONSE_BYTES + 1);
            }
            if (body.length > MAX_KEY_RESPONSE_BYTES) {
                limitedLog.warn(WARN_JWT_KEY_SERVER_OVERSIZE, kid, MAX_KEY_RESPONSE_BYTES);
                return Optional.empty();
            }
            val key = JWTEncodingDecodingUtils.encodedX509ToPublicKey(new String(body, StandardCharsets.UTF_8));
            if (key.isEmpty()) {
                limitedLog.warn(WARN_JWT_KEY_SERVER_UNDECODABLE, kid);
            }
            return key;
        } catch (IOException e) {
            limitedLog.warn(WARN_JWT_KEY_SERVER_IO, kid, e.toString());
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            // The client refuses a URL it cannot connect to, such as one with a port
            // beyond the range of ports. Its message repeats the URL.
            limitedLog.warn(WARN_JWT_KEY_SERVER_URL_UNUSABLE, kid);
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    // The request to a URL, if the URL is one of http or https with a host. The
    // message of the refusal repeats the URL and is not passed on.
    private static Optional<HttpRequest> requestOf(String url, String method) {
        try {
            val builder = HttpRequest.newBuilder().uri(URI.create(url)).timeout(HTTP_REQUEST_TIMEOUT);
            if ("post".equalsIgnoreCase(method)) {
                return Optional.of(builder.POST(HttpRequest.BodyPublishers.noBody()).build());
            }
            return Optional.of(builder.GET().build());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Removes every cache entry whose own TTL has elapsed. Entries may
     * carry different TTLs, so the whole set is scanned rather than only
     * the oldest-inserted head.
     */
    private void pruneCache() {
        val now = clock.instant();
        cachingTimes.removeIf(entry -> {
            if (entry.hasExpired(now)) {
                keyCache.remove(entry.cacheKey());
                return true;
            }
            return false;
        });
    }

    private record CacheKey(String keyServerUrl, String kid) {}

    private record CacheEntry(CacheKey cacheKey, Instant cachingTime, long ttlMillis) {
        boolean hasExpired(Instant now) {
            return cachingTime.plusMillis(ttlMillis).isBefore(now);
        }
    }
}
