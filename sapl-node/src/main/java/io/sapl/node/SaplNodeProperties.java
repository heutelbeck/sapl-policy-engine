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
package io.sapl.node;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.node.boot.SaplStartupConfigurationException;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The settings of SAPL Node under {@code io.sapl.node}: authentication and
 * users, the APIs the node offers, and the settings and limits of its
 * transports. The packaged application.yml sets the listener ports.
 */
@Data
@Slf4j
@ConfigurationProperties(prefix = "io.sapl.node")
public class SaplNodeProperties implements InitializingBean {

    static final String         ERROR_DUPLICATE_API_KEY_ID  = "SAPL Node refused to start. Duplicate apiKeyId '%s' in user configuration.";
    private static final String ACTION_DUPLICATE_API_KEY_ID = """
            Each apiKeyId under io.sapl.node.users must be unique. The
            apiKeyId is the middle segment of the wire token sapl_<id>_<secret>
            and is used for O(1) routing.

            Generate fresh credentials with:

              sapl generate apikey --id <user-id>

            then replace the duplicates.""";

    static final String         ERROR_MISSING_API_KEY_ID  = "SAPL Node refused to start. User '%s' has an apiKey but no apiKeyId configured.";
    private static final String ACTION_MISSING_API_KEY_ID = """
            Every user entry with an apiKey needs an apiKeyId, the middle segment of
            the wire token sapl_<id>_<secret>, so the server can find the entry.

            Generate fresh credentials with:

              sapl generate apikey --id <user-id>

            then copy both the apiKeyId and the apiKey into the user entry.""";

    static final String         ERROR_MISSING_PDP_ID  = "SAPL Node refused to start. User '%s' has no pdpId configured and rejectOnMissingPdpId is enabled.";
    private static final String ACTION_MISSING_PDP_ID = """
            Either set a pdpId on the user entry:

              io.sapl.node.users[N].pdpId: <tenant-id>

            or relax the requirement so missing values fall back to the
            global default:

              io.sapl.node.rejectOnMissingPdpId=false

            See the multi-tenant configuration reference at
            https://sapl.io/docs/latest/7_2_Configuration for details.""";

    static final String WARN_API_KEY_NOT_ENCODED = "User '{}' has an apiKey that does not look encoded. "
            + "The matcher requires the encoded form. Configure the "
            + "{{argon2id}}... or $argon2id$... value from the generator output, not the plaintext key.";

    /**
     * Permits access to every API of the node without authentication.
     */
    private boolean allowNoAuth = false;

    /**
     * Turns on Basic authentication with the user entries.
     */
    private boolean allowBasicAuth = false;

    /**
     * Turns on API key authentication with the user entries.
     */
    private boolean allowApiKeyAuth = false;

    /**
     * Turns on OAuth2 authentication with JWTs.
     */
    private boolean allowOauth2Auth = false;

    /**
     * Passes subscription secrets to policy information points unchanged,
     * including literal ENC[...] tokens. By default every scalar must unseal
     * with a key of the node.
     */
    private boolean usePlaintextSubscriptionSecrets = false;

    // The PDP id settings apply to all authentication methods. All boot-time
    // validation runs in afterPropertiesSet() once Spring has called every
    // setter, so the binder's setter ordering does not affect the outcome.

    /**
     * Rejects a user entry or a token that names no PDP id. When false, the
     * default PDP id is used for it.
     */
    private boolean rejectOnMissingPdpId = false;

    /**
     * The PDP id of a user entry or a token that names none.
     */
    private String defaultPdpId = StreamingPolicyDecisionPoint.DEFAULT_PDP_ID;

    /**
     * The user entries, each with an id, a PDP id and the credentials for Basic
     * or API key authentication.
     */
    private List<UserEntry> users = new ArrayList<>();

    // O(1) lookup index for API key authentication, built in afterPropertiesSet().
    // Indexed by the public apiKeyId segment of the sapl_<id>_<secret> wire
    // format. Derived from the users and no setting: without the getter and
    // setter of a bean property, configuration cannot bind to it.
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private Map<String, UserEntry> apiKeyIdIndex = Map.of();

