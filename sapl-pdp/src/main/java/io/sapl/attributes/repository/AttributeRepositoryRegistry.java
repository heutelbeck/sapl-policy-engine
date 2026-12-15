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

import static io.sapl.pdp.configuration.source.PdpIdValidator.isValidPdpId;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.shared.BlankText;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The attribute repository instances of a PDP, each under its name and with
 * the PDP ids that may use it. A registry never changes after it is built.
 * It owns the repositories of its instances and closes them.
 */
@Slf4j
public final class AttributeRepositoryRegistry implements AutoCloseable {

    /** The name of the instance that keeps its values in memory. */
    public static final String VOLATILE = "volatile";

    static final String ERROR_ALLOW_AND_DENY         = "The attribute repository instance %s has both allowed and denied PDP ids, but may have only one of them.";
    static final String ERROR_DEFAULT_NOT_REGISTERED = "The default attribute repository instance %s is not registered.";
    static final String ERROR_DUPLICATE_NAME         = "The attribute repository instance %s is registered twice.";
    static final String ERROR_INVALID_PDP_ID         = "The attribute repository instance %s allows or denies an entry that is no PDP id.";
    static final String ERROR_NAME_BLANK             = "The name of an attribute repository instance must not be blank.";
    static final String ERROR_NAME_MISSING           = "No attribute repository instance is named.";
    static final String ERROR_NOT_ALLOWED            = "The attribute repository instance %s does not allow the PDP id %s.";
    static final String ERROR_NOT_REGISTERED         = "There is no attribute repository instance %s.";
    static final String ERROR_REPOSITORY_SHARED      = "The attribute repository instances %s and %s have the same attribute repository, but each instance needs its own.";
    static final String WARN_CLOSE_FAILED            = "The attribute repository instance {} failed to close: {}";

    private final Map<String, Registered> instances;
    private final String                  defaultInstance;

    private AttributeRepositoryRegistry(Map<String, Registered> instances, String defaultInstance) {
        this.instances       = Map.copyOf(instances);
        this.defaultInstance = defaultInstance;
    }

    /**
     * @return a builder of a registry
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * @return the name of the instance of a PDP id that names none
     */
    public String defaultRepositoryName() {
        return defaultInstance;
    }

    /**
     * Registers the one listener of the registry at the repository of every
     * instance. It is registered before the first subscription.
     *
     * @param listener receives the changes of every instance
     * @throws IllegalStateException if a listener is already registered
     */
    public void registerListener(@NonNull Listener listener) {
        for (val instance : instances.values()) {
            instance.repository()
                    .registerListener((pdpId, changes) -> listener.onChange(instance.name(), pdpId, changes));
        }
    }

    /**
     * Looks up the instance a PDP id may use under a name. It never throws
     * for a name.
     *
     * @param pdpId the PDP id that asks
     * @param name the name of the instance. A PDP id that names none uses
     * {@link #defaultRepositoryName()}.
     * @return the instance, or why the PDP id gets none: no name is given, no
     * instance has the name, or the instance does not allow the PDP id
     */
    public Lookup repositoryFor(@NonNull String pdpId, @Nullable String name) {
        if (name == null) {
            return new None(ERROR_NAME_MISSING);
        }
        val instance = instances.get(name);
        if (instance == null) {
            return new None(ERROR_NOT_REGISTERED.formatted(name));
        }
        if (!instance.allows(pdpId)) {
            return new None(ERROR_NOT_ALLOWED.formatted(name, pdpId));
        }
        return instance;
    }

    /**
     * Closes the repository of every instance. A repository that fails to
     * close does not keep the others open.
     */
    @Override
    public void close() {
        for (val instance : instances.values()) {
            try {
                instance.repository().close();
            } catch (RuntimeException e) {
                log.warn(WARN_CLOSE_FAILED, instance.name(), e.getMessage());
            }
        }
    }

    /** Receives the changes of the attribute values of every instance. */
    @FunctionalInterface
    public interface Listener {

        /**
         * Called with the changes one transaction caused in one instance.
         *
         * @param attributeRepository the name of the instance
         * @param pdpId the PDP id the changed addresses hold in
         * @param changes the new attribute value per changed subscribed
         * address (unmodifiable, never empty)
         */
        void onChange(String attributeRepository, String pdpId, Map<AttributeAddress, AttributeValue> changes);
    }

    /** The answer of a lookup. */
    public sealed interface Lookup {

