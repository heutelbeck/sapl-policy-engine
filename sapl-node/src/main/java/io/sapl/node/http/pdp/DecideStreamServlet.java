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

import io.sapl.node.SubscriptionSecretsException;
import io.sapl.node.SubscriptionSecretsUnsealing;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.stream.Stream;
import io.sapl.node.auth.http.HttpAuthHandler;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bypass-Spring servlet for {@code POST /api/pdp/decide}: server-sent-event
 * stream of {@link AuthorizationDecision} values for a single subscription.
 */
public final class DecideStreamServlet extends SseStreamServlet<AuthorizationSubscription, AuthorizationDecision> {

    private final MultiplexingBlockingPolicyDecisionPoint pdp;
    private final SubscriptionSecretsUnsealing            secretsUnsealing;

    /**
     * Creates the servlet.
     *
     * @param pdp the blocking PDP
     * @param authHandler the HTTP authentication handler
     * @param mapper the JSON mapper
     * @param secretsUnsealing unseals the secrets of arriving subscriptions
     * @param keepAliveInterval the SSE keep-alive interval
     * @param keepAliveScheduler scheduler for keep-alive frames
     * @param pumpExecutor executor for stream pumps
     * @param connectionRegistry registry for active SSE connections
     */
    public DecideStreamServlet(MultiplexingBlockingPolicyDecisionPoint pdp,
            HttpAuthHandler authHandler,
            JsonMapper mapper,
            SubscriptionSecretsUnsealing secretsUnsealing,
            Duration keepAliveInterval,
            ScheduledExecutorService keepAliveScheduler,
            ExecutorService pumpExecutor,
            SseConnectionRegistry connectionRegistry) {
        super(authHandler, mapper, keepAliveInterval, keepAliveScheduler, pumpExecutor, connectionRegistry);
        this.pdp              = pdp;
        this.secretsUnsealing = secretsUnsealing;
    }

    @Override
    protected Class<AuthorizationSubscription> subscriptionType() {
        return AuthorizationSubscription.class;
    }

    @Override
    protected AuthorizationSubscription unsealSecrets(AuthorizationSubscription subscription)
            throws SubscriptionSecretsException {
        return secretsUnsealing.unseal(subscription);
    }

    @Override
    protected Stream<AuthorizationDecision> openStream(AuthorizationSubscription subscription, String pdpId) {
        return pdp.decide(subscription, pdpId);
    }

    @Override
    protected AuthorizationDecision indeterminate() {
        return AuthorizationDecision.INDETERMINATE;
    }
}
