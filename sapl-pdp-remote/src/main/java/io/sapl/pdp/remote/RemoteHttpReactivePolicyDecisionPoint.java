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

import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

import com.nimbusds.jose.jwk.OctetKeyPair;
import io.netty.channel.ChannelOption;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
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
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;
import org.springframework.core.codec.EncodingException;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.util.MimeType;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.security.oauth2.client.AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryReactiveOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.reactive.function.client.ServerOAuth2AuthorizedClientExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;
import reactor.util.retry.Retry;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import javax.net.ssl.SSLException;

/**
 * HTTP/HTTPS client for connecting to a remote SAPL Policy Decision Point.
 * <p>
 * This class implements the {@link ReactivePolicyDecisionPoint} interface,
 * allowing
 * seamless integration with applications that use SAPL for authorization.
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
 * {@value #RETRY_ESCALATION_THRESHOLD} consecutive failures.
 * <p>
 * A plaintext http connection is refused when the client is built, unless the
 * builder is told to allow it. The client never looks into the secrets of a
 * subscription. With a sealing key it seals them all. Without one a request
 * whose subscription holds secrets fails with an
 * {@link UnsealedSubscriptionSecretsException}
 * from the call before anything is sent, unless the builder is told to let
 * secrets leave unsealed.
 *
 * @see RemotePolicyDecisionPoint#builder()
 */
@Slf4j
public final class RemoteHttpReactivePolicyDecisionPoint implements ReactivePolicyDecisionPoint, AutoCloseable {

    private static final String DECIDE                = "/api/pdp/decide";
    private static final String DECIDE_ONCE           = "/api/pdp/decide-once";
    private static final String MULTI_DECIDE          = "/api/pdp/multi-decide";
    private static final String MULTI_DECIDE_ALL      = "/api/pdp/multi-decide-all";
    private static final String MULTI_DECIDE_ALL_ONCE = "/api/pdp/multi-decide-all-once";

    static final String ERROR_AUTH_FAILED                 = "PDP authentication failed (HTTP {}). Check credentials configuration.";
    static final String ERROR_AUTH_METHOD_ALREADY_DEFINED = "Authentication method already defined.";
    static final String ERROR_HTTP_STATUS                 = "The PDP returned HTTP {}.";
    static final String ERROR_INSECURE_TRANSPORT          = "Refusing to connect to the remote PDP over a plaintext http connection. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Use an https baseUrl, or explicitly accept the risk with allowInsecureTransport().";
    static final String ERROR_REQUEST_FAILED              = "The request to the PDP failed ({}).";
    static final String ERROR_STREAM_ENDED                = "PDP decision stream ended.";
    static final String ERROR_SUBSCRIPTION_ENCODING       = "The subscription cannot be encoded as JSON.";
    static final String WARN_INSECURE_TRANSPORT           = "Connecting to the remote PDP over a plaintext http connection because allowInsecureTransport() is set. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Use an https baseUrl in production.";
    static final int    RETRY_ESCALATION_THRESHOLD        = RemotePdpRetry.RETRY_ESCALATION_THRESHOLD;

    private final RemotePdpLifecycle  lifecycle = new RemotePdpLifecycle();
    private final WebClient           client;
    private final SubscriptionSealing sealing;

    @Setter
    @Getter
    private volatile int firstBackoffMillis = 1000;

    // Sustained failure backs off to a 60s heartbeat, not a tight reconnect storm.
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
     * @throws InsecureTransportException if the base URL is a plaintext http URL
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
     * @throws InsecureTransportException if the base URL is a plaintext http URL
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
     * @throws InsecureTransportException if the base URL is a plaintext http URL
     */
    public RemoteHttpReactivePolicyDecisionPoint(String baseUrl,
            String clientKey,
            String clientSecret,
            HttpClient httpClient) {
        enforceTransportSecurity(baseUrl, false);
        client  = WebClient.builder().exchangeStrategies(saplExchangeStrategies())
                .clientConnector(new ReactorClientHttpConnector(httpClient)).baseUrl(baseUrl)
                .defaultHeaders(header -> header.setBasicAuth(clientKey, clientSecret, StandardCharsets.UTF_8)).build();
        sealing = SubscriptionSealing.REFUSING_SECRETS;
    }

    private RemoteHttpReactivePolicyDecisionPoint(WebClient client, SubscriptionSealing sealing) {
        this.client  = client;
        this.sealing = sealing;
    }

