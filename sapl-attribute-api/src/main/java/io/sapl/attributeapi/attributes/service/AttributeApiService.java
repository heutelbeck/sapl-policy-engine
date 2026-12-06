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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributeapi.attributes.dto.AttributeBatchChange;
import io.sapl.attributeapi.attributes.dto.AttributePublishRequest;
import io.sapl.attributeapi.auth.AttributeApiSecurityProperties;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue.Absent;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Applied;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.TimeToLive;
import io.sapl.attributes.repository.Transaction;
import lombok.val;
import tools.jackson.databind.JsonNode;

/**
 * The layer between the HTTP controller and the attribute repository. Checks
 * the requests, publishes changes as transactions of the PDP id of the caller
 * and reads through the reader of the repository.
 */
@Service
@ConditionalOnProperty(name = "io.sapl.attribute-api.enabled", havingValue = "true")
@EnableConfigurationProperties(AttributeApiSecurityProperties.class)
public class AttributeApiService {

    static final String ERROR_ARGUMENTS_LIMIT    = "A request may have at most %d arguments.";
    static final String ERROR_LIMIT_NOT_POSITIVE = "The limit must be at least one.";
    static final String ERROR_LIMIT_TOO_HIGH     = "The limit may be at most %d.";
    static final String ERROR_MISSING_NAME       = "Every change of a batch needs an attribute name.";
    static final String ERROR_MISSING_OPERATION  = "Every change of a batch needs an operation.";
    static final String ERROR_MISSING_VALUE      = "A value to put is missing.";
    static final String ERROR_NOT_READABLE       = "The attribute repository cannot be read.";
    static final String ERROR_OFFSET_NEGATIVE    = "The offset must not be negative.";
    static final String ERROR_PUBLISH_FAILED     = "The attribute repository failed to tell the result of a change.";
    static final String ERROR_REJECTED           = "The attribute repository did not accept the change, because of %s.";

    /**
     * How long a request waits for a change to take effect before it answers
     * that the change is pending.
     */
    static final Duration PUBLISH_WAIT = Duration.ofSeconds(10);

    private static final String NAME_FIELD      = "name";
    private static final String ENTITY_FIELD    = "entity";
    private static final String ARGUMENTS_FIELD = "arguments";
    private static final String VALUE_FIELD     = "value";

    private final AttributeRepository            repository;
    private final AttributeApiSecurityProperties properties;
    private final Duration                       publishWait;

    /**
     * @param repository the attribute repository of the application
     * @param properties the limits of a request and the default PDP id
     */
    @Autowired
    public AttributeApiService(AttributeRepository repository, AttributeApiSecurityProperties properties) {
        this(repository, properties, PUBLISH_WAIT);
    }

    /**
     * @param publishWait how long a request waits for a change to take effect
     */
    AttributeApiService(AttributeRepository repository,
            AttributeApiSecurityProperties properties,
            Duration publishWait) {
        this.repository  = repository;
        this.properties  = properties;
        this.publishWait = publishWait;
    }

    /** Whether a change took effect, or is accepted and still waits. */
    public enum Outcome {
        /** The change took effect. */
        APPLIED,
        /** The change is accepted and takes effect once the database can be reached. */
        PENDING
    }

    /**
     * Puts a value at an address. A missing time to live, or one not longer
     * than zero, does not limit it.
     *
     * @param entity the entity, or {@code null} for an environment attribute
     * @param name the fully qualified attribute name
     * @param arguments the arguments as JSON, or as text if they are no JSON
     * @param request the value and the time to live in seconds
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @return whether the change took effect or is pending
     * @throws IllegalArgumentException if the request is invalid
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the change
     */
    public Outcome publish(@Nullable String entity, String name, @Nullable List<String> arguments,
            AttributePublishRequest request, @Nullable String pdpId) {
        val address = address(entity, name, arguments, pdpId);
        return publish(Transaction.of(put(address, request.value(), request.ttl())));
    }

    /**
     * Removes the value at an address. Removing where there is no value
     * changes nothing and is no error.
     *
     * @param entity the entity, or {@code null} for an environment attribute
     * @param name the fully qualified attribute name
     * @param arguments the arguments as JSON, or as text if they are no JSON
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @return whether the change took effect or is pending
     * @throws IllegalArgumentException if the request is invalid
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the change
     */
    public Outcome delete(@Nullable String entity, String name, @Nullable List<String> arguments,
            @Nullable String pdpId) {
        return publish(Transaction.of(new Remove(address(entity, name, arguments, pdpId))));
    }

    /**
     * Applies several changes as one transaction: all of them take effect, or
     * none.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param changes the changes
     * @return whether the changes took effect or are pending
     * @throws IllegalArgumentException if a change is invalid
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the changes
     */
    public Outcome patchBatchChange(@Nullable String pdpId, List<AttributeBatchChange> changes) {
        val operations = new ArrayList<AttributeOperation>();
        for (val change : changes) {
            operations.add(operation(change, resolvePdpId(pdpId)));
        }
        return publish(Transaction.of(operations.toArray(AttributeOperation[]::new)));
    }

