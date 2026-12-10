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

import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstances.Selection.Refused;
import io.sapl.extensions.attributerepository.AttributeRepositoryInstances.Selection.Selected;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver;
import io.sapl.pdp.configuration.ExtensionsProcessor;
import io.sapl.pdp.configuration.PreparationResult;
import lombok.NonNull;
import org.jspecify.annotations.Nullable;

/**
 * Gives each PDP id the attribute repository instance its configuration
 * names in the field {@code attributeRepository} of {@code pdp.json}, or the
 * default instance if it names none. Before a configuration is compiled, the
 * name of its instance is resolved, so every attribute of the configuration
 * names a concrete instance. A configuration whose instance is not
 * enabled or does not allow its PDP id is rejected, so the configuration
 * before stays active. An accepted configuration only changes the instance
 * the PDP id uses. Nothing is built or closed.
 * <p>
 * The extensions of a configuration go to the extensions processor it wraps.
 *
 * @since 5.0.0
 */
public final class AttributeRepositorySelection implements ExtensionsProcessor, AttributeRepositoryNameResolver {

    private final AttributeRepositoryInstances    instances;
    private final MultiplexingAttributeRepository multiplexer;
    private final ExtensionsProcessor             extensions;

    /**
     * @param instances the instances of the node
     * @param multiplexer the attribute repository of the node, built on the
     * instances
     * @param extensions the processor of the extensions of a configuration
     */
    public AttributeRepositorySelection(@NonNull AttributeRepositoryInstances instances,
            @NonNull MultiplexingAttributeRepository multiplexer,
            @NonNull ExtensionsProcessor extensions) {
        this.instances   = instances;
        this.multiplexer = multiplexer;
        this.extensions  = extensions;
    }

    @Override
    public Resolution resolve(String pdpId, @Nullable String attributeRepository) {
        return switch (instances.select(pdpId, attributeRepository)) {
        case Selected(var instance) -> new Resolution.Resolved(instance.name());
        case Refused(var reason)    -> new Resolution.Refused(reason);
        };
    }

    @Override
    public PreparationResult prepare(String pdpId, PDPConfiguration configuration) {
        return extensions.prepare(pdpId, configuration);
    }

    @Override
    public void commit(String pdpId, PDPConfiguration configuration) {
        extensions.commit(pdpId, configuration);
        // The instances never change, so the instance that resolve named before compiling is still selected.
        if (instances.select(pdpId, configuration.attributeRepository()) instanceof Selected(var instance)) {
            multiplexer.use(pdpId, instance);
        }
    }

    @Override
    public void remove(String pdpId) {
        extensions.remove(pdpId);
        multiplexer.remove(pdpId);
    }
}
