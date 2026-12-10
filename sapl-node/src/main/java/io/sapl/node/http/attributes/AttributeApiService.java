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
package io.sapl.node.http.attributes;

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
import org.springframework.stereotype.Service;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue.Absent;
import io.sapl.attributes.repository.AttributeValue.Present;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Reason;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.PublishResult.ValueTooLarge;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.AttributeRepositoryFactory;
import io.sapl.node.SaplNodeProperties;
import io.sapl.util.RateLimitedLogger;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.databind.JsonNode;

/**
 * The layer between the HTTP controller and the attribute repository. Checks
 * the requests, publishes changes as transactions of the PDP id of the caller
 * and reads through the reader of the repository.
 */
@Slf4j
@Service
class AttributeApiService {

    static final String ERROR_NOT_READABLE    = "The attribute repository cannot be read.";
    static final String ERROR_NO_RESULT       = "The attribute repository did not tell the result of the change in time. The change may still take effect.";
    static final String ERROR_PUBLISH_FAILED  = "The attribute repository failed to tell the result of a change.";
    static final String ERROR_REFUSED         = "The database of the attribute repository refuses the change for its data.";
    static final String ERROR_REJECTED        = "The attribute repository did not accept the change, because of %s.";
    static final String ERROR_TOO_LARGE       = "The change is too large for the attribute repository to store.";
    static final String ERROR_VALUE_TOO_LARGE = "A value is larger than the limit of %d bytes of the attribute repository.";

    static final String WARN_NO_INSTANCE = "A request of the Attribute API got no attribute repository instance: {}";

    /**
     * How long a request waits at most for the result of a change. A
     * repository tells the result within its transaction timeout, which is
     * shorter, so this only guards against a repository that never answers.
     */
    static final Duration PUBLISH_WAIT = Duration.ofSeconds(30);

    private static final String NAME_FIELD      = "name";
    private static final String ENTITY_FIELD    = "entity";
    private static final String ARGUMENTS_FIELD = "arguments";
    private static final String VALUE_FIELD     = "value";

    private final RateLimitedLogger noInstanceLog = new RateLimitedLogger(log, Duration.ofSeconds(10));

    private final AttributeRepositoryRegistry registry;
    private final SaplNodeProperties          properties;
    private final Duration                    publishWait;

    /**
     * @param registry the attribute repository instances of the node
     * @param properties the limits of a request
     */
    @Autowired
    AttributeApiService(AttributeRepositoryRegistry registry, SaplNodeProperties properties) {
        this(registry, properties, PUBLISH_WAIT);
    }

    /**
     * @param publishWait how long a request waits at most for the result of a
     * change
     */
    AttributeApiService(AttributeRepositoryRegistry registry, SaplNodeProperties properties, Duration publishWait) {
        this.registry    = registry;
        this.properties  = properties;
        this.publishWait = publishWait;
    }

    /**
     * Reads the value at an address.
     *
     * @param pdpId the PDP id of the caller
     * @param attributeRepository the name of the attribute repository instance
     * @param body the address: {@code name}, and {@code entity} and
     * {@code arguments} if it has them
     * @return the value as JSON
     * @throws IllegalArgumentException if the request is invalid
     * @throws NoSuchElementException if there is no value at the address
     * @throws NoSuchAttributeRepositoryException if the caller gets no
     * attribute repository instance under the name
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public JsonNode read(String pdpId, String attributeRepository, String body) {
        val reader = reader(repositoryOf(pdpId, attributeRepository));
        return switch (reader.get(pdpId, requestReader().address(body))) {
        case Present(var value)      -> ValueJsonMarshaller.toJsonNodeLenient(value);
        case Absent ignored          -> throw new NoSuchElementException();
        case Unavailable(var reason) -> throw new AttributeRepositoryUnavailableException(reason.message());
        };
    }

    /**
     * Writes and deletes values in one transaction: all operations take
     * effect, or none.
     *
     * @param pdpId the PDP id of the caller
     * @param attributeRepository the name of the attribute repository instance
     * @param body the {@code operations}, each an address with a {@code value}
     * and an optional {@code ttl} in seconds, or with {@code "op":"delete"}
     * @throws IllegalArgumentException if the request is invalid
     * @throws TransactionTooLargeException if the repository can never store
     * the operations
     * @throws NoSuchAttributeRepositoryException if the caller gets no
     * attribute repository instance under the name
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the operations now
     */
    public void write(String pdpId, String attributeRepository, String body) {
        val repository = repositoryOf(pdpId, attributeRepository);
        publish(repository, pdpId, requestReader().operations(body));
    }

