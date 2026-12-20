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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.configuration.source.RemoteBundleSourceConfig.FetchMode;
import lombok.val;

@DisplayName("RemoteBundleSourceConfig")
class RemoteBundleSourceConfigTests {

    private static final BundleSecurityPolicy POLICY = BundleSecurityPolicy.builder().disableSignatureVerification()
            .build();

    @ParameterizedTest(name = "{0} -> exposed={1}")
    @CsvSource({ "http://192.0.2.10/bundles, true", "HTTP://192.0.2.10/bundles, true",
            "http://127.0.0.1:8080/bundles, true", "http://localhost:8080/bundles, true",
            "https://192.0.2.10/bundles, false", "https://bundles.example.com/bundles, false" })
    @DisplayName("a credential is exposed over any plaintext http URL")
    void credentialExposureByUrl(String baseUrl, boolean exposed) {
        assertThat(RemoteBundleSourceConfig.credentialIsExposed(baseUrl)).isEqualTo(exposed);
    }

    @Test
    @DisplayName("bundle names and poll overrides use the same normalized PDP ids in declaration order")
    void whenBundleNamesHaveExtensionsThenIdsAndOverridesAreNormalized() {
        val interval = Duration.ofSeconds(2);
        val config   = pollingConfig(List.of("p.saplbundle", "a", "b.saplbundle.saplbundle"),
                Map.of("p.saplbundle", interval));

        assertThat(config.pdpIds()).containsExactly("p", "a", "b.saplbundle");
        assertThat(config.pdpIdPollIntervals()).containsOnlyKeys("p").containsEntry("p", interval);
    }

    @MethodSource("invalidBundleNames")
    @ParameterizedTest(name = "names {0} and overrides {1}")
    @DisplayName("empty or duplicate PDP ids after normalization are rejected")
    void whenNormalizedBundleNamesAreInvalidThenConstructionFails(List<String> names, Map<String, Duration> overrides) {
        assertThatThrownBy(() -> pollingConfig(names, overrides)).isInstanceOf(PDPConfigurationException.class);
    }

    private static Stream<Arguments> invalidBundleNames() {
        return Stream.of(arguments(List.of(".saplbundle"), Map.of()), arguments(List.of("p", "p"), Map.of()),
                arguments(List.of("p", "p.saplbundle"), Map.of()),
                arguments(List.of("p"), Map.of("p", Duration.ofSeconds(1), "p.saplbundle", Duration.ofSeconds(2))));
    }

    @ParameterizedTest(name = "base URL {0}")
    @DisplayName("a remote bundle base URL must allow a PDP id to be appended")
    @ValueSource(strings = { "bundles", "//example.com/bundles", "ftp://example.com/bundles", "https:/bundles",
            "https://example.com:0", "https://example.com:65536", "https://example.com/path?token=1",
            "https://example.com/path#fragment" })
    void whenBaseUrlIsNotAbsoluteHttpOrHttpsThenConstructionFails(String baseUrl) {
        assertThatThrownBy(() -> config(baseUrl, null, null)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(RemoteBundleSourceConfig.ERROR_BASE_URL_INVALID);
    }

    private static RemoteBundleSourceConfig pollingConfig(List<String> names, Map<String, Duration> overrides) {
        return new RemoteBundleSourceConfig("HTTPS://bundles.example.com/bundles", names,
                RemoteBundleSourceConfig.FetchMode.POLLING, Duration.ofMillis(100), Duration.ofSeconds(5), null, null,
                true, POLICY, overrides, Duration.ofMillis(50), Duration.ofMillis(200));
    }

    @Test
    @DisplayName("credentials over plain http are rejected by default")
    void whenCredentialsOverPlainHttpWithoutOptInThenConfigFailsClosed() {
        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> config("http://192.0.2.10/bundles", "Authorization", "Bearer secret"))
                .withMessage(RemoteBundleSourceConfig.ERROR_INSECURE_CREDENTIAL_TRANSPORT);
    }