    private OAuthConfig oauth = new OAuthConfig();

    // The PDP API answers authorization subscriptions over the SAPL HTTP API,
    // the OpenID Authorization API and RSocket. The OpenID Authorization API
    // can be turned off on its own.
    private ApiSwitch pdpApi         = new ApiSwitch();
    private ApiSwitch openidAuthzApi = new ApiSwitch();

    private AttributeApi attributeApi = new AttributeApi();

    /**
     * Seconds between the keep-alive comments of a decision stream over HTTP.
     */
    private long keepAlive = 15;

    /**
     * The most subscriptions one multi-subscription may hold, on every
     * transport.
     */
    private int maxMultiSubscriptionCount = 256;

    private Http    http    = new Http();
    private Limits  limits  = new Limits();
    private RSocket rsocket = new RSocket();
    private Scalar  scalar  = new Scalar();

    /**
     * Returns an unmodifiable view of the user entries.
     *
     * @return unmodifiable list of user entries
     */
    public List<UserEntry> getUsers() {
        return Collections.unmodifiableList(users);
    }

    /**
     * Stores the user entries. Validation, pdpId normalisation and
     * apiKeyIdIndex construction happen in {@link #afterPropertiesSet()}
     * once Spring has bound every setter, so binder ordering between
     * {@code setUsers}, {@code setRejectOnMissingPdpId} and
     * {@code setDefaultPdpId} does not affect the outcome.
     *
     * @param users the user entries to set
     */
    public void setUsers(List<UserEntry> users) {
        this.users = new ArrayList<>(users);
    }

    /**
     * Final boot-time validation: enforces apiKey constraints, normalises
     * or rejects missing pdpId per {@link #rejectOnMissingPdpId}, and
     * builds the apiKeyId O(1) lookup index.
     */
    @Override
    public void afterPropertiesSet() {
        val nextIndex = new HashMap<String, UserEntry>();
        for (val user : users) {
            if (user.getApiKey() != null) {
                requireApiKeyId(user);
                warnIfApiKeyLooksPlaintext(user);
            }
            normalizeOrRejectPdpId(user);
            val apiKeyId = user.getApiKeyId();
            if (apiKeyId != null && !apiKeyId.isBlank() && nextIndex.putIfAbsent(apiKeyId, user) != null) {
                throw new SaplStartupConfigurationException(ERROR_DUPLICATE_API_KEY_ID.formatted(apiKeyId),
                        ACTION_DUPLICATE_API_KEY_ID);
            }
        }
        this.apiKeyIdIndex = Map.copyOf(nextIndex);
    }

    /**
     * Returns an O(1) lookup map from {@code apiKeyId} (the public middle
     * segment of {@code sapl_<id>_<secret>}) to user entry. Built in
     * {@link #afterPropertiesSet()}. Users without an {@code apiKeyId}
     * configured are omitted.
     *
     * @return immutable map by apiKeyId. Empty when no users configured
     */
    public Map<String, UserEntry> apiKeyIdIndex() {
        return apiKeyIdIndex;
    }

    /**
     * Stores the flag. Per-user validation runs once in
     * {@link #afterPropertiesSet()} so binder ordering does not matter.
     *
     * @param rejectOnMissingPdpId true to reject users without pdpId at startup
     */
    public void setRejectOnMissingPdpId(boolean rejectOnMissingPdpId) {
        this.rejectOnMissingPdpId = rejectOnMissingPdpId;
    }

    private void warnIfApiKeyLooksPlaintext(UserEntry user) {
        // Two formats are accepted by the matcher: Spring's delegated form
        // {algo}<hash> (e.g. {argon2id}$argon2id$v=19$...) and the bare PHC
        // string $argon2*$... produced directly by Argon2PasswordEncoder.
        // A configured apiKey matching neither shape is almost certainly
        // the plaintext from `sapl generate apikey` instead of the encoded
        // line, and the matcher will silently fail at every request.
        val key = user.getApiKey();
        if (!looksEncoded(key)) {
            log.warn(WARN_API_KEY_NOT_ENCODED, user.getId());
        }
    }

