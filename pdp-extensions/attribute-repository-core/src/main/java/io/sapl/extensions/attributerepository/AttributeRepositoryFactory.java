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

/**
 * Builds the attribute repository on a database. Each database is a module
 * with an {@link AttributeRepositoryProvider}, found through the
 * {@link ServiceLoader}. The factory selects the provider by the type, lets it
 * create the access to the database from the settings and builds the
 * {@link PersistentAttributeRepository} on it.
 *
 * @since 4.2.0
 */
@UtilityClass
public class AttributeRepositoryFactory {

    static final String ERROR_UNKNOWN_TYPE = "The attribute repository type '%s' is not available. Available types: %s.";

    private static final Map<String, AttributeRepositoryProvider> PROVIDERS = loadProviders();

    /**
     * @param type the type of the database, matched regardless of case
     * @param settings the settings of the database
     * @param capacity how many waiting transactions the repository accepts
     * @return the repository on the database
     * @throws IllegalArgumentException if no provider of the type is on the
     * class path, a setting is invalid or the capacity is less than one
     * @throws NullPointerException if a required setting is missing
     */
    public static AttributeRepository create(String type, ObjectValue settings, int capacity) {
        val store = providerOf(type).createStore(settings);
        try {
            return new PersistentAttributeRepository(store, capacity,
                    PersistentAttributeRepository.DEFAULT_POLL_INTERVAL,
                    PersistentAttributeRepository.DEFAULT_FIRST_RETRY_DELAY,
                    PersistentAttributeRepository.DEFAULT_MAX_RETRY_DELAY);
        } catch (RuntimeException e) {
            store.close();
            throw e;
        }
    }

    /**
     * @param type the type of the database, matched regardless of case
     * @return the provider of the type
     * @throws IllegalArgumentException if no provider of the type is on the
     * class path
     */
    static AttributeRepositoryProvider providerOf(String type) {
        val provider = PROVIDERS.get(type.toLowerCase(Locale.ROOT));
        if (provider == null) {
            throw new IllegalArgumentException(ERROR_UNKNOWN_TYPE.formatted(type, availableTypes()));
        }
        return provider;
    }

    /**
     * @return the types of the providers on the class path, in lower case
     */
    public static Set<String> availableTypes() {
        return new TreeSet<>(PROVIDERS.keySet());
    }

    private static Map<String, AttributeRepositoryProvider> loadProviders() {
        val providers = new HashMap<String, AttributeRepositoryProvider>();
        for (val provider : ServiceLoader.load(AttributeRepositoryProvider.class)) {
            providers.putIfAbsent(provider.type().toLowerCase(Locale.ROOT), provider);
        }
        return Map.copyOf(providers);
    }
}
