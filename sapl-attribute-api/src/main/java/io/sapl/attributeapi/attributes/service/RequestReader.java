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
package io.sapl.attributeapi.attributes.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeFilter.EntityCondition;
import io.sapl.attributes.repository.AttributeFilter.NameCondition;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.TimeToLive;
import lombok.val;

/**
 * Reads the JSON bodies of the requests of the Attribute API. A body is read
 * by the rules of the value model, so numbers keep every digit. A member that
 * a body does not know is rejected, so that a misspelt member is never
 * ignored.
 */
final class RequestReader {

    static final String ERROR_ARGUMENTS_LIMIT        = "A request may have at most %d arguments.";
    static final String ERROR_ARGUMENT_POSITION      = "The argument position '%s' must be a whole number of at least zero.";
    static final String ERROR_BODY_NOT_JSON          = "The body of the request is no JSON: %s";
    static final String ERROR_ENTITY_AND_ENVIRONMENT = "A filter selects either an entity or the environment, not both.";
    static final String ERROR_MISSING_MEMBER         = "The member '%s' is missing.";
    static final String ERROR_NAME_AND_LIBRARY       = "A filter selects either a name or a library, not both.";
    static final String ERROR_NOT_AN_ARRAY           = "The member '%s' must be an array.";
    static final String ERROR_NOT_AN_OBJECT          = "The %s must be an object.";
    static final String ERROR_NOT_A_BOOLEAN          = "The member '%s' must be true or false.";
    static final String ERROR_NOT_A_TEXT             = "The member '%s' must be a text.";
    static final String ERROR_NOT_A_WHOLE_NUMBER     = "The member '%s' must be a whole number from %d to %d.";
    static final String ERROR_UNKNOWN_MEMBER         = "The member '%s' is unknown here.";
    static final String ERROR_UNKNOWN_OPERATION      = "The operation '%s' is unknown. It is 'write' or 'delete'.";

    static final String ADDRESS_OBJECT = "address";
    static final String ARGUMENTS      = "arguments of the filter";
    static final String BODY           = "body of the request";
    static final String FILTER_OBJECT  = "filter";
    static final String OPERATION      = "operation";

    private static final String ADDRESSES_MEMBER      = "addresses";
    private static final String ARGUMENTS_MEMBER      = "arguments";
    private static final String ARGUMENT_COUNT_MEMBER = "argumentCount";
    private static final String ENTITY_MEMBER         = "entity";
    private static final String ENVIRONMENT_MEMBER    = "environment";
    private static final String FILTER_MEMBER         = "filter";
    private static final String LIBRARY_MEMBER        = "library";
    private static final String LIMIT_MEMBER          = "limit";
    private static final String NAME_MEMBER           = "name";
    private static final String OFFSET_MEMBER         = "offset";
    private static final String OPERATIONS_MEMBER     = "operations";
    private static final String OP_MEMBER             = "op";
    private static final String TTL_MEMBER            = "ttl";
    private static final String VALUE_MEMBER          = "value";

    private static final String WRITE  = "write";
    private static final String DELETE = "delete";

    private static final Set<String> ADDRESS_MEMBERS = Set.of(ENTITY_MEMBER, NAME_MEMBER, ARGUMENTS_MEMBER);
    private static final Set<String> COUNT_MEMBERS   = Set.of(FILTER_MEMBER);
    private static final Set<String> DELETE_MEMBERS  = Set.of(ADDRESSES_MEMBER);
    private static final Set<String> FILTER_MEMBERS  = Set.of(NAME_MEMBER, LIBRARY_MEMBER, ENTITY_MEMBER,
            ENVIRONMENT_MEMBER, ARGUMENTS_MEMBER, ARGUMENT_COUNT_MEMBER);
    private static final Set<String> LIST_MEMBERS    = Set.of(FILTER_MEMBER, LIMIT_MEMBER, OFFSET_MEMBER);
    private static final Set<String> REMOVE_MEMBERS  = Set.of(OP_MEMBER, ENTITY_MEMBER, NAME_MEMBER, ARGUMENTS_MEMBER);
    private static final Set<String> PUT_MEMBERS     = Set.of(OP_MEMBER, ENTITY_MEMBER, NAME_MEMBER, ARGUMENTS_MEMBER,
            VALUE_MEMBER, TTL_MEMBER);
    private static final Set<String> WRITE_MEMBERS   = Set.of(OPERATIONS_MEMBER);

    private static final Pattern POSITION = Pattern.compile("0|[1-9]\\d{0,9}");