    /**
     * Exchange strategies whose JSON codecs register {@link SaplJacksonModule}
     * so SAPL {@link Value} types in subscriptions and decisions serialize and
     * deserialize correctly. Used by every WebClient this class builds.
     */
    private static ExchangeStrategies saplExchangeStrategies() {
        val mapper = JsonMapper.builder().addModule(new SaplJacksonModule()).build();
        return ExchangeStrategies.builder().codecs(configurer -> {
            configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(mapper) {
                @Override
                public @NonNull DataBuffer encodeValue(@NonNull Object value, @NonNull DataBufferFactory buffers,
                        @NonNull ResolvableType type, @Nullable MimeType mimeType,
                        @Nullable Map<String, Object> hints) {
                    try {
                        return super.encodeValue(value, buffers, type, mimeType, hints);
                    } catch (IllegalArgumentException e) {
                        // SAPL value serializers reject undefined and error values directly.
                        throw new EncodingException(ERROR_SUBSCRIPTION_ENCODING, e);
                    }
                }
            });
            configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(mapper));
        }).build();
    }

    private static void enforceTransportSecurity(String baseUrl, boolean allowInsecureTransport) {
        if (isEncryptedBaseUrl(baseUrl)) {
            return;
        }
        if (!allowInsecureTransport) {
            throw new InsecureTransportException(ERROR_INSECURE_TRANSPORT);
        }
        log.warn(WARN_INSECURE_TRANSPORT);
    }

    private static boolean isEncryptedBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            return false;
        }
        return baseUrl.regionMatches(true, 0, "https://", 0, "https://".length());
    }

    @Override
    public Flux<AuthorizationDecision> decide(AuthorizationSubscription authzSubscription, String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val sealed              = sealing.seal(authzSubscription);
        val consecutiveFailures = new AtomicLong();
        val type                = new ParameterizedTypeReference<ServerSentEvent<AuthorizationDecision>>() {};
        return Flux
                .defer(() -> streamSse(DECIDE, type, sealed).doOnNext(d -> consecutiveFailures.set(0))
                        .doOnError(this::logStreamError).concatWith(Flux.error(new StreamEndedException())))
                .onErrorResume(error -> afterFailure(error, AuthorizationDecision.INDETERMINATE))
                .retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged()
                .transform(lifecycle::untilClosed);
    }

    @Override
    public Mono<AuthorizationDecision> decideOnce(AuthorizationSubscription authzSubscription, String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val sealed = sealing.seal(authzSubscription);
        val type   = new ParameterizedTypeReference<AuthorizationDecision>() {};
        return client.post().uri(DECIDE_ONCE).accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(sealed).retrieve().bodyToMono(type).timeout(Duration.ofMillis(timeoutMillis))
                .doOnError(this::logStreamError).onErrorReturn(AuthorizationDecision.INDETERMINATE)
                .transform(lifecycle::untilClosed).defaultIfEmpty(AuthorizationDecision.INDETERMINATE);
    }

    @Override
    public Flux<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription multiAuthzSubscription,
            String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val sealed              = sealing.seal(multiAuthzSubscription);
        val consecutiveFailures = new AtomicLong();
        val type                = new ParameterizedTypeReference<ServerSentEvent<IdentifiableAuthorizationDecision>>() {};
        return Flux
                .defer(() -> streamSse(MULTI_DECIDE, type, sealed).doOnNext(d -> consecutiveFailures.set(0))
                        .doOnError(this::logStreamError).concatWith(Flux.error(new StreamEndedException())))
                .onErrorResume(error -> afterFailure(error, IdentifiableAuthorizationDecision.INDETERMINATE))
                .retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged()
                .transform(lifecycle::untilClosed);
    }

    @Override
    public Flux<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription multiAuthzSubscription,
            String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val sealed              = sealing.seal(multiAuthzSubscription);
        val consecutiveFailures = new AtomicLong();
        val type                = new ParameterizedTypeReference<ServerSentEvent<MultiAuthorizationDecision>>() {};
        return Flux
                .defer(() -> streamSse(MULTI_DECIDE_ALL, type, sealed).doOnNext(d -> consecutiveFailures.set(0))
                        .doOnError(this::logStreamError).concatWith(Flux.error(new StreamEndedException())))
                .onErrorResume(error -> afterFailure(error, MultiAuthorizationDecision.indeterminate()))
                .retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged()
                .transform(lifecycle::untilClosed);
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
     * @throws IllegalArgumentException if the client seals secrets and the secrets
     * of a subscription cannot be sealed
     * @throws UnsealedSubscriptionSecretsException if a subscription holds secrets and the client
     * neither seals them nor was built to let them leave unsealed
     */
    public Mono<MultiAuthorizationDecision> decideAllOnce(MultiAuthorizationSubscription multiAuthzSubscription) {
        val sealed = sealing.seal(multiAuthzSubscription);
        val type   = new ParameterizedTypeReference<MultiAuthorizationDecision>() {};
        return client.post().uri(MULTI_DECIDE_ALL_ONCE).accept(MediaType.APPLICATION_JSON)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(sealed).retrieve().bodyToMono(type)
                .timeout(Duration.ofMillis(timeoutMillis)).doOnError(this::logStreamError)
                .onErrorReturn(MultiAuthorizationDecision.indeterminate()).transform(lifecycle::untilClosed)
                .defaultIfEmpty(MultiAuthorizationDecision.indeterminate());
    }

    /**
     * Ends open streams and cancels outstanding requests and retries. The
     * underlying connection provider remains available to other clients.
     */
    @Override
    public void close() {
        lifecycle.close();
    }

    /**
     * Closes this client.
     */
    public void dispose() {
        close();
    }

    private <T> Flux<T> streamSse(String path, ParameterizedTypeReference<ServerSentEvent<T>> type,
            Object authzSubscription) {
        // Liveness runs before mapNotNull drops keep-alive frames, so total silence
        // past inactivityTimeoutMillis fails closed and reconnects, while keep-alives
        // keep a quiet stream alive.
        return client.post().uri(path).accept(MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
                .bodyValue(authzSubscription).retrieve().bodyToFlux(type)
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)),
                        ignored -> Mono.delay(Duration.ofMillis(inactivityTimeoutMillis)))
                .mapNotNull(ServerSentEvent::data);
    }

    /**
     * What a stream does after a failure. It decides indeterminate. Then it
     * fails, so that it is opened again, unless its subscription has no JSON.
     * No further attempt can send that one, so its stream ends.
     */
    private static <T> Flux<T> afterFailure(Throwable failure, T indeterminate) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof EncodingException) {
                return Flux.just(indeterminate);
            }
        }
        return Flux.concat(Flux.just(indeterminate), Flux.error(failure));
    }

    private Retry createRetrySpec(AtomicLong consecutiveFailures) {
        return RemotePdpRetry.createRetrySpec(consecutiveFailures, maxRetries, firstBackoffMillis, maxBackOffMillis);
    }

    private void logStreamError(Throwable error) {
        if (error instanceof StreamEndedException) {
            return;
        }
        if (error instanceof WebClientResponseException wcre) {
            val statusCode = wcre.getStatusCode().value();
            log.error(ERROR_HTTP_STATUS, statusCode);
            if (statusCode == 401 || statusCode == 403) {
                log.error(ERROR_AUTH_FAILED, statusCode);
            }
        } else {
            log.error(ERROR_REQUEST_FAILED, error.getClass().getSimpleName());
        }
    }

    /**
     * Creates a builder for a remote PDP reached over HTTP.
     *
     * @return a new builder
     */
    public static RemoteHttpPolicyDecisionPointBuilder builder() {
        return new RemoteHttpPolicyDecisionPointBuilder();
    }

    /**
     * Builds a {@link RemoteHttpReactivePolicyDecisionPoint}.
     */
    @NoArgsConstructor
    public static class RemoteHttpPolicyDecisionPointBuilder {
        private String                          baseUrl                     = "https://localhost:8443";
        private static final ConnectionProvider DEFAULT_CONNECTION_PROVIDER = ConnectionProvider.builder("sapl-pdp")
                .maxConnections(64).pendingAcquireMaxCount(10_000).build();

        private HttpClient                                     httpClient = HttpClient
                .create(DEFAULT_CONNECTION_PROVIDER).protocol(HttpProtocol.HTTP11, HttpProtocol.H2);
        private Function<WebClient.Builder, WebClient.Builder> authenticationCustomizer;
        private boolean                                        allowInsecureTransport;
        private SubscriptionSealing                            sealing    = SubscriptionSealing.REFUSING_SECRETS;
        private boolean                                        usePlaintextSubscriptionSecrets;

        /**
         * Accept a plaintext (non-https) connection to the PDP. Without TLS,
         * subscriptions, decisions and credentials can be read and decisions
         * forged on the network. Insecure, opt-in only. Logs a warning when the
         * client is built.
         *
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder allowInsecureTransport() {
            this.allowInsecureTransport = true;
            return this;
        }

        /**
         * Accepts any server certificate. Insecure, for development only. Logs a
         * warning.
         *
         * @return this builder
         * @throws SSLException if the SSL context cannot be built
         */
        public RemoteHttpPolicyDecisionPointBuilder withUnsecureSSL() throws SSLException {
            RemotePdpRetry.logInsecureSslWarning();
            val sslContext = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
            return this.secure(sslContext);
        }

        /**
         * Uses the given SSL context for the connection to the PDP.
         *
         * @param sslContext the SSL context
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder secure(SslContext sslContext) {
            this.httpClient = httpClient.secure(spec -> spec.sslContext(sslContext));
            return this;
        }

        /**
         * Sets the base URL of the PDP.
         *
         * @param baseUrl the base URL of the PDP
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /**
         * Replaces the HTTP client used to reach the PDP.
         *
         * @param httpClient the HTTP client
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder withHttpClient(HttpClient httpClient) {
            this.httpClient = httpClient;
            return this;
        }

        /**
         * Sets a channel option of the HTTP client.
         *
         * @param <O> the type of the option value
         * @param key the channel option
         * @param value the value of the option, or null to remove it
         * @return this builder
         */
        public <O> RemoteHttpPolicyDecisionPointBuilder option(ChannelOption<O> key, @Nullable O value) {
            this.httpClient = this.httpClient.option(key, value);
            return this;
        }

        private void setApplyAuthenticationFunction(UnaryOperator<WebClient.Builder> applyFunction) {
            if (this.authenticationCustomizer == null) {
                this.authenticationCustomizer = applyFunction;
            } else {
                throw new IllegalStateException(ERROR_AUTH_METHOD_ALREADY_DEFINED);
            }
        }

        /**
         * Authenticates with HTTP Basic authentication.
         *
         * @param clientKey the client key
         * @param clientSecret the client secret
         * @return this builder
         * @throws IllegalStateException if an authentication method is already set
         */
        public RemoteHttpPolicyDecisionPointBuilder basicAuth(String clientKey, String clientSecret) {
            setApplyAuthenticationFunction(builder -> builder
                    .defaultHeaders(header -> header.setBasicAuth(clientKey, clientSecret, StandardCharsets.UTF_8)));
            return this;
        }

        /**
         * Authenticates with an API key sent as bearer token.
         *
         * @param apikey the API key
         * @return this builder
         * @throws IllegalStateException if an authentication method is already set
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
         */
        public RemoteHttpPolicyDecisionPointBuilder tokenRelay(Supplier<String> tokenSupplier) {
            setApplyAuthenticationFunction(builder -> builder.filter((request, next) -> {
                val token = tokenSupplier.get();
                if (token != null) {
                    return next.exchange(ClientRequest.from(request).headers(h -> h.setBearerAuth(token)).build());
                }
                return next.exchange(request);
            }));
            return this;
        }

        /**
         * Authenticates with OAuth2 client credentials.
         *
         * @param clientRegistrationRepository the repository of client registrations
         * @param registrationId the id of the client registration to use
         * @return this builder
         * @throws IllegalStateException if an authentication method is already set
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
         * Seals the secrets of each subscription to the public key of the PDP
         * before sending it, so only the PDP can read them. Everything in the
         * secrets is taken as clear text and sealed, also a text that already is
         * a sealed token. Without this option a request whose subscription holds
         * secrets fails before anything is sent, unless
         * {@link #usePlaintextSubscriptionSecrets()} is set.
         *
         * @param recipientPublicKey the X25519 public key of the PDP, with a key
         * id
         * @return this builder
         * @throws IllegalArgumentException if the key is null, not X25519 or names
         * no key id
         */
        public RemoteHttpPolicyDecisionPointBuilder sealSecretsWith(OctetKeyPair recipientPublicKey) {
            this.sealing = SubscriptionSealing.to(recipientPublicKey);
            return this;
        }

        /**
         * Sends subscription secrets unchanged, including literal {@code ENC[...]}
         * tokens. The client logs a warning when built. Cannot be combined with
         * {@link #sealSecretsWith(OctetKeyPair)}.
         *
         * @return this builder
         */
        public RemoteHttpPolicyDecisionPointBuilder usePlaintextSubscriptionSecrets() {
            usePlaintextSubscriptionSecrets = true;
            return this;
        }

        /**
         * Builds the remote PDP.
         *
         * @return the remote PDP
         * @throws IllegalStateException if both a sealing key and plaintext
         * subscription secrets are configured
         * @throws InsecureTransportException if the base URL is a plaintext http URL
         * without {@link #allowInsecureTransport()}
         */
        public RemoteHttpReactivePolicyDecisionPoint build() {
            enforceTransportSecurity(baseUrl, allowInsecureTransport);
            val               clientSealing = usePlaintextSubscriptionSecrets
                    ? sealing.withPlaintextSubscriptionSecrets(isEncryptedBaseUrl(baseUrl))
                    : sealing;
            WebClient.Builder builder       = WebClient.builder().exchangeStrategies(saplExchangeStrategies())
                    .clientConnector(new ReactorClientHttpConnector(this.httpClient)).baseUrl(this.baseUrl);

            if (this.authenticationCustomizer != null) {
                builder = authenticationCustomizer.apply(builder);
            }
            return new RemoteHttpReactivePolicyDecisionPoint(builder.build(), clientSealing);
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
