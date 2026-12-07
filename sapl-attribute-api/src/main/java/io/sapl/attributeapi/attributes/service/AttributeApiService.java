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

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributeapi.auth.AttributeApiSecurityProperties;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue.Absent;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Applied;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.Transaction;
import lombok.val;
import tools.jackson.databind.JsonNode;

import static io.sapl.attributes.repository.PublishResult.Reason.REFUSED;
import static io.sapl.attributes.repository.PublishResult.Reason.TOO_LARGE;

/**
 * The layer between the HTTP controller and the attribute repository. Checks
 * the requests, publishes changes as transactions of the PDP id of the caller
 * and reads through the reader of the repository.
 */
@Service
@EnableConfigurationProperties(AttributeApiSecurityProperties.class)
@ConditionalOnProperty(name = "io.sapl.attribute-api.enabled", havingValue = "true")
public class AttributeApiService {

    static final String ERROR_NOT_READABLE   = "The attribute repository cannot be read.";
    static final String ERROR_PUBLISH_FAILED = "The attribute repository failed to tell the result of a change.";
    static final String ERROR_REFUSED        = "The database of the attribute repository refuses the change for its data.";
    static final String ERROR_REJECTED       = "The attribute repository did not accept the change, because of %s.";
    static final String ERROR_TOO_LARGE      = "The change is too large for the attribute repository to store.";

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
     * Reads the value at an address.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param body the address: {@code name}, and {@code entity} and
     * {@code arguments} if it has them
     * @return the value as JSON
     * @throws IllegalArgumentException if the request is invalid
     * @throws NoSuchElementException if there is no value at the address
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public JsonNode read(@Nullable String pdpId, String body) {
        return switch (reader().get(requestReader(pdpId).address(body))) {
        case Present(var value)      -> ValueJsonMarshaller.toJsonNodeLenient(value);
        case Absent ignored          -> throw new NoSuchElementException();
        case Unavailable(var reason) -> throw new AttributeRepositoryUnavailableException(reason.message());
        };
    }

    /**
     * Writes and deletes values in one transaction: all operations take
     * effect, or none.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param body the {@code operations}, each an address with a {@code value}
     * and an optional {@code ttl} in seconds, or with {@code "op":"delete"}
     * @return whether the operations took effect or are pending
     * @throws IllegalArgumentException if the request is invalid
     * @throws TransactionTooLargeException if the repository can never store
     * the operations
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the operations now
     */
    public Outcome write(@Nullable String pdpId, String body) {
        return publish(requestReader(pdpId).operations(body));
    }

    /**
     * Removes the values at addresses in one transaction. Removing where there
     * is no value changes nothing and is no error.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param body the {@code addresses}
     * @return whether the removals took effect or are pending
     * @throws IllegalArgumentException if the request is invalid
     * @throws TransactionTooLargeException if the repository can never store
     * the removals
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the removals now
     */
    public Outcome delete(@Nullable String pdpId, String body) {
        return publish(requestReader(pdpId).removes(body));
    }

    /**
     * Lists one page of the values a filter selects, each with its address.
     * The repository decides the order, which stays the same while the values
     * do not change.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param body an optional {@code filter}, {@code limit} and
     * {@code offset}, or {@code null} for the first page of all values
     * @return the address and the value of each listed attribute
     * @throws IllegalArgumentException if the request is invalid
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public List<JsonNode> list(@Nullable String pdpId, @Nullable String body) {
        val page   = requestReader(pdpId).page(body, properties.getMaxLimit());
        val listed = new ArrayList<JsonNode>();
        reader().list(resolvePdpId(pdpId), page.filter(), page.offset(), page.limit())
                .forEach((address, value) -> listed.add(toJsonNode(address, value)));
        return listed;
    }

    /**
     * Counts the values a filter selects.
     *
     * @param pdpId the PDP id of the caller, or {@code null} for the default
     * @param body an optional {@code filter}, or {@code null} for all values
     * @return the number of values
     * @throws IllegalArgumentException if the request is invalid
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public long count(@Nullable String pdpId, @Nullable String body) {
        return reader().count(resolvePdpId(pdpId), requestReader(pdpId).filter(body));
    }

    /**
     * Publishes a transaction and waits a bounded time for its result.
     *
     * @return applied, or pending if the result did not arrive in time
     * @throws TransactionTooLargeException if the repository can never store
     * the transaction
     * @throws TransactionRefusedException if the database refuses the
     * transaction for its data
     * @throws AttributeRepositoryUnavailableException if the repository
     * rejects the transaction for now
     */
    private Outcome publish(List<AttributeOperation> operations) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(new Transaction(operations), result::complete);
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
        case Applied ignored                               -> Outcome.APPLIED;
        case Rejected(var reason) when reason == TOO_LARGE -> throw new TransactionTooLargeException(ERROR_TOO_LARGE);
        case Rejected(var reason) when reason == REFUSED   -> throw new TransactionRefusedException(ERROR_REFUSED);
        case Rejected(var reason)                          ->
            throw new AttributeRepositoryUnavailableException(ERROR_REJECTED.formatted(reason));
        };
    }

    private AttributeRepositoryReader reader() {
        if (repository instanceof AttributeRepositoryReader reader) {
            return reader;
        }
        throw new AttributeRepositoryUnavailableException(ERROR_NOT_READABLE);
    }

    private RequestReader requestReader(@Nullable String pdpId) {
        return new RequestReader(resolvePdpId(pdpId), properties.getMaxArguments());
    }

    private String resolvePdpId(@Nullable String pdpId) {
        return pdpId == null || pdpId.isBlank() ? properties.getDefaultPdpId() : pdpId;
    }

    private static JsonNode toJsonNode(AttributeAddress address, Value value) {
        val object = ObjectValue.builder();
        if (address.entity() != null) {
            object.put(ENTITY_FIELD, address.entity());
        }
        object.put(NAME_FIELD, Value.of(address.name())).put(ARGUMENTS_FIELD, Value.ofArray(address.arguments()))
                .put(VALUE_FIELD, value);
        return ValueJsonMarshaller.toJsonNodeLenient(object.build());
    }
}
