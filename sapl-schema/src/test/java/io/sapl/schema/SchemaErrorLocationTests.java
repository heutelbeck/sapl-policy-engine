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
package io.sapl.schema;

import static io.sapl.schema.SchemaTestSupport.assertErrors;
import static io.sapl.schema.SchemaTestSupport.assertRejectedInVariable;
import static io.sapl.schema.SchemaTestSupport.json;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Problems and errors name their variable and the reference that leads to it")
class SchemaErrorLocationTests {
    private static final String STRING_VARIABLE_REFERENCED_TWICE = "{'type':'object','properties':{'x':{'$ref':'sapl:variable:text'},'y':{'$ref':'sapl:variable:text'}}}";

    static Stream<Arguments> rejectedSchemas() {
        return Stream.of(arguments("the schema", "{'not':true}", Map.of(), SchemaProblem.NOT, "/not", null, null),
                arguments("a referenced variable schema",
                        "{'type':'object','properties':{'x':{'$ref':'sapl:variable:a'}}}",
                        Map.of("a", json("{'minLength':1}")), SchemaProblem.MISSING_TYPE, "/minLength", "a",
                        "/properties/x/$ref"),
                arguments("a variable schema referenced by a variable schema",
                        "{'type':'array','items':{'$ref':'sapl:variable:a'}}",
                        Map.of("a", json("{'$defs':{'d':{'$ref':'sapl:variable:b'}}}"), "b", json("{'not':true}")),
                        SchemaProblem.NOT, "/not", "b", "/items/$ref"),
                arguments("a variable schema referenced through fewer schemas under a longer pointer", """
                        {'type':['array','object'],
                         'items':{'type':'array','items':{'type':'array','items':{'$ref':'sapl:variable:a'}}},
                         'properties':{'b':{'allOf':[{'$ref':'sapl:variable:a'}]}}}
                        """, Map.of("a", json("{'not':true}")), SchemaProblem.NOT, "/not", "a",
                        "/properties/b/allOf/0/$ref"),
                arguments("a variable schema referenced directly and through a variable schema that comes first", """
                        {'type':'object','properties':{'x':{'type':'array','items':{'$ref':'sapl:variable:a'}},
                         'y':{'$ref':'sapl:variable:b'}}}
                        """, Map.of("a", json("{'$ref':'sapl:variable:b'}"), "b", json("{'not':true}")),
                        SchemaProblem.NOT, "/not", "b", "/properties/y/$ref"));
    }

    @MethodSource("rejectedSchemas")
    @ParameterizedTest(name = "A problem in {0}")
    @DisplayName("A compilation problem names the variable and the first reference in the schema that led to it")
    void locatesCompilationProblem(String place, String schema, Map<String, Value> variables, SchemaProblem problem,
            String schemaPointer, String variable, String referencePointer) {
        assertRejectedInVariable(json(schema), variables, SchemaLimits.defaults(), problem, schemaPointer, variable,
                referencePointer);
    }

    @Test
    @DisplayName("A validation error in a variable schema names the first reference to it, whichever the value came through")
    void locatesValidationError() {
        val schema = Schema.compile(json(STRING_VARIABLE_REFERENCED_TWICE), Map.of("text", json("{'type':'string'}")),
                SchemaLimits.defaults());
        assertErrors(schema, json("{'y':1}"),
                new ValidationError("/y", "/type", ValidationReason.TYPE, "text", "/properties/x/$ref"));
    }
}
