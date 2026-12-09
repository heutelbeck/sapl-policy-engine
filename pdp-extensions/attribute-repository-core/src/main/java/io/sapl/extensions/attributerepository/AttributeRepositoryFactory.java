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

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;

import io.sapl.api.model.ObjectValue;
import io.sapl.attributes.repository.AttributeRepository;
import lombok.experimental.UtilityClass;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.wholeNumber;
import static java.util.Objects.requireNonNullElse;

/**
 * Builds the attribute repository on a database. Each database is a module
 * with an {@link AttributeRepositoryProvider}, found through the
 * {@link ServiceLoader}. The factory selects the provider by the type, lets it
 * create the access to the database from the settings and builds the
 * {@link PersistentAttributeRepository} on it. The type {@value #MEMORY} names
 * no database. A PDP id of this type keeps its values in the shared repository
 * in memory.
 *
 * @since 4.2.0
 */
@UtilityClass
public class AttributeRepositoryFactory {

    static final String ERROR_UNKNOWN_TYPE = "The attribute repository type '%s' is not available. Available types: %s.";

    /** The setting with the most bytes of the text of a value. */
    static final String MAX_VALUE_BYTES = "maxValueBytes";

    /**
     * The type that keeps the values of a PDP id in the shared repository in
     * memory, which has no repository of its own and no provider.
     */
    static final String MEMORY = "memory";

    /**
     * The most bytes of the text of a value in memory. No database bounds it,
     * and the limits of a put bound each text in the value but not the value,
     * so it is the largest whole number the setting takes.
     */
    static final int MOST_MEMORY_VALUE_BYTES = Integer.MAX_VALUE;

    private static final Map<String, AttributeRepositoryProvider> PROVIDERS = loadProviders();

    /**
     * @param type the type of the database, matched regardless of case.
     * {@value #MEMORY} is none
     * @param settings the settings of the database
     * @param capacity how many waiting transactions the repository accepts
     * @return the repository on the database, which lets in values up to the
     * setting {@value #MAX_VALUE_BYTES}
     * @throws InvalidSettingsException if no provider of the type is on the
     * class path, or a setting is missing or invalid
     * @throws IllegalArgumentException if the capacity is less than one
     */
    static AttributeRepository create(String type, ObjectValue settings, int capacity) {
        val provider      = providerOf(type);
        val maxValueBytes = maxValueBytesOf(provider.mostValueBytes(), settings);
        val store         = provider.createStore(settings);
        try {
            return new PersistentAttributeRepository(store, capacity,
                    PersistentAttributeRepository.DEFAULT_POLL_INTERVAL,
                    PersistentAttributeRepository.DEFAULT_FIRST_RETRY_DELAY,
                    PersistentAttributeRepository.DEFAULT_MAX_RETRY_DELAY,
                    PersistentAttributeRepository.DEFAULT_TRANSACTION_TIMEOUT, maxValueBytes);
        } catch (RuntimeException e) {
            store.close();
            throw e;
        }
    }

    /**
     * @param type the type of the database, matched regardless of case
     * @return the provider of the type
     * @throws InvalidSettingsException if no provider of the type is on the
     * class path
     */
    static AttributeRepositoryProvider providerOf(String type) {
        val provider = PROVIDERS.get(type.toLowerCase(Locale.ROOT));
        if (provider == null) {
            throw new InvalidSettingsException(ERROR_UNKNOWN_TYPE.formatted(type, availableTypes()));
        }
        return provider;
    }

    /**
     * @param type a type, matched regardless of case
     * @return whether the type is {@value #MEMORY}
     */
    static boolean isMemory(String type) {
        return MEMORY.equals(type.toLowerCase(Locale.ROOT));
    }

    /**
     * Reads the setting {@value #MAX_VALUE_BYTES}, the most bytes of the text
     * of a value, as {@link ValueLimit} counts them.
     *
     * @param type {@value #MEMORY} or the type of a database, matched
     * regardless of case
     * @param settings the settings of the type
     * @return the setting, or without it the default, but no more than the
     * type holds
     * @throws InvalidSettingsException if the type is neither {@value #MEMORY}
     * nor has a provider on the class path, or the setting is no whole number
     * from one to the most bytes the type holds
     */
    static int maxValueBytesOf(String type, ObjectValue settings) {
        if (isMemory(type)) {
            return maxValueBytesOf(MOST_MEMORY_VALUE_BYTES, settings);
        }
        return maxValueBytesOf(providerOf(type).mostValueBytes(), settings);
    }

    private static int maxValueBytesOf(int mostValueBytes, ObjectValue settings) {
        return requireNonNullElse(wholeNumber(settings, MAX_VALUE_BYTES, 1, mostValueBytes),
                Math.min(ValueLimit.DEFAULT_MAX_VALUE_BYTES, mostValueBytes));
    }

    /**
     * @return {@value #MEMORY} and the types of the providers on the class
     * path, in lower case
     */
    static Set<String> availableTypes() {
        val types = new TreeSet<>(PROVIDERS.keySet());
        types.add(MEMORY);
        return types;
    }

    private static Map<String, AttributeRepositoryProvider> loadProviders() {
        val providers = new HashMap<String, AttributeRepositoryProvider>();
        for (val provider : ServiceLoader.load(AttributeRepositoryProvider.class)) {
            providers.putIfAbsent(provider.type().toLowerCase(Locale.ROOT), provider);
        }
        return Map.copyOf(providers);
    }
}
