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
package io.sapl.spring.pdp.remote;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.function.Consumer;

import javax.net.ssl.SSLException;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.pdp.remote.DelegatingBlockingPolicyDecisionPoint;
import io.sapl.pdp.remote.RSocketRemotePolicyDecisionPoint;
import io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.RemoteHttpPolicyDecisionPointBuilder;
import io.sapl.pdp.remote.RemotePolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * Provides a remote PDP over HTTP or RSocket when {@code io.sapl.pdp.remote.enabled}
 * is set. Refuses to connect over an unencrypted channel unless this is
 * explicitly allowed. A Unix domain socket counts as protected.
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
@EnableConfigurationProperties(RemotePDPProperties.class)
@ConditionalOnProperty(prefix = "io.sapl.pdp.remote", name = "enabled", havingValue = "true")
public class RemotePDPAutoConfiguration {

    static final String ERROR_INSECURE_TRANSPORT                     = "Refusing to connect to the remote PDP over an unencrypted channel. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Use https (or rsocket tls), or set io.sapl.pdp.remote.allow-insecure-http=true to permit this for local development only.";
    static final String ERROR_OAUTH2_REGISTRATION_REPOSITORY_MISSING = """
            io.sapl.pdp.remote.oauth2.client-registration-id=%s is configured but no \
            ReactiveClientRegistrationRepository bean is available. \
            Add spring-boot-starter-oauth2-client to your dependencies and declare \
            the client registration under spring.security.oauth2.client.registration.%s.""";
    static final String ERROR_SEAL_TO_UNREADABLE                     = "The key file %s in io.sapl.pdp.remote.seal-to cannot be read: %s";
    static final String ERROR_SEAL_TO_UNUSABLE                       = "The key file %s in io.sapl.pdp.remote.seal-to cannot seal the secrets of subscriptions: %s";
    static final String ERROR_SECRETS_WITHOUT_SEAL_TO                = "The subscription holds secrets, but io.sapl.pdp.remote.seal-to is not set, so it is not sent to the remote PDP. Set io.sapl.pdp.remote.seal-to to the JWK file with the public key of the PDP, or accept the risk with io.sapl.pdp.remote.allow-unsealed-subscription-secrets=true.";
    static final String ERROR_SSL_BUNDLES_MISSING                    = "The ssl-bundle %s is configured in io.sapl.pdp.remote.ssl-bundle, but no SslBundles bean is available.";
    static final String ERROR_UNSUPPORTED_REMOTE_PDP_CONNECTION_TYPE = "Unsupported remote PDP connection type: %s.";

    static final String WARN_INSECURE_TRANSPORT = "Connecting to the remote PDP over an unencrypted channel because io.sapl.pdp.remote.allow-insecure-http is set. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Use https (or rsocket tls) in production.";

    private static final String TYPE_HTTP    = "http";
    private static final String TYPE_RSOCKET = "rsocket";

    private final RemotePDPProperties configuration;

    private final ObjectProvider<ReactiveClientRegistrationRepository> clientRegistrationRepositoryProvider;

    private final ObjectProvider<SslBundles> sslBundlesProvider;

    @Bean
    @ConditionalOnMissingBean
    ReactivePolicyDecisionPoint policyDecisionPoint() throws SSLException {
        val client = switch (configuration.getType()) {
        case TYPE_HTTP    -> buildHttpPdp();
        case TYPE_RSOCKET -> buildRSocketPdp();
        default           -> throw new IllegalStateException(
                ERROR_UNSUPPORTED_REMOTE_PDP_CONNECTION_TYPE.formatted(configuration.getType()));
        };
        return new ExplainingRemotePolicyDecisionPoint(client);
    }

    @Bean
    @ConditionalOnMissingBean
    StreamingPolicyDecisionPoint blockingPolicyDecisionPoint(ReactivePolicyDecisionPoint reactivePdp) {
        return new DelegatingBlockingPolicyDecisionPoint(reactivePdp);
    }

