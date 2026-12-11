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
package io.sapl.spring.pdp.embedded;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.sapl.attributes.repository.InMemoryAttributeRepository;

/**
 * Configuration properties for the embedded PDP.
 */
@Data
@Validated
@ConfigurationProperties(prefix = "io.sapl.pdp.embedded")
public class EmbeddedPDPProperties {

    /**
     * Turns the embedded PDP on or off.
     */
    @NotNull
    private Boolean enabled = true;

    /**
     * Selects the source of configuration and policies:
     * <p>
     * The options are:
     * <p>
     * - RESOURCES: Loads a fixed set of documents and pdp.json from the bundled
     * resources. These will be loaded once and cannot be updated at runtime.
     * <p>
     * - DIRECTORY: Monitors a single directory for documents and configuration.
     * Will automatically update any changes made at runtime. Changes will directly
     * be reflected in decisions made in already existing subscriptions.
     * <p>
     * - MULTI_DIRECTORY: Monitors subdirectories within a base directory, where
     * each subdirectory name becomes the pdpId for multi-tenant routing.
     * <p>
     * - BUNDLES: Monitors a directory for .saplbundle files, where each bundle
     * filename (without extension) becomes the pdpId for multi-tenant routing.
     * <p>
     * - REMOTE_BUNDLES: Fetches .saplbundle files from a remote HTTP server.
     * Supports regular polling and long-poll change detection with ETag-based
     * conditional requests.
     */
    @NotNull
    private PDPDataSource pdpConfigType = PDPDataSource.RESOURCES;

    /**
     * This property sets the path to the folder where the pdp.json configuration
     * file is located.
     * <p>
     * If the pdpConfigType is set to RESOURCES, / is the root of the context path.
     * For DIRECTORY, MULTI_DIRECTORY, or BUNDLES, it must be a valid path on the
     * system's file system.
     */
    @NotEmpty
    private String configPath = "/policies";

    /**
     * This property sets the path to the folder where the *.sapl documents are
     * located.
     * <p>
     * If the pdpConfigType is set to RESOURCES, / is the root of the context path.
     * For DIRECTORY, MULTI_DIRECTORY, or BUNDLES, it must be a valid path on the
     * system's file system.
     */
    @NotEmpty
    private String policiesPath = "/policies";

    /**
     * Use a coarse-resolution cached clock for observability timestamps (decision
     * trace and attribute value freshness) instead of the accurate system clock.
     * Cheaper per decision at high throughput, at the cost of coarser timestamp
     * precision. Temporal policy reasoning (time PIP, certificate validity, JWT
     * expiry, scheduling) always uses the accurate clock. Defaults to false.
     */
    private boolean coarseTimestamps = false;

    /**
     * Security configuration for bundle signature verification.
     * Used when pdpConfigType is BUNDLES or REMOTE_BUNDLES.
     */
    private BundleSecurityProperties bundleSecurity = new BundleSecurityProperties();

    /**
     * Secrets decryption configuration. Used to unseal bundle secrets sealed with
     * this PDP's (or its cluster's) X25519 recipient public key.
     */
    private SecretsProperties secrets = new SecretsProperties();

    /**
     * Configuration of the attribute repository that holds the attributes the
     * application publishes for policies.
     */
    @Valid
    private AttributeRepositoryProperties attributeRepository = new AttributeRepositoryProperties();

    /**
     * Configuration for remote bundle fetching.
     * Only used when pdpConfigType is REMOTE_BUNDLES.
     */
    private RemoteBundleProperties remoteBundles = new RemoteBundleProperties();

    /**
     * Indicate the source type for loading policies.
     */
    public enum PDPDataSource {

        /**
         * Loads a fixed set of documents and pdp.json from the bundled
         * resources. These will be loaded once and cannot be updated at runtime.
         */
        RESOURCES,
        /**
         * Monitors a single directory for documents and configuration.
         * Will automatically update on changes at runtime.
         */
        DIRECTORY,
        /**
         * Monitors subdirectories within a base directory, where each
         * subdirectory name becomes the pdpId for multi-tenant routing.
         */
        MULTI_DIRECTORY,
        /**
         * Monitors a directory for .saplbundle files, where each bundle
         * filename (without extension) becomes the pdpId for multi-tenant routing.
         */
        BUNDLES,
        /**
         * Fetches .saplbundle files from a remote HTTP server with
         * ETag-based change detection.
         */
        REMOTE_BUNDLES

    }

