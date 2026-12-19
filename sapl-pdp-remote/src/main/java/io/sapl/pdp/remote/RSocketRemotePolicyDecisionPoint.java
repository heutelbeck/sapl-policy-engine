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

import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.EnumMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import com.nimbusds.jose.jwk.OctetKeyPair;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.unix.DomainSocketAddress;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.core.RSocketConnector;
import io.rsocket.metadata.AuthMetadataCodec;
import io.rsocket.transport.netty.client.TcpClientTransport;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.SaplVersion;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import javax.net.ssl.SSLException;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.InMemoryReactiveOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.tcp.TcpClient;
import reactor.util.retry.Retry;

/**
 * High-performance remote PDP client using the direct RSocket API over a pool
 * of connections. Bypasses Spring Messaging layer for minimal overhead.
 * <p>
 * Unless told otherwise, the client speaks the SAPL binary format and falls
 * back to protobuf for a node that does not speak it. It decides this once per
 * node and then stays in protobuf for as long as it lives. A new client tries
 * the binary format again.
 * {@link Builder#binaryFormat()} and {@link Builder#protobufFormat()} pin the
 * client to one format.
 * <p>
 * A one-shot request whose connection ended before it answered is sent again
 * on another connection of the pool.
 * <p>
 * Supports basic authentication, API key / static bearer token, and OAuth2
 * client_credentials grant via RSocket setup frame metadata. For OAuth2 the
 * setup payload is recomputed on every connect, so the server's connection
 * disposal at JWT expiry triggers a reconnect with a freshly minted token.
 * <p>
 * A connection over the network without TLS is refused when the client is
 * built, unless the builder is told to allow it. A Unix domain socket needs no
 * TLS. The client never looks into the secrets of a subscription. With a
 * sealing key it seals them all. Without one a request whose subscription
 * holds secrets fails with an
 * {@link UnsealedSubscriptionSecretsException} from the call
 * before anything is sent, unless the builder is told to let secrets leave
 * unsealed.
 *
 * @see RemotePolicyDecisionPoint#builder()
 */
@Slf4j
public class RSocketRemotePolicyDecisionPoint implements ReactivePolicyDecisionPoint, AutoCloseable {

    private static final String ROUTE_DECIDE                = "decide";
    private static final String ROUTE_DECIDE_ONCE           = "decide-once";
    private static final String ROUTE_MULTI_DECIDE          = "multi-decide";
    private static final String ROUTE_MULTI_DECIDE_ALL      = "multi-decide-all";
    private static final String ROUTE_MULTI_DECIDE_ALL_ONCE = "multi-decide-all-once";

    static final String ERROR_DECODE_AUTHORIZATION_DECISION              = "Failed to decode authorization decision ({}).";
    static final String ERROR_DECODE_IDENTIFIABLE_AUTHORIZATION_DECISION = "Failed to decode identifiable authorization decision ({}).";
    static final String ERROR_DECODE_MULTI_AUTHORIZATION_DECISION        = "Failed to decode multi authorization decision ({}).";
    static final String ERROR_ENCODE_MULTI_SUBSCRIPTION                  = "Failed to encode multi-subscription ({}).";
    static final String ERROR_ENCODE_SUBSCRIPTION                        = "Failed to encode subscription ({}).";
    static final String ERROR_INSECURE_TRANSPORT                         = "Refusing to connect to the remote PDP over a plaintext RSocket connection. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Enable TLS with secure(...), connect over a unix domain socket with socketPath(...), or explicitly accept the risk with allowInsecureTransport().";
    static final String ERROR_INVALID_BACKOFF                            = "The first backoff must be at least 1 ms, and the maximum backoff must be at least the first and at most %d ms.";
    static final String ERROR_INVALID_CONNECTIONS                        = "The number of connections must be at least 1.";
    static final String ERROR_INVALID_TIMEOUT                            = "The timeout must be between 1 ms and %d ms.";
    static final String ERROR_NO_AUTHORIZED_CLIENT                       = "OAuth2 client manager returned no authorized client for registration: %s.";
    static final String ERROR_RSOCKET_CONNECTION                         = "The RSocket connection failed ({}).";
    static final String ERROR_STREAM_ENDED                               = "PDP decision stream ended.";
    static final String ERROR_SUBSCRIPTION_UNSENDABLE                    = "The subscription cannot be sent in the format of the connection.";
    static final String WARN_INSECURE_TRANSPORT                          = "Connecting to the remote PDP over a plaintext RSocket connection because allowInsecureTransport() is set. Without TLS, subscriptions, decisions and credentials can be read and decisions forged on the network. Enable TLS with secure(...) in production.";