    private final String pdpId;
    private final int    maxArguments;

    /**
     * @param pdpId the PDP id every address of the request belongs to
     * @param maxArguments how many arguments an address may have at most
     */
    RequestReader(String pdpId, int maxArguments) {
        this.pdpId        = pdpId;
        this.maxArguments = maxArguments;
    }

    /** A page of a list: how many values to skip and how many to list at most. */
    record Page(AttributeFilter filter, int offset, int limit) {}

    /** Reads the body of a read: one address. */
    AttributeAddress address(@Nullable String body) {
        val address = object(parse(body), BODY);
        allowOnly(address, ADDRESS_MEMBERS);
        return addressOf(address);
    }

    /** Reads the body of a write: operations that write or delete. */
    List<AttributeOperation> operations(@Nullable String body) {
        val request = object(parse(body), BODY);
        allowOnly(request, WRITE_MEMBERS);
        val operations = new ArrayList<AttributeOperation>();
        for (val operation : array(request, OPERATIONS_MEMBER)) {
            operations.add(operation(operation));
        }
        return operations;
    }

    /** Reads the body of a delete: the addresses whose values to remove. */
    List<AttributeOperation> removes(@Nullable String body) {
        val request = object(parse(body), BODY);
        allowOnly(request, DELETE_MEMBERS);
        val removes = new ArrayList<AttributeOperation>();
        for (val address : array(request, ADDRESSES_MEMBER)) {
            val object = object(address, ADDRESS_OBJECT);
            allowOnly(object, ADDRESS_MEMBERS);
            removes.add(new Remove(addressOf(object)));
        }
        return removes;
    }

    /** Reads the body of a list, which may be missing: a filter and a page. */
    Page page(@Nullable String body, int maxLimit) {
        val request = optionalObject(body);
        allowOnly(request, LIST_MEMBERS);
        return new Page(filterOf(request), (int) wholeNumber(request, OFFSET_MEMBER, 0, Integer.MAX_VALUE, 0),
                (int) wholeNumber(request, LIMIT_MEMBER, 1, maxLimit, maxLimit));
    }

    /** Reads the body of a count, which may be missing: a filter. */
    AttributeFilter filter(@Nullable String body) {
        val request = optionalObject(body);
        allowOnly(request, COUNT_MEMBERS);
        return filterOf(request);
    }

    private AttributeOperation operation(Value operation) {
        val object = object(operation, OPERATION);
        val op     = object.containsKey(OP_MEMBER) ? text(object, OP_MEMBER) : WRITE;
        switch (op) {
        case WRITE  -> {
            allowOnly(object, PUT_MEMBERS);
            return new Put(addressOf(object), required(object, VALUE_MEMBER), timeToLive(object));
        }
        case DELETE -> {
            allowOnly(object, REMOVE_MEMBERS);
            return new Remove(addressOf(object));
        }
        default     -> throw new IllegalArgumentException(ERROR_UNKNOWN_OPERATION.formatted(op));
        }
    }

    private AttributeAddress addressOf(ObjectValue address) {
        val name      = text(address, NAME_MEMBER);
        val entity    = address.get(ENTITY_MEMBER);
        val arguments = address.containsKey(ARGUMENTS_MEMBER) ? List.copyOf(array(address, ARGUMENTS_MEMBER))
                : List.<Value>of();
        if (arguments.size() > maxArguments) {
            throw new IllegalArgumentException(ERROR_ARGUMENTS_LIMIT.formatted(maxArguments));
        }
        return new AttributeAddress(entity, name, arguments, pdpId);
    }

    private static TimeToLive timeToLive(ObjectValue operation) {
        if (!operation.containsKey(TTL_MEMBER)) {
            return TimeToLive.UNLIMITED;
        }
        val seconds = wholeNumber(operation, TTL_MEMBER, 1, TimeToLive.Limited.MAX.toSeconds(), 0);
        return new TimeToLive.Limited(Duration.ofSeconds(seconds));
    }

