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
package io.sapl.node.http.pdp;

import static io.sapl.node.http.ProblemResponses.sendProblem;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import io.sapl.api.stream.Stream;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.node.http.RequestBodyTooLargeException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.sapl.node.SubscriptionSecretsException;
import io.sapl.util.RateLimitedLogger;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base for the {@code text/event-stream} bypass-Spring servlets. Each
 * concrete subclass parses the request body into a typed subscription,
 * opens a SAPL {@link Stream} of decisions, and lets this base class pump
 * decisions out as Server-Sent Events on a virtual thread, with optional
 * keep-alive comment frames.
 *
 * @param <S> the subscription type
 * @param <D> the decision type emitted by the stream
 */
@Slf4j
public abstract class SseStreamServlet<S, D> extends AbstractBypassServlet {

    private static final String CONTENT_TYPE_SSE = "text/event-stream;charset=UTF-8";
    private static final String KEEP_ALIVE_FRAME = ": keep-alive\n\n";

    static final String ERROR_MALFORMED_SUBSCRIPTION = "Malformed subscription.";

    static final String WARN_DECISION_NOT_WRITTEN       = "A decision for pdpId={} could not be written to the SSE stream. The subscriber gets INDETERMINATE instead.";
    static final String WARN_EXPIRY_SCHEDULING_REJECTED = "SSE token-expiry scheduling rejected, closing connection now: {}";
    static final String WARN_PUMP_REJECTED              = "SSE pump rejected by executor for pdpId={}: {}";

    // Keep-alive is tunable but not disableable. A non-positive interval falls back
    // to the default, a positive one is floored.
    private static final Duration DEFAULT_KEEP_ALIVE = Duration.ofSeconds(15);
    private static final Duration MIN_KEEP_ALIVE     = Duration.ofSeconds(1);

    private static final RateLimitedLogger unwritableDecisionLog = new RateLimitedLogger(log, Duration.ofSeconds(10));

    private final HttpAuthHandler          authHandler;
    private final JsonMapper               mapper;
    private final Duration                 keepAliveInterval;
    private final ScheduledExecutorService keepAliveScheduler;
    private final ExecutorService          pumpExecutor;
    private final SseConnectionRegistry    connectionRegistry;

    /**
     * Creates the servlet base.
     *
     * @param authHandler the HTTP authentication handler
     * @param mapper the JSON mapper
     * @param keepAliveInterval the SSE keep-alive interval, normalized by
     * {@link #effectiveKeepAliveInterval(Duration)}
     * @param keepAliveScheduler scheduler for keep-alive frames and token expiry
     * @param pumpExecutor executor for stream pumps
     * @param connectionRegistry registry for active SSE connections
     */
    protected SseStreamServlet(HttpAuthHandler authHandler,
            JsonMapper mapper,
            Duration keepAliveInterval,
            ScheduledExecutorService keepAliveScheduler,
            ExecutorService pumpExecutor,
            SseConnectionRegistry connectionRegistry) {
        this.authHandler        = authHandler;
        this.mapper             = mapper;
        this.keepAliveInterval  = effectiveKeepAliveInterval(keepAliveInterval);
        this.keepAliveScheduler = keepAliveScheduler;
        this.pumpExecutor       = pumpExecutor;
        this.connectionRegistry = connectionRegistry;
    }

    /**
     * Normalizes the configured keep-alive interval. Keep-alive cannot be
     * disabled: a {@code null}, zero, or negative interval falls back to the
     * default, and an interval below the minimum is raised to it.
     *
     * @param configured the configured interval, may be null
     * @return a positive, floored interval
     */
    static Duration effectiveKeepAliveInterval(@Nullable Duration configured) {
        if (configured == null || configured.isZero() || configured.isNegative()) {
            return DEFAULT_KEEP_ALIVE;
        }
        return configured.compareTo(MIN_KEEP_ALIVE) < 0 ? MIN_KEEP_ALIVE : configured;
    }

    /**
     * The runtime class of the subscription type for Jackson.
     *
     * @return the subscription class
     */
    protected abstract Class<S> subscriptionType();

    /**
     * Opens the PDP stream for the given subscription and tenant.
     *
     * @param subscription the parsed subscription
     * @param pdpId the resolved tenant identifier
     * @return the SAPL stream
     */
    protected abstract Stream<D> openStream(S subscription, String pdpId);

    /**
     * Unseals the secrets of the parsed subscription.
     *
     * @param subscription the parsed subscription
     * @return the subscription with unsealed secrets
     * @throws SubscriptionSecretsException if the node refuses the secrets
     */
    protected abstract S unsealSecrets(S subscription) throws SubscriptionSecretsException;

    /**
     * Builds an indeterminate / fallback decision for upstream failures.
     *
     * @return the fallback decision value
     */
    protected abstract D indeterminate();