    static final int RETRY_ESCALATION_THRESHOLD = RemotePdpRetry.RETRY_ESCALATION_THRESHOLD;

    private final RemotePdpLifecycle               lifecycle = new RemotePdpLifecycle();
    private final @Nullable RSocketClientResources clientResources;
    private final RSocketPool                      pool;
    private final SubscriptionSealing              sealing;

    @Getter
    private final int firstBackoffMillis;

    @Getter
    private final int maxBackOffMillis;

    // Bounds a fresh connect so a dead PDP cannot hang the client. Cached sockets
    // are reused untimed. Mirrors the HTTP client.
    @Getter
    private final int timeoutMillis;

    // A pool of reconnecting connections: each is reused while alive and opened
    // anew after it is lost. A request leases a connection at each subscription,
    // so retryWhen in decide() naturally resubscribes on another or a reopened
    // connection when its connection is lost.
    RSocketRemotePolicyDecisionPoint(Mono<RSocket> rSocketMono, int firstBackoffMillis, int maxBackOffMillis) {
        this(rSocketMono, firstBackoffMillis, maxBackOffMillis, 5000);
    }

    RSocketRemotePolicyDecisionPoint(Mono<RSocket> rSocketMono,
            int firstBackoffMillis,
            int maxBackOffMillis,
            int timeoutMillis) {
        this(rSocketMono, firstBackoffMillis, maxBackOffMillis, timeoutMillis, 1);
    }

    RSocketRemotePolicyDecisionPoint(Mono<RSocket> rSocketMono,
            int firstBackoffMillis,
            int maxBackOffMillis,
            int timeoutMillis,
            int connections) {
        this(format -> rSocketMono, PayloadFormat.PROTOBUF, false, firstBackoffMillis, maxBackOffMillis, timeoutMillis,
                connections, null, SubscriptionSealing.REFUSING_SECRETS);
    }

    private RSocketRemotePolicyDecisionPoint(Function<PayloadFormat, Mono<RSocket>> connect,
            PayloadFormat format,
            boolean mayFallBack,
            int firstBackoffMillis,
            int maxBackOffMillis,
            int timeoutMillis,
            int connections,
            @Nullable RSocketClientResources clientResources,
            SubscriptionSealing sealing) {
        this.clientResources    = clientResources;
        this.sealing            = sealing;
        this.pool               = new RSocketPool(
                connectionFormat -> connect.apply(connectionFormat).timeout(Duration.ofMillis(timeoutMillis)), format,
                mayFallBack, connections, firstBackoffMillis, maxBackOffMillis);
        this.firstBackoffMillis = firstBackoffMillis;
        this.maxBackOffMillis   = maxBackOffMillis;
        this.timeoutMillis      = timeoutMillis;
    }

    private Retry createRetrySpec(AtomicLong consecutiveFailures) {
        return RemotePdpRetry.createRetrySpec(consecutiveFailures, Long.MAX_VALUE, firstBackoffMillis,
                maxBackOffMillis);
    }

