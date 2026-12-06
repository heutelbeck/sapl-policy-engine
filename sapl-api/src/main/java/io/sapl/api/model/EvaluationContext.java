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
package io.sapl.api.model;

import static io.sapl.api.model.ReservedIdentifiers.ACTION;
import static io.sapl.api.model.ReservedIdentifiers.ENVIRONMENT;
import static io.sapl.api.model.ReservedIdentifiers.RELATIVE_LOCATION;
import static io.sapl.api.model.ReservedIdentifiers.RELATIVE_VALUE;
import static io.sapl.api.model.ReservedIdentifiers.RESOURCE;
import static io.sapl.api.model.ReservedIdentifiers.SUBJECT;

import java.util.Map;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.pdp.AuthorizationSubscription;
import lombok.NonNull;
import lombok.val;

/**
 * What one evaluation of a policy document works with: the ids of the PDP, its
 * configuration and the authorization subscription, the subscription itself,
 * the function broker, the relative value and location, the attribute bindings
 * and the captured head values.
 *
 * @param pdpId the id of the PDP
 * @param configurationId the id of the PDP configuration
 * @param subscriptionId the id of the authorization subscription
 * @param authorizationSubscription the authorization subscription
 * @param functionBroker the function broker that evaluates function calls
 * @param relativeValue the relative value {@code @}
 * @param relativeLocation the relative location {@code #}
 * @param attributeBindings the attribute values the evaluation reads
 * @param capturedHeadValues the captured head values of the authorization
 * subscription
 */
public record EvaluationContext(
        @NonNull String pdpId,
        @NonNull String configurationId,
        @NonNull String subscriptionId,
        @NonNull AuthorizationSubscription authorizationSubscription,
        @NonNull FunctionBroker functionBroker,
        @NonNull Value relativeValue,
        @NonNull Value relativeLocation,
        @NonNull Map<AttributeFinderInvocation, AttributeBinding> attributeBindings,
        @NonNull CapturedHeadValues capturedHeadValues) {

    private static final CapturedHeadValues NO_CAPTURED_HEAD_VALUES = new CapturedHeadValues();

    /**
     * Convenience constructor without attribute bindings.
     * The attribute bindings default to an empty map so callers do not
     * need to pass them. The evaluation loop uses the
     * canonical constructor to pass populated attribute bindings.
     *
     * @param pdpId the id of the PDP
     * @param configurationId the id of the PDP configuration
     * @param subscriptionId the id of the authorization subscription
     * @param authorizationSubscription the authorization subscription
     * @param functionBroker the function broker that evaluates function calls
     * @param relativeValue the relative value {@code @}
     * @param relativeLocation the relative location {@code #}
     */
    public EvaluationContext(@NonNull String pdpId,
            @NonNull String configurationId,
            @NonNull String subscriptionId,
            @NonNull AuthorizationSubscription authorizationSubscription,
            @NonNull FunctionBroker functionBroker,
            @NonNull Value relativeValue,
            @NonNull Value relativeLocation) {
        this(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker, relativeValue,
                relativeLocation, Map.of(), NO_CAPTURED_HEAD_VALUES);
    }

    private EvaluationContext(String pdpId,
            String configurationId,
            String subscriptionId,
            AuthorizationSubscription authorizationSubscription,
            FunctionBroker functionBroker) {
        this(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker, Value.UNDEFINED,
                Value.UNDEFINED, Map.of(), NO_CAPTURED_HEAD_VALUES);
    }

    /**
     * Creates a context without relative value, relative location, attribute
     * bindings and captured head values.
     *
     * @param pdpId the id of the PDP
     * @param configurationId the id of the PDP configuration
     * @param subscriptionId the id of the authorization subscription
     * @param authorizationSubscription the authorization subscription
     * @param functionBroker the function broker that evaluates function calls
     * @return the context
     */
    public static EvaluationContext of(String pdpId, String configurationId, String subscriptionId,
            AuthorizationSubscription authorizationSubscription, FunctionBroker functionBroker) {
        return new EvaluationContext(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker);
    }

    /**
     * The subject of the authorization subscription.
     *
     * @return the subject
     */
    public Value subject() {
        return authorizationSubscription.subject();
    }

    /**
     * The action of the authorization subscription.
     *
     * @return the action
     */
    public Value action() {
        return authorizationSubscription.action();
    }

    /**
     * The resource of the authorization subscription.
     *
     * @return the resource
     */
    public Value resource() {
        return authorizationSubscription.resource();
    }

    /**
     * The environment of the authorization subscription.
     *
     * @return the environment
     */
    public Value environment() {
        return authorizationSubscription.environment();
    }

    /**
     * The value of a reserved identifier.
     *
     * @param identifier a reserved identifier
     * @return the value of the identifier, or undefined if it is not reserved
     */
    public Value get(String identifier) {
        return switch (identifier) {
        case SUBJECT           -> subject();
        case ACTION            -> action();
        case RESOURCE          -> resource();
        case ENVIRONMENT       -> environment();
        case RELATIVE_LOCATION -> relativeLocation;
        case RELATIVE_VALUE    -> relativeValue;
        default                -> Value.UNDEFINED;
        };
    }

    /**
     * Returns a new context with the given relative value and location.
     *
     * @param relativeValue the relative value {@code @}
     * @param relativeLocation the relative location {@code #}
     * @return a new context with the same request data and the supplied
     * relative value and location
     */
    public EvaluationContext withRelativeValue(Value relativeValue, Value relativeLocation) {
        return new EvaluationContext(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker,
                relativeValue, relativeLocation, attributeBindings, capturedHeadValues);
    }

    /**
     * Returns a new context with the given relative value and an undefined
     * relative location.
     *
     * @param relativeValue the relative value {@code @}
     * @return a new context with the same request data and the supplied
     * relative value
     */
    public EvaluationContext withRelativeValue(Value relativeValue) {
        return new EvaluationContext(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker,
                relativeValue, Value.UNDEFINED, attributeBindings, capturedHeadValues);
    }

    /**
     * Returns a new context with the given attribute bindings. Used by the
     * trigger loop between rounds: build a fresh map with the current
     * known attribute values, call this builder, hand the resulting
     * context to {@code evaluate(ctx)}.
     *
     * @param attributeBindings the attribute bindings to evaluate against
     * @return a new context with the same request data and the
     * supplied attribute bindings
     */
    public EvaluationContext withAttributeBindings(Map<AttributeFinderInvocation, AttributeBinding> attributeBindings) {
        return new EvaluationContext(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker,
                relativeValue, relativeLocation, attributeBindings, capturedHeadValues);
    }

    /**
     * Returns a new context with the given captured head values. Used by the
     * head value capture loop, which evaluates against the same attribute
     * bindings again after it has captured a value.
     *
     * @param capturedHeadValues the captured head values of the authorization
     * subscription
     * @return a new context with the same request data and attribute bindings
     * and the supplied captured head values
     */
    public EvaluationContext withCapturedHeadValues(CapturedHeadValues capturedHeadValues) {
        return new EvaluationContext(pdpId, configurationId, subscriptionId, authorizationSubscription, functionBroker,
                relativeValue, relativeLocation, attributeBindings, capturedHeadValues);
    }

    /**
     * @param key an attribute read
     * @return the value the attribute bindings hold for the read, or {@link Unbound} if
     * it holds none yet
     */
    public StreamResult lookup(AttributeFinderInvocation key) {
        val entry = attributeBindings.get(key);
        return entry == null ? Unbound.INSTANCE : entry.value();
    }
}