    /**
     * Validates the parsed subscription before the SSE response is opened.
     *
     * @param subscription the parsed subscription
     * @param request the HTTP request
     * @param response the HTTP response
     * @return true if stream setup may continue
     * @throws IOException if writing an error response fails
     */
    protected boolean acceptSubscription(S subscription, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        return true;
    }

    @Override
    protected void handlePost(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response)
            throws ServletException, IOException {
        final String  pdpId;
        final Instant tokenExpiresAt;
        try {
            val authResult = authHandler.authenticate(request);
            pdpId          = authResult.pdpId();
            tokenExpiresAt = authResult.expiresAt();
        } catch (HttpAuthenticationException e) {
            log.debug("HTTP authentication failed: {}", e.getMessage());
            authHandler.challenge(request, response, e);
            sendProblem(request, response, HttpServletResponse.SC_UNAUTHORIZED,
                    HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED);
            return;
        }

        S subscription;
        try (val in = request.getInputStream()) {
            subscription = mapper.readValue(in, subscriptionType());
        } catch (IOException | JacksonException e) {
            if (RequestBodyTooLargeException.isCausedBy(e)) {
                log.debug("Rejected oversized subscription: {}", e.getMessage());
                sendProblem(request, response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                        ERROR_REQUEST_BODY_TOO_LARGE);
                return;
            }
            log.debug("Failed to parse subscription: {}", e.getMessage());
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST, ERROR_MALFORMED_SUBSCRIPTION);
            return;
        }
        if (subscription == null) {
            log.debug("Rejected null subscription.");
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST, ERROR_MALFORMED_SUBSCRIPTION);
            return;
        }
        if (!acceptSubscription(subscription, request, response)) {
            return;
        }
        final S unsealed;
        try {
            unsealed = unsealSecrets(subscription);
        } catch (SubscriptionSecretsException e) {
            log.debug("Refused the secrets of a subscription: {}", e.getMessage());
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            return;
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(CONTENT_TYPE_SSE);
        response.setHeader("Cache-Control", "no-cache");
        response.flushBuffer();

        val asyncContext = request.startAsync();
        asyncContext.setTimeout(0);
        // The connection owns the monitor that serializes every write to the
        // response. The pump, the keep-alive frame, and the registry's shutdown
        // frame all write through it, so the shutdown write cannot interleave with a
        // pump or keep-alive write on the same non-thread-safe PrintWriter.
        val connection = new SseConnection(asyncContext);
        connectionRegistry.register(connection);
        scheduleConnectionExpiry(connection, tokenExpiresAt);

        try {
            pumpExecutor.submit(() -> pump(connection, unsealed, pdpId));
        } catch (RejectedExecutionException e) {
            log.warn(WARN_PUMP_REJECTED, pdpId, e.getMessage());
            connectionRegistry.unregister(connection);
            connection.complete();
        }
    }

    /**
     * Closes the stream when the authenticating credential expires. A JWT
     * authenticates the connection only once, but the stream is long-lived, so
     * without this the connection would keep delivering decisions past the
     * token's expiry. Mirrors the RSocket transport, which disposes the
     * connection at the same instant. Does nothing for credentials that do not
     * expire (basic auth, api key) or when the expiry is already past at setup.
     *
     * @param connection the SSE connection to close at expiry
     * @param expiresAt the credential expiry instant, or null when none
     */
    private void scheduleConnectionExpiry(SseConnection connection, @Nullable Instant expiresAt) {
        if (expiresAt == null || keepAliveScheduler == null) {
            return;
        }
        val delayMillis = Math.max(0L, Duration.between(Instant.now(), expiresAt).toMillis());
        try {
            val expiryTask = keepAliveScheduler.schedule(() -> closeExpired(connection), delayMillis,
                    TimeUnit.MILLISECONDS);
            connection.setExpiryTask(expiryTask);
        } catch (RejectedExecutionException e) {
            log.warn(WARN_EXPIRY_SCHEDULING_REJECTED, e.getMessage());
            closeExpired(connection);
        }
    }

    private void closeExpired(SseConnection connection) {
        connectionRegistry.unregister(connection);
        // Close the upstream stream so the parked pump wakes and releases the PDP
        // subscription, then complete the response. Mirrors the RSocket transport's
        // hard dispose at token expiry rather than waiting for the next keep-alive.
        connection.closeStream();
        connection.complete();
    }

    /**
     * Drives the SSE response from a SAPL {@link Stream} of decisions.
     * <p>
     * Backpressure is structural, not explicit: {@code openStream} returns
     * a {@code LatestSlotStream} whose producer overwrites the single slot
     * when the consumer lags. {@code awaitNext} therefore reads only the
     * most recent decision, and a slow client throttles the pump by
     * blocking on socket flush via TCP flow control. Old decisions are
     * dropped at the source slot rather than queued. The response buffer
     * is bounded by the container's configured response buffer plus the
     * kernel socket send buffer.
     */
    private void pump(SseConnection connection, S subscription, String pdpId) {
        ScheduledFuture<?> keepAliveTask = null;
        try (val stream = openStream(subscription, pdpId)) {
            connection.bindStream(stream);
            keepAliveTask = scheduleKeepAlive(connection, stream);
            try {
                while (!Thread.currentThread().isInterrupted() && processNextEvent(stream, connection, pdpId)) {
                    // The loop body is intentionally empty. processNextEvent drives one iteration.
                }
            } catch (Exception e) {
                log.debug("SSE stream terminated for pdpId={}: {}", pdpId, e.getMessage());
                val frame = eventFrame(indeterminate());
                if (frame != null) {
                    connection.write(frame);
                }
            }
        } catch (Exception e) {
            log.debug("SSE stream setup failed for pdpId={}: {}", pdpId, e.getMessage());
        } finally {
            // Cancel before teardown closes the response writer.
            if (keepAliveTask != null) {
                keepAliveTask.cancel(false);
            }
            teardown(connection);
        }
    }

    private void teardown(SseConnection connection) {
        connection.close();
        // Release the bound-stream reference. The stream is already closed by the
        // pump's try-with-resources, so this only clears the field for GC.
        connection.closeStream();
        connectionRegistry.unregister(connection);
        connection.complete();
    }

    /**
     * One iteration of the pump loop. Returns true when the loop should
     * continue, false when the stream has ended, the client has disconnected,
     * the pump was interrupted, or serialisation failed irrecoverably.
     */
    private boolean processNextEvent(Stream<D> stream, SseConnection connection, String pdpId) {
        final D decision;
        try {
            decision = stream.awaitNext();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (decision == null) {
            return false;
        }
        var frame = eventFrame(decision);
        if (frame == null) {
            // A decision that cannot be written, for example one holding a value nested too
            // deeply, is replaced by INDETERMINATE and the stream goes on, as on RSocket.
            unwritableDecisionLog.warn(WARN_DECISION_NOT_WRITTEN, pdpId);
            frame = eventFrame(indeterminate());
            if (frame == null) {
                return false;
            }
        }
        if (!connection.write(frame)) {
            log.debug("SSE stream client disconnected for pdpId={}", pdpId);
            return false;
        }
        return true;
    }

    @Nullable
    private ScheduledFuture<?> scheduleKeepAlive(SseConnection connection, Stream<D> stream) {
        if (keepAliveScheduler == null) {
            return null;
        }
        val periodMillis = keepAliveInterval.toMillis();
        // The scheduler thread only dispatches. The blocking write+flush runs on the
        // per-connection virtual-thread pump. A slow client that stalls the flush via
        // TCP flow control therefore parks a cheap virtual thread, never a thread of
        // the bounded keep-alive scheduler pool.
        return keepAliveScheduler.scheduleAtFixedRate(() -> dispatchKeepAlive(connection, stream), periodMillis,
                periodMillis, TimeUnit.MILLISECONDS);
    }

    private void dispatchKeepAlive(SseConnection connection, Stream<D> stream) {
        // Skip the tick while a prior keep-alive is still parked in a slow flush, so a
        // stalled client cannot pile up virtual threads on the write monitor.
        if (!connection.tryBeginKeepAlive()) {
            return;
        }
        try {
            pumpExecutor.execute(() -> {
                try {
                    sendKeepAlive(connection, stream);
                } finally {
                    connection.endKeepAlive();
                }
            });
        } catch (RejectedExecutionException e) {
            connection.endKeepAlive();
            log.debug("Keep-alive dispatch rejected. The pump executor is shutting down: {}", e.getMessage());
        }
    }

    private void sendKeepAlive(SseConnection connection, Stream<D> stream) {
        // A failed keep-alive means the connection is closed or the idle client is
        // gone. Close the stream to unblock the pump parked in awaitNext, whose
        // finally block then tears down this task.
        if (!connection.write(KEEP_ALIVE_FRAME)) {
            closeQuietly(stream);
        }
    }

    private void closeQuietly(Stream<D> stream) {
        try {
            stream.close();
        } catch (Exception e) {
            log.debug("Closing SSE stream after client disconnect failed: {}", e.getMessage());
        }
    }

    /**
     * Serialises a decision into an SSE {@code data:} frame, or returns null on a
     * Jackson serialization error so the pump can stop instead of re-attempting to
     * write subsequent events to a doomed stream.
     */
    @Nullable
    private String eventFrame(D value) {
        try {
            return "data:" + mapper.writeValueAsString(value) + "\n\n";
        } catch (JacksonException e) {
            log.debug("Failed to serialize SSE event: {}", e.getMessage());
            return null;
        }
    }
}