    /**
     * Configuration of the attribute repository.
     */
    @Data
    public static class AttributeRepositoryProperties {

        /**
         * How many published transactions may wait to be applied. A transaction
         * published while this many wait is rejected. Must be at least one.
         */
        @Min(1)
        private int capacity = InMemoryAttributeRepository.DEFAULT_CAPACITY;
    }

    /**
     * Secrets decryption configuration for bundles whose secrets are sealed to
     * this PDP's X25519 recipient public key.
     */
    @Data
    public static class SecretsProperties {

        /**
         * Paths to X25519 recipient private key files (JWK). Configure the current
         * and previous keys together during bundle-recipient rotation. Each sealed
         * leaf is routed by its JWE key id.
         */
        private List<String> privateKeyPaths = new ArrayList<>();

        /**
         * X25519 recipient private keys as JWK strings. This is the plural
         * alternative to {@link #privateKeyPaths}.
         */
        @ToString.Exclude
        private List<String> privateKeys = new ArrayList<>();

        /**
         * Accept configurations whose secrets are not sealed.
         * <p>
         * WARNING: When a decryption key is configured, cleartext secrets are refused
         * by default. Enabling this accepts them. Only use in trusted or development
         * environments.
         */
        private boolean acceptUnencrypted = false;
    }

    /**
     * Security properties for bundle signature verification.
     * <p>
     * Behavior:
     * <ul>
     * <li>If publicKeyPath or publicKey is set: signature verification enabled</li>
     * <li>If no key and allowUnsigned=true: unsigned bundles accepted</li>
     * <li>Otherwise: startup fails with clear error</li>
     * </ul>
     */
    @Data
    public static class BundleSecurityProperties {

        /**
         * Path to the Ed25519 public key file for bundle signature verification.
         * If set, signature verification is enabled.
         */
        private String publicKeyPath;

        /**
         * Base64-encoded Ed25519 public key for bundle signature verification.
         * Alternative to publicKeyPath for containerized deployments where
         * the key is injected via environment variable.
         */
        private String publicKey;

        /**
         * Disable signature verification for bundles.
         * <p>
         * WARNING: Disabling signature verification allows loading of unsigned
         * bundles from potentially untrusted sources. Only use in isolated
         * development environments.
         */
        private boolean allowUnsigned = false;

        /**
         * List of tenant identifiers for which unsigned bundles are accepted.
         * <p>
         * Tenants listed here may load unsigned bundles without requiring the
         * global allowUnsigned flag. This enables per-tenant
         * granularity: staging may use unsigned bundles during development while
         * production must always be signed.
         * <p>
         * Default (empty list): no tenants accept unsigned bundles.
         * <p>
         * Example:
         *
         * <pre>
         * unsignedTenants:
         *   - development
         *   - staging
         * </pre>
         */
        private List<String> unsignedTenants = new ArrayList<>();

        /**
         * Named public key catalogue for per-tenant key binding.
         * Maps key identifiers to Base64-encoded Ed25519 public keys.
         * <p>
         * Example:
         *
         * <pre>
         * keys:
         *   prod-key-2025: "MCowBQYDK2VwAyEA..."
         *   staging-key:   "MCowBQYDK2VwAyEA..."
         * </pre>
         */
        private Map<String, String> keys = new HashMap<>();

        /**
         * Per-tenant key binding. Maps pdpId (tenant identifier) to a list of
         * trusted key identifiers from the keys catalogue.
         * <p>
         * When a tenant is configured here, only the listed keys are accepted
         * for that tenant's bundles. If a tenant is NOT listed, the global
         * publicKey/publicKeyPath is used as fallback.
         * <p>
         * Example:
         *
         * <pre>
         * tenants:
         *   production: ["prod-key-2025", "prod-key-2026"]
         *   staging:    ["staging-key"]
         * </pre>
         */
        private Map<String, List<String>> tenants = new HashMap<>();

    }

    /**
     * Configuration for fetching bundles from a remote HTTP server.
     * <p>
     * Bundles are addressed by convention: {@code {baseUrl}/{pdpId}}.
     * Change detection uses HTTP conditional requests (ETag / If-None-Match).
     */
    @Data
    public static class RemoteBundleProperties {

