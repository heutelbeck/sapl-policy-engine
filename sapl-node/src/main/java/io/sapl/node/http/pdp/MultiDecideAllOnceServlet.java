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

import static io.sapl.node.MultiSubscriptionLimits.DEFAULT_MAX_MULTI_SUBSCRIPTION_COUNT;
import static io.sapl.node.MultiSubscriptionLimits.exceededMessage;
import static io.sapl.node.MultiSubscriptionLimits.exceedsMaxCount;
import static io.sapl.node.MultiSubscriptionLimits.requirePositiveMax;
import static io.sapl.node.http.ProblemResponses.sendProblem;

import java.io.IOException;

import org.jspecify.annotations.NonNull;

import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.stream.Stream;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.node.auth.http.HttpAuthenticationException;
import io.sapl.node.http.RequestBodyTooLargeException;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.sapl.node.SubscriptionSecretsException;
import io.sapl.node.SubscriptionSecretsUnsealing;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bypass-Spring servlet for {@code POST /api/pdp/multi-decide-all-once}: a
 * single bundled {@link MultiAuthorizationDecision} for the supplied
 * multi-subscription. Built on the blocking PDP's
 * {@link Stream}-based {@code decideAll} with {@code awaitNext()} for the
 * first emission, then close.
 */
@Slf4j
public class MultiDecideAllOnceServlet extends AbstractBypassServlet {

    private static final String CONTENT_TYPE_JSON = "application/json";

    static final String ERROR_DECISION_EVALUATION_FAILED   = "Decision evaluation failed for multi-decide-all-once. Returning INDETERMINATE.";
    static final String ERROR_DECISION_SERIALIZATION       = "Failed to serialize decision for multi-decide-all-once. Returning INDETERMINATE.";
    static final String ERROR_MALFORMED_MULTI_SUBSCRIPTION = "Malformed multi-subscription.";

    private final MultiplexingBlockingPolicyDecisionPoint pdp;
    private final HttpAuthHandler                         authHandler;
    private final JsonMapper                              mapper;
    private final SubscriptionSecretsUnsealing            secretsUnsealing;
    private final int                                     maxMultiSubscriptionCount;

    /**
     * Creates a servlet with the default multi-subscription entry limit.
     *
     * @param pdp the blocking PDP
     * @param authHandler the HTTP authentication handler
     * @param mapper the JSON mapper
     * @param secretsUnsealing unseals the secrets of arriving subscriptions
     */
    public MultiDecideAllOnceServlet(MultiplexingBlockingPolicyDecisionPoint pdp,
            HttpAuthHandler authHandler,
            JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing) {
        this(pdp, authHandler, mapper, secretsUnsealing, DEFAULT_MAX_MULTI_SUBSCRIPTION_COUNT);
    }

    /**
     * Creates a servlet with a configured multi-subscription entry limit.
     *
     * @param pdp the blocking PDP
     * @param authHandler the HTTP authentication handler
     * @param mapper the JSON mapper
     * @param secretsUnsealing unseals the secrets of arriving subscriptions
     * @param maxMultiSubscriptionCount maximum entries accepted per
     * multi-subscription
     */
    public MultiDecideAllOnceServlet(MultiplexingBlockingPolicyDecisionPoint pdp,
            HttpAuthHandler authHandler,
            JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing,
            int maxMultiSubscriptionCount) {
        this.pdp                       = pdp;
        this.authHandler               = authHandler;
        this.mapper                    = mapper;
        this.secretsUnsealing          = secretsUnsealing;
        this.maxMultiSubscriptionCount = requirePositiveMax(maxMultiSubscriptionCount);
    }

    @Override
    protected void handlePost(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response)
            throws ServletException, IOException {
        final String pdpId;
        try {
            pdpId = authHandler.authenticate(request).pdpId();
        } catch (HttpAuthenticationException e) {
            log.debug("HTTP authentication failed: {}", e.getMessage());
            authHandler.challenge(request, response, e);
            sendProblem(request, response, HttpServletResponse.SC_UNAUTHORIZED,
                    HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED);
            return;
        }

        MultiAuthorizationSubscription subscription;
        try (val in = request.getInputStream()) {
            subscription = mapper.readValue(in, MultiAuthorizationSubscription.class);
        } catch (IOException | JacksonException e) {
            if (RequestBodyTooLargeException.isCausedBy(e)) {
                log.debug("Rejected oversized multi-subscription: {}", e.getMessage());
                sendProblem(request, response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                        ERROR_REQUEST_BODY_TOO_LARGE);
                return;
            }
            log.debug("Failed to parse multi-subscription: {}", e.getMessage());
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST, ERROR_MALFORMED_MULTI_SUBSCRIPTION);
            return;
        }
        if (subscription == null) {
            log.debug("Rejected null multi-subscription.");
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST, ERROR_MALFORMED_MULTI_SUBSCRIPTION);
            return;
        }
        if (exceedsMaxCount(subscription, maxMultiSubscriptionCount)) {
            log.debug("Rejected multi-subscription with {} entries. The maximum is {}.", subscription.size(),
                    maxMultiSubscriptionCount);
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST,
                    exceededMessage(subscription, maxMultiSubscriptionCount));
            return;
        }

        try {
            subscription = secretsUnsealing.unseal(subscription);
        } catch (SubscriptionSecretsException e) {
            log.debug("Refused the secrets of a subscription: {}", e.getMessage());
            sendProblem(request, response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage());
            return;
        }

        MultiAuthorizationDecision decision;
        try (val stream = pdp.decideAll(subscription, pdpId)) {
            decision = stream.awaitNext();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            decision = MultiAuthorizationDecision.indeterminate();
        } catch (Exception e) {
            // Fail closed: no raw 500 (stack leak). Return INDETERMINATE like the streaming
            // servlet.
            log.error(ERROR_DECISION_EVALUATION_FAILED, e);
            decision = MultiAuthorizationDecision.indeterminate();
        }
        if (decision == null) {
            decision = MultiAuthorizationDecision.indeterminate();
        }

        // Serialize first so the status code reflects the actual outcome.
        // Writing 200 then mapper.writeValue would leave the client with
        // "200 OK" plus a truncated body on a Jackson failure mid-write.
        byte[] body;
        try {
            body = mapper.writeValueAsBytes(decision);
        } catch (Exception e) {
            log.error(ERROR_DECISION_SERIALIZATION, e);
            body = mapper.writeValueAsBytes(MultiAuthorizationDecision.indeterminate());
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(CONTENT_TYPE_JSON);
        response.setContentLength(body.length);
        try (val out = response.getOutputStream()) {
            out.write(body);
        }
    }
}
