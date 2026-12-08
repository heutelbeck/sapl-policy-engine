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
package io.sapl.node.rsocket.pdp;

import static io.sapl.node.MultiSubscriptionLimits.DEFAULT_MAX_MULTI_SUBSCRIPTION_COUNT;
import static io.sapl.node.MultiSubscriptionLimits.requirePositiveMax;
import static io.sapl.node.rsocket.pdp.UnsupportedSetupInterceptor.ERROR_UNSUPPORTED_DATA_MIME_TYPE;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.rsocket.ConnectionSetupPayload;
import io.rsocket.Payload;
import io.rsocket.RSocket;
import io.rsocket.RSocketErrorException;
import io.rsocket.SocketAcceptor;
import io.rsocket.exceptions.InvalidException;
import io.rsocket.exceptions.RejectedException;
import io.rsocket.exceptions.RejectedSetupException;
import io.rsocket.exceptions.UnsupportedSetupException;
import io.rsocket.util.DefaultPayload;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.api.stream.EngineThreads;
import io.sapl.node.SubscriptionSecretsException;
import io.sapl.node.SubscriptionSecretsUnsealing;
import io.sapl.util.RateLimitedLogger;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Direct RSocket acceptor for high-performance PDP communication. Bypasses Spring Messaging layer to reduce overhead.
 * <p>
 * The data MIME type of the SETUP frame selects the encoding of all payloads
 * of a connection, see {@link WireFormat}: protobuf, or the SAPL binary
 * format. A connection with any other data MIME type is refused with
 * {@code UNSUPPORTED_SETUP}, which needs the {@link UnsupportedSetupInterceptor}
 * on the server.
 * <p>
 * Authentication is performed once per connection via the
 * {@link RSocketConnectionAuthenticator}. The authenticated PDP ID is stored on
 * the per-connection {@code RSocket} instance and passed explicitly to the
 * {@link ReactivePolicyDecisionPoint} for tenant routing.
 * <p>
 * When the authenticated credential carries an expiry (a JWT {@code exp}
 * claim), the connection is disposed at that instant, so an expired token
 * cannot retain access on a long-lived connection. The client reconnects with
 * fresh credentials. Credentials without an expiry (basic auth, API key) leave
 * the connection open until the client closes it.
 * <p>
 * Request-response operations ({@code decide-once}) use
 * {@link MultiplexingBlockingPolicyDecisionPoint#decideOnce} on virtual threads for
 * maximum throughput. Streaming operations use the reactive PDP methods
 * directly.
 * <p>
 * Bad input (an unreadable payload, unknown route) is reported to the client
 * with the RSocket {@code INVALID} error code (0x204), which the spec defines
 * as a request that is invalid and that the client should not retry. Genuine policy
 * indeterminacy still surfaces as a normal {@code AuthorizationDecision}
 * with the {@code INDETERMINATE} verb.
 */
@Slf4j
public class RSocketPdpAcceptor implements SocketAcceptor {

    private static final String ROUTE_DECIDE                = "decide";
    private static final String ROUTE_DECIDE_ONCE           = "decide-once";
    private static final String ROUTE_MULTI_DECIDE          = "multi-decide";
    private static final String ROUTE_MULTI_DECIDE_ALL      = "multi-decide-all";
    private static final String ROUTE_MULTI_DECIDE_ALL_ONCE = "multi-decide-all-once";

    private static final ByteBuf ROUTE_DECIDE_BUF                = preEncode(ROUTE_DECIDE);
    private static final ByteBuf ROUTE_DECIDE_ONCE_BUF           = preEncode(ROUTE_DECIDE_ONCE);
    private static final ByteBuf ROUTE_MULTI_DECIDE_BUF          = preEncode(ROUTE_MULTI_DECIDE);
    private static final ByteBuf ROUTE_MULTI_DECIDE_ALL_BUF      = preEncode(ROUTE_MULTI_DECIDE_ALL);
    private static final ByteBuf ROUTE_MULTI_DECIDE_ALL_ONCE_BUF = preEncode(ROUTE_MULTI_DECIDE_ALL_ONCE);

    static final String ERROR_AUTH_FAILED                         = "Authentication failed.";
    static final String ERROR_BAD_REQUEST                         = "Bad request.";
    static final String ERROR_ENCODE_DECISION_FAILED              = "Failed to encode decision: {}";
    static final String ERROR_ENCODE_IDENTIFIABLE_DECISION_FAILED = "Failed to encode identifiable decision: {}";
    static final String ERROR_ENCODE_MULTI_DECISION_FAILED        = "Failed to encode multi-decision: {}";
    static final String ERROR_IN_ROUTE                            = "Error in {}: {}";
    static final String ERROR_PARSE_MULTI_SUBSCRIPTION_FAILED     = "Failed to parse multi-subscription: {}";
    static final String ERROR_PARSE_SUBSCRIPTION_FAILED           = "Failed to parse subscription: {}";
    static final String ERROR_SECRETS_REFUSED                     = "Refused the secrets of a subscription: {}";
    static final String ERROR_UNKNOWN_ROUTE                       = "Unknown RSocket route '{}'.";
    static final String ERROR_UNSUPPORTED_SETUP                   = "RSocket setup names the unsupported data MIME type '{}'.";
    static final String WARN_DECIDE_ONCE_OVERFLOWED               = "Deciding once for pdpId={} overflowed the stack. A value nested too deeply by a PIP or a function is the most likely cause. Answering INDETERMINATE.";
    static final String WARN_EXPIRY_SCHEDULE_REJECTED             = "Could not schedule connection expiry. Disposing the connection now.";
    static final String WARN_MULTI_DECIDE_ALL_ONCE_NULL           = "decideAll for pdpId={} produced no value before stream completion. Returning INDETERMINATE for the entire batch. This indicates a server-side defect.";

    // Static is intentional: virtual-thread-per-task holds no platform
    // threads or pooled resources when idle, so dispose() at shutdown
    // would buy nothing.
    private static final Scheduler VIRTUAL_THREAD_SCHEDULER = Schedulers
            .fromExecutorService(Executors.newThreadPerTaskExecutor(EngineThreads.virtual().factory()));

    private static final RateLimitedLogger overflowLog = new RateLimitedLogger(log, Duration.ofSeconds(10));

    private final MultiplexingBlockingPolicyDecisionPoint  blockingPdp;
    private final ReactivePolicyDecisionPoint              pdp;
    private final SubscriptionSecretsUnsealing             secretsUnsealing;
    private final @Nullable RSocketConnectionAuthenticator authenticator;
    private final int                                      maxMultiSubscriptionCount;

    /**
     * Creates an acceptor with optional connection authentication.
     *
     * @param blockingPdp the blocking policy decision point used for unary
     * (request-response) calls
     * @param pdp the reactive policy decision point used for streaming
     * (request-stream) calls
     * @param secretsUnsealing unseals the secrets of arriving subscriptions
     * @param authenticator the connection authenticator, or null for
     * unauthenticated access
     */
    public RSocketPdpAcceptor(MultiplexingBlockingPolicyDecisionPoint blockingPdp,
            ReactivePolicyDecisionPoint pdp,
            SubscriptionSecretsUnsealing secretsUnsealing,
            @Nullable RSocketConnectionAuthenticator authenticator) {
        this(blockingPdp, pdp, secretsUnsealing, authenticator, DEFAULT_MAX_MULTI_SUBSCRIPTION_COUNT);
    }

    /**
     * Creates an acceptor with optional connection authentication and a configured
     * multi-subscription entry limit.
     *
     * @param blockingPdp the blocking policy decision point used for unary
     * (request-response) calls
     * @param pdp the reactive policy decision point used for streaming
     * (request-stream) calls
     * @param secretsUnsealing unseals the secrets of arriving subscriptions
     * @param authenticator the connection authenticator, or null for
     * unauthenticated access
     * @param maxMultiSubscriptionCount maximum entries accepted per
     * multi-subscription
     */
    public RSocketPdpAcceptor(MultiplexingBlockingPolicyDecisionPoint blockingPdp,
            ReactivePolicyDecisionPoint pdp,
            SubscriptionSecretsUnsealing secretsUnsealing,
            @Nullable RSocketConnectionAuthenticator authenticator,
            int maxMultiSubscriptionCount) {
        this.blockingPdp               = blockingPdp;
        this.pdp                       = pdp;
        this.secretsUnsealing          = secretsUnsealing;
        this.authenticator             = authenticator;
        this.maxMultiSubscriptionCount = requirePositiveMax(maxMultiSubscriptionCount);
    }

    /**
     * Creates an acceptor without authentication (development only).
     *
     * @param blockingPdp the blocking policy decision point used for unary calls
     * @param pdp the reactive policy decision point used for streaming calls
     * @param secretsUnsealing unseals the secrets of arriving subscriptions
     */
    public RSocketPdpAcceptor(MultiplexingBlockingPolicyDecisionPoint blockingPdp,
            ReactivePolicyDecisionPoint pdp,
            SubscriptionSecretsUnsealing secretsUnsealing) {
        this(blockingPdp, pdp, secretsUnsealing, null);
    }

    @Override
    public @NonNull Mono<RSocket> accept(@NonNull ConnectionSetupPayload setup, @NonNull RSocket sendingSocket) {
        val format = WireFormat.ofMimeType(setup.dataMimeType());
        if (format == null) {
            log.debug(ERROR_UNSUPPORTED_SETUP, setup.dataMimeType());
            return Mono.error(new UnsupportedSetupException(ERROR_UNSUPPORTED_DATA_MIME_TYPE));
        }
        if (authenticator == null) {
            return Mono.just(new PdpRSocket(blockingPdp, pdp, secretsUnsealing,
                    StreamingPolicyDecisionPoint.DEFAULT_PDP_ID, maxMultiSubscriptionCount, format));
        }
        // Offload setup authentication (Argon2 verification, JWT/JWKS decode) onto a
        // virtual thread so the blocking work never runs on the Netty event loop and
        // cannot starve connection acceptance or in-flight decision streams. Mirrors
        // the decision path's subscribeOn below.
        return authenticator.authenticate(setup).subscribeOn(VIRTUAL_THREAD_SCHEDULER).<RSocket>map(result -> {
            scheduleConnectionExpiry(sendingSocket, result.expiresAt());
            return new PdpRSocket(blockingPdp, pdp, secretsUnsealing, result.pdpId(), maxMultiSubscriptionCount,
                    format);
        }).onErrorMap(e -> {
            log.debug("RSocket setup authentication failed: {}", e.getMessage());
            return new RejectedSetupException(ERROR_AUTH_FAILED);
        });
    }

    private static void scheduleConnectionExpiry(RSocket connection, @Nullable Instant expiresAt) {
        if (expiresAt == null) {
            return;
        }
        val delayMillis = Math.max(0L, Duration.between(Instant.now(), expiresAt).toMillis());
        try {
            val expiryTask = Schedulers.parallel().schedule(connection::dispose, delayMillis, TimeUnit.MILLISECONDS);
            // Cancel the expiry timer if the connection closes before the token
            // expires, so an early disconnect releases the timer task and the
            // RSocket reference it captures immediately rather than leaking until
            // expiry under connection churn.
            connection.onClose().doFinally(ignored -> expiryTask.dispose()).subscribe();
        } catch (RejectedExecutionException e) {
            log.warn(WARN_EXPIRY_SCHEDULE_REJECTED);
            connection.dispose();
        }
    }

    private static ByteBuf preEncode(String route) {
        return Unpooled.unreleasableBuffer(Unpooled.wrappedBuffer(route.getBytes(StandardCharsets.UTF_8))).asReadOnly();
    }

    private static final class PdpRSocket implements RSocket {

        private final MultiplexingBlockingPolicyDecisionPoint blockingPdp;
        private final ReactivePolicyDecisionPoint             pdp;
        private final SubscriptionSecretsUnsealing            secretsUnsealing;
        private final String                                  pdpId;
        private final int                                     maxMultiSubscriptionCount;
        private final WireFormat                              format;

        PdpRSocket(MultiplexingBlockingPolicyDecisionPoint blockingPdp,
                ReactivePolicyDecisionPoint pdp,
                SubscriptionSecretsUnsealing secretsUnsealing,
                String pdpId,
                int maxMultiSubscriptionCount,
                WireFormat format) {
            this.blockingPdp               = blockingPdp;
            this.pdp                       = pdp;
            this.secretsUnsealing          = secretsUnsealing;
            this.pdpId                     = pdpId;
            this.maxMultiSubscriptionCount = maxMultiSubscriptionCount;
            this.format                    = format;
        }

        @Override
        public @NonNull Mono<Payload> requestResponse(@NonNull Payload payload) {
            try {
                val metadata = payload.metadata();
                if (matches(metadata, ROUTE_DECIDE_ONCE_BUF)) {
                    val data = extractData(payload);
                    return Mono.fromCallable(() -> handleDecideOnceBlocking(data))
                            .subscribeOn(VIRTUAL_THREAD_SCHEDULER);
                }
                if (matches(metadata, ROUTE_MULTI_DECIDE_ALL_ONCE_BUF)) {
                    val data = extractData(payload);
                    return Mono.fromCallable(() -> handleMultiDecideAllOnceBlocking(data))
                            .subscribeOn(VIRTUAL_THREAD_SCHEDULER);
                }
                log.debug(ERROR_UNKNOWN_ROUTE, decodeRouteForLog(metadata));
                return Mono.error(new InvalidException(ERROR_BAD_REQUEST));
            } finally {
                payload.release();
            }
        }

        @Override
        public @NonNull Flux<Payload> requestStream(@NonNull Payload payload) {
            try {
                val metadata = payload.metadata();
                if (matches(metadata, ROUTE_DECIDE_BUF)) {
                    return handleDecide(extractData(payload));
                }
                if (matches(metadata, ROUTE_MULTI_DECIDE_BUF)) {
                    return handleMultiDecide(extractData(payload));
                }
                if (matches(metadata, ROUTE_MULTI_DECIDE_ALL_BUF)) {
                    return handleMultiDecideAll(extractData(payload));
                }
                log.debug(ERROR_UNKNOWN_ROUTE, decodeRouteForLog(metadata));
                return Flux.error(new InvalidException(ERROR_BAD_REQUEST));
            } finally {
                payload.release();
            }
        }

        private Payload handleDecideOnceBlocking(byte[] data) throws RSocketErrorException {
            val                   subscription = parseSubscriptionOrThrow(data);
            AuthorizationDecision decision;
            try {
                decision = blockingPdp.decideOnce(subscription, pdpId);
            } catch (StackOverflowError e) {
                // The stack has unwound, so the requester is answered. Reactor would treat the
                // error as fatal and leave the request without a response.
                overflowLog.warn(WARN_DECIDE_ONCE_OVERFLOWED, pdpId);
                decision = AuthorizationDecision.INDETERMINATE;
            }
            return encodeDecision(decision);
        }

        private Payload handleMultiDecideAllOnceBlocking(byte[] data)
                throws RSocketErrorException, InterruptedException {
            val subscription = parseMultiSubscriptionOrThrow(data);
            try (val stream = blockingPdp.decideAll(subscription, pdpId)) {
                val decision = stream.awaitNext();
                if (decision == null) {
                    log.warn(WARN_MULTI_DECIDE_ALL_ONCE_NULL, pdpId);
                    return encodeMultiDecision(MultiAuthorizationDecision.indeterminate());
                }
                return encodeMultiDecision(decision);
            }
        }

        private Flux<Payload> handleDecide(byte[] data) {
            final AuthorizationSubscription subscription;
            try {
                subscription = parseSubscriptionOrThrow(data);
            } catch (RSocketErrorException e) {
                return Flux.error(e);
            }
            return pdp.decide(subscription, pdpId).onErrorResume(error -> {
                log.debug(ERROR_IN_ROUTE, ROUTE_DECIDE, error.getMessage());
                return Flux.just(AuthorizationDecision.INDETERMINATE);
            }).map(this::encodeDecision);
        }

        private Flux<Payload> handleMultiDecide(byte[] data) {
            final MultiAuthorizationSubscription subscription;
            try {
                subscription = parseMultiSubscriptionOrThrow(data);
            } catch (RSocketErrorException e) {
                log.debug(ERROR_PARSE_MULTI_SUBSCRIPTION_FAILED, e.getMessage());
                return Flux.error(e);
            }
            return pdp.decide(subscription, pdpId).onErrorResume(error -> {
                log.debug(ERROR_IN_ROUTE, ROUTE_MULTI_DECIDE, error.getMessage());
                return Flux.just(IdentifiableAuthorizationDecision.INDETERMINATE);
            }).map(this::encodeIdentifiableDecision);
        }

        private Flux<Payload> handleMultiDecideAll(byte[] data) {
            final MultiAuthorizationSubscription subscription;
            try {
                subscription = parseMultiSubscriptionOrThrow(data);
            } catch (RSocketErrorException e) {
                log.debug(ERROR_PARSE_MULTI_SUBSCRIPTION_FAILED, e.getMessage());
                return Flux.error(e);
            }
            return pdp.decideAll(subscription, pdpId).onErrorResume(error -> {
                log.debug(ERROR_IN_ROUTE, ROUTE_MULTI_DECIDE_ALL, error.getMessage());
                return Flux.just(MultiAuthorizationDecision.indeterminate());
            }).map(this::encodeMultiDecision);
        }

        private AuthorizationSubscription parseSubscriptionOrThrow(byte[] data) throws RSocketErrorException {
            try {
                return secretsUnsealing.unseal(format.readSubscription(data));
            } catch (IOException e) {
                log.debug(ERROR_PARSE_SUBSCRIPTION_FAILED, e.getMessage());
                throw new InvalidException(ERROR_BAD_REQUEST, e);
            } catch (SubscriptionSecretsException e) {
                log.debug(ERROR_SECRETS_REFUSED, e.getMessage());
                throw new RejectedException(e.getMessage(), e);
            }
        }

        private MultiAuthorizationSubscription parseMultiSubscriptionOrThrow(byte[] data) throws RSocketErrorException {
            try {
                return secretsUnsealing.unseal(format.readMultiSubscription(data, maxMultiSubscriptionCount));
            } catch (IOException e) {
                log.debug(ERROR_PARSE_MULTI_SUBSCRIPTION_FAILED, e.getMessage());
                throw new InvalidException(ERROR_BAD_REQUEST, e);
            } catch (SubscriptionSecretsException e) {
                log.debug(ERROR_SECRETS_REFUSED, e.getMessage());
                throw new RejectedException(e.getMessage(), e);
            }
        }

        private static boolean matches(ByteBuf metadata, ByteBuf route) {
            return metadata.readableBytes() == route.readableBytes() && ByteBufUtil.equals(metadata,
                    metadata.readerIndex(), route, route.readerIndex(), route.readableBytes());
        }

        private static String decodeRouteForLog(ByteBuf metadata) {
            if (metadata.readableBytes() == 0) {
                return "";
            }
            return metadata.toString(StandardCharsets.UTF_8);
        }

        private static byte[] extractData(Payload payload) {
            val data      = payload.data();
            val dataBytes = new byte[data.readableBytes()];
            data.readBytes(dataBytes);
            return dataBytes;
        }

        private Payload encodeDecision(AuthorizationDecision decision) {
            try {
                return DefaultPayload.create(format.write(decision));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_DECISION_FAILED, e.getMessage());
                return encodeIndeterminateDecision();
            }
        }

        private Payload encodeIdentifiableDecision(IdentifiableAuthorizationDecision decision) {
            try {
                return DefaultPayload.create(format.write(decision));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_IDENTIFIABLE_DECISION_FAILED, e.getMessage());
                return encodeIndeterminateDecision();
            }
        }

        private Payload encodeMultiDecision(MultiAuthorizationDecision decision) {
            try {
                return DefaultPayload.create(format.write(decision));
            } catch (IOException e) {
                log.error(ERROR_ENCODE_MULTI_DECISION_FAILED, e.getMessage());
                return encodeIndeterminateDecision();
            }
        }

        private Payload encodeIndeterminateDecision() {
            try {
                return DefaultPayload.create(format.write(AuthorizationDecision.INDETERMINATE));
            } catch (IOException fallbackError) {
                log.error(ERROR_ENCODE_DECISION_FAILED, fallbackError.getMessage());
                return DefaultPayload.create(new byte[0]);
            }
        }
    }
}