        /**
         * Base URL of the bundle server.
         * Example: {@code https://pap.example.com/bundles}
         */
        private String baseUrl;

        /**
         * List of PDP identifiers to fetch bundles for.
         */
        private List<String> pdpIds = new ArrayList<>();

        /**
         * Change detection mode.
         */
        private RemoteFetchMode mode = RemoteFetchMode.POLLING;

        /**
         * Default interval between polls. Applies to all pdpIds unless
         * overridden in {@link #pdpIdPollIntervals}.
         */
        private Duration pollInterval = Duration.ofSeconds(5);

        /**
         * Server hold timeout for long-poll mode.
         */
        private Duration longPollTimeout = Duration.ofSeconds(30);

        /**
         * Optional HTTP header name for authentication
         * (e.g., {@code Authorization}, {@code X-Api-Key}).
         */
        private String authHeaderName;

        /**
         * Optional HTTP header value for authentication
         * (e.g., {@code Bearer <token>}, {@code <api-key>}).
         */
        private String authHeaderValue;

        /**
         * Whether authentication credentials may be sent over plaintext HTTP.
         * Keep disabled outside trusted local or proxied deployments.
         */
        private boolean allowInsecureTransport = false;

        /**
         * Whether to follow HTTP 3xx redirects.
         */
        private boolean followRedirects = true;

        /**
         * Per-pdpId poll interval overrides. Keys are pdpId strings,
         * values are durations.
         */
        private Map<String, Duration> pdpIdPollIntervals = new HashMap<>();

        /**
         * Initial backoff duration after a fetch failure.
         */
        private Duration firstBackoff = Duration.ofMillis(500);

        /**
         * Maximum backoff duration after repeated failures.
         */
        private Duration maxBackoff = Duration.ofSeconds(5);

        /**
         * The realm identifier. Required in MULTI mode. The signed index must
         * declare this realm.
         */
        private String realm;

        /**
         * The path of the signed realm index, appended to baseUrl. Required in
         * MULTI mode.
         */
        private String indexPath = "index";

        /**
         * Wall-clock duration without any successful contact (a 200 or 304) after
         * which a pdpId is marked stale and a health warning is raised, while the
         * last-good configuration keeps serving. When unset, a value derived from
         * the effective poll or long-poll cadence is used.
         */
        private Duration staleAfterNoContact;

        /**
         * Wall-clock duration without any successful contact after which a pdpId
         * fails closed. Off by default. When set, it must be greater than
         * {@link #staleAfterNoContact}.
         */
        private Duration failClosedAfterNoContact;

    }

    /**
     * Change detection mode for remote bundle fetching.
     */
    public enum RemoteFetchMode {
        /** Regular interval-based polling. */
        POLLING,
        /** Long-poll GET with automatic reconnect on timeout. */
        LONG_POLL,
        /** Monitor a signed realm index and fetch its dynamic set of bundles. */
        MULTI
    }

    /**
     * Maximum number of entries in the function result cache. SAPL functions
     * are pure and side-effect-free, so results are cached across evaluations
     * using Window-TinyLFU eviction. Set to 0 to disable caching.
     * Default: 10000.
     */
    private int functionCacheSize = 10_000;

    /**
     * If this property is set to true, PDP decision metrics are recorded for
     * Prometheus via Micrometer.
     */
    private boolean metricsEnabled = false;

    /**
     * If this property is set to true, JSON in logged traces and reports is pretty
     * printed.
     */
    private boolean prettyPrintReports = false;

    /**
     * If this property is set to true, the full JSON evaluation trace is logged on
     * each decision.
     */
    private boolean printTrace = false;

    /**
     * If this property is set to true, the JSON evaluation report is logged on each
     * decision.
     */
    private boolean printJsonReport = false;

    /**
     * If this property is set to true, the textual decision report is logged on
     * each decision.
     */
    private boolean printTextReport = false;

    /**
     * If this property is set to true, subscription lifecycle events (new
     * authorization subscriptions) are logged.
     */
    private boolean printSubscriptionEvents = false;

    /**
     * If this property is set to true, unsubscription lifecycle events (ended
     * authorization subscriptions) are logged.
     */
    private boolean printUnsubscriptionEvents = false;

}
