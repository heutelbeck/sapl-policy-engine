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
package io.sapl.extensions.attributerepository.postgres;

import java.util.List;
import java.util.Properties;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.aot.hint.ExecutableMode;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.aot.hint.TypeReference;
import org.springframework.boot.context.properties.bind.BindableRuntimeHintsRegistrar;

import io.sapl.extensions.attributerepository.postgres.PostgresAttributeRepositoryProvider.PostgresFields;

/**
 * Lets a native image bind the settings of an attribute repository instance
 * of the type {@code postgres}, and lets the PostgreSQL JDBC driver create
 * the socket factory of its TLS connections, which it finds by the name of
 * its class.
 *
 * @since 5.0.0
 */
final class PostgresRuntimeHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(@NonNull RuntimeHints hints, @Nullable ClassLoader classLoader) {
        BindableRuntimeHintsRegistrar.forTypes(PostgresFields.class).registerHints(hints, classLoader);
        hints.reflection().registerType(RegisteredSocketFactory.class,
                type -> type.withConstructor(List.of(TypeReference.of(Properties.class)), ExecutableMode.INVOKE));
    }
}
