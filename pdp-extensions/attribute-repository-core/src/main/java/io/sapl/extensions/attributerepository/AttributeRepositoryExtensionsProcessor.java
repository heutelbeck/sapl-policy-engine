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
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.pdp.configuration.ExtensionsProcessor;
import io.sapl.pdp.configuration.PreparationResult;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import io.sapl.pdp.configuration.PreparationResult.Rejected;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.extensions.attributerepository.ProviderFields.requiredText;

/**
 * Gives each PDP id the attribute repository its configuration names. The
 * extension {@code attributerepository} of a configuration, the file
 * {@code ext-attributerepository.json}, names the database in its field
 * {@code type} and holds its settings. Its secrets, for example the
 * credentials of the database, are in
 * {@code ext-attributerepository-secrets.json} or its sealed form. Both are
 * merged into the settings of the database, the secrets last. The setting
 * {@code maxValueBytes} limits the size of a value for every type.
 * <p>
 * A PDP id whose configuration has no such extension uses the shared
 * repository in memory, which takes values up to the default of this setting.
 * The type {@code memory} keeps the PDP id in the shared repository and sets
 * the size of its values there. So its values stay when its configuration
 * moves between no extension and this type. A repository whose settings did
 * not change is kept. A repository that cannot be built makes the attributes
 * of its PDP id unavailable until a configuration replaces it.
 *
 * @since 5.0.0
 */
@Slf4j
public final class AttributeRepositoryExtensionsProcessor implements ExtensionsProcessor {

    static final String ERROR_BUILD_FAILED     = "The attribute repository of the PDP id {} could not be built, so its attributes are unavailable. It failed with {}.";
    static final String ERROR_INVALID_SETTINGS = "The attribute repository of the PDP id {} could not be built, so its attributes are unavailable. {}";
    static final String ERROR_NOT_AN_OBJECT    = "The extension %s and its secrets must each be a JSON object.";

    static final String EXTENSION = "attributerepository";
    static final String TYPE      = "type";

    private final MultiplexingAttributeRepository repositories;
    private final int                             capacity;
    private final Map<String, ObjectValue>        deployed = new ConcurrentHashMap<>();

    /**
     * @param repositories the repositories per PDP id
     * @param capacity how many waiting transactions a repository on a database
     * accepts
     */
    public AttributeRepositoryExtensionsProcessor(@NonNull MultiplexingAttributeRepository repositories, int capacity) {
        this.repositories = repositories;
        this.capacity     = capacity;
    }

    /**
     * Accepts a configuration without the extension, and one whose extension
     * names {@value AttributeRepositoryFactory#MEMORY} or a type of database on
     * the class path and, if it has one, a valid setting
     * {@value AttributeRepositoryFactory#MAX_VALUE_BYTES}. The settings of the
     * database itself are checked when it is built.
     */
    @Override
    public PreparationResult prepare(String pdpId, PDPConfiguration configuration) {
        try {
            val settings = settingsOf(configuration);
            if (settings != null) {
                AttributeRepositoryFactory.maxValueBytesOf(requiredText(settings, TYPE), settings);
            }
            return new Accepted();
        } catch (InvalidSettingsException e) {
            return new Rejected(e.getMessage());
        }
    }

    @Override
    public void commit(String pdpId, PDPConfiguration configuration) {
        final ObjectValue settings;
        try {
            settings = settingsOf(configuration);
        } catch (IllegalArgumentException e) {
            unavailable(pdpId, e);
            return;
        }
        if (settings == null) {
            remove(pdpId);
            return;
        }
        if (settings.equals(deployed.put(pdpId, settings))) {
            return;
        }
        final AttributeRepository repository;
        try {
            val type = requiredText(settings, TYPE);
            if (AttributeRepositoryFactory.isMemory(type)) {
                repositories.useShared(pdpId, AttributeRepositoryFactory.maxValueBytesOf(type, settings));
                return;
            }
            repository = AttributeRepositoryFactory.create(type, settings, capacity);
        } catch (RuntimeException e) {
            unavailable(pdpId, e);
            return;
        }
        repositories.use(pdpId, repository);
    }

    @Override
    public void remove(String pdpId) {
        deployed.remove(pdpId);
        repositories.useShared(pdpId);
    }

    /**
     * Lets a PDP id use a closed repository, whose subscribed addresses are
     * unavailable and which rejects every transaction. Invalid settings are
     * logged with their message, which names no credential. Of any other
     * failure only the kind is logged, since the message of a driver may
     * contain a credential.
     */
    private void unavailable(String pdpId, RuntimeException failure) {
        if (failure instanceof InvalidSettingsException) {
            log.error(ERROR_INVALID_SETTINGS, pdpId, failure.getMessage());
        } else {
            log.error(ERROR_BUILD_FAILED, pdpId, failure.getClass().getName());
        }
        val closed = new InMemoryAttributeRepository(1);
        closed.close();
        repositories.use(pdpId, closed);
    }

    /** The extension and its secrets merged, or {@code null} if the configuration has neither. */
    private static @Nullable ObjectValue settingsOf(PDPConfiguration configuration) {
        val extension = configuration.extensions().get(EXTENSION);
        val secrets   = configuration.extensionSecrets().get(EXTENSION);
        if (extension == null && secrets == null) {
            return null;
        }
        val settings = ObjectValue.builder();
        for (val part : new Value[] { extension, secrets }) {
            if (part instanceof ObjectValue object) {
                settings.putAll(object);
            } else if (part != null) {
                throw new InvalidSettingsException(ERROR_NOT_AN_OBJECT.formatted(EXTENSION));
            }
        }
        return settings.build();
    }
}
