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
package io.sapl.lsp.configuration;

import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import io.sapl.schema.Schema;
import io.sapl.schema.SchemaLimits;
import lombok.val;

@DisplayName("Schemas documented for the standard functions and attributes")
class DocumentedSchemasTests {

    static Stream<Map.Entry<String, Value>> documentedSchemas() {
        val configuration = LSPConfiguration.minimal();
        return Stream.concat(configuration.getFunctionSchemas().entrySet().stream(),
                configuration.getAttributeSchemas().entrySet().stream());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("documentedSchemas")
    @DisplayName("Every documented schema is a schema of the SAPL profile, so the editor proposes its paths")
    void documentedSchemaIsSchemaOfTheProfile(Map.Entry<String, Value> documentedSchema) {
        assertThatCode(() -> Schema.compile(documentedSchema.getValue(), Map.of(), SchemaLimits.defaults()))
                .doesNotThrowAnyException();
    }
}