    /**
     * Reads the value at an address.
     *
     * @param entity the entity, or {@code null} for an environment attribute
     * @param name the fully qualified attribute name
     * @param arguments the arguments as JSON, or as text if they are no JSON
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @return the value as JSON
     * @throws IllegalArgumentException if the request is invalid
     * @throws NoSuchElementException if there is no value at the address
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public JsonNode get(@Nullable String entity, String name, @Nullable List<String> arguments,
            @Nullable String pdpId) {
        return switch (reader().get(address(entity, name, arguments, pdpId))) {
        case Present(var value)      -> ValueJsonMarshaller.toJsonNodeLenient(value);
        case Absent ignored          -> throw new NoSuchElementException();
        case Unavailable(var reason) -> throw new AttributeRepositoryUnavailableException(reason.message());
        };
    }

    /**
     * Lists one page of the values of the PDP id of the caller, each with its
     * address. The repository decides the order, which stays the same while
     * the values do not change.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param limit how many values to list at most, or {@code null} for the
     * configured most
     * @param offset how many values to skip, or {@code null} for none
     * @return entity, name, arguments and value of each listed attribute
     * @throws IllegalArgumentException if the limit or the offset is invalid
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public List<JsonNode> getAll(@Nullable String pdpId, @Nullable Integer limit, @Nullable Integer offset) {
        if (limit != null && limit <= 0) {
            throw new IllegalArgumentException(ERROR_LIMIT_NOT_POSITIVE);
        }
        if (limit != null && limit > properties.getMaxLimit()) {
            throw new IllegalArgumentException(ERROR_LIMIT_TOO_HIGH.formatted(properties.getMaxLimit()));
        }
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException(ERROR_OFFSET_NEGATIVE);
        }
        val page   = reader().list(resolvePdpId(pdpId), AttributeFilter.ALL, offset == null ? 0 : offset,
                limit == null ? properties.getMaxLimit() : limit);
        val listed = new ArrayList<JsonNode>();
        page.forEach((address, value) -> listed.add(toJsonNode(address, value)));
        return listed;
    }

    /**
     * Counts the values of the PDP id of the caller.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @return the number of values
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public long count(@Nullable String pdpId) {
        return reader().count(resolvePdpId(pdpId), AttributeFilter.ALL);
    }

    /**
     * Publishes a transaction and waits a bounded time for its result.
     *
     * @return applied, or pending if the result did not arrive in time
     * @throws AttributeRepositoryUnavailableException if the repository
     * rejects the transaction
     */
    private Outcome publish(Transaction transaction) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(transaction, result::complete);
        final PublishResult told;
        try {
            told = result.get(publishWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return Outcome.PENDING;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Outcome.PENDING;
        } catch (ExecutionException e) {
            throw new IllegalStateException(ERROR_PUBLISH_FAILED, e);
        }
        return switch (told) {
        case Applied ignored      -> Outcome.APPLIED;
        case Rejected(var reason) ->
            throw new AttributeRepositoryUnavailableException(ERROR_REJECTED.formatted(reason));
        };
    }

    private AttributeRepositoryReader reader() {
        if (repository instanceof AttributeRepositoryReader reader) {
            return reader;
        }
        throw new AttributeRepositoryUnavailableException(ERROR_NOT_READABLE);
    }

    private AttributeOperation operation(AttributeBatchChange change, String pdpId) {
        if (change.op() == null) {
            throw new IllegalArgumentException(ERROR_MISSING_OPERATION);
        }
        if (change.name() == null) {
            throw new IllegalArgumentException(ERROR_MISSING_NAME);
        }
        val entity    = change.entity() == null ? null : ValueJsonMarshaller.fromJsonNode(change.entity());
        val arguments = change.arguments() == null ? List.<Value>of()
                : change.arguments().stream().map(ValueJsonMarshaller::fromJsonNode).toList();
        requireArgumentsLimit(arguments);
        val address = new AttributeAddress(entity, change.name(), arguments, pdpId);
        return switch (change.op()) {
        case PUT    -> put(address, change.value(), change.ttl());
        case DELETE -> new Remove(address);
        };
    }

    private static Put put(AttributeAddress address, @Nullable JsonNode value, @Nullable Long ttl) {
        if (value == null) {
            throw new IllegalArgumentException(ERROR_MISSING_VALUE);
        }
        final TimeToLive timeToLive;
        if (ttl == null || ttl <= 0) {
            timeToLive = TimeToLive.UNLIMITED;
        } else {
            timeToLive = new TimeToLive.Limited(Duration.ofSeconds(ttl));
        }
        return new Put(address, ValueJsonMarshaller.fromJsonNode(value), timeToLive);
    }

    private AttributeAddress address(@Nullable String entity, String name, @Nullable List<String> arguments,
            @Nullable String pdpId) {
        val argumentValues = arguments == null ? List.<Value>of()
                : arguments.stream().map(AttributeApiService::fromString).toList();
        requireArgumentsLimit(argumentValues);
        val entityValue = entity != null && !entity.isBlank() ? Value.of(entity) : null;
        return new AttributeAddress(entityValue, name, argumentValues, resolvePdpId(pdpId));
    }

    private void requireArgumentsLimit(List<Value> arguments) {
        if (arguments.size() > properties.getMaxArguments()) {
            throw new IllegalArgumentException(ERROR_ARGUMENTS_LIMIT.formatted(properties.getMaxArguments()));
        }
    }

    private String resolvePdpId(@Nullable String pdpId) {
        return pdpId == null || pdpId.isBlank() ? properties.getDefaultPdpId() : pdpId;
    }

    /** A query parameter as JSON, or as text if it is no JSON. */
    private static Value fromString(String data) {
        val parsed = ValueJsonMarshaller.json(data);
        return parsed instanceof ErrorValue ? Value.of(data) : parsed;
    }

    private static JsonNode toJsonNode(AttributeAddress address, Value value) {
        val entity = address.entity() != null ? address.entity() : Value.NULL;
        val object = ObjectValue.builder().put(ENTITY_FIELD, entity).put(NAME_FIELD, Value.of(address.name()))
                .put(ARGUMENTS_FIELD, Value.ofArray(address.arguments())).put(VALUE_FIELD, value).build();
        return ValueJsonMarshaller.toJsonNodeLenient(object);
    }
}
