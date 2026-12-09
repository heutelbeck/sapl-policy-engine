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
package io.sapl.attributes.repository;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static io.sapl.api.model.ValueJsonMarshaller.MAX_DEPTH;
import static io.sapl.api.shared.NameValidator.requireValidName;

/**
 * The address of an attribute value in an attribute repository: the attribute
 * name, the entity or none, and the arguments. A {@code null} {@code entity}
 * denotes an environment attribute. Arguments are defensively copied at
 * construction. The entity and every argument are nested no deeper than
 * {@link ValueJsonMarshaller#MAX_DEPTH} levels of arrays and objects and hold
 * no error.
 * <p>
 * An address holds within a PDP id and does not name it. The PDP id stands
 * beside the address wherever a repository is asked: in a transaction, a
 * subscription, a read and a change it tells. Equal addresses of two PDP ids
 * are equal, and a value published under one PDP id is never observed under
 * another.
 * <p>
 * An {@link AttributeFinderInvocation} is projected onto an address with
 * {@link #fromInvocation(AttributeFinderInvocation)}. Neither its PDP id nor
 * its options (initial time out, poll interval, backoff, grace period, retries,
 * fresh) are part of the address. A repository holds attribute values and
 * does not fetch them, so these options have no meaning there.
 *
 * @param entity entity, or {@code null} for an environment attribute
 * @param name fully qualified attribute name
 * @param arguments attribute arguments (defensively copied)
 *
 * @since 5.0.0
 */
public record AttributeAddress(@Nullable Value entity, @NonNull String name, @NonNull List<Value> arguments) {

    static final String ERROR_ERROR_VALUE = "An error is no attribute value, so it can be neither the entity nor an argument of an address, nor be held in one.";
    static final String ERROR_NESTED_TOO_DEEPLY = "The entity and the arguments of an address must each be nested no deeper than %d levels of arrays and objects.";

    public AttributeAddress {
        requireValidName(name);
        if ((entity != null && isNestedTooDeeply(entity))
                || arguments.stream().anyMatch(AttributeAddress::isNestedTooDeeply)) {
            throw new IllegalArgumentException(ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH));
        }
        if ((entity != null && holdsError(entity)) || arguments.stream().anyMatch(AttributeAddress::holdsError)) {
            throw new IllegalArgumentException(ERROR_ERROR_VALUE);
        }
        arguments = List.copyOf(arguments);
    }

    /**
     * Projects an {@link AttributeFinderInvocation} onto an address by leaving
     * out its PDP id and its options.
     *
     * @param invocation the invocation to project
     * @return the corresponding address
     */
    public static AttributeAddress fromInvocation(@NonNull AttributeFinderInvocation invocation) {
        return new AttributeAddress(invocation.entity(), invocation.attributeName().full(), invocation.arguments());
    }

    /**
     * Tells whether the entity or an argument holds the character U+0000 in a
     * text or in the name of a member. PostgreSQL stores no such address.
     *
     * @return whether the address holds the character U+0000
     */
    boolean holdsNul() {
        return (entity != null && holdsNul(entity)) || arguments.stream().anyMatch(AttributeAddress::holdsNul);
    }

    static boolean holdsNul(Value value) {
        return switch (value) {
        case TextValue(var text) -> text.indexOf('\0') >= 0;
        case ArrayValue array    -> array.stream().anyMatch(AttributeAddress::holdsNul);
        case ObjectValue object  -> object.entrySet().stream()
                .anyMatch(member -> member.getKey().indexOf('\0') >= 0 || holdsNul(member.getValue()));
        default                  -> false;
        };
    }

    /**
     * Whether a value is nested deeper than {@link ValueJsonMarshaller#MAX_DEPTH}
     * levels of arrays and objects, the limit of a value on every wire. A value
     * that is neither an array nor an object is no level. The check stops at the
     * first level beyond the limit, so it is safe on a value of any depth and a
     * value that passes it is safe to walk.
     *
     * @param value the value
     * @return true if the value is nested deeper than the limit
     */
    static boolean isNestedTooDeeply(Value value) {
        return hasMoreLevelsThan(MAX_DEPTH, value);
    }

    private static boolean hasMoreLevelsThan(int levels, Value value) {
        return switch (value) {
        case ArrayValue array   -> levels == 0 || array.stream().anyMatch(item -> hasMoreLevelsThan(levels - 1, item));
        case ObjectValue object ->
            levels == 0 || object.values().stream().anyMatch(item -> hasMoreLevelsThan(levels - 1, item));
        default                 -> false;
        };
    }

    /**
     * Whether a value is an error or holds one in an array or an object. An
     * error is no attribute value, so it never reaches a repository.
     *
     * @param value the value
     * @return true if the value is or holds an error
     */
    static boolean holdsError(Value value) {
        return switch (value) {
        case ErrorValue ignored -> true;
        case ArrayValue array   -> array.stream().anyMatch(AttributeAddress::holdsError);
        case ObjectValue object -> object.values().stream().anyMatch(AttributeAddress::holdsError);
        default                 -> false;
        };
    }
}