    private ReactivePolicyDecisionPoint buildHttpPdp() throws SSLException {
        log.info("Binding to http remote PDP server: {}.", configuration.getHost());
        val builder = RemotePolicyDecisionPoint.builder().http().baseUrl(configuration.getHost());
        applyHttpAuthentication(builder);
        enforceTransportSecurity(isHttpsHost());
        applyHttpTls(builder);
        // Transport decision already vetted above, so the builder's own guard needs the
        // opt-in.
        if (!isHttpsHost()) {
            builder.allowInsecureTransport();
        }
        if (!configuration.getSealTo().isEmpty()) {
            sealSecretsWith(builder::sealSecretsWith);
        }
        if (configuration.isAllowUnsealedSubscriptionSecrets()) {
            builder.allowUnsealedSubscriptionSecrets();
        }
        val pdp = builder.build();
        if (configuration.getFirstBackoff() != null) {
            pdp.setFirstBackoffMillis((int) configuration.getFirstBackoff().toMillis());
            pdp.setMaxBackOffMillis((int) configuration.getMaxBackoff().toMillis());
        }
        if (configuration.getTimeout() != null) {
            pdp.setTimeoutMillis((int) configuration.getTimeout().toMillis());
        }
        return pdp;
    }

    private SslContext sslBundleContext() throws SSLException {
        val bundleName = configuration.getSslBundle();
        val bundles    = sslBundlesProvider.getIfAvailable();
        if (bundles == null) {
            throw new IllegalStateException(ERROR_SSL_BUNDLES_MISSING.formatted(bundleName));
        }
        val trustManagerFactory = bundles.getBundle(bundleName).getManagers().getTrustManagerFactory();
        return SslContextBuilder.forClient().trustManager(trustManagerFactory).build();
    }

    private void sealSecretsWith(Consumer<OctetKeyPair> sealing) {
        val key = sealingKey();
        try {
            sealing.accept(key);
        } catch (IllegalArgumentException refusal) {
            throw new IllegalStateException(
                    ERROR_SEAL_TO_UNUSABLE.formatted(configuration.getSealTo(), refusal.getMessage()), refusal);
        }
    }

    private OctetKeyPair sealingKey() {
        val keyFile = configuration.getSealTo();
        try {
            return OctetKeyPair.parse(Files.readString(Path.of(keyFile)));
        } catch (IOException | ParseException e) {
            throw new IllegalStateException(ERROR_SEAL_TO_UNREADABLE.formatted(keyFile, e.getMessage()), e);
        }
    }

    private void applyHttpTls(RemoteHttpPolicyDecisionPointBuilder builder) throws SSLException {
        if (configuration.isIgnoreCertificates()) {
            builder.withUnsecureSSL();
        } else if (!configuration.getSslBundle().isEmpty()) {
            builder.secure(sslBundleContext());
        }
    }

    private void applyHttpAuthentication(RemoteHttpPolicyDecisionPointBuilder builder) {
        val registrationId = configuration.getOauth2().getClientRegistrationId();
        if (!registrationId.isEmpty()) {
            log.info("Connecting with OAuth2 client_credentials (registration: {}).", registrationId);
            builder.oauth2(requireClientRegistrationRepository(registrationId), registrationId);
        } else if (configuration.isTokenRelay()) {
            log.info("Connecting with token relay (forwarding user credential per request).");
            builder.tokenRelay(RemotePDPAutoConfiguration::extractCurrentToken);
        } else if (!configuration.getKey().isEmpty()) {
            log.info("Connecting with basic authentication.");
            builder.basicAuth(configuration.getKey(), configuration.getSecret());
        } else if (!configuration.getBearerToken().isEmpty()) {
            log.info("Connecting with bearer token authentication.");
            builder.apiKey(configuration.getBearerToken());
        }
    }

