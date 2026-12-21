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
import static jakarta.servlet.http.HttpServletResponse.SC_BAD_REQUEST;
import static jakarta.servlet.http.HttpServletResponse.SC_OK;
import static jakarta.servlet.http.HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE;
import static jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;

import java.io.IOException;
import java.time.Duration;

import org.jspecify.annotations.NonNull;

import tools.jackson.core.JacksonException;

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.node.http.RequestBodyTooLargeException;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.sapl.node.SubscriptionSecretsException;
import io.sapl.node.SubscriptionSecretsUnsealing;
import io.sapl.util.RateLimitedLogger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bypass-Spring servlet for {@code POST /api/pdp/decide-once}. Reads an
 * {@link AuthorizationSubscription} as JSON, calls the blocking PDP directly,
 * and writes the {@link AuthorizationDecision} as JSON. Authentication is
 * delegated to {@link HttpAuthHandler} which caches results.
 */
@Slf4j
@RequiredArgsConstructor
public class DecideOnceServlet extends AbstractBypassServlet {

    private static final String CONTENT_TYPE_JSON = "application/json";

    static final String ERROR_DECISION_EVALUATION_FAILED = "Decision evaluation failed for decide-once. Returning INDETERMINATE.";
    static final String ERROR_DECISION_SERIALIZATION     = "Failed to serialize decision for decide-once. Returning INDETERMINATE.";
    static final String ERROR_MALFORMED_SUBSCRIPTION     = "Malformed authorization subscription.";
    static final String WARN_DECIDE_ONCE_OVERFLOWED      = "Deciding once for pdpId={} overflowed the stack. A value nested too deeply by a PIP or a function is the most likely cause. Returning INDETERMINATE.";

    private static final RateLimitedLogger overflowLog = new RateLimitedLogger(log, Duration.ofSeconds(10));

    private final MultiplexingBlockingPolicyDecisionPoint pdp;
    private final HttpAuthHandler                         authHandler;
    private final JsonMapper                              mapper;
    private final SubscriptionSecretsUnsealing            secretsUnsealing;

    @Override
    protected void handlePost(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response)
            throws ServletException, IOException {
        final String pdpId;
        try {
            pdpId = authHandler.authenticate(request).pdpId();
        } catch (HttpAuthenticationException e) {
            log.debug("HTTP authentication failed: {}", e.getMessage());
            authHandler.challenge(request, response, e);
            sendProblem(request, response, SC_UNAUTHORIZED, HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED);
            return;
        }

        AuthorizationSubscription subscription;
        try (val in = request.getInputStream()) {
            subscription = mapper.readValue(in, AuthorizationSubscription.class);
        } catch (IOException | JacksonException e) {
            if (RequestBodyTooLargeException.isCausedBy(e)) {
                log.debug("Rejected oversized authorization subscription: {}", e.getMessage());
                sendProblem(request, response, SC_REQUEST_ENTITY_TOO_LARGE, ERROR_REQUEST_BODY_TOO_LARGE);
                return;
            }
            log.debug("Failed to parse authorization subscription: {}", e.getMessage());
            sendProblem(request, response, SC_BAD_REQUEST, ERROR_MALFORMED_SUBSCRIPTION);
            return;
        }

        if (subscription == null) {
            sendProblem(request, response, SC_BAD_REQUEST, ERROR_MALFORMED_SUBSCRIPTION);
            return;
        }

        try {
            subscription = secretsUnsealing.unseal(subscription);
        } catch (SubscriptionSecretsException e) {
            log.debug("Refused the secrets of a subscription: {}", e.getMessage());
            sendProblem(request, response, SC_BAD_REQUEST, e.getMessage());
            return;
        }

        AuthorizationDecision decision;
        try {
            decision = pdp.decideOnce(subscription, pdpId);
        } catch (Exception e) {
            // Fail closed: no raw 500 (stack leak). Return INDETERMINATE like the streaming
            // servlet.
            log.error(ERROR_DECISION_EVALUATION_FAILED, e);
            decision = AuthorizationDecision.INDETERMINATE;
        } catch (StackOverflowError e) {
            // The stack has unwound, so the request is answered like any other failure.
            overflowLog.warn(WARN_DECIDE_ONCE_OVERFLOWED, pdpId);
            decision = AuthorizationDecision.INDETERMINATE;
        }
        // Serialize first so the status code reflects the actual outcome.
        // Writing 200 then mapper.writeValue would leave the client with
        // "200 OK" plus a truncated body on a Jackson failure mid-write.
        byte[] body;
        try {
            body = mapper.writeValueAsBytes(decision);
        } catch (Exception e) {
            log.error(ERROR_DECISION_SERIALIZATION, e);
            body = mapper.writeValueAsBytes(AuthorizationDecision.INDETERMINATE);
        }
        response.setStatus(SC_OK);
        response.setContentType(CONTENT_TYPE_JSON);
        response.setContentLength(body.length);
        try (val out = response.getOutputStream()) {
            out.write(body);
        }
    }
}