    private static boolean looksEncoded(String key) {
        return key.startsWith("{") || key.startsWith("$argon2id$") || key.startsWith("$argon2i$")
                || key.startsWith("$argon2d$");
    }

    private void normalizeOrRejectPdpId(UserEntry user) {
        if (user.getPdpId() == null || user.getPdpId().isBlank()) {
            if (rejectOnMissingPdpId) {
                throw new SaplStartupConfigurationException(ERROR_MISSING_PDP_ID.formatted(user.getId()),
                        ACTION_MISSING_PDP_ID);
            }
            user.setPdpId(defaultPdpId);
        }
    }

    private static void requireApiKeyId(UserEntry user) {
        val apiKeyId = user.getApiKeyId();
        if (apiKeyId == null || apiKeyId.isBlank()) {
            throw new SaplStartupConfigurationException(ERROR_MISSING_API_KEY_ID.formatted(user.getId()),
                    ACTION_MISSING_API_KEY_ID);
        }
    }

    /**
     * Represents a user entry with credentials for Basic or API Key authentication.
     */
    @Data
    public static class UserEntry {
        private String           id;
        private String           pdpId;
        private BasicCredentials basic;
        private String           apiKey;
        private String           apiKeyId;
    }

    /**
     * Basic authentication credentials (username and encoded secret).
     */
    @Data
    public static class BasicCredentials {
        private String username;
        private String secret;
    }

    /**
     * Turns an API of the node on or off.
     */
    @Data
    public static class ApiSwitch {
        /**
         * Turns the API on or off. Off, the API is not registered and its paths
         * answer 404.
         */
        private boolean enabled = true;
    }

    /**
     * Settings of the Attribute API, which changes and reads the attribute
     * values of the PDP id of the client.
     */
    @Data
    public static class AttributeApi {
        /**
         * Turns the Attribute API on or off. Off, it is not registered and its
         * path answers 404.
         */
        private boolean enabled = true;

        /**
         * The most arguments of one attribute address. More are rejected.
         */
        private int maxArguments = 50;

        /**
         * The most values of one page of a list, and the size of a page without
         * a limit.
         */
        private int maxLimit = 1000;

        /**
         * The largest request body the Attribute API reads, in bytes. A larger
         * request is rejected with 413 before anything reaches the attribute
         * repository. The default of 1 MiB fits ordinary attribute values and
         * batches of them. An operator who writes larger values raises it.
         */
        private long maxRequestBodyBytes = 1024L * 1024;
    }

    /**
     * Settings of the HTTP transport of the PDP API.
     */
    @Data
    public static class Http {
        /**
         * The largest request body the PDP API reads, in bytes. A larger request
         * is rejected.
         */
        private long maxRequestBodyBytes = 65536;

        private Sse       sse       = new Sse();
        private AuthCache authCache = new AuthCache();
    }

    /**
     * Settings of decision streams over server-sent events.
     */
    @Data
    public static class Sse {
        /**
         * Threads that send keep-alive comments. Zero sizes the pool by the
         * processors of the host.
         */
        private int keepAlivePoolSize = 0;
    }

    /**
     * How long the PDP HTTP API remembers the outcome of an authentication.
     * The positive time is how long revoked credentials keep working.
     */
    @Data
    public static class AuthCache {
        /**
         * How long a successful authentication is remembered. Revoked
         * credentials keep working for this long.
         */
        private Duration positiveTtl = Duration.ofMinutes(5);

        /**
         * How long a failed authentication is remembered.
         */
        private Duration negativeTtl = Duration.ofSeconds(5);

        /**
         * The most authentication outcomes remembered at once.
         */
        private long maxSize = 10000;
    }

