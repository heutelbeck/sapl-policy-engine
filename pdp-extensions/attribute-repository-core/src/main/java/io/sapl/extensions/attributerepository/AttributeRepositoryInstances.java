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

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.sapl.attributes.repository.AttributeRepository;
import lombok.val;

/**
 * The attribute repository instances of the node that are enabled, and the
 * instance a PDP id uses when its configuration names none. Each PDP id uses
 * one instance, which must allow it. Closing closes every instance.
 *
 * @since 5.0.0
 */
public final class AttributeRepositoryInstances implements AutoCloseable {

    static final String ERROR_DEFAULT_NOT_AN_INSTANCE = "The default attribute repository instance %s is no enabled instance.";
    static final String ERROR_DUPLICATE_INSTANCE      = "The attribute repository instance %s is given twice.";
    static final String ERROR_NOT_ALLOWED             = "The attribute repository instance %s does not allow the PDP id %s.";
    static final String ERROR_NOT_AN_INSTANCE         = "The configuration of the PDP id %s names the attribute repository instance %s, which is no enabled instance of this node.";

    /** The name of the built-in instance in memory. */
    public static final String VOLATILE = "volatile";

    private final Map<String, AttributeRepositoryInstance> instances = new LinkedHashMap<>();
    private final String                                   defaultInstance;
    private final int                                      volatileMaxValueBytes;

    /**
     * @param instances the enabled instances
     * @param defaultInstance the name of the instance of a PDP id whose
     * configuration names none
     * @param volatileMaxValueBytes the most bytes of a value in the instance
     * {@value #VOLATILE}, which does not limit its values itself
     * @throws IllegalArgumentException if two instances have the same name or
     * the default names none of them
     */
    AttributeRepositoryInstances(Collection<AttributeRepositoryInstance> instances,
            String defaultInstance,
            int volatileMaxValueBytes) {
        for (val instance : instances) {
            if (this.instances.putIfAbsent(instance.name(), instance) != null) {
                throw new IllegalArgumentException(ERROR_DUPLICATE_INSTANCE.formatted(instance.name()));
            }
        }
        if (!this.instances.containsKey(defaultInstance)) {
            throw new IllegalArgumentException(ERROR_DEFAULT_NOT_AN_INSTANCE.formatted(defaultInstance));
        }
        this.defaultInstance       = defaultInstance;
        this.volatileMaxValueBytes = volatileMaxValueBytes;
    }

    /**
     * Selects the instance of a PDP id.
     *
     * @param pdpId the PDP id
     * @param name the instance the configuration of the PDP id names, or
     * {@code null} for the default instance
     * @return the instance, or why the PDP id cannot use it. The reason names
     * the PDP id and the instance
     */
    public Selection select(String pdpId, @Nullable String name) {
        val chosen   = name == null ? defaultInstance : name;
        val instance = instances.get(chosen);
        if (instance == null) {
            return new Selection.Refused(ERROR_NOT_AN_INSTANCE.formatted(pdpId, chosen));
        }
        if (!instance.pdpIds().allows(pdpId)) {
            return new Selection.Refused(ERROR_NOT_ALLOWED.formatted(chosen, pdpId));
        }
        return new Selection.Selected(instance);
    }

    /**
     * @return the enabled instances
     */
    public List<AttributeRepositoryInstance> all() {
        return List.copyOf(instances.values());
    }

    /**
     * @param repository a repository
     * @return whether it is the repository of the instance {@value #VOLATILE}
     */
    boolean isVolatile(AttributeRepository repository) {
        val instance = instances.get(VOLATILE);
        return instance != null && instance.repository() == repository;
    }

    /**
     * @return the most bytes of a value in the instance {@value #VOLATILE}
     */
    int volatileMaxValueBytes() {
        return volatileMaxValueBytes;
    }

    /**
     * Closes the repository of every instance. Closing again changes nothing.
     */
    @Override
    public void close() {
        instances.values().forEach(instance -> instance.repository().close());
    }

    /**
     * The instance a PDP id uses, or why it cannot use it.
     */
    public sealed interface Selection {

        /**
         * @param instance the instance the PDP id uses
         */
        record Selected(AttributeRepositoryInstance instance) implements Selection {}

        /**
         * @param reason why the PDP id cannot use the instance
         */
        record Refused(String reason) implements Selection {}
    }
}
