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
package io.sapl.api.attributes;

import java.util.List;

import io.sapl.api.model.Value;
import io.sapl.api.shared.FullyQualifiedName;
import lombok.NonNull;
import lombok.val;

/**
 * The read of an attribute from a policy information point: which attribute,
 * of which entity, with which arguments, fetched how, on behalf of which PDP.
 * <p>
 * The name is an {@link FullyQualifiedName}, which is valid by construction.
 * Creating an invocation from one checks nothing, so an attribute compiled
 * once is read without checking its name again.
 *
 * @param pdpId the id of the PDP the attribute is read for
 * @param attributeName the fully qualified name of the attribute
 * @param entity the entity whose attribute is read, or null for an environment
 * attribute
 * @param arguments the values of the arguments, copied so that the
 * invocation does not change once created
 * @param options how the attribute is fetched
 * @param ctx what the policy information point may use besides the arguments
 */
public record AttributeFinderInvocation(
        @NonNull String pdpId,
        @NonNull FullyQualifiedName attributeName,
        Value entity,
        @NonNull List<Value> arguments,
        @NonNull AttributeOptions options,
        @NonNull AttributeAccessContext ctx) {

    static final String ERROR_ARGUMENT_NULL = "An argument of an attribute finder invocation must not be null.";

    /**
     * Copies the arguments. An invocation is a key the attribute broker shares
     * attribute subscriptions by, so it must not change once created.
     *
     * @throws IllegalArgumentException if an argument is null
     */
    public AttributeFinderInvocation {
        for (val argument : arguments) {
            if (argument == null) {
                throw new IllegalArgumentException(ERROR_ARGUMENT_NULL);
            }
        }
        arguments = List.copyOf(arguments);
    }

    /**
     * Creates the read of an attribute whose name is given as text. The text is
     * checked here.
     *
     * @param pdpId the id of the PDP the attribute is read for
     * @param attributeName the fully qualified name of the attribute
     * @param entity the entity whose attribute is read, or null for an
     * environment attribute
     * @param arguments the values of the arguments
     * @param options how the attribute is fetched
     * @param ctx what the policy information point may use besides the
     * arguments
     * @throws IllegalArgumentException if the name is no fully qualified name
     * of two segments
     */
    public AttributeFinderInvocation(@NonNull String pdpId,
            @NonNull String attributeName,
            Value entity,
            @NonNull List<Value> arguments,
            @NonNull AttributeOptions options,
            @NonNull AttributeAccessContext ctx) {
        this(pdpId, new FullyQualifiedName(attributeName), entity, arguments, options, ctx);
    }

    /**
     * Creates the read of an environment attribute whose name is given as text.
     * The text is checked here.
     *
     * @param pdpId the id of the PDP the attribute is read for
     * @param attributeName the fully qualified name of the attribute
     * @param arguments the values of the arguments
     * @param options how the attribute is fetched
     * @param ctx what the policy information point may use besides the
     * arguments
     * @throws IllegalArgumentException if the name is no fully qualified name
     * of two segments
     */
    public AttributeFinderInvocation(@NonNull String pdpId,
            @NonNull String attributeName,
            @NonNull List<Value> arguments,
            @NonNull AttributeOptions options,
            @NonNull AttributeAccessContext ctx) {
        this(pdpId, new FullyQualifiedName(attributeName), null, arguments, options, ctx);
    }

    /**
     * Checks if this invocation is for an environment attribute.
     * <p>
     * Environment attributes like {@code <time.now>} have no entity (entity is
     * null), while entity attributes like
     * {@code user.<pip.role>} have an entity value.
     *
     * @return true if entity is null (environment attribute), false otherwise
     */
    public boolean isEnvironmentAttributeInvocation() {
        return null == entity;
    }

}
