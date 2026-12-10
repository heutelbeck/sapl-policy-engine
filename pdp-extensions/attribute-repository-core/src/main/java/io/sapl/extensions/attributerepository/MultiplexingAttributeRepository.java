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
package io.sapl.extensions.attributerepository;

import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryMultiplexer;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.AttributeRepositoryUnavailableException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.RepositoryListener;
import io.sapl.attributes.repository.Transaction;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstances.Selection.Selected;
import lombok.NonNull;
import lombok.val;

import static io.sapl.pdp.configuration.source.PdpIdValidator.requireValidPdpId;

/**
 * The attribute repository of a node: it finds the attribute repository
 * instance of a name and hands on to it. The instances belong to the node,
 * which builds them at start, and they never change. Several PDP ids share an
 * instance, and each PDP id has its own values there.
 * <p>
 * A subscription names its instance. With every subscription the multiplexer
 * checks that the name is an instance of the node and that the instance
 * allows the PDP id. If not, every address of the subscription is unavailable
 * and no instance gets anything of it. A subscription that names none reads
 * from the default instance, also one made as at an
 * {@link AttributeRepository}. A change is told with the name of the instance
 * it comes from. The multiplexer holds nothing about a subscription and
 * merges nothing: every answer and every change is the one of an instance, on
 * the thread and in the order of that instance.
 * <p>
 * A transaction and a read name no instance. They go to the instance the
 * accepted configuration of their PDP id uses, which the node tells with
 * {@link #use} and {@link #remove}. A PDP id without an accepted
 * configuration cannot be read, and its transactions are rejected.
 *
 * @since 5.0.0
 */
