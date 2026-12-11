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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

import io.sapl.extensions.attributerepository.RuntimeHintsContractTests;
import io.sapl.extensions.attributerepository.postgres.PostgresAttributeRepositoryProvider.PostgresFields;
import lombok.val;

@DisplayName("PostgresRuntimeHints")
class PostgresRuntimeHintsTests extends RuntimeHintsContractTests {

    @Override
    protected Stream<Class<?>> boundRecords() {
        return Stream.of(PostgresFields.class);
    }

    @Test
    @DisplayName("A native image lets the driver create the socket factory of its TLS connections, which it finds by its name")
    void whenHintsRegisteredThenDriverCanCreateTheSocketFactory() throws NoSuchMethodException {
        val constructor = RegisteredSocketFactory.class.getConstructor(Properties.class);

        assertThat(RuntimeHintsPredicates.reflection().onConstructorInvocation(constructor)).accepts(registeredHints());
    }
}
