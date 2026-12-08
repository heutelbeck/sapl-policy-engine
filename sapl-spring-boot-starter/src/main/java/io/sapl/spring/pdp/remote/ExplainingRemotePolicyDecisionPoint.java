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

import static io.sapl.spring.pdp.remote.RemotePDPAutoConfiguration.ERROR_SECRETS_WITHOUT_SEAL_TO;

import java.util.function.Supplier;

import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.pdp.remote.UnsealedSubscriptionSecretsException;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The remote PDP of the starter. Explains a refusal of the client in the
 * properties of the starter, so the application sees which property to set
 * instead of a method of the client.
 *
 * @param client the remote PDP client
 */
record ExplainingRemotePolicyDecisionPoint(ReactivePolicyDecisionPoint client)
        implements ReactivePolicyDecisionPoint, AutoCloseable {

    @Override
    public Flux<AuthorizationDecision> decide(AuthorizationSubscription authorizationSubscription, String pdpId) {
        return explained(() -> client.decide(authorizationSubscription, pdpId));
    }

    @Override
    public Mono<AuthorizationDecision> decideOnce(AuthorizationSubscription authorizationSubscription, String pdpId) {
        return explained(() -> client.decideOnce(authorizationSubscription, pdpId));
    }

    @Override
    public Flux<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription multiSubscription,
            String pdpId) {
        return explained(() -> client.decide(multiSubscription, pdpId));
    }

    @Override
    public Flux<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription multiSubscription, String pdpId) {
        return explained(() -> client.decideAll(multiSubscription, pdpId));
    }

    @Override
    public void close() throws Exception {
        if (client instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }

    private static <T> T explained(Supplier<T> call) {
        try {
            return call.get();
        } catch (UnsealedSubscriptionSecretsException refusal) {
            throw new IllegalStateException(ERROR_SECRETS_WITHOUT_SEAL_TO, refusal);
        }
    }
}