    @Test
    @DisplayName("credentials over plain http build only with the explicit insecure opt-in")
    void whenCredentialsOverPlainHttpWithOptInThenConfigBuilds() {
        assertThatCode(() -> config("http://192.0.2.10/bundles", "Authorization", "Bearer secret", true))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("toString redacts the auth header value")
    void whenToStringThenAuthHeaderValueRedacted() {
        val cfg = config("https://bundles.example.com/bundles", "Authorization", "Bearer super-secret-token");

        assertThat(cfg.toString()).doesNotContain("super-secret-token").contains("REDACTED");
    }

    @Test
    @DisplayName("base URLs with userinfo are rejected without echoing the credential")
    void whenBaseUrlContainsUserInfoThenConfigFailsClosed() {
        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> config("https://user:secret@bundles.example.com/bundles", null, null))
                .withMessage(RemoteBundleSourceConfig.ERROR_BASE_URL_USERINFO);
    }

    @ValueSource(longs = { 0L, -10L })
    @ParameterizedTest(name = "longPollTimeout={0}s")
    @DisplayName("a non-positive longPollTimeout is rejected at construction, like every other duration field")
    void whenLongPollTimeoutNonPositiveThenConstructionFails(long seconds) {
        val pdpIds          = List.of("default");
        val pollInterval    = Duration.ofMillis(100);
        val longPollTimeout = Duration.ofSeconds(seconds);
        val pollIntervals   = Map.<String, Duration>of();
        val connectTimeout  = Duration.ofMillis(50);
        val readTimeout     = Duration.ofMillis(200);
        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> new RemoteBundleSourceConfig("https://bundles.example.com/bundles", pdpIds,
                        RemoteBundleSourceConfig.FetchMode.LONG_POLL, pollInterval, longPollTimeout, null, null, true,
                        POLICY, pollIntervals, connectTimeout, readTimeout))
                .withMessage(RemoteBundleSourceConfig.ERROR_LONG_POLL_TIMEOUT_NON_POSITIVE);
    }

    @ParameterizedTest(name = "invalid pdpId: {0}")
    @ValueSource(strings = { "../admin", "tenant?x=1", "a/b", "with space" })
    @DisplayName("a pdpId that fails validation is rejected at construction, consistent with directory sources")
    void whenInvalidPdpIdThenConstructionFails(String pdpId) {
        val invalid         = List.of(pdpId);
        val pollInterval    = Duration.ofMillis(100);
        val longPollTimeout = Duration.ofSeconds(5);
        val pollIntervals   = Map.<String, Duration>of();
        val connectTimeout  = Duration.ofMillis(50);
        val readTimeout     = Duration.ofMillis(200);
        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> new RemoteBundleSourceConfig("https://bundles.example.com/bundles", invalid,
                        RemoteBundleSourceConfig.FetchMode.POLLING, pollInterval, longPollTimeout, null, null, true,
                        POLICY, pollIntervals, connectTimeout, readTimeout))
                .withMessage(PdpIdValidator.ERROR_PDP_ID_INVALID_CHARACTERS);
    }

    @ValueSource(longs = { 0L, -100L })
    @ParameterizedTest(name = "override={0}ms")
    @DisplayName("a non-positive per-pdpId poll interval override is rejected at construction")
    void whenPdpIdPollIntervalOverrideNonPositiveThenConstructionFails(long millis) {
        val pollIntervals  = Map.of("default", Duration.ofMillis(millis));
        val pdpIds         = List.of("default");
        val firstBackoff   = Duration.ofMillis(100);
        val maxBackoff     = Duration.ofSeconds(5);
        val connectTimeout = Duration.ofMillis(50);
        val readTimeout    = Duration.ofMillis(200);

        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> new RemoteBundleSourceConfig("https://bundles.example.com/bundles", pdpIds,
                        RemoteBundleSourceConfig.FetchMode.POLLING, firstBackoff, maxBackoff, null, null, true, POLICY,
                        pollIntervals, connectTimeout, readTimeout))
                .withMessage(RemoteBundleSourceConfig.ERROR_PDP_ID_POLL_INTERVAL_NON_POSITIVE.formatted("default"));
    }

    @CsvSource({ "POLLING, , PT75M", "POLLING, , PT74M", "LONG_POLL, , PT150S", "MULTI, , PT150S",
            "POLLING, PT60S, PT60S" })
    @ParameterizedTest(name = "{0}, explicit {1}, fail closed after {2}")
    @DisplayName("fail-closed must be later than every effective stale deadline")
    void whenFailClosedIsTooEarlyThenConstructionFails(FetchMode mode, Duration explicit, Duration failClosed) {
        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> freshnessConfig(mode, explicit, failClosed))
                .withMessage(RemoteBundleSourceConfig.ERROR_FAIL_CLOSED_NOT_AFTER_STALE);
    }

    @CsvSource({ "POLLING, , PT75M1S, PT60S, PT75M", "LONG_POLL, , PT151S, PT150S, PT150S",
            "MULTI, , PT151S, PT150S, PT150S", "POLLING, PT60S, PT61S, PT60S, PT60S" })
    @ParameterizedTest(name = "{0}, explicit {1}, fail closed after {2}")
    @DisplayName("fail-closed may follow the longest deadline while each PDP id keeps its own threshold")
    void whenFailClosedIsLaterThenEachIdKeepsItsDeadline(FetchMode mode, Duration explicit, Duration failClosed,
            Duration general, Duration slow) {
        assertThat(freshnessConfig(mode, explicit, failClosed))
                .extracting(RemoteBundleSourceConfig::staleAfterNoContact, config -> config.staleAfterNoContact("fast"),
                        config -> config.staleAfterNoContact("slow"))
                .containsExactly(general, general, slow);
    }

    private static RemoteBundleSourceConfig freshnessConfig(FetchMode mode, Duration explicit, Duration failClosed) {
        val ids       = mode == FetchMode.MULTI ? List.<String>of() : List.of("fast", "slow");
        val overrides = mode == FetchMode.MULTI ? Map.<String, Duration>of() : Map.of("slow", Duration.ofMinutes(15));
        return new RemoteBundleSourceConfig("https://bundles.example.com", ids, mode, Duration.ofSeconds(10),
                Duration.ofSeconds(30), null, null, false, true, POLICY, overrides, Duration.ofMillis(100),
                Duration.ofSeconds(5), "acme", "index", explicit, failClosed);
    }

    @Test
    @DisplayName("MULTI mode requires a realm")
    void whenMultiWithoutRealmThenConstructionFails() {
        assertThatExceptionOfType(PDPConfigurationException.class).isThrownBy(() -> multiConfig(null, "index"))
                .withMessage(RemoteBundleSourceConfig.ERROR_REALM_BLANK);
    }

    @Test
    @DisplayName("MULTI mode requires an index path")
    void whenMultiWithoutIndexPathThenConstructionFails() {
        assertThatExceptionOfType(PDPConfigurationException.class).isThrownBy(() -> multiConfig("acme", null))
                .withMessage(RemoteBundleSourceConfig.ERROR_INDEX_PATH_BLANK);
    }

    @Test
    @DisplayName("MULTI mode builds with an empty pdpIds list and exposes realm and index path")
    void whenMultiWithRealmAndIndexPathThenBuildsWithoutPdpIds() {
        val cfg = multiConfig("acme", "index");
        assertThat(cfg.realm()).isEqualTo("acme");
        assertThat(cfg.indexPath()).isEqualTo("index");
        assertThat(cfg.pdpIds()).isEmpty();
    }

    @Test
    @DisplayName("single mode still requires a non-empty pdpIds list")
    void whenSingleModeWithEmptyPdpIdsThenConstructionFails() {
        val noPdpIds        = List.<String>of();
        val pollInterval    = Duration.ofMillis(100);
        val longPollTimeout = Duration.ofSeconds(5);
        val pollIntervals   = Map.<String, Duration>of();
        val firstBackoff    = Duration.ofMillis(100);
        val maxBackoff      = Duration.ofSeconds(5);

        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> new RemoteBundleSourceConfig("https://bundles.example.com/bundles", noPdpIds,
                        RemoteBundleSourceConfig.FetchMode.POLLING, pollInterval, longPollTimeout, null, null, false,
                        true, POLICY, pollIntervals, firstBackoff, maxBackoff))
                .withMessage(RemoteBundleSourceConfig.ERROR_PDP_IDS_EMPTY);
    }

    private static RemoteBundleSourceConfig multiConfig(String realm, String indexPath) {
        return new RemoteBundleSourceConfig("https://regent.example.com/realms/acme/", List.of(),
                RemoteBundleSourceConfig.FetchMode.MULTI, Duration.ofMillis(100), Duration.ofSeconds(5), null, null,
                false, true, POLICY, Map.of(), Duration.ofMillis(100), Duration.ofSeconds(5), realm, indexPath);
    }

    @Test
    @DisplayName("a per-pdpId poll interval override for an unknown pdpId is rejected")
    void whenPdpIdPollIntervalOverrideUsesUnknownPdpIdThenConstructionFails() {
        val pollIntervals  = Map.of("staging", Duration.ofSeconds(5));
        val pdpIds         = List.of("production");
        val firstBackoff   = Duration.ofMillis(100);
        val maxBackoff     = Duration.ofSeconds(5);
        val connectTimeout = Duration.ofMillis(50);
        val readTimeout    = Duration.ofMillis(200);

        assertThatExceptionOfType(PDPConfigurationException.class)
                .isThrownBy(() -> new RemoteBundleSourceConfig("https://bundles.example.com/bundles", pdpIds,
                        RemoteBundleSourceConfig.FetchMode.POLLING, firstBackoff, maxBackoff, null, null, true, POLICY,
                        pollIntervals, connectTimeout, readTimeout))
                .withMessage(RemoteBundleSourceConfig.ERROR_PDP_ID_POLL_INTERVAL_UNKNOWN_ID.formatted("staging"));
    }

    @Test
    @DisplayName("sub-second poll intervals are accepted when explicitly configured")
    void whenPollIntervalsAreSubSecondButPositiveThenConstructionSucceeds() {
        val pollIntervals = Map.of("default", Duration.ofMillis(100));

        assertThatCode(() -> new RemoteBundleSourceConfig("https://bundles.example.com/bundles", List.of("default"),
                RemoteBundleSourceConfig.FetchMode.POLLING, Duration.ofMillis(100), Duration.ofSeconds(5), null, null,
                true, POLICY, pollIntervals, Duration.ofMillis(50), Duration.ofMillis(200))).doesNotThrowAnyException();
    }

    private static RemoteBundleSourceConfig config(String baseUrl, String authName, String authValue) {
        return new RemoteBundleSourceConfig(baseUrl, List.of("default"), RemoteBundleSourceConfig.FetchMode.POLLING,
                Duration.ofMillis(100), Duration.ofSeconds(5), authName, authValue, true, POLICY, Map.of(),
                Duration.ofMillis(50), Duration.ofMillis(200));
    }

    private static RemoteBundleSourceConfig config(String baseUrl, String authName, String authValue,
            boolean allowInsecureTransport) {
        return new RemoteBundleSourceConfig(baseUrl, List.of("default"), RemoteBundleSourceConfig.FetchMode.POLLING,
                Duration.ofMillis(100), Duration.ofSeconds(5), authName, authValue, allowInsecureTransport, true,
                POLICY, Map.of(), Duration.ofMillis(50), Duration.ofMillis(200));
    }
}