    /**
     * Builds the filter in one step, so that the filter itself rejects
     * conditions that contradict each other, such as a name and a library.
     */
    private static AttributeFilter filterOf(ObjectValue request) {
        if (!request.containsKey(FILTER_MEMBER)) {
            return AttributeFilter.ALL;
        }
        val object = object(required(request, FILTER_MEMBER), FILTER_OBJECT);
        allowOnly(object, FILTER_MEMBERS);
        val arguments     = new TreeMap<Integer, Value>();
        val argumentCount = object.containsKey(ARGUMENT_COUNT_MEMBER)
                ? (int) wholeNumber(object, ARGUMENT_COUNT_MEMBER, 0, Integer.MAX_VALUE, 0)
                : null;
        if (object.containsKey(ARGUMENTS_MEMBER)) {
            for (val argument : object(required(object, ARGUMENTS_MEMBER), ARGUMENTS).entrySet()) {
                arguments.put(position(argument.getKey()), argument.getValue());
            }
        }
        return new AttributeFilter(nameCondition(object), entityCondition(object), arguments, argumentCount);
    }

    private static NameCondition nameCondition(ObjectValue filter) {
        if (filter.containsKey(NAME_MEMBER) && filter.containsKey(LIBRARY_MEMBER)) {
            throw new IllegalArgumentException(ERROR_NAME_AND_LIBRARY);
        }
        if (filter.containsKey(LIBRARY_MEMBER)) {
            return new NameCondition.InLibrary(text(filter, LIBRARY_MEMBER));
        }
        if (filter.containsKey(NAME_MEMBER)) {
            return new NameCondition.Exactly(text(filter, NAME_MEMBER));
        }
        return NameCondition.ANY;
    }

    private static EntityCondition entityCondition(ObjectValue object) {
        val entity      = object.get(ENTITY_MEMBER);
        val environment = object.get(ENVIRONMENT_MEMBER);
        if (entity != null && environment != null) {
            throw new IllegalArgumentException(ERROR_ENTITY_AND_ENVIRONMENT);
        }
        if (entity != null) {
            return new EntityCondition.EqualTo(entity);
        }
        if (environment == null) {
            return EntityCondition.ANY;
        }
        if (!(environment instanceof BooleanValue(var only))) {
            throw new IllegalArgumentException(ERROR_NOT_A_BOOLEAN.formatted(ENVIRONMENT_MEMBER));
        }
        return only ? EntityCondition.ENVIRONMENT : EntityCondition.ANY;
    }

    private static int position(String key) {
        if (!POSITION.matcher(key).matches() || Long.parseLong(key) > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(ERROR_ARGUMENT_POSITION.formatted(key));
        }
        return Integer.parseInt(key);
    }

    private static Value parse(@Nullable String body) {
        val parsed = ValueJsonMarshaller.json(body == null ? "" : body);
        if (parsed instanceof ErrorValue error) {
            throw new IllegalArgumentException(ERROR_BODY_NOT_JSON.formatted(error.message()));
        }
        return parsed;
    }

    private static ObjectValue optionalObject(@Nullable String body) {
        if (body == null || body.isBlank()) {
            return Value.EMPTY_OBJECT;
        }
        return object(parse(body), BODY);
    }

    private static ObjectValue object(Value value, String what) {
        if (value instanceof ObjectValue object) {
            return object;
        }
        throw new IllegalArgumentException(ERROR_NOT_AN_OBJECT.formatted(what));
    }

    private static void allowOnly(ObjectValue object, Set<String> members) {
        for (val member : object.keySet()) {
            if (!members.contains(member)) {
                throw new IllegalArgumentException(ERROR_UNKNOWN_MEMBER.formatted(member));
            }
        }
    }

    private static Value required(ObjectValue object, String member) {
        val value = object.get(member);
        if (value == null) {
            throw new IllegalArgumentException(ERROR_MISSING_MEMBER.formatted(member));
        }
        return value;
    }

    private static String text(ObjectValue object, String member) {
        if (required(object, member) instanceof TextValue(var text)) {
            return text;
        }
        throw new IllegalArgumentException(ERROR_NOT_A_TEXT.formatted(member));
    }

    private static ArrayValue array(ObjectValue object, String member) {
        if (required(object, member) instanceof ArrayValue array) {
            return array;
        }
        throw new IllegalArgumentException(ERROR_NOT_AN_ARRAY.formatted(member));
    }

    private static long wholeNumber(ObjectValue object, String member, long min, long max, long otherwise) {
        val value = object.get(member);
        if (value == null) {
            return otherwise;
        }
        if (value instanceof NumberValue(var number) && number.stripTrailingZeros().scale() <= 0
                && number.compareTo(BigDecimal.valueOf(min)) >= 0 && number.compareTo(BigDecimal.valueOf(max)) <= 0) {
            return number.longValueExact();
        }
        throw new IllegalArgumentException(ERROR_NOT_A_WHOLE_NUMBER.formatted(member, min, max));
    }
}