    /**
     * Removes the values at addresses in one transaction. Removing where there
     * is no value changes nothing and is no error.
     *
     * @param pdpId the PDP id of the caller
     * @param attributeRepository the name of the attribute repository instance
     * @param body the {@code addresses}
     * @throws IllegalArgumentException if the request is invalid
     * @throws TransactionTooLargeException if the repository can never store
     * the removals
     * @throws NoSuchAttributeRepositoryException if the caller gets no
     * attribute repository instance under the name
     * @throws AttributeRepositoryUnavailableException if the repository does
     * not accept the removals now
     */
    public void delete(String pdpId, String attributeRepository, String body) {
        val repository = repositoryOf(pdpId, attributeRepository);
        publish(repository, pdpId, requestReader().removes(body));
    }

    /**
     * Lists one page of the values a filter selects, each with its address.
     * The repository decides the order, which stays the same while the values
     * do not change.
     *
     * @param pdpId the PDP id of the caller
     * @param attributeRepository the name of the attribute repository instance
     * @param body an optional {@code filter}, {@code limit} and
     * {@code offset}, or {@code null} for the first page of all values
     * @return the address and the value of each listed attribute
     * @throws IllegalArgumentException if the request is invalid
     * @throws NoSuchAttributeRepositoryException if the caller gets no
     * attribute repository instance under the name
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public List<JsonNode> list(String pdpId, String attributeRepository, @Nullable String body) {
        val reader = reader(repositoryOf(pdpId, attributeRepository));
        val page   = requestReader().page(body, properties.getAttributeApi().getMaxLimit());
        val listed = new ArrayList<JsonNode>();
        reader.list(pdpId, page.filter(), page.offset(), page.limit())
                .forEach((address, value) -> listed.add(toJsonNode(address, value)));
        return listed;
    }

    /**
     * Counts the values a filter selects.
     *
     * @param pdpId the PDP id of the caller
     * @param attributeRepository the name of the attribute repository instance
     * @param body an optional {@code filter}, or {@code null} for all values
     * @return the number of values
     * @throws IllegalArgumentException if the request is invalid
     * @throws NoSuchAttributeRepositoryException if the caller gets no
     * attribute repository instance under the name
     * @throws AttributeRepositoryUnavailableException if the repository cannot
     * be read
     */
    public long count(String pdpId, String attributeRepository, @Nullable String body) {
        val reader = reader(repositoryOf(pdpId, attributeRepository));
        return reader.count(pdpId, requestReader().filter(body));
    }

    /**
     * Publishes a transaction and waits for its result.
     *
     * @throws TransactionTooLargeException if the repository can never store
     * the transaction
     * @throws TransactionRefusedException if the database refuses the
     * transaction for its data
     * @throws AttributeRepositoryUnavailableException if the repository
     * rejects the transaction for now or does not tell its result in time
     */
    private void publish(AttributeRepository repository, String pdpId, List<AttributeOperation> operations) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(new Transaction(pdpId, operations), result::complete);
        final PublishResult told;
        try {
            told = result.get(publishWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new AttributeRepositoryUnavailableException(ERROR_NO_RESULT, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AttributeRepositoryUnavailableException(ERROR_NO_RESULT, e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(ERROR_PUBLISH_FAILED, e);
        }
        if (told instanceof Rejected(var reason)) {
            throw rejection(reason);
        }
        if (told instanceof ValueTooLarge(var maxValueBytes)) {
            throw new TransactionTooLargeException(ERROR_VALUE_TOO_LARGE.formatted(maxValueBytes));
        }
    }

    private static RuntimeException rejection(Reason reason) {
        return switch (reason) {
        case TOO_LARGE -> new TransactionTooLargeException(ERROR_TOO_LARGE);
        case REFUSED   -> new TransactionRefusedException(ERROR_REFUSED);
        default        -> new AttributeRepositoryUnavailableException(ERROR_REJECTED.formatted(reason));
        };
    }

    /**
     * @return the attribute repository of the instance of a name
     * @throws NoSuchAttributeRepositoryException if the PDP id gets no
     * instance under the name
     */
    private AttributeRepository repositoryOf(String pdpId, String attributeRepository) {
        // A text that is no name of an instance comes from the caller as it is and stays out of the log.
        if (!AttributeRepositoryFactory.isInstanceName(attributeRepository)) {
            throw new NoSuchAttributeRepositoryException();
        }
        return switch (registry.repositoryFor(pdpId, attributeRepository)) {
        case Registered registered -> registered.repository();
        case None(var reason)      -> {
            noInstanceLog.warn(WARN_NO_INSTANCE, reason);
            throw new NoSuchAttributeRepositoryException();
        }
        };
    }

    private static AttributeRepositoryReader reader(AttributeRepository repository) {
        if (repository instanceof AttributeRepositoryReader reader) {
            return reader;
        }
        throw new AttributeRepositoryUnavailableException(ERROR_NOT_READABLE);
    }

    private RequestReader requestReader() {
        return new RequestReader(properties.getAttributeApi().getMaxArguments());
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