        /**
         * An instance of the registry.
         *
         * @param name the name of the instance
         * @param repository the attribute repository of the instance
         * @param allow the only PDP ids that may use the instance, or
         * {@code null}
         * @param deny the PDP ids that may not use the instance, or
         * {@code null}. Without both every PDP id may use the instance.
         */
        record Registered(
                String name,
                @NonNull AttributeRepository repository,
                @Nullable Set<String> allow,
                @Nullable Set<String> deny) implements Lookup {

            /**
             * @throws IllegalArgumentException if the name is blank, if both
             * allowed and denied PDP ids are given, or if one of them is no
             * PDP id
             */
            public Registered {
                if (name == null || BlankText.isBlank(name)) {
                    throw new IllegalArgumentException(ERROR_NAME_BLANK);
                }
                if (allow != null && deny != null) {
                    throw new IllegalArgumentException(ERROR_ALLOW_AND_DENY.formatted(name));
                }
                allow = pdpIdsOf(name, allow);
                deny  = pdpIdsOf(name, deny);
            }

            /**
             * @param pdpId a PDP id
             * @return whether the PDP id may use the instance
             */
            public boolean allows(String pdpId) {
                if (allow != null) {
                    return allow.contains(pdpId);
                }
                return deny == null || !deny.contains(pdpId);
            }

            private static @Nullable Set<String> pdpIdsOf(String name, @Nullable Set<String> pdpIds) {
                if (pdpIds == null) {
                    return null;
                }
                for (val pdpId : pdpIds) {
                    if (!isValidPdpId(pdpId)) {
                        throw new IllegalArgumentException(ERROR_INVALID_PDP_ID.formatted(name));
                    }
                }
                return Set.copyOf(pdpIds);
            }
        }

        /**
         * No instance.
         *
         * @param reason why the PDP id gets no instance
         */
        record None(String reason) implements Lookup {}
    }

    /**
     * Builds a registry. It builds the instance
     * {@value AttributeRepositoryRegistry#VOLATILE} in memory itself, unless
     * an instance is registered under that name or {@link #noVolatile()} is
     * called. The instance of a PDP id that names none is
     * {@value AttributeRepositoryRegistry#VOLATILE}, unless
     * {@link #defaultRepository(String)} names another one.
     */
    public static final class Builder {

        private final Map<String, Registered> instances       = new LinkedHashMap<>();
        private String                        defaultInstance = VOLATILE;
        private boolean                       volatileWanted  = true;

        private Builder() {
        }

        /**
         * Registers an instance that every PDP id may use.
         *
         * @param name the name of the instance
         * @param repository the attribute repository of the instance
         * @return this builder
         * @throws IllegalArgumentException if the name is blank or already
         * registered, or if the repository is the one of another instance
         */
        public Builder register(String name, AttributeRepository repository) {
            return register(new Registered(name, repository, null, null));
        }

        /**
         * Registers an instance that only the given PDP ids may use.
         *
         * @param name the name of the instance
         * @param repository the attribute repository of the instance
         * @param pdpIds the only PDP ids that may use the instance
         * @return this builder
         * @throws IllegalArgumentException if the name is blank or already
         * registered, if the repository is the one of another instance, or if
         * an entry is no PDP id
         */
        public Builder registerAllowing(String name, AttributeRepository repository, @NonNull Set<String> pdpIds) {
            return register(new Registered(name, repository, pdpIds, null));
        }

        /**
         * Registers an instance that every PDP id but the given ones may use.
         *
         * @param name the name of the instance
         * @param repository the attribute repository of the instance
         * @param pdpIds the PDP ids that may not use the instance
         * @return this builder
         * @throws IllegalArgumentException if the name is blank or already
         * registered, if the repository is the one of another instance, or if
         * an entry is no PDP id
         */
        public Builder registerDenying(String name, AttributeRepository repository, @NonNull Set<String> pdpIds) {
            return register(new Registered(name, repository, null, pdpIds));
        }

        /**
         * Names the instance of a PDP id that names none.
         *
         * @param name the name of an instance
         * @return this builder
         */
        public Builder defaultRepository(@NonNull String name) {
            defaultInstance = name;
            return this;
        }

        /**
         * Builds no instance {@value AttributeRepositoryRegistry#VOLATILE} in
         * memory.
         *
         * @return this builder
         */
        public Builder noVolatile() {
            volatileWanted = false;
            return this;
        }

        /**
         * Builds the registry, which then owns the registered repositories.
         * If it throws, the repositories stay with the caller.
         *
         * @return the registry
         * @throws IllegalArgumentException if the default instance is not
         * registered
         */
        public AttributeRepositoryRegistry build() {
            val buildsVolatile = volatileWanted && !instances.containsKey(VOLATILE);
            val defaultIsBuilt = buildsVolatile && VOLATILE.equals(defaultInstance);
            if (!defaultIsBuilt && !instances.containsKey(defaultInstance)) {
                throw new IllegalArgumentException(ERROR_DEFAULT_NOT_REGISTERED.formatted(defaultInstance));
            }
            val all = new LinkedHashMap<>(instances);
            if (buildsVolatile) {
                all.put(VOLATILE, new Registered(VOLATILE, new InMemoryAttributeRepository(), null, null));
            }
            return new AttributeRepositoryRegistry(all, defaultInstance);
        }

        private Builder register(Registered instance) {
            if (instances.containsKey(instance.name())) {
                throw new IllegalArgumentException(ERROR_DUPLICATE_NAME.formatted(instance.name()));
            }
            for (val registered : instances.values()) {
                // Identity, since a repository has one listener and so serves one instance.
                if (registered.repository() == instance.repository()) {
                    throw new IllegalArgumentException(
                            ERROR_REPOSITORY_SHARED.formatted(registered.name(), instance.name()));
                }
            }
            instances.put(instance.name(), instance);
            return this;
        }
    }
}
