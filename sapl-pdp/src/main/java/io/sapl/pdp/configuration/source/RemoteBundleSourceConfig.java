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
package io.sapl.pdp.configuration.source;

import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable configuration for a remote bundle PDP configuration source.
 * <p>
 * Bundles are fetched from {@code {baseUrl}/{pdpId}} for each configured PDP
 * ID. Change detection uses HTTP conditional requests (ETag / If-None-Match).
 * </p>
 *
 * @param baseUrl
 * the base URL of the bundle server (e.g.,
 * {@code https://pap.example.com/bundles})
 * @param pdpIds
 * the PDP identifiers to fetch, with an optional trailing
 * {@code .saplbundle} removed from each name
 * @param mode
 * the change detection mode (polling or long-poll)
 * @param pollInterval
 * the default interval between polls (used in POLLING mode)
 * @param longPollTimeout
 * the server hold timeout for long-poll mode
 * @param authHeaderName
 * optional HTTP header name for authentication (e.g., {@code Authorization})
 * @param authHeaderValue
 * optional HTTP header value for authentication (e.g., {@code Bearer <token>})
 * @param allowInsecureTransport
 * whether authentication credentials may be sent over plaintext HTTP
 * @param followRedirects
 * whether to follow HTTP 3xx redirects
 * @param securityPolicy
 * the bundle signature verification policy
 * @param pdpIdPollIntervals
 * per-pdpId poll interval overrides in {@code POLLING} mode
 * @param firstBackoff
 * initial backoff duration after a fetch failure
 * @param maxBackoff
 * maximum backoff duration after repeated failures
 * @param realm
 * the realm identifier, required in {@code MULTI} mode. The index must declare
 * this realm.
 * @param indexPath
 * the path of the realm index, appended to {@code baseUrl} (required in
 * {@code MULTI} mode)
 * @param staleAfterNoContact
 * how long a pdpId may go without successful contact before it is marked
 * {@code STALE} while still serving its last-good configuration. When unset,
 * the default is five times the bundle's poll interval, with a minimum of
 * 60 seconds. {@code LONG_POLL} and {@code MULTI} bundles use
 * {@code longPollTimeout}. In {@code MULTI}, {@code pollInterval} controls
 * only the realm index.
 * @param failClosedAfterNoContact
 * how long a pdpId may go without a successful contact before it fails closed
 * (stops serving its last-good configuration and denies), or {@code null} to
 * never fail closed on staleness. When set, it must be greater than every
 * effective stale deadline.
 */
@Slf4j
public record RemoteBundleSourceConfig(
        String baseUrl,
        List<String> pdpIds,
        FetchMode mode,
        Duration pollInterval,
        Duration longPollTimeout,
        @Nullable String authHeaderName,
        @Nullable String authHeaderValue,
        boolean allowInsecureTransport,
        boolean followRedirects,
        BundleSecurityPolicy securityPolicy,
        Map<String, Duration> pdpIdPollIntervals,
        Duration firstBackoff,
        Duration maxBackoff,
        @Nullable String realm,
        @Nullable String indexPath,
        @Nullable Duration staleAfterNoContact,
        @Nullable Duration failClosedAfterNoContact) {

    private static final String BUNDLE_EXTENSION = ".saplbundle";
    private static final int STALE_MULTIPLIER = 5;
    private static final Duration STALE_FLOOR = Duration.ofSeconds(60);

    static final String ERROR_AUTH_HEADER_INCOMPLETE = "Both authHeaderName and authHeaderValue must be provided together, or both must be null.";
    private static final int MAX_PORT = 65535;

    static final String ERROR_BASE_URL_BLANK = "The baseUrl must not be null or blank.";
    static final String ERROR_BASE_URL_INVALID = "The base URL must use HTTP or HTTPS with a host, an optional port from 1 to 65535, and no query or fragment.";
    static final String ERROR_BASE_URL_USERINFO = "The baseUrl must not contain URI userinfo.";
    static final String ERROR_FAIL_CLOSED_NOT_AFTER_STALE = "The failClosedAfterNoContact must be greater than staleAfterNoContact.";
    static final String ERROR_FIRST_BACKOFF_NON_POSITIVE = "The firstBackoff must be positive.";
    static final String ERROR_INDEX_PATH_BLANK = "The indexPath must not be null or blank when mode is MULTI.";
    static final String ERROR_INSECURE_CREDENTIAL_TRANSPORT = "Remote bundle credentials require https. Credentials over plaintext http are refused unless allowInsecureTransport is true.";
    static final String ERROR_LONG_POLL_TIMEOUT_NON_POSITIVE = "The longPollTimeout must be positive.";
    static final String ERROR_LONG_POLL_TIMEOUT_NULL = "The longPollTimeout must not be null.";
    static final String ERROR_MAX_BACKOFF_NON_POSITIVE = "The maxBackoff must be positive.";
    static final String ERROR_MODE_NULL = "The mode must not be null.";
    static final String ERROR_PDP_IDS_EMPTY = "The pdpIds must not be null or empty.";
    static final String ERROR_PDP_ID_DUPLICATE = "The PDP id '%s' is configured more than once.";
    static final String ERROR_PDP_ID_POLL_INTERVAL_NON_POSITIVE = "The pdpIdPollIntervals for pdpId '%s' must be positive.";
    static final String ERROR_PDP_ID_POLL_INTERVAL_UNKNOWN_ID = "The pdpIdPollIntervals contains unknown pdpId '%s'.";
    static final String ERROR_POLL_INTERVAL_NON_POSITIVE = "The pollInterval must be positive.";
    static final String ERROR_POLL_INTERVAL_NULL = "The pollInterval must not be null.";
    static final String ERROR_REALM_BLANK = "The realm must not be null or blank when mode is MULTI.";
    static final String ERROR_SECURITY_POLICY_NULL = "The securityPolicy must not be null.";
    static final String ERROR_STALE_AFTER_NON_POSITIVE = "The staleAfterNoContact must be positive.";
    static final String WARN_CREDENTIALS_OVER_PLAINTEXT = "Bundle source sends an authentication credential to '{}' over an unencrypted (http) connection because allowInsecureTransport is true. The credential travels in cleartext and can be read by anything on the network path.";

    /**
     * Change detection mode for remote bundle fetching.
     */
    public enum FetchMode {
        /** Regular interval-based polling with ETag conditional requests. */
        POLLING,
        /** Long-poll GET with automatic reconnect on timeout. */
        LONG_POLL,
        /**
         * Realm mode: monitor a signed realm index and fetch the dynamic set of
         * bundles it lists, tracking additions, removals, and version changes.
         */
        MULTI
    }

    /**
     * Compact constructor with fail-fast validation.
     */
    public RemoteBundleSourceConfig {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new PDPConfigurationException(ERROR_BASE_URL_BLANK);
        }
        validateBaseUrl(baseUrl);
        Objects.requireNonNull(mode, ERROR_MODE_NULL);
        if (mode == FetchMode.MULTI) {
            if (realm == null || realm.isBlank()) {
                throw new PDPConfigurationException(ERROR_REALM_BLANK);
            }
            if (indexPath == null || indexPath.isBlank()) {
                throw new PDPConfigurationException(ERROR_INDEX_PATH_BLANK);
            }
        } else if (pdpIds == null || pdpIds.isEmpty()) {
            throw new PDPConfigurationException(ERROR_PDP_IDS_EMPTY);
        }
        pdpIds = pdpIds == null ? List.of() : normalizePdpIds(pdpIds);
        Objects.requireNonNull(pollInterval, ERROR_POLL_INTERVAL_NULL);
        Objects.requireNonNull(longPollTimeout, ERROR_LONG_POLL_TIMEOUT_NULL);
        Objects.requireNonNull(securityPolicy, ERROR_SECURITY_POLICY_NULL);
        if (pollInterval.isNegative() || pollInterval.isZero()) {
            throw new PDPConfigurationException(ERROR_POLL_INTERVAL_NON_POSITIVE);
        }
        if (longPollTimeout.isNegative() || longPollTimeout.isZero()) {
            throw new PDPConfigurationException(ERROR_LONG_POLL_TIMEOUT_NON_POSITIVE);
        }
        if (firstBackoff == null || firstBackoff.isNegative() || firstBackoff.isZero()) {
            throw new PDPConfigurationException(ERROR_FIRST_BACKOFF_NON_POSITIVE);
        }
        if (maxBackoff == null || maxBackoff.isNegative() || maxBackoff.isZero()) {
            throw new PDPConfigurationException(ERROR_MAX_BACKOFF_NON_POSITIVE);
        }
        if ((authHeaderName == null) == (authHeaderValue != null)) {
            throw new PDPConfigurationException(ERROR_AUTH_HEADER_INCOMPLETE);
        }
        if (authHeaderValue != null) {
            enforceCredentialTransportSecurity(baseUrl, allowInsecureTransport);
        }
        pdpIdPollIntervals = pdpIdPollIntervals == null ? Map.of() : normalizePollIntervals(pdpIds, pdpIdPollIntervals);
        if (staleAfterNoContact == null && mode != FetchMode.POLLING) {
            staleAfterNoContact = defaultStaleAfterNoContact(longPollTimeout);
        }
        val latestStale = staleAfterNoContact != null ? staleAfterNoContact
                : defaultStaleAfterNoContact(longestPollInterval(pdpIds, pollInterval, pdpIdPollIntervals));
        if (!latestStale.isPositive()) {
            throw new PDPConfigurationException(ERROR_STALE_AFTER_NON_POSITIVE);
        }
        if (failClosedAfterNoContact != null && failClosedAfterNoContact.compareTo(latestStale) <= 0) {
            throw new PDPConfigurationException(ERROR_FAIL_CLOSED_NOT_AFTER_STALE);
        }
    }

    private static Duration longestPollInterval(List<String> ids, Duration interval, Map<String, Duration> overrides) {
        return ids.stream().map(id -> overrides.getOrDefault(id, interval)).max(Duration::compareTo).orElseThrow();
    }

    private static Duration defaultStaleAfterNoContact(Duration cadence) {
        val derived = cadence.multipliedBy(STALE_MULTIPLIER);
        return derived.compareTo(STALE_FLOOR) > 0 ? derived : STALE_FLOOR;
    }

    /**
     * Convenience constructor for single-mode sources without a realm or index
     * path that refuses to send a credential over plaintext http.
     */
    public RemoteBundleSourceConfig(String baseUrl,
            List<String> pdpIds,
            FetchMode mode,
            Duration pollInterval,
            Duration longPollTimeout,
            @Nullable String authHeaderName,
            @Nullable String authHeaderValue,
            boolean followRedirects,
            BundleSecurityPolicy securityPolicy,
            Map<String, Duration> pdpIdPollIntervals,
            Duration firstBackoff,
            Duration maxBackoff) {
        this(baseUrl, pdpIds, mode, pollInterval, longPollTimeout, authHeaderName, authHeaderValue, false,
                followRedirects, securityPolicy, pdpIdPollIntervals, firstBackoff, maxBackoff, null, null, null, null);
    }

    /**
     * Convenience constructor for single-mode sources without a realm or index
     * path.
     */
    public RemoteBundleSourceConfig(String baseUrl,
            List<String> pdpIds,
            FetchMode mode,
            Duration pollInterval,
            Duration longPollTimeout,
            @Nullable String authHeaderName,
            @Nullable String authHeaderValue,
            boolean allowInsecureTransport,
            boolean followRedirects,
            BundleSecurityPolicy securityPolicy,
            Map<String, Duration> pdpIdPollIntervals,
            Duration firstBackoff,
            Duration maxBackoff) {
        this(baseUrl, pdpIds, mode, pollInterval, longPollTimeout, authHeaderName, authHeaderValue,
                allowInsecureTransport, followRedirects, securityPolicy, pdpIdPollIntervals, firstBackoff, maxBackoff,
                null, null, null, null);
    }

    /**
     * Convenience constructor that derives the freshness thresholds: the default
     * freshness-warning threshold and no fail-closed on staleness.
     */
    public RemoteBundleSourceConfig(String baseUrl,
            List<String> pdpIds,
            FetchMode mode,
            Duration pollInterval,
            Duration longPollTimeout,
            @Nullable String authHeaderName,
            @Nullable String authHeaderValue,
            boolean allowInsecureTransport,
            boolean followRedirects,
            BundleSecurityPolicy securityPolicy,
            Map<String, Duration> pdpIdPollIntervals,
            Duration firstBackoff,
            Duration maxBackoff,
            @Nullable String realm,
            @Nullable String indexPath) {
        this(baseUrl, pdpIds, mode, pollInterval, longPollTimeout, authHeaderName, authHeaderValue,
                allowInsecureTransport, followRedirects, securityPolicy, pdpIdPollIntervals, firstBackoff, maxBackoff,
                realm, indexPath, null, null);
    }

    /**
     * Returns the stale deadline for bundles without a poll interval override.
     *
     * @return the explicit deadline or the default for the general bundle cadence
     */
    @Override
    public Duration staleAfterNoContact() {
        return staleAfterNoContact != null ? staleAfterNoContact : defaultStaleAfterNoContact(pollInterval);
    }

    Duration staleAfterNoContact(String pdpId) {
        return staleAfterNoContact != null ? staleAfterNoContact : defaultStaleAfterNoContact(pollIntervalFor(pdpId));
    }

    Duration pollIntervalFor(String pdpId) {
        return pdpIdPollIntervals.getOrDefault(pdpId, pollInterval);
    }

    // Redacts the credential so it never reaches logs, dumps, or exception
    // messages.
    @Override
    public String toString() {
        return "RemoteBundleSourceConfig[baseUrl=" + baseUrl + ", pdpIds=" + pdpIds + ", mode=" + mode
                + ", pollInterval=" + pollInterval + ", longPollTimeout=" + longPollTimeout + ", authHeaderName="
                + authHeaderName + ", authHeaderValue=" + (authHeaderValue == null ? null : "REDACTED")
                + ", allowInsecureTransport=" + allowInsecureTransport + ", followRedirects=" + followRedirects
                + ", securityPolicy=" + securityPolicy + ", pdpIdPollIntervals=" + pdpIdPollIntervals
                + ", firstBackoff=" + firstBackoff + ", maxBackoff=" + maxBackoff + ", realm=" + realm + ", indexPath="
                + indexPath + "]";
    }

    /**
     * True when a credential sent to {@code baseUrl} would travel in cleartext.
     * That is the case when the URL does not use https.
     */
    static boolean credentialIsExposed(String baseUrl) {
        return !isEncryptedBaseUrl(baseUrl);
    }

    private static void enforceCredentialTransportSecurity(String baseUrl, boolean allowInsecureTransport) {
        if (!credentialIsExposed(baseUrl)) {
            return;
        }
        if (!allowInsecureTransport) {
            throw new PDPConfigurationException(ERROR_INSECURE_CREDENTIAL_TRANSPORT);
        }
        log.warn(WARN_CREDENTIALS_OVER_PLAINTEXT, origin(URI.create(baseUrl)));
    }

    private static void validateBaseUrl(String baseUrl) {
        try {
            val uri = URI.create(baseUrl);
            if (uri.getRawUserInfo() != null) {
                throw new PDPConfigurationException(ERROR_BASE_URL_USERINFO);
            }
            if (!isHttpUri(uri) || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new PDPConfigurationException(ERROR_BASE_URL_INVALID);
            }
        } catch (IllegalArgumentException e) {
            throw new PDPConfigurationException(ERROR_BASE_URL_INVALID, e);
        }
    }

    static boolean isHttpUri(URI uri) {
        val scheme = uri.getScheme();
        return uri.isAbsolute() && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getPort() != 0
                && uri.getPort() <= MAX_PORT && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
    }

    static String origin(URI uri) {
        return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    private static boolean isEncryptedBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            return false;
        }
        return baseUrl.regionMatches(true, 0, "https://", 0, "https://".length());
    }

    private static String normalizePdpId(String name) {
        val pdpId = name != null && name.endsWith(BUNDLE_EXTENSION)
                ? name.substring(0, name.length() - BUNDLE_EXTENSION.length())
                : name;
        PdpIdValidator.validatePdpId(pdpId);
        return pdpId;
    }

    private static List<String> normalizePdpIds(List<String> names) {
        val ids = new LinkedHashSet<String>();
        for (val name : names) {
            val pdpId = normalizePdpId(name);
            if (!ids.add(pdpId)) {
                throw new PDPConfigurationException(ERROR_PDP_ID_DUPLICATE.formatted(pdpId));
            }
        }
        return List.copyOf(ids);
    }

    private static Map<String, Duration> normalizePollIntervals(List<String> pdpIds, Map<String, Duration> intervals) {
        val normalized = new HashMap<String, Duration>();
        for (val entry : intervals.entrySet()) {
            val pdpId = normalizePdpId(entry.getKey());
            if (!pdpIds.contains(pdpId)) {
                throw new PDPConfigurationException(ERROR_PDP_ID_POLL_INTERVAL_UNKNOWN_ID.formatted(pdpId));
            }
            val interval = entry.getValue();
            if (interval == null || interval.isNegative() || interval.isZero()) {
                throw new PDPConfigurationException(ERROR_PDP_ID_POLL_INTERVAL_NON_POSITIVE.formatted(pdpId));
            }
            if (normalized.put(pdpId, interval) != null) {
                throw new PDPConfigurationException(ERROR_PDP_ID_DUPLICATE.formatted(pdpId));
            }
        }
        return Map.copyOf(normalized);
    }

}
