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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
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
import io.sapl.api.proto.SaplProtobufCodec;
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
 * High-performance remote PDP client using direct RSocket API with protobuf
 * serialization. Bypasses Spring Messaging layer for minimal overhead.
 * <p>
 * Supports basic authentication, API key / static bearer token, and OAuth2
 * client_credentials grant via RSocket setup frame metadata. For OAuth2 the
 * setup payload is recomputed on every connect, so the server's connection
 * disposal at JWT expiry triggers a reconnect with a freshly minted token.
 *
 * @see RemotePolicyDecisionPoint#builder()
 */
@Slf4j
public class ProtobufRemoteReactivePolicyDecisionPoint implements ReactivePolicyDecisionPoint, AutoCloseable {

    private static final String ROUTE_DECIDE                = "decide";
    private static final String ROUTE_DECIDE_ONCE           = "decide-once";
    private static final String ROUTE_MULTI_DECIDE          = "multi-decide";
    private static final String ROUTE_MULTI_DECIDE_ALL      = "multi-decide-all";
    private static final String ROUTE_MULTI_DECIDE_ALL_ONCE = "multi-decide-all-once";

    static final String ERROR_DECODE_AUTHORIZATION_DECISION              = "Failed to decode authorization decision: {}";
    static final String ERROR_DECODE_IDENTIFIABLE_AUTHORIZATION_DECISION = "Failed to decode identifiable authorization decision: {}";
    static final String ERROR_DECODE_MULTI_AUTHORIZATION_DECISION        = "Failed to decode multi authorization decision: {}";
    static final String ERROR_ENCODE_MULTI_SUBSCRIPTION                  = "Failed to encode multi-subscription: {}";
    static final String ERROR_ENCODE_SUBSCRIPTION                        = "Failed to encode subscription: {}";
    static final String ERROR_INSECURE_CREDENTIAL_TRANSPORT              = "Refusing to send remote PDP credentials over a plaintext RSocket connection. Enable TLS with secure(...), or explicitly accept the risk with allowInsecureTransport().";
    static final String ERROR_NO_AUTHORIZED_CLIENT                       = "OAuth2 client manager returned no authorized client for registration: %s.";
    static final String ERROR_RSOCKET_CONNECTION                         = "RSocket connection error: {} ({}).";
    static final String ERROR_STREAM_ENDED                               = "PDP decision stream ended.";
    static final String WARN_INSECURE_CREDENTIAL_TRANSPORT               = "Sending remote PDP credentials over a plaintext RSocket connection because allowInsecureTransport() is set. A network attacker can capture the credential. Do not use in production.";

    static final int RETRY_ESCALATION_THRESHOLD = RemotePdpRetry.RETRY_ESCALATION_THRESHOLD;

    private final @Nullable RSocketClientResources clientResources;
    private final Mono<RSocket>                    rSocketMono;
    private final AtomicReference<RSocket>         cachedSocket = new AtomicReference<>();
    private final AtomicReference<Mono<RSocket>>   connecting   = new AtomicReference<>();
    private final AtomicBoolean                    disposed     = new AtomicBoolean();

    @Getter
    private final int firstBackoffMillis;

    @Getter
    private final int maxBackOffMillis;

    // Bounds a fresh connect so a dead PDP cannot hang the client. Cached sockets
    // are reused untimed. Mirrors the HTTP client.
    @Getter
    private final int timeoutMillis;

    // Reconnecting cache: reuses the RSocket while alive, reconnects after
    // connection drop. Mono.defer() re-evaluates on each subscription, so
    // retryWhen in decide() naturally triggers reconnection when the cached
    // socket is disposed.
    ProtobufRemoteReactivePolicyDecisionPoint(Mono<RSocket> rSocketMono, int firstBackoffMillis, int maxBackOffMillis) {
        this(rSocketMono, firstBackoffMillis, maxBackOffMillis, 5000);
    }

    ProtobufRemoteReactivePolicyDecisionPoint(Mono<RSocket> rSocketMono,
            int firstBackoffMillis,
            int maxBackOffMillis,
            int timeoutMillis) {
        this(rSocketMono, firstBackoffMillis, maxBackOffMillis, timeoutMillis, null);
    }