public final class MultiplexingAttributeRepository
        implements AttributeRepository, AttributeRepositoryReader, AttributeRepositoryMultiplexer {

    static final String ERROR_LISTENER_ALREADY_REGISTERED = "The attribute repository already has a listener.";
    static final String ERROR_NOT_AN_INSTANCE             = "The attribute repository instance %s is no instance of this multiplexer.";
    static final String ERROR_NOT_READABLE                = "The attribute repository of the PDP id %s cannot be read.";
    static final String ERROR_NO_LISTENER                 = "The attribute repository has no listener. Register one before subscribing.";

    private final AttributeRepositoryInstances instances;
    private final InMemoryAttributeRepository  closedRepository = new InMemoryAttributeRepository(1);
    private final AtomicReference<Listener>    listener         = new AtomicReference<>();

    /** The instance of every PDP id with an accepted configuration. */
    private final Map<String, AttributeRepository> routes = new ConcurrentHashMap<>();

    /**
     * @param instances the instances, each a repository without a listener.
     * The multiplexer registers its listener on each and closes them
     */
    public MultiplexingAttributeRepository(@NonNull AttributeRepositoryInstances instances) {
        this.instances = instances;
        for (val instance : instances.all()) {
            instance.repository().registerListener((pdpId, changes) -> changed(instance.name(), pdpId, changes));
        }
        closedRepository.registerListener((pdpId, changes) -> {});
        closedRepository.close();
    }

    /**
     * Lets the transactions and the reads of a PDP id go to an instance from
     * now on.
     *
     * @param pdpId the PDP id
     * @param instance one of the instances of the multiplexer
     * @throws IllegalArgumentException if the PDP id is no valid PDP id, or the
     * instance is not one of the multiplexer
     */
    public void use(@NonNull String pdpId, @NonNull AttributeRepositoryInstance instance) {
        requireValidPdpId(pdpId);
        if (!instances.all().contains(instance)) {
            throw new IllegalArgumentException(ERROR_NOT_AN_INSTANCE.formatted(instance.name()));
        }
        routes.put(pdpId, instance.repository());
    }

    /**
     * Takes the instance from a PDP id whose configuration was removed. Its
     * values stay in the instance it used.
     *
     * @param pdpId the PDP id
     * @throws IllegalArgumentException if the PDP id is no valid PDP id
     */
    public void remove(@NonNull String pdpId) {
        routes.remove(requireValidPdpId(pdpId));
    }

    @Override
    public void registerListener(@NonNull Listener listener) {
        if (!this.listener.compareAndSet(null, listener)) {
            throw new IllegalStateException(ERROR_LISTENER_ALREADY_REGISTERED);
        }
    }

    @Override
    public void subscribe(@Nullable String attributeRepository, @NonNull String pdpId,
            @NonNull Set<AttributeAddress> addresses, @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer) {
        requireListener();
        repositoryOf(attributeRepository, requireValidPdpId(pdpId)).subscribe(pdpId, addresses, answer);
    }

    @Override
    public void unsubscribe(@Nullable String attributeRepository, @NonNull String pdpId,
            @NonNull Set<AttributeAddress> addresses) {
        requireListener();
        repositoryOf(attributeRepository, requireValidPdpId(pdpId)).unsubscribe(pdpId, addresses);
    }

    @Override
    public void publish(@NonNull Transaction transaction, @NonNull Consumer<PublishResult> callback) {
        repositoryOf(transaction.pdpId()).publish(transaction, callback);
    }

    @Override
    public void publish(@NonNull Transaction transaction) {
        repositoryOf(transaction.pdpId()).publish(transaction);
    }

    @Override
    public void registerListener(@NonNull RepositoryListener listener) {
        registerListener((attributeRepository, pdpId, changes) -> listener.onChange(pdpId, changes));
    }

    @Override
    public void subscribe(@NonNull String pdpId, @NonNull Set<AttributeAddress> addresses,
            @NonNull Consumer<Map<AttributeAddress, AttributeValue>> answer) {
        subscribe(null, pdpId, addresses, answer);
    }

    @Override
    public void unsubscribe(@NonNull String pdpId, @NonNull Set<AttributeAddress> addresses) {
        unsubscribe(null, pdpId, addresses);
    }

    /**
     * Closes every instance. Each tells its last changes itself.
     */
    @Override
    public void close() {
        instances.close();
    }

    @Override
    public AttributeValue get(@NonNull String pdpId, @NonNull AttributeAddress address) {
        try {
            return readerOf(requireValidPdpId(pdpId)).get(pdpId, address);
        } catch (AttributeRepositoryUnavailableException e) {
            return new Unavailable(Value.error(e.getMessage()));
        }
    }

    @Override
    public SequencedMap<AttributeAddress, Value> list(@NonNull String pdpId, @NonNull AttributeFilter filter,
            int offset, int limit) {
        return readerOf(requireValidPdpId(pdpId)).list(pdpId, filter, offset, limit);
    }

    @Override
    public long count(@NonNull String pdpId, @NonNull AttributeFilter filter) {
        return readerOf(requireValidPdpId(pdpId)).count(pdpId, filter);
    }

    private void changed(String attributeRepository, String pdpId, Map<AttributeAddress, AttributeValue> changes) {
        val told = listener.get();
        if (told != null) {
            told.onChange(attributeRepository, pdpId, changes);
        }
    }

    private void requireListener() {
        if (listener.get() == null) {
            throw new IllegalStateException(ERROR_NO_LISTENER);
        }
    }

    /**
     * @throws AttributeRepositoryUnavailableException if the repository of
     * the PDP id cannot be read
     */
    private AttributeRepositoryReader readerOf(String pdpId) {
        if (repositoryOf(pdpId) instanceof AttributeRepositoryReader reader) {
            return reader;
        }
        throw new AttributeRepositoryUnavailableException(ERROR_NOT_READABLE.formatted(pdpId));
    }

    /**
     * The repository of the instance of a name, or the closed repository if
     * the name is no instance or the instance does not allow the PDP id.
     */
    private AttributeRepository repositoryOf(@Nullable String attributeRepository, String pdpId) {
        if (instances.select(pdpId, attributeRepository) instanceof Selected(var instance)) {
            return instance.repository();
        }
        return closedRepository;
    }

    /**
     * The repository of the instance the accepted configuration of a PDP id
     * uses, or the closed repository for a PDP id without one.
     */
    private AttributeRepository repositoryOf(String pdpId) {
        return routes.getOrDefault(pdpId, closedRepository);
    }
}
