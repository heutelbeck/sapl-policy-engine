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
package io.sapl.pdp.configuration;

import org.jspecify.annotations.Nullable;

/**
 * The {@link AttributeRepositoryNameResolver} of a PDP that has one attribute
 * repository and no instances. Its attribute finder invocations name no
 * instance, so it refuses a configuration that names one.
 */
public final class NoAttributeRepositoryInstances implements AttributeRepositoryNameResolver {

    static final String ERROR_NO_INSTANCES = "The configuration of the PDP id %s names the attribute repository instance %s, but this PDP has one attribute repository and no instances.";

    @Override
    public Resolution resolve(String pdpId, @Nullable String attributeRepository) {
        if (attributeRepository != null) {
            return new Resolution.Refused(ERROR_NO_INSTANCES.formatted(pdpId, attributeRepository));
        }
        return new Resolution.Resolved(null);
    }
}
