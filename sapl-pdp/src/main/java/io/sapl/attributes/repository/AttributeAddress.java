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
import io.sapl.pdp.configuration.source.PdpIdValidator;
import lombok.NonNull;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;

import static io.sapl.api.model.ValueJsonMarshaller.MAX_DEPTH;
import static io.sapl.api.pdp.StreamingPolicyDecisionPoint.DEFAULT_PDP_ID;
import static io.sapl.api.shared.NameValidator.requireValidName;
import static io.sapl.pdp.configuration.source.PdpIdValidator.MAX_PDP_ID_LENGTH;
import static io.sapl.pdp.configuration.source.PdpIdValidator.isValidPdpId;

/**
 * The address of an attribute value in an attribute repository. An address is
 * always complete: the attribute name, the entity or none, the arguments and
 * the PDP id. It is an {@link AttributeFinderInvocation} without its options.
 * A {@code null} {@code entity} denotes an environment attribute. Arguments are
 * defensively copied at construction. The entity and every argument are nested
 * no deeper than {@link ValueJsonMarshaller#MAX_DEPTH} levels of arrays and
 * objects and hold no error.
 * <p>
 * The {@code pdpId} partitions the addresses, so a value published for one PDP
 * id is never observed under another. It follows the rules of the PDP ids of
 * the configuration, so a repository may use it in the names of its keys.
 * Publishers that do not partition by PDP
 * id may use the {@code (entity, name, arguments)} constructor, which targets
 * the default PDP id.
 * <p>
 * An {@link AttributeFinderInvocation} is projected onto an address with
 * {@link #fromInvocation(AttributeFinderInvocation)}. The options of an
 * invocation (initial time out, poll interval, backoff, grace period, retries,
 * fresh) are not part of the address. A repository holds attribute values and
 * does not fetch them, so these options have no meaning there.
 *
 * @param entity entity, or {@code null} for an environment attribute
 * @param name fully qualified attribute name
 * @param arguments attribute arguments (defensively copied)
 * @param pdpId PDP id the address belongs to
 *
 * @since 5.0.0
 */
public record AttributeAddress(
        @Nullable Value entity,
        @NonNull String name,
        @NonNull List<Value> arguments,
        @NonNull String pdpId) {

    static final String ERROR_ERROR_VALUE = "An error is no attribute value, so it can be neither the entity nor an argument of an address, nor be held in one.";
    static final String ERROR_INVALID_PDP_ID = "A PDP id must have 1 to %d characters, each a letter, a digit, a dot, a hyphen or an underscore.";
    static final String ERROR_NESTED_TOO_DEEPLY = "The entity and the arguments of an address must each be nested no deeper than %d levels of arrays and objects.";
    static final String ERROR_SEVERAL_PDP_IDS = "All addresses must belong to one PDP id.";

    public AttributeAddress {
        requireValidName(name);
        if ((entity != null && isNestedTooDeeply(entity))
                || arguments.stream().anyMatch(AttributeAddress::isNestedTooDeeply)) {
            throw new IllegalArgumentException(ERROR_NESTED_TOO_DEEPLY.formatted(MAX_DEPTH));
        }
        if ((entity != null && holdsError(entity)) || arguments.stream().anyMatch(AttributeAddress::holdsError)) {
            throw new IllegalArgumentException(ERROR_ERROR_VALUE);
        }
        requireValidPdpId(pdpId);
        arguments = List.copyOf(arguments);
    }

    /**
     * Refuses a PDP id that no attribute repository can hold, before it reaches
     * one.
     *
     * @param pdpId a PDP id
     * @return the PDP id
     * @throws IllegalArgumentException if the PDP id is empty, longer than
     * {@link PdpIdValidator#MAX_PDP_ID_LENGTH}
     * or holds a character other than a letter, a digit, a dot, a hyphen or an
     * underscore
     */
    public static String requireValidPdpId(@NonNull String pdpId) {
        if (!isValidPdpId(pdpId)) {
            throw new IllegalArgumentException(ERROR_INVALID_PDP_ID.formatted(MAX_PDP_ID_LENGTH));
        }
        return pdpId;
    }

    /**
     * Convenience for publishers that use one PDP id: targets the default PDP id.
     *
     * @param entity entity, or {@code null} for an environment attribute
     * @param name fully qualified attribute name
     * @param arguments attribute arguments (defensively copied)
     */
    public AttributeAddress(@Nullable Value entity, @NonNull String name, @NonNull List<Value> arguments) {
        this(entity, name, arguments, DEFAULT_PDP_ID);
    }

    /**
     * Projects an {@link AttributeFinderInvocation} onto an address by leaving
     * out its options and keeping its PDP id.
     *
     * @param invocation the invocation to project
     * @return the corresponding address
     */
    public static AttributeAddress fromInvocation(@NonNull AttributeFinderInvocation invocation) {
        return new AttributeAddress(invocation.entity(), invocation.attributeName().full(), invocation.arguments(),
                invocation.pdpId());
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

    /**
     * The PDP id that all of the given addresses belong to.
     *
     * @param addresses the addresses
     * @return their PDP id, or {@code null} if there is no address
     * @throws IllegalArgumentException if they belong to several PDP ids
     */
    public static @Nullable String pdpIdOf(@NonNull Collection<AttributeAddress> addresses) {
        String pdpId = null;
        for (val address : addresses) {
            if (pdpId == null) {
                pdpId = address.pdpId();
            } else if (!pdpId.equals(address.pdpId())) {
                throw new IllegalArgumentException(ERROR_SEVERAL_PDP_IDS);
            }
        }
        return pdpId;
    }
}
