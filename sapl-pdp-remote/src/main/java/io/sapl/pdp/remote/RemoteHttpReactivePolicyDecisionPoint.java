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
package io.sapl.pdp.remote;

import static io.netty.handler.ssl.SslContextBuilder.forClient;
import static io.sapl.pdp.remote.RemotePdpRetry.ERROR_STREAM_ENDED;
import static io.sapl.pdp.remote.RemotePdpRetry.createRetrySpec;
import static io.sapl.pdp.remote.RemotePdpRetry.logInsecureSslWarning;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.time.Duration.ofMillis;
import static org.springframework.web.reactive.function.client.ClientRequest.from;
import static reactor.core.publisher.Flux.concat;
import static reactor.core.publisher.Mono.delay;

import java.io.Serial;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import javax.net.ssl.SSLException;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;
import org.springframework.core.codec.EncodingException;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.security.oauth2.client.AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryReactiveOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.reactive.function.client.ServerOAuth2AuthorizedClientExchangeFilterFunction;
import org.springframework.util.MimeType;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import io.sapl.api.SaplVersion;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import reactor.util.retry.Retry;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP/HTTPS client for connecting to a remote SAPL Policy Decision Point.
 * <p>
 * This class implements the {@link ReactivePolicyDecisionPoint} interface,
 * allowing applications to stream decisions. The remote server derives
 * the tenant from credentials and ignores the local {@code pdpId}.
 * <p>
 * Supports multiple authentication methods:
 * <ul>
 * <li>Basic authentication</li>
 * <li>API key authentication</li>
 * <li>OAuth2 client credentials</li>
 * </ul>
 * <p>
 * The client automatically handles connection failures with exponential backoff
 * (with jitter) and returns {@link AuthorizationDecision#INDETERMINATE} during
 * reconnection. Log severity escalates from WARN to ERROR after
 * {@value RemotePdpRetry#RETRY_ESCALATION_THRESHOLD} consecutive failures.
 *
 * @see RemotePolicyDecisionPoint#builder()
 */
@Slf4j
public final class RemoteHttpReactivePolicyDecisionPoint implements ReactivePolicyDecisionPoint {

    private static final String DECIDE                = "/api/pdp/decide";
    private static final String DECIDE_ONCE           = "/api/pdp/decide-once";
    private static final String MULTI_DECIDE          = "/api/pdp/multi-decide";
    private static final String MULTI_DECIDE_ALL      = "/api/pdp/multi-decide-all";
    private static final String MULTI_DECIDE_ALL_ONCE = "/api/pdp/multi-decide-all-once";

    static final String ERROR_AUTHENTICATION_ALREADY_DEFINED = "An authentication method is already defined for %s.";
    static final String ERROR_AUTH_FAILED                    = "PDP authentication failed (HTTP {}). Check credentials configuration.";
    static final String ERROR_ENCODE_SUBSCRIPTION            = "Failed to encode the authorization subscription.";
    static final String ERROR_HTTP_STATUS                    = "PDP returned HTTP {}.";
    static final String ERROR_INSECURE_CREDENTIAL_TRANSPORT  = "Refusing to send remote PDP credentials over a plaintext http connection. Use an https baseUrl, or explicitly accept the risk with allowInsecureTransport().";
    static final String ERROR_STREAM_FAILED                  = "PDP communication failed ({}).";
    static final String WARN_INSECURE_CREDENTIAL_TRANSPORT   = "Sending remote PDP credentials over a plaintext http connection because allowInsecureTransport() is set. A network attacker can capture the credential. Do not use in production.";

    private final WebClient client;

    @Setter
    @Getter
    private volatile int firstBackoffMillis = 1000;

    @Setter
    @Getter
    private volatile int maxBackOffMillis = 60000;

    @Setter
    @Getter
    private volatile long maxRetries = Long.MAX_VALUE;

    @Setter
    @Getter
    private volatile int timeoutMillis = 5000;

    @Setter
    @Getter
    private volatile int inactivityTimeoutMillis = 60_000;

    /**
     * Creates a Basic-auth HTTP PDP client using the supplied TLS context.
     *
     * @param baseUrl the remote PDP base URL
     * @param clientKey Basic-auth username
     * @param clientSecret Basic-auth password
     * @param sslContext TLS context for the underlying HTTP client
     * @throws IllegalStateException if credentials would be sent over plaintext
     * HTTP
     */
    public RemoteHttpReactivePolicyDecisionPoint(String baseUrl,
            String clientKey,
            String clientSecret,
            SslContext sslContext) {
        this(baseUrl, clientKey, clientSecret, HttpClient.create().secure(spec -> spec.sslContext(sslContext)));
    }

    /**
     * Creates a Basic-auth HTTPS PDP client using Reactor Netty defaults.
     *
     * @param baseUrl the remote PDP base URL
     * @param clientKey Basic-auth username
     * @param clientSecret Basic-auth password
     * @throws IllegalStateException if credentials would be sent over plaintext
     * HTTP
     */
    public RemoteHttpReactivePolicyDecisionPoint(String baseUrl, String clientKey, String clientSecret) {
        this(baseUrl, clientKey, clientSecret, HttpClient.create().secure());
    }

    /**
     * Creates a Basic-auth PDP client using a caller-supplied HTTP client.
     *
     * @param baseUrl the remote PDP base URL
     * @param clientKey Basic-auth username
     * @param clientSecret Basic-auth password
     * @param httpClient Reactor Netty HTTP client to use
     * @throws IllegalStateException if credentials would be sent over plaintext
     * HTTP
     */
    public RemoteHttpReactivePolicyDecisionPoint(String baseUrl,
            String clientKey,
            String clientSecret,
            HttpClient httpClient) {
        enforceCredentialTransportSecurity(baseUrl, false);
        client = WebClient.builder().exchangeStrategies(saplExchangeStrategies())
                .clientConnector(new ReactorClientHttpConnector(httpClient)).baseUrl(baseUrl)
                .defaultHeaders(header -> header.setBasicAuth(clientKey, clientSecret, UTF_8)).build();
    }

    private RemoteHttpReactivePolicyDecisionPoint(WebClient client) {
        this.client = client;
    }

    @Override
    public Flux<AuthorizationDecision> decide(AuthorizationSubscription authzSubscription, String pdpId) {
        val type = new ParameterizedTypeReference<ServerSentEvent<AuthorizationDecision>>() {};
        return streamDecisions(DECIDE, type, authzSubscription, () -> AuthorizationDecision.INDETERMINATE);
    }

    @Override
    public Mono<AuthorizationDecision> decideOnce(AuthorizationSubscription authzSubscription, String pdpId) {
        val type = new ParameterizedTypeReference<AuthorizationDecision>() {};
        return client.post().uri(DECIDE_ONCE).accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(authzSubscription).retrieve().bodyToMono(type).timeout(ofMillis(timeoutMillis))
                .doOnError(this::logStreamError).onErrorReturn(AuthorizationDecision.INDETERMINATE)
                .defaultIfEmpty(AuthorizationDecision.INDETERMINATE);
    }

    @Override
    public Flux<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription multiAuthzSubscription,
            String pdpId) {
        val type = new ParameterizedTypeReference<ServerSentEvent<IdentifiableAuthorizationDecision>>() {};
        return streamDecisions(MULTI_DECIDE, type, multiAuthzSubscription,
                () -> IdentifiableAuthorizationDecision.INDETERMINATE);
    }

    @Override
    public Flux<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription multiAuthzSubscription,
            String pdpId) {
        val type = new ParameterizedTypeReference<ServerSentEvent<MultiAuthorizationDecision>>() {};
        return streamDecisions(MULTI_DECIDE_ALL, type, multiAuthzSubscription,
                MultiAuthorizationDecision::indeterminate);
    }

    /**
     * Evaluates multiple authorization subscriptions and returns all decisions
     * in a single bundled response. This is a one-shot operation that completes
     * after the first bundled result.
     * <p>
     * Not part of the {@link ReactivePolicyDecisionPoint} interface.
     *
     * @param multiAuthzSubscription the multi-subscription to evaluate
     * @return the bundled authorization decisions
     */
    public Mono<MultiAuthorizationDecision> decideAllOnce(MultiAuthorizationSubscription multiAuthzSubscription) {
        val type = new ParameterizedTypeReference<MultiAuthorizationDecision>() {};
        return client.post().uri(MULTI_DECIDE_ALL_ONCE).accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(multiAuthzSubscription).retrieve().bodyToMono(type)
                .timeout(ofMillis(timeoutMillis)).doOnError(this::logStreamError)
                .onErrorReturn(MultiAuthorizationDecision.indeterminate())
                .defaultIfEmpty(MultiAuthorizationDecision.indeterminate());
    }

    /**
     * Starts configuring an HTTP client for the remote PDP.
     *
     * @return a new client builder
     */
    public static RemoteHttpPolicyDecisionPointBuilder builder() {
        return new RemoteHttpPolicyDecisionPointBuilder();
    }

    private static ExchangeStrategies saplExchangeStrategies() {
        val mapper = JsonMapper.builder().addModule(new SaplJacksonModule()).build();
        return ExchangeStrategies.builder().codecs(configurer -> {
            configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(mapper) {
                @Override
                public @NonNull DataBuffer encodeValue(@NonNull Object value, @NonNull DataBufferFactory bufferFactory,
                        @NonNull ResolvableType valueType, @Nullable MimeType mimeType,
                        @Nullable Map<String, Object> hints) {
                    try {
                        return super.encodeValue(value, bufferFactory, valueType, mimeType, hints);
                    } catch (RuntimeException error) {
                        // SAPL serializers can throw plain IllegalArgumentException, also used by the transport.
                        throw new EncodingException(ERROR_ENCODE_SUBSCRIPTION, error);
                    }
                }
            });
            configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(mapper));
        }).build();
    }

    private static void enforceCredentialTransportSecurity(String baseUrl, boolean allowInsecureTransport) {
        if (isEncryptedBaseUrl(baseUrl)) {
            return;
        }
        if (!allowInsecureTransport) {
            throw new IllegalStateException(ERROR_INSECURE_CREDENTIAL_TRANSPORT);
        }
        log.warn(WARN_INSECURE_CREDENTIAL_TRANSPORT);
    }

    private static boolean isEncryptedBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            return false;
        }
        return baseUrl.regionMatches(true, 0, "https://", 0, "https://".length());
    }

    private <T> Flux<T> streamDecisions(String path, ParameterizedTypeReference<ServerSentEvent<T>> type,
            Object subscription, Supplier<T> indeterminate) {
        val consecutiveFailures = new AtomicLong();
        return Flux
                .defer(() -> streamSse(path, type, subscription).doOnNext(ignored -> consecutiveFailures.set(0))
                        .doOnError(this::logStreamError).concatWith(Flux.error(new StreamEndedException())))
                .onErrorResume(error -> concat(Flux.just(indeterminate.get()), Flux.error(error)))
                .retryWhen(retryForStream(consecutiveFailures)).distinctUntilChanged();
    }

    private <T> Flux<T> streamSse(String path, ParameterizedTypeReference<ServerSentEvent<T>> type,
            Object authzSubscription) {
        // Liveness runs before mapNotNull drops keep-alive frames, so total silence
        // past inactivityTimeoutMillis fails closed and reconnects, while keep-alives
        // keep a quiet stream alive.
        return client.post().uri(path).accept(MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(authzSubscription).retrieve().bodyToFlux(type)
                .timeout(delay(ofMillis(timeoutMillis)), ignored -> delay(ofMillis(inactivityTimeoutMillis)))
                .mapNotNull(ServerSentEvent::data);
    }

    private Retry retryForStream(AtomicLong consecutiveFailures) {
        return createRetrySpec(consecutiveFailures, maxRetries, firstBackoffMillis, maxBackOffMillis,
                error -> !(error instanceof EncodingException));
    }

    private void logStreamError(Throwable error) {
        if (error instanceof WebClientResponseException response) {
            val statusCode = response.getStatusCode().value();
            log.error(ERROR_HTTP_STATUS, statusCode);
            if (statusCode == 401 || statusCode == 403) {
                log.error(ERROR_AUTH_FAILED, statusCode);
            }
        } else {
            log.error(ERROR_STREAM_FAILED, error.getClass().getSimpleName());
        }
    }

    /**
     * Configures transport, authentication and JSON codecs for an HTTP PDP.
     */
    @NoArgsConstructor
    public static class RemoteHttpPolicyDecisionPointBuilder {
        private static final ConnectionProvider DEFAULT_CONNECTION_PROVIDER = ConnectionProvider.builder("sapl-pdp")
                .maxConnections(64).pendingAcquireMaxCount(10_000).build();

        private String                                         baseUrl    = "https://localhost:8443";
        private HttpClient                                     httpClient = HttpClient
                .create(DEFAULT_CONNECTION_PROVIDER).protocol(HttpProtocol.HTTP11, HttpProtocol.H2);
        private Function<WebClient.Builder, WebClient.Builder> authenticationCustomizer;
        private boolean                                        allowInsecureTransport;

        /**
         * Accept sending credentials over a plaintext (non-https) connection.
         * Insecure, opt-in only.
         *
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder allowInsecureTransport() {
            this.allowInsecureTransport = true;
            return this;
        }

        /**
         * Disables certificate verification for development.
         *
         * @return this builder
         * @throws SSLException if the TLS context cannot be created
         */
        public RemoteHttpPolicyDecisionPointBuilder withUnsecureSSL() throws SSLException {
            logInsecureSslWarning();
            val sslContext = forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
            return this.secure(sslContext);
        }

        /**
         * Uses the supplied TLS context.
         *
         * @param sslContext the TLS context
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder secure(SslContext sslContext) {
            this.httpClient = httpClient.secure(spec -> spec.sslContext(sslContext));
            return this;
        }

        /**
         * Sets the remote PDP endpoint.
         *
         * @param baseUrl the base URL for all decision requests
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /**
         * Uses a caller-configured HTTP client.
         *
         * @param httpClient the Reactor Netty client
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder withHttpClient(HttpClient httpClient) {
            this.httpClient = httpClient;
            return this;
        }

        /**
         * Sets a transport channel option.
         *
         * @param <O> the option value type
         * @param key the channel option
         * @param value the value to set, or null to remove the option
         * @return this builder
         */
        public <O> RemoteHttpPolicyDecisionPointBuilder option(ChannelOption<O> key, @Nullable O value) {
            this.httpClient = this.httpClient.option(key, value);
            return this;
        }

        /**
         * Sends Basic credentials encoded in UTF-8.
         *
         * @param clientKey the username
         * @param clientSecret the password
         * @return this builder
         * @throws IllegalStateException if an authentication method is already configured
         */
        public RemoteHttpPolicyDecisionPointBuilder basicAuth(String clientKey, String clientSecret) {
            setApplyAuthenticationFunction(
                    builder -> builder.defaultHeaders(header -> header.setBasicAuth(clientKey, clientSecret, UTF_8)));
            return this;
        }

        /**
         * Sends an API key as a bearer token.
         *
         * @param apikey the API key
         * @return this builder
         * @throws IllegalStateException if an authentication method is already configured
         */
        public RemoteHttpPolicyDecisionPointBuilder apiKey(String apikey) {
            setApplyAuthenticationFunction(
                    builder -> builder.defaultHeaders(header -> header.add("Authorization", "Bearer " + apikey)));
            return this;
        }

        /**
         * Configure per-request bearer token relay. The supplier is called on
         * each request to obtain the current token (e.g., from a security
         * context). If the supplier returns null, no Authorization header is
         * added.
         *
         * @param tokenSupplier supplies the bearer token for the current
         * request
         * @return this builder
         * @throws IllegalStateException if an authentication method is already configured
         */
        public RemoteHttpPolicyDecisionPointBuilder tokenRelay(Supplier<String> tokenSupplier) {
            setApplyAuthenticationFunction(builder -> builder.filter((request, next) -> {
                val token = tokenSupplier.get();
                if (token != null) {
                    return next.exchange(from(request).headers(h -> h.setBearerAuth(token)).build());
                }
                return next.exchange(request);
            }));
            return this;
        }

        /**
         * Obtains bearer tokens from an OAuth2 client registration.
         *
         * @param clientRegistrationRepository the available client registrations
         * @param registrationId the client registration to use
         * @return this builder
         * @throws IllegalStateException if an authentication method is already configured
         */
        public RemoteHttpPolicyDecisionPointBuilder oauth2(
                ReactiveClientRegistrationRepository clientRegistrationRepository, String registrationId) {
            val clientService           = new InMemoryReactiveOAuth2AuthorizedClientService(
                    clientRegistrationRepository);
            val authorizedClientManager = new AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager(
                    clientRegistrationRepository, clientService);
            val oauth2FilterFunction    = new ServerOAuth2AuthorizedClientExchangeFilterFunction(
                    authorizedClientManager);
            oauth2FilterFunction.setDefaultClientRegistrationId(registrationId);
            setApplyAuthenticationFunction(builder -> builder.filter(oauth2FilterFunction));
            return this;
        }

        /**
         * Creates the configured remote PDP client.
         *
         * @return the remote PDP client
         * @throws IllegalStateException if credentials would be sent over plaintext without consent
         */
        public RemoteHttpReactivePolicyDecisionPoint build() {
            enforceCredentialTransportSecurity();
            WebClient.Builder builder = WebClient.builder().exchangeStrategies(saplExchangeStrategies())
                    .clientConnector(new ReactorClientHttpConnector(this.httpClient)).baseUrl(this.baseUrl);

            if (this.authenticationCustomizer != null) {
                builder = authenticationCustomizer.apply(builder);
            }
            return new RemoteHttpReactivePolicyDecisionPoint(builder.build());
        }

        private void setApplyAuthenticationFunction(UnaryOperator<WebClient.Builder> applyFunction) {
            if (this.authenticationCustomizer == null) {
                this.authenticationCustomizer = applyFunction;
            } else {
                throw new IllegalStateException(ERROR_AUTHENTICATION_ALREADY_DEFINED.formatted(getClass().getName()));
            }
        }

        private void enforceCredentialTransportSecurity() {
            if (authenticationCustomizer == null) {
                return;
            }
            RemoteHttpReactivePolicyDecisionPoint.enforceCredentialTransportSecurity(baseUrl, allowInsecureTransport);
        }
    }

    private static final class StreamEndedException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        StreamEndedException() {
            super(ERROR_STREAM_ENDED);
        }
    }
}
