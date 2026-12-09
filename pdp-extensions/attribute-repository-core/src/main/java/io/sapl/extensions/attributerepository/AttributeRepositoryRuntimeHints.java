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

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.boot.context.properties.bind.BindableRuntimeHintsRegistrar;

import io.sapl.extensions.attributerepository.AttributeRepositoryFactory.InstanceFields;
import io.sapl.extensions.attributerepository.AttributeRepositoryFactory.TransportFields;

/**
 * Lets a native image bind the settings of an attribute repository instance.
 * The records they are bound to are created through reflection, which a
 * native image allows only for the types it is told.
 *
 * @since 5.0.0
 */
final class AttributeRepositoryRuntimeHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(@NonNull RuntimeHints hints, @Nullable ClassLoader classLoader) {
        // The set of PDP ids is a record of its own file, which the hints of the record that holds it do not cover.
        BindableRuntimeHintsRegistrar.forTypes(InstanceFields.class, TransportFields.class, PdpIds.class)
                .registerHints(hints, classLoader);
    }
}