    /**
     * Admission limits of the transports. Zero means unlimited.
     */
    @Data
    public static class Limits {
        private HttpLimits    http    = new HttpLimits();
        private RSocketLimits rsocket = new RSocketLimits();
    }

    /**
     * Admission limits of the PDP HTTP API. Zero means unlimited.
     */
    @Data
    public static class HttpLimits {
        /**
         * The most requests per second the endpoints for a single decision
         * admit, over all clients. Zero means unlimited.
         */
        private int requestsPerSecond = 0;

        private SseLimits sse = new SseLimits();
    }

    /**
     * Admission limits of decision streams over HTTP. Zero means unlimited.
     */
    @Data
    public static class SseLimits {
        /**
         * The most decision streams over HTTP that are open at once, over all
         * clients. Zero means unlimited.
         */
        private int maxConcurrentStreams = 0;
    }

    /**
     * Admission limits of the RSocket transport. Zero means unlimited.
     */
    @Data
    public static class RSocketLimits {
        /**
         * The most RSocket connections that are open at once. Zero means
         * unlimited.
         */
        private int maxConnections = 0;

        /**
         * The most decision streams one RSocket connection holds open. Zero
         * means unlimited.
         */
        private int maxStreamsPerConnection = 0;

        /**
         * The most requests for a single decision per second, over all
         * connections. Zero means unlimited.
         */
        private int requestsPerSecond = 0;
    }

    /**
     * Settings of the RSocket transport of the PDP API.
     */
    @Data
    public static class RSocket {
        /**
         * Turns the RSocket transport on or off.
         */
        private boolean enabled = true;

        /**
         * The address the RSocket transport listens on.
         */
        private String address = "127.0.0.1";

        /**
         * The TCP port the RSocket transport listens on.
         */
        private int port;

        /**
         * A Unix domain socket to listen on instead of the address and port.
         */
        private @Nullable String socketPath;

        /**
         * The largest payload the RSocket transport accepts, in bytes.
         */
        private int maxInboundPayloadSize = 16777215;

        private RSocketSsl ssl = new RSocketSsl();

        /**
         * @return whether the transport listens on a Unix domain socket instead
         * of the address and port
         */
        public boolean usesUnixSocket() {
            return socketPath != null && !socketPath.isBlank();
        }

        /**
         * @return whether the transport is encrypted
         */
        public boolean usesTls() {
            val bundle = ssl.getBundle();
            return bundle != null && !bundle.isBlank();
        }
    }

    /**
     * TLS of the RSocket transport.
     */
    @Data
    public static class RSocketSsl {
        /**
         * The name of a Spring SSL bundle. Without it the transport is not
         * encrypted.
         */
        private @Nullable String bundle;
    }

    /**
     * Settings of the Scalar API reference for trying out OAuth2.
     */
    @Data
    public static class Scalar {
        /**
         * The OAuth2 client id the Scalar API reference offers in its dialog to
         * authorize.
         */
        private @Nullable String oauthClientId;

        /**
         * The redirect URI of the OAuth2 flow of the Scalar API reference.
         */
        private String oauthRedirectUri = "/scalar";
    }

    /**
     * OAuth2/JWT configuration for extracting PDP ID from tokens.
     */
    @Data
    public static class OAuthConfig {
        /**
         * The JWT claim that holds the PDP id.
         */
        private String pdpIdClaim = "sapl_pdp_id";

        /**
         * The audiences of which a token must name at least one. Empty means
         * the audience is not checked.
         */
        private List<String> audiences = new ArrayList<>();

        /**
         * The scopes of which a token must carry at least one. Empty means no
         * scope is required: any token passing signature, issuer, timestamp and
         * audience validation is accepted.
         */
        private List<String> requiredScopes = new ArrayList<>();

        /**
         * Accepts a JWT without an expiry claim. Secure by default: such a token
         * is rejected, because it would grant access that never expires.
         */
        private boolean allowJwtWithoutExpiry = false;
    }

}
