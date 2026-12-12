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
package io.sapl.api.pdp;

import static io.sapl.api.model.ReservedIdentifiers.ACTION;
import static io.sapl.api.model.ReservedIdentifiers.ENVIRONMENT;
import static io.sapl.api.model.ReservedIdentifiers.RESOURCE;
import static io.sapl.api.model.ReservedIdentifiers.SUBJECT;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Secrets;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.shared.ValueKindNames;
import lombok.NonNull;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Represents an authorization subscription containing subject, action,
 * resource, and environment attributes for policy evaluation.
 * <p>
 * Each authorization subscription consists of:
 * <ul>
 * <li>a subject describing the entity which is requesting permission</li>
 * <li>an action describing for which activity the subject is requesting
 * permission</li>
 * <li>a resource describing or even containing the resource for which the
 * subject is requesting the permission to execute the action</li>
 * <li>an environment object describing additional contextual information from
 * the environment which may be required for evaluating the underlying
 * policies</li>
 * </ul>
 * <p>
 * Objects are marshaled using the Jackson ObjectMapper. If omitted, a default
 * mapper is used. A custom mapper can be supplied.
 */
public record AuthorizationSubscription(
        @NonNull Value subject,
        @NonNull Value action,
        @NonNull Value resource,
        @NonNull Value environment,
        @NonNull Secrets secrets) {

    private static final ObjectMapper DEFAULT_MAPPER = JsonMapper.builder().build();
    static final String ERROR_SECRETS_NOT_OBJECT = "The secrets must be a JSON object, but marshalled to %s.";
    private static final String SECRETS_KEY = "secrets";

    /**
     * Creates an AuthorizationSubscription from the plain object of named
     * secrets.
     *
     * @param subject the subject requesting access
     * @param action the action being requested
     * @param resource the resource being accessed
     * @param environment contextual environment data
     * @param secrets the named secrets for policy information points
     */
    public AuthorizationSubscription(@NonNull Value subject,
            @NonNull Value action,
            @NonNull Value resource,
            @NonNull Value environment,
            @NonNull ObjectValue secrets) {
        this(subject, action, resource, environment, new Secrets(secrets));
    }

    /**
     * Creates an AuthorizationSubscription with the given subject, action, and
     * resource. Environment defaults to UNDEFINED. Objects are marshaled using a
     * bare default JsonMapper.
     *
     * @param subject an object describing the subject
     * @param action an object describing the action
     * @param resource an object describing the resource
     * @return new AuthorizationSubscription
     */
    public static AuthorizationSubscription of(Object subject, Object action, Object resource) {
        return of(subject, action, resource, DEFAULT_MAPPER);
    }

    /**
     * Creates an AuthorizationSubscription with the given subject, action, and
     * resource. Environment defaults to UNDEFINED. Objects are marshaled using the
     * supplied ObjectMapper.
     *
     * @param subject an object describing the subject
     * @param action an object describing the action
     * @param resource an object describing the resource
     * @param mapper the ObjectMapper to be used for marshaling
     * @return new AuthorizationSubscription
     */
    public static AuthorizationSubscription of(Object subject, Object action, Object resource, ObjectMapper mapper) {
        return of(subject, action, resource, null, null, mapper);
    }

    /**
     * Creates an AuthorizationSubscription with all four attributes. Objects are
     * marshaled using a bare default JsonMapper.
     *
     * @param subject an object describing the subject
     * @param action an object describing the action
     * @param resource an object describing the resource
     * @param environment an object describing the environment (null becomes
     * UNDEFINED)
     * @return new AuthorizationSubscription
     */
    public static AuthorizationSubscription of(Object subject, Object action, Object resource, Object environment) {
        return of(subject, action, resource, environment, null, DEFAULT_MAPPER);
    }

    /**
     * Creates an AuthorizationSubscription with all four attributes. Objects are
     * marshaled using the supplied ObjectMapper.
     *
     * @param subject an object describing the subject
     * @param action an object describing the action
     * @param resource an object describing the resource
     * @param environment an object describing the environment (null becomes
     * UNDEFINED)
     * @param secrets an object holding the named secrets (null becomes no
     * secrets)
     * @param mapper the ObjectMapper to be used for marshaling
     * @return new AuthorizationSubscription
     * @throws IllegalArgumentException if the secrets are not marshalled to an
     * object
     */
    public static AuthorizationSubscription of(Object subject, Object action, Object resource, Object environment,
            Object secrets, ObjectMapper mapper) {
        return new AuthorizationSubscription(toValue(subject, mapper), toValue(action, mapper),
                toValue(resource, mapper), environment == null ? Value.UNDEFINED : toValue(environment, mapper),
                secrets == null ? Value.EMPTY_OBJECT : toObjectValue(secrets, mapper));
    }

    private static @NonNull ObjectValue toObjectValue(Object secrets, ObjectMapper mapper) {
        val value = toValue(secrets, mapper);
        if (value instanceof ObjectValue object) {
            return object;
        }
        // Fail fast: a malformed (non-object) secrets config is rejected, not silently
        // emptied. The secrets must be a JSON object.
        throw new IllegalArgumentException(ERROR_SECRETS_NOT_OBJECT.formatted(ValueKindNames.of(value)));
    }

    private static Value toValue(Object object, ObjectMapper mapper) {
        return switch (object) {
        case null              -> Value.UNDEFINED;
        case Value value       -> value;
        case JsonNode jsonNode -> ValueJsonMarshaller.fromJsonNode(jsonNode);
        default                -> ValueJsonMarshaller.fromJsonNode(mapper.valueToTree(object));
        };
    }

    @Override
    public String toString() {
        val asObject = ObjectValue.builder().put(SUBJECT, subject).put(ACTION, action).put(RESOURCE, resource);
        if (!(environment instanceof UndefinedValue)) {
            asObject.put(ENVIRONMENT, environment);
        }
        if (!secrets.isEmpty()) {
            asObject.put(SECRETS_KEY, secrets.redacted());
        }
        return asObject.build().toString();
    }
}