    private ReactivePolicyDecisionPoint buildRSocketPdp() throws SSLException {
        val builder = RemotePolicyDecisionPoint.builder().rsocket();
        if (configuration.getSocketPath().isEmpty()) {
            log.info("Binding to rsocket remote PDP server: {}:{}.", configuration.getHost(), configuration.getPort());
            builder.host(configuration.getHost()).port(configuration.getPort());
        } else {
            log.info("Binding to rsocket remote PDP server via unix domain socket: {}.", configuration.getSocketPath());
            builder.socketPath(configuration.getSocketPath());
        }
        builder.keepAlive(configuration.getKeepAlive(), configuration.getMaxLifeTime());
        builder.connections(configuration.getConnections());
        if (configuration.getFirstBackoff() != null) {
            builder.backoff(configuration.getFirstBackoff(), configuration.getMaxBackoff());
        }
        if (configuration.getTimeout() != null) {
            builder.timeout(configuration.getTimeout());
        }
        if (RemotePDPProperties.FORMAT_BINARY.equals(configuration.getFormat())) {
            builder.binaryFormat();
        } else if (RemotePDPProperties.FORMAT_PROTOBUF.equals(configuration.getFormat())) {
            builder.protobufFormat();
        }
        applyRSocketAuthentication(builder);
        // A unix domain socket is local IPC with no network hop, so it counts as a
        // secure channel.
        val channelEncrypted = configuration.isTls() || configuration.isIgnoreCertificates()
                || !configuration.getSslBundle().isEmpty() || !configuration.getSocketPath().isEmpty();
        enforceTransportSecurity(channelEncrypted);
        applyRSocketTls(builder);
        // Transport decision already vetted above, so the builder's own guard needs the
        // opt-in. The builder counts a unix domain socket as protected by itself.
        if (!channelEncrypted) {
            builder.allowInsecureTransport();
        }
        if (!configuration.getSealTo().isEmpty()) {
            sealSecretsWith(builder::sealSecretsWith);
        }
        if (configuration.isAllowUnsealedSubscriptionSecrets()) {
            builder.allowUnsealedSubscriptionSecrets();
        }
        return builder.build();
    }

    private void applyRSocketAuthentication(RSocketRemotePolicyDecisionPoint.Builder builder) {
        val registrationId = configuration.getOauth2().getClientRegistrationId();
        if (!registrationId.isEmpty()) {
            val principalName = configuration.getOauth2().getPrincipalName().isEmpty() ? registrationId
                    : configuration.getOauth2().getPrincipalName();
            log.info("Connecting with OAuth2 client_credentials (registration: {}, principal: {}).", registrationId,
                    principalName);
            builder.oauth2(requireClientRegistrationRepository(registrationId), registrationId, principalName);
        } else if (!configuration.getKey().isEmpty()) {
            log.info("Connecting with basic authentication.");
            builder.basicAuth(configuration.getKey(), configuration.getSecret());
        } else if (!configuration.getBearerToken().isEmpty()) {
            log.info("Connecting with bearer token authentication.");
            builder.apiKey(configuration.getBearerToken());
        }
    }

    private void applyRSocketTls(RSocketRemotePolicyDecisionPoint.Builder builder) throws SSLException {
        if (configuration.isIgnoreCertificates()) {
            builder.withUnsecureSSL();
        } else if (!configuration.getSslBundle().isEmpty()) {
            builder.secure(sslBundleContext());
        } else if (configuration.isTls()) {
            builder.secure();
        }
    }

    private ReactiveClientRegistrationRepository requireClientRegistrationRepository(String registrationId) {
        val repo = clientRegistrationRepositoryProvider.getIfAvailable();
        if (repo == null) {
            throw new IllegalStateException(
                    ERROR_OAUTH2_REGISTRATION_REPOSITORY_MISSING.formatted(registrationId, registrationId));
        }
        return repo;
    }

    private void enforceTransportSecurity(boolean channelEncrypted) {
        if (channelEncrypted) {
            return;
        }
        if (!configuration.isAllowInsecureHttp()) {
            throw new IllegalStateException(ERROR_INSECURE_TRANSPORT);
        }
        log.warn(WARN_INSECURE_TRANSPORT);
    }

    private boolean isHttpsHost() {
        return configuration.getHost().regionMatches(true, 0, "https://", 0, "https://".length());
    }

    private static String extractCurrentToken() {
        val auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getCredentials() instanceof String token) {
            return token;
        }
        return null;
    }

}
