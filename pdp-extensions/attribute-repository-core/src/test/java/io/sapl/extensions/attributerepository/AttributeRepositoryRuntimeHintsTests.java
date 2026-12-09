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

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;

import io.sapl.extensions.attributerepository.AttributeRepositoryFactory.InstanceFields;
import io.sapl.extensions.attributerepository.AttributeRepositoryFactory.TransportFields;

@DisplayName("AttributeRepositoryRuntimeHints")
class AttributeRepositoryRuntimeHintsTests extends RuntimeHintsContractTests {

    @Override
    protected Stream<Class<?>> boundRecords() {
        return Stream.of(InstanceFields.class, TransportFields.class);
    }
}