    @Override
    public Flux<AuthorizationDecision> decide(AuthorizationSubscription authzSubscription, String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val sealed              = sealing.seal(authzSubscription);
        val consecutiveFailures = new AtomicLong();
        return pool.stream(connection -> {
            try {
                val payload = createPayload(ROUTE_DECIDE, connection.format().write(sealed));
                return connection.socket().requestStream(payload)
                        .map(answer -> decodeAuthorizationDecision(connection.format(), answer))
                        .doOnNext(d -> consecutiveFailures.set(0));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_SUBSCRIPTION, e.getClass().getSimpleName());
                return Flux.error(new UnsendableSubscriptionException());
            }
        })
                // Bound the wait for the first decision so a silent server retries. Later items
                // are not timed, keeping a healthy stream open. Mirrors the HTTP client.
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)), item -> Mono.never())
                .concatWith(Flux.error(new StreamEndedException()))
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
        return pool.request(connection -> {
            try {
                val payload = createPayload(ROUTE_DECIDE_ONCE, connection.format().write(sealed));
                return connection.socket().requestResponse(payload)
                        .map(answer -> decodeAuthorizationDecision(connection.format(), answer));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_SUBSCRIPTION, e.getClass().getSimpleName());
                return Mono.just(AuthorizationDecision.INDETERMINATE);
            }
        })
                // Bound the wait for the response so a silent live server fails closed instead
                // of
                // hanging the caller. Mirrors the HTTP client.
                .timeout(Duration.ofMillis(timeoutMillis))
                .doOnError(error -> log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName()))
                .onErrorReturn(AuthorizationDecision.INDETERMINATE).transform(lifecycle::untilClosed)
                .defaultIfEmpty(AuthorizationDecision.INDETERMINATE);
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
        return pool.stream(connection -> {
            try {
                val payload = createPayload(ROUTE_MULTI_DECIDE, connection.format().write(sealed));
                return connection.socket().requestStream(payload)
                        .map(answer -> decodeIdentifiableAuthorizationDecision(connection.format(), answer))
                        .doOnNext(d -> consecutiveFailures.set(0));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_SUBSCRIPTION, e.getClass().getSimpleName());
                return Flux.error(new UnsendableSubscriptionException());
            }
        })
                // Bound the wait for the first decision so a silent server retries. Later items
                // are not timed, keeping a healthy stream open. Mirrors the single decide().
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)), item -> Mono.never())
                .concatWith(Flux.error(new StreamEndedException()))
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
        return pool.stream(connection -> {
            try {
                val payload = createPayload(ROUTE_MULTI_DECIDE_ALL, connection.format().write(sealed));
                return connection.socket().requestStream(payload)
                        .map(answer -> decodeMultiAuthorizationDecision(connection.format(), answer))
                        .doOnNext(d -> consecutiveFailures.set(0));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_SUBSCRIPTION, e.getClass().getSimpleName());
                return Flux.error(new UnsendableSubscriptionException());
            }
        })
                // Bound the wait for the first decision so a silent server retries. Later items
                // are not timed, keeping a healthy stream open. Mirrors the single decide().
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)), item -> Mono.never())
                .concatWith(Flux.error(new StreamEndedException()))
                .onErrorResume(error -> afterFailure(error, MultiAuthorizationDecision.indeterminate()))
                .retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged()
                .transform(lifecycle::untilClosed);
    }

    /**
     * Evaluates multiple authorization subscriptions and returns all decisions
     * in a single bundled response. This is a one-shot operation that completes
     * after the first bundled result.
     * <p>
     * Mirrors the {@code MultiDecideAllOnce} RPC in the proto service definition.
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
        return pool.request(connection -> {
            try {
                val payload = createPayload(ROUTE_MULTI_DECIDE_ALL_ONCE, connection.format().write(sealed));
                return connection.socket().requestResponse(payload)
                        .map(answer -> decodeMultiAuthorizationDecision(connection.format(), answer));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_SUBSCRIPTION, e.getClass().getSimpleName());
                return Mono.just(MultiAuthorizationDecision.indeterminate());
            }
        })
                // Bound the wait so a silent server fails closed. Mirrors the HTTP client.
                .timeout(Duration.ofMillis(timeoutMillis))
                .doOnError(error -> log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName()))
                .onErrorReturn(MultiAuthorizationDecision.indeterminate()).transform(lifecycle::untilClosed)
                .defaultIfEmpty(MultiAuthorizationDecision.indeterminate());
    }

    private Payload createPayload(String route, byte[] data) {
        return DefaultPayload.create(data, route.getBytes(StandardCharsets.UTF_8));
    }

    private AuthorizationDecision decodeAuthorizationDecision(PayloadFormat format, Payload payload) {
        try {
            return format.readDecision(extractData(payload));
        } catch (IOException e) {
            log.error(ERROR_DECODE_AUTHORIZATION_DECISION, e.getClass().getSimpleName());
            return AuthorizationDecision.INDETERMINATE;
        } finally {
            payload.release();
        }
    }

    private IdentifiableAuthorizationDecision decodeIdentifiableAuthorizationDecision(PayloadFormat format,
            Payload payload) {
        try {
            return format.readIdentifiableDecision(extractData(payload));
        } catch (IOException e) {
            log.error(ERROR_DECODE_IDENTIFIABLE_AUTHORIZATION_DECISION, e.getClass().getSimpleName());
            return IdentifiableAuthorizationDecision.INDETERMINATE;
        } finally {
            payload.release();
        }
    }

    private MultiAuthorizationDecision decodeMultiAuthorizationDecision(PayloadFormat format, Payload payload) {
        try {
            return format.readMultiDecision(extractData(payload));
        } catch (IOException e) {
            log.error(ERROR_DECODE_MULTI_AUTHORIZATION_DECISION, e.getClass().getSimpleName());
            return MultiAuthorizationDecision.indeterminate();
        } finally {
            payload.release();
        }
    }

    private byte[] extractData(Payload payload) {
        val buf   = payload.data();
        val bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        return bytes;
    }

    /**
     * Closes the RSocket connections and releases their shared event loops.
     */
    @Override
    public void close() {
        dispose();
    }

    /**
     * Dispose the RSocket connections and release their shared event loops.
     */
    public void dispose() {
        lifecycle.close();
        pool.dispose();
        if (clientResources != null) {
            clientResources.close();
        }
    }

    /**
     * What a stream does after a failure. It decides indeterminate. Then it
     * fails, so that it is opened again, unless its subscription cannot be sent
     * at all. No further attempt can send that one, so its stream ends.
     */
    private static <T> Flux<T> afterFailure(Throwable failure, T indeterminate) {
        if (failure instanceof UnsendableSubscriptionException) {
            return Flux.just(indeterminate);
        }
        log.debug(ERROR_RSOCKET_CONNECTION, failure.getClass().getSimpleName());
        return Flux.concat(Flux.just(indeterminate), Flux.error(failure));
    }

    private static final class UnsendableSubscriptionException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        UnsendableSubscriptionException() {
            super(ERROR_SUBSCRIPTION_UNSENDABLE);
        }
    }

    private static final class StreamEndedException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;

        StreamEndedException() {
            super(ERROR_STREAM_ENDED);
        }
    }

    /**
     * Create a new builder.
     *
     * @return a new builder instance
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder for {@link RSocketRemotePolicyDecisionPoint}. Supports
     * TLS, basic authentication, API key / static bearer token, and OAuth2
     * client_credentials authentication via RSocket setup frame metadata.
     * <p>
     * All authentication here is connection-scoped, carried once on the setup
     * frame. There is no per-request bearer relay equivalent to the HTTP
     * client's {@code tokenRelay}. To propagate an end-user token per request,
     * use the HTTP transport or open one RSocket connection per principal.
     */
    public static class Builder {

        private TcpClient           tcpClient   = TcpClient.create();
        private Duration            keepAlive   = Duration.ofSeconds(20);
        private Duration            maxLifeTime = Duration.ofSeconds(60);
        private Mono<Payload>       setupPayloadMono;
        private boolean             secure;
        private boolean             allowInsecureTransport;
        private int                 connections = 1;
        private PayloadFormat       format      = PayloadFormat.BINARY;
        private boolean             mayFallBack = true;
        private SubscriptionSealing sealing     = SubscriptionSealing.REFUSING_SECRETS;
        private boolean             usePlaintextSubscriptionSecrets;
        // Sustained failure backs off to a 60s heartbeat, not a tight reconnect storm.
        private int firstBackoffMillis = 500;
        private int maxBackoffMillis   = 60000;
        private int timeoutMillis      = 5000;

        /**
         * Configure insecure SSL (development only).
         *
         * @return this builder
         * @throws SSLException if SSL configuration fails
         */
        public Builder withUnsecureSSL() throws SSLException {
            RemotePdpRetry.logInsecureSslWarning();
            val sslContext = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
            return this.secure(sslContext);
        }

        /**
         * Enable SSL with default settings.
         *
         * @return this builder
         */
        public Builder secure() {
            tcpClient = tcpClient.secure();
            secure    = true;
            return this;
        }

        /**
         * Accept a plaintext (non-TLS) connection to the PDP over the network.
         * Without TLS, subscriptions, decisions and credentials can be read and
         * decisions forged on the network. Insecure, opt-in only. Logs a warning
         * when the client is built.
         *
         * @return this builder
         */
        public Builder allowInsecureTransport() {
            allowInsecureTransport = true;
            return this;
        }

        /**
         * Enable SSL with custom SslContext.
         *
         * @param sslContext the SSL context to use
         * @return this builder
         */
        public Builder secure(SslContext sslContext) {
            tcpClient = tcpClient.secure(spec -> spec.sslContext(sslContext));
            secure    = true;
            return this;
        }

        /**
         * Set the host to connect to.
         *
         * @param host the hostname
         * @return this builder
         */
        public Builder host(String host) {
            tcpClient = tcpClient.host(host);
            return this;
        }

        /**
         * Set the port to connect to.
         *
         * @param port the port number
         * @return this builder
         */
        public Builder port(int port) {
            tcpClient = tcpClient.port(port);
            return this;
        }

        /**
         * Connect via Unix domain socket instead of TCP.
         * Requires Netty native transport (epoll on Linux, kqueue on macOS).
         * A Unix domain socket never leaves the host, so it counts as a protected
         * connection and needs neither TLS nor {@link #allowInsecureTransport()}.
         *
         * @param path the socket file path
         * @return this builder
         */
        public Builder socketPath(String path) {
            tcpClient = tcpClient.remoteAddress(() -> new DomainSocketAddress(path));
            return this;
        }

        /**
         * Configure basic authentication via RSocket setup frame metadata.
         *
         * @param username the username
         * @param password the password
         * @return this builder
         */
        public Builder basicAuth(String username, String password) {
            val metadata = AuthMetadataCodec.encodeSimpleMetadata(ByteBufAllocator.DEFAULT, username.toCharArray(),
                    password.toCharArray());
            this.setupPayloadMono = Mono.just(DefaultPayload.create(Unpooled.EMPTY_BUFFER, metadata));
            return this;
        }

        /**
         * Configure bearer token authentication via RSocket setup frame
         * metadata. The token is sent verbatim and is not refreshed. If it
         * expires the connection cannot recover. Use
         * {@link #oauth2(ReactiveClientRegistrationRepository, String)} for
         * managed JWT lifecycle.
         *
         * @param token the bearer token (API key or static JWT)
         * @return this builder
         */
        public Builder apiKey(String token) {
            val metadata = AuthMetadataCodec.encodeBearerMetadata(ByteBufAllocator.DEFAULT, token.toCharArray());
            this.setupPayloadMono = Mono.just(DefaultPayload.create(Unpooled.EMPTY_BUFFER, metadata));
            return this;
        }

        /**
         * Configure OAuth2 client_credentials grant authentication, using the
         * supplied {@code registrationId} as the principal name for the
         * authorized-client cache.
         *
         * @param clientRegistrationRepository the Spring OAuth2 client
         * registration repository
         * @param registrationId the registration ID identifying the
         * client_credentials grant configuration
         * @return this builder
         */
        public Builder oauth2(ReactiveClientRegistrationRepository clientRegistrationRepository,
                String registrationId) {
            return oauth2(clientRegistrationRepository, registrationId, registrationId);
        }

        /**
         * Configure OAuth2 client_credentials grant authentication. The
         * supplied Spring Security {@code OAuth2AuthorizedClientManager} is
         * queried on every connect attempt. The cached token is reused while
         * valid and refreshed automatically as it approaches its expiry
         * (Spring's default 60 s clock skew). When the SAPL Node server
         * disposes the RSocket connection on JWT {@code exp}, the client's
         * reconnect path re-evaluates the supplier and obtains a fresh token.
         * <p>
         * The token is fetched lazily inside the connect path. Identity
         * provider outages at connect time propagate as connection errors and
         * are retried by the streaming decision path. One-shot calls
         * (decideOnce) fail closed to {@code INDETERMINATE}.
         *
         * @param clientRegistrationRepository the Spring OAuth2 client
         * registration repository
         * @param registrationId the registration ID identifying the
         * client_credentials grant configuration
         * @param principalName the principal name used as cache key by
         * {@link AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager}
         * @return this builder
         */
        public Builder oauth2(ReactiveClientRegistrationRepository clientRegistrationRepository, String registrationId,
                String principalName) {
            val clientService           = new InMemoryReactiveOAuth2AuthorizedClientService(
                    clientRegistrationRepository);
            val authorizedClientManager = new AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager(
                    clientRegistrationRepository, clientService);
            val principal               = new AnonymousAuthenticationToken(principalName, principalName,
                    AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
            this.setupPayloadMono = Mono.defer(() -> {
                val authorizeRequest = OAuth2AuthorizeRequest.withClientRegistrationId(registrationId)
                        .principal(principal).build();
                return authorizedClientManager.authorize(authorizeRequest)
                        .switchIfEmpty(Mono
                                .error(new IllegalStateException(ERROR_NO_AUTHORIZED_CLIENT.formatted(registrationId))))
                        .map(client -> client.getAccessToken().getTokenValue()).map(token -> {
                            val metadata = AuthMetadataCodec.encodeBearerMetadata(ByteBufAllocator.DEFAULT,
                                    token.toCharArray());
                            return (Payload) DefaultPayload.create(Unpooled.EMPTY_BUFFER, metadata);
                        });
            });
            return this;
        }

        /**
         * Generic seam for callers that need full control over setup-frame
         * metadata. The supplied {@link Mono} is subscribed on every connect
         * attempt, so token refresh strategies beyond
         * {@link #oauth2(ReactiveClientRegistrationRepository, String)} can
         * plug in here.
         *
         * @param setupPayloadMono the setup payload supplier
         * @return this builder
         */
        public Builder setupPayloadMono(Mono<Payload> setupPayloadMono) {
            this.setupPayloadMono = setupPayloadMono;
            return this;
        }

        /**
         * Set the keepalive and max lifetime durations.
         *
         * @param keepAlive how frequently to emit KEEPALIVE frames
         * @param maxLifeTime how long to allow between KEEPALIVE frames from
         * the remote end before assuming connectivity is lost
         * @return this builder
         */
        public Builder keepAlive(Duration keepAlive, Duration maxLifeTime) {
            this.keepAlive   = keepAlive;
            this.maxLifeTime = maxLifeTime;
            return this;
        }

        /**
         * Set how long the client waits before it tries again after a failed
         * connection or request. The wait starts at the first backoff and grows
         * with each further failure up to the maximum backoff. 500 ms and 60 s
         * unless set.
         *
         * @param firstBackoff the wait after the first failure, at least 1 ms
         * @param maxBackoff the longest wait, at least the first backoff and at
         * most {@link Integer#MAX_VALUE} ms
         * @return this builder
         * @throws IllegalArgumentException if a backoff is out of range
         */
        public Builder backoff(Duration firstBackoff, Duration maxBackoff) {
            if (!isPositiveIntMillis(firstBackoff) || !isPositiveIntMillis(maxBackoff)
                    || maxBackoff.compareTo(firstBackoff) < 0) {
                throw new IllegalArgumentException(ERROR_INVALID_BACKOFF.formatted(Integer.MAX_VALUE));
            }
            this.firstBackoffMillis = (int) firstBackoff.toMillis();
            this.maxBackoffMillis   = (int) maxBackoff.toMillis();
            return this;
        }

        /**
         * Set how long the client waits for a connection to open and for the
         * first decision before it decides {@code INDETERMINATE}. 5 s unless set.
         *
         * @param timeout the timeout, at least 1 ms and at most
         * {@link Integer#MAX_VALUE} ms
         * @return this builder
         * @throws IllegalArgumentException if the timeout is out of range
         */
        public Builder timeout(Duration timeout) {
            if (!isPositiveIntMillis(timeout)) {
                throw new IllegalArgumentException(ERROR_INVALID_TIMEOUT.formatted(Integer.MAX_VALUE));
            }
            this.timeoutMillis = (int) timeout.toMillis();
            return this;
        }

        private static boolean isPositiveIntMillis(Duration duration) {
            return duration.compareTo(Duration.ofMillis(1)) >= 0
                    && duration.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) <= 0;
        }

        /**
         * Set how many connections the client keeps to the node, so that the node
         * can serve its requests on as many of its cores. A one-shot request goes
         * to the connection with the fewest requests in flight, a stream stays on
         * the connection it was opened on. A connection that is lost is opened
         * anew in the background while the others serve on. One connection unless
         * set.
         *
         * @param connections the number of connections, at least 1
         * @return this builder
         * @throws IllegalArgumentException if the number is less than 1
         */
        public Builder connections(int connections) {
            if (connections < 1) {
                throw new IllegalArgumentException(ERROR_INVALID_CONNECTIONS);
            }
            this.connections = connections;
            return this;
        }

        /**
         * Speak the SAPL binary format only. A node that does not speak it is not
         * spoken to in protobuf, and its refusal makes the decisions
         * {@code INDETERMINATE}. Unless this or {@link #protobufFormat()} is set,
         * the client speaks the binary format and falls back to protobuf for a
         * node that does not speak it.
         *
         * @return this builder
         */
        public Builder binaryFormat() {
            this.format      = PayloadFormat.BINARY;
            this.mayFallBack = false;
            return this;
        }

        /**
         * Speak protobuf only, and never try the SAPL binary format. Unless this
         * or {@link #binaryFormat()} is set, the client speaks the binary format
         * and falls back to protobuf for a node that does not speak it.
         *
         * @return this builder
         */
        public Builder protobufFormat() {
            this.format      = PayloadFormat.PROTOBUF;
            this.mayFallBack = false;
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
        public Builder sealSecretsWith(OctetKeyPair recipientPublicKey) {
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
        public Builder usePlaintextSubscriptionSecrets() {
            usePlaintextSubscriptionSecrets = true;
            return this;
        }

        /**
         * Build the {@link RSocketRemotePolicyDecisionPoint}.
         *
         * @return a new instance
         * @throws IllegalStateException if both a sealing key and plaintext
         * subscription secrets are configured
         * @throws InsecureTransportException if the connection goes over the network
         * without TLS and without {@link #allowInsecureTransport()}
         */
        public RSocketRemotePolicyDecisionPoint build() {
            val connectionProtected = secure || connectsToUnixDomainSocket();
            if (!connectionProtected) {
                if (!allowInsecureTransport) {
                    throw new InsecureTransportException(ERROR_INSECURE_TRANSPORT);
                }
                log.warn(WARN_INSECURE_TRANSPORT);
            }
            val clientSealing = usePlaintextSubscriptionSecrets
                    ? sealing.withPlaintextSubscriptionSecrets(connectionProtected)
                    : sealing;
            val connectors    = new EnumMap<PayloadFormat, RSocketConnector>(PayloadFormat.class);
            for (val payloadFormat : PayloadFormat.values()) {
                val connector = RSocketConnector.create().keepAlive(keepAlive, maxLifeTime)
                        .dataMimeType(payloadFormat.mimeType());
                if (setupPayloadMono != null) {
                    connector.setupPayload(setupPayloadMono);
                }
                connectors.put(payloadFormat, connector);
            }
            val                                          clientResources = RSocketClientResources.acquire();
            val                                          client          = tcpClient;
            final Function<PayloadFormat, Mono<RSocket>> connect         = connectionFormat -> Mono
                    .defer(() -> connectors.get(connectionFormat)
                            .connect(TcpClientTransport.create(clientResources.configure(client))));
            return new RSocketRemotePolicyDecisionPoint(connect, format, mayFallBack, firstBackoffMillis,
                    maxBackoffMillis, timeoutMillis, connections, clientResources, clientSealing);
        }

        // A unix domain socket is local IPC without a network hop.
        private boolean connectsToUnixDomainSocket() {
            return tcpClient.configuration().remoteAddress().get() instanceof DomainSocketAddress;
        }
    }
}