    private ProtobufRemoteReactivePolicyDecisionPoint(Mono<RSocket> rSocketMono,
            int firstBackoffMillis,
            int maxBackOffMillis,
            int timeoutMillis,
            @Nullable RSocketClientResources clientResources) {
        this.clientResources = clientResources;
        val connectMono = rSocketMono;
        this.rSocketMono        = Mono.defer(() -> {
                                    val existing = cachedSocket.get();
                                    if (existing != null && !existing.isDisposed()) {
                                        return Mono.just(existing);
                                    }
                                    // Single-flight the connect so concurrent first subscriptions share one attempt
                                    // instead of each leaking a socket.
                                    return connecting.updateAndGet(current -> current != null ? current
                                            : connectMono.timeout(Duration.ofMillis(timeoutMillis))
                                                    .doOnNext(this::cacheOrDisposeIfDisposed)
                                                    .doFinally(signal -> connecting.set(null)).cache());
                                });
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
        val consecutiveFailures = new AtomicLong();
        return rSocketMono.flatMapMany(rSocket -> {
            try {
                val payload = createPayload(ROUTE_DECIDE,
                        SaplProtobufCodec.writeAuthorizationSubscription(authzSubscription));
                return rSocket.requestStream(payload).map(this::decodeAuthorizationDecision)
                        .doOnNext(d -> consecutiveFailures.set(0));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_SUBSCRIPTION, e.getMessage());
                return Flux.just(AuthorizationDecision.INDETERMINATE);
            }
        })
                // Bound the wait for the first decision so a silent server retries. Later items
                // are not timed, keeping a healthy stream open. Mirrors the HTTP client.
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)), item -> Mono.never())
                .concatWith(Flux.error(new StreamEndedException())).onErrorResume(error -> {
                    log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName(), error.getMessage());
                    return Flux.concat(Flux.just(AuthorizationDecision.INDETERMINATE), Flux.error(error));
                }).retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged();
    }

    @Override
    public Mono<AuthorizationDecision> decideOnce(AuthorizationSubscription authzSubscription, String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        return rSocketMono.flatMap(rSocket -> {
            try {
                val payload = createPayload(ROUTE_DECIDE_ONCE,
                        SaplProtobufCodec.writeAuthorizationSubscription(authzSubscription));
                return rSocket.requestResponse(payload).map(this::decodeAuthorizationDecision);
            } catch (IOException e) {
                log.error(ERROR_ENCODE_SUBSCRIPTION, e.getMessage());
                return Mono.just(AuthorizationDecision.INDETERMINATE);
            }
        })
                // Bound the wait for the response so a silent live server fails closed instead
                // of
                // hanging the caller. Mirrors the HTTP client.
                .timeout(Duration.ofMillis(timeoutMillis))
                .doOnError(error -> log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName(),
                        error.getMessage()))
                .onErrorReturn(AuthorizationDecision.INDETERMINATE).defaultIfEmpty(AuthorizationDecision.INDETERMINATE);
    }

    @Override
    public Flux<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription multiAuthzSubscription,
            String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val consecutiveFailures = new AtomicLong();
        return rSocketMono.flatMapMany(rSocket -> {
            try {
                val payload = createPayload(ROUTE_MULTI_DECIDE,
                        SaplProtobufCodec.writeMultiAuthorizationSubscription(multiAuthzSubscription));
                return rSocket.requestStream(payload).map(this::decodeIdentifiableAuthorizationDecision)
                        .doOnNext(d -> consecutiveFailures.set(0));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_SUBSCRIPTION, e.getMessage());
                return Flux.just(IdentifiableAuthorizationDecision.INDETERMINATE);
            }
        })
                // Bound the wait for the first decision so a silent server retries. Later items
                // are not timed, keeping a healthy stream open. Mirrors the single decide().
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)), item -> Mono.never())
                .concatWith(Flux.error(new StreamEndedException())).onErrorResume(error -> {
                    log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName(), error.getMessage());
                    return Flux.concat(Flux.just(IdentifiableAuthorizationDecision.INDETERMINATE), Flux.error(error));
                }).retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged();
    }

    @Override
    public Flux<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription multiAuthzSubscription,
            String pdpId) {
        // The pdpId argument is intentionally unused. The remote SAPL server
        // derives the tenant from the access token (JWT claim, API-key user
        // record), so multi-tenant routing is determined entirely by the
        // configured credentials of this client.
        val consecutiveFailures = new AtomicLong();
        return rSocketMono.flatMapMany(rSocket -> {
            try {
                val payload = createPayload(ROUTE_MULTI_DECIDE_ALL,
                        SaplProtobufCodec.writeMultiAuthorizationSubscription(multiAuthzSubscription));
                return rSocket.requestStream(payload).map(this::decodeMultiAuthorizationDecision)
                        .doOnNext(d -> consecutiveFailures.set(0));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_SUBSCRIPTION, e.getMessage());
                return Flux.just(MultiAuthorizationDecision.indeterminate());
            }
        })
                // Bound the wait for the first decision so a silent server retries. Later items
                // are not timed, keeping a healthy stream open. Mirrors the single decide().
                .timeout(Mono.delay(Duration.ofMillis(timeoutMillis)), item -> Mono.never())
                .concatWith(Flux.error(new StreamEndedException())).onErrorResume(error -> {
                    log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName(), error.getMessage());
                    return Flux.concat(Flux.just(MultiAuthorizationDecision.indeterminate()), Flux.error(error));
                }).retryWhen(createRetrySpec(consecutiveFailures)).distinctUntilChanged();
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
     */
    public Mono<MultiAuthorizationDecision> decideAllOnce(MultiAuthorizationSubscription multiAuthzSubscription) {
        return rSocketMono.flatMap(rSocket -> {
            try {
                val payload = createPayload(ROUTE_MULTI_DECIDE_ALL_ONCE,
                        SaplProtobufCodec.writeMultiAuthorizationSubscription(multiAuthzSubscription));
                return rSocket.requestResponse(payload).map(this::decodeMultiAuthorizationDecision);
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_SUBSCRIPTION, e.getMessage());
                return Mono.just(MultiAuthorizationDecision.indeterminate());
            }
        })
                // Bound the wait so a silent server fails closed. Mirrors the HTTP client.
                .timeout(Duration.ofMillis(timeoutMillis))
                .doOnError(error -> log.debug(ERROR_RSOCKET_CONNECTION, error.getClass().getSimpleName(),
                        error.getMessage()))
                .onErrorReturn(MultiAuthorizationDecision.indeterminate())
                .defaultIfEmpty(MultiAuthorizationDecision.indeterminate());
    }

    private Payload createPayload(String route, byte[] data) {
        return DefaultPayload.create(data, route.getBytes(StandardCharsets.UTF_8));
    }

    private AuthorizationDecision decodeAuthorizationDecision(Payload payload) {
        try {
            val data = extractData(payload);
            return SaplProtobufCodec.readAuthorizationDecision(data);
        } catch (IOException e) {
            log.error(ERROR_DECODE_AUTHORIZATION_DECISION, e.getMessage());
            return AuthorizationDecision.INDETERMINATE;
        } finally {
            payload.release();
        }
    }

    private IdentifiableAuthorizationDecision decodeIdentifiableAuthorizationDecision(Payload payload) {
        try {
            val data = extractData(payload);
            return SaplProtobufCodec.readIdentifiableAuthorizationDecision(data);
        } catch (IOException e) {
            log.error(ERROR_DECODE_IDENTIFIABLE_AUTHORIZATION_DECISION, e.getMessage());
            return IdentifiableAuthorizationDecision.INDETERMINATE;
        } finally {
            payload.release();
        }
    }

    private MultiAuthorizationDecision decodeMultiAuthorizationDecision(Payload payload) {
        try {
            val data = extractData(payload);
            return SaplProtobufCodec.readMultiAuthorizationDecision(data);
        } catch (IOException e) {
            log.error(ERROR_DECODE_MULTI_AUTHORIZATION_DECISION, e.getMessage());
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

    // Routes a freshly connected socket to the cache, unless dispose() has run in
    // the meantime. A socket that arrives after dispose() is disposed here so an
    // in-flight connect cannot leak a live connection past shutdown.
    private void cacheOrDisposeIfDisposed(RSocket socket) {
        if (disposed.get()) {
            socket.dispose();
        } else {
            cachedSocket.set(socket);
        }
    }

    /**
     * Closes the RSocket connection and releases its shared event loops.
     */
    @Override
    public void close() {
        dispose();
    }

    /**
     * Dispose the RSocket connection and release its shared event loops.
     */
    public void dispose() {
        disposed.set(true);
        connecting.set(null);
        val socket = cachedSocket.getAndSet(null);
        if (socket != null) {
            socket.dispose();
        }
        if (clientResources != null) {
            clientResources.close();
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
     * Builder for {@link ProtobufRemoteReactivePolicyDecisionPoint}. Supports
     * TLS, basic authentication, API key / static bearer token, and OAuth2
     * client_credentials authentication via RSocket setup frame metadata.
     * <p>
     * All authentication here is connection-scoped, carried once on the setup
     * frame. There is no per-request bearer relay equivalent to the HTTP
     * client's {@code tokenRelay}. To propagate an end-user token per request,
     * use the HTTP transport or open one RSocket connection per principal.
     */
    public static class Builder {

        private TcpClient     tcpClient   = TcpClient.create();
        private Duration      keepAlive   = Duration.ofSeconds(20);
        private Duration      maxLifeTime = Duration.ofSeconds(60);
        private Mono<Payload> setupPayloadMono;
        private boolean       secure;
        private boolean       allowInsecureTransport;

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
         * Accept sending credentials over a plaintext (non-TLS) connection. Insecure,
         * opt-in only.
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
         *
         * @param path the socket file path
         * @return this builder
         */
        public Builder socketPath(String path) {
            tcpClient = tcpClient.remoteAddress(() -> new io.netty.channel.unix.DomainSocketAddress(path));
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
         * Build the {@link ProtobufRemoteReactivePolicyDecisionPoint}.
         *
         * @return a new instance
         */
        public ProtobufRemoteReactivePolicyDecisionPoint build() {
            if (setupPayloadMono != null && !secure) {
                if (!allowInsecureTransport) {
                    throw new IllegalStateException(ERROR_INSECURE_CREDENTIAL_TRANSPORT);
                }
                log.warn(WARN_INSECURE_CREDENTIAL_TRANSPORT);
            }
            val connector = RSocketConnector.create().keepAlive(keepAlive, maxLifeTime);
            if (setupPayloadMono != null) {
                connector.setupPayload(setupPayloadMono);
            }
            val clientResources = RSocketClientResources.acquire();
            val client          = tcpClient;
            val rSocketMono     = Mono
                    .defer(() -> connector.connect(TcpClientTransport.create(clientResources.configure(client))));
            // Sustained failure backs off to a 60s heartbeat, not a tight reconnect storm.
            return new ProtobufRemoteReactivePolicyDecisionPoint(rSocketMono, 500, 60000, 5000, clientResources);
        }
    }
}
