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

import static io.sapl.schema.SchemaTestSupport.NO_VARIABLES;
import static io.sapl.schema.SchemaTestSupport.assertRejected;
import static io.sapl.schema.SchemaTestSupport.assertValidity;
import static java.util.Objects.requireNonNull;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toUnmodifiableMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.schema.JsonSchemaSuite.SuiteSchema;
import lombok.val;

/**
 * Holds the compiler to the list of expectations for the JSON Schema Test
 * Suite. The build loads the suite and names its directory in a system
 * property. Without the property no schema is checked.
 */
@DisplayName("JSON Schema Test Suite")
class JsonSchemaSuiteTests {
    static final String ERROR_UNKNOWN_EXPECTATION = "The expectation '%s' is neither ACCEPTED, ACCEPTED_WITH_RUST_REGEX with the difference nor a problem at a pointer.";

    private static final String SUITE_PROPERTY = "sapl.jsonSchemaSuite";

    private static final Map<String, Expectation> EXPECTATIONS = expectations();

    private static final List<SuiteSchema> SUITE = suite();

    /** What the list of expectations states for one schema of the suite. */
    private sealed interface Expectation {
        String ACCEPTED_TEXT                 = "ACCEPTED";
        String ACCEPTED_WITH_RUST_REGEX_TEXT = "ACCEPTED_WITH_RUST_REGEX ";
        String PROBLEM_SEPARATOR             = " at ";

        static Expectation parse(String text) {
            if (ACCEPTED_TEXT.equals(text)) {
                return new Accepted();
            }
            if (text.startsWith(ACCEPTED_WITH_RUST_REGEX_TEXT)) {
                return new AcceptedWithRustRegex();
            }
            val problemAndPointer = text.split(PROBLEM_SEPARATOR, 2);
            if (problemAndPointer.length != 2) {
                throw new IllegalArgumentException(ERROR_UNKNOWN_EXPECTATION.formatted(text));
            }
            return new Rejected(SchemaProblem.valueOf(problemAndPointer[0]), problemAndPointer[1]);
        }
    }

    private record Accepted() implements Expectation {}

    private record AcceptedWithRustRegex() implements Expectation {}

    private record Rejected(SchemaProblem problem, String schemaPointer) implements Expectation {}

    private static Map<String, Expectation> expectations() {
        val expectations = new Properties();
        try (val list = JsonSchemaSuiteTests.class.getResourceAsStream("/suite-expectations.properties")) {
            expectations.load(requireNonNull(list));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return expectations.stringPropertyNames().stream().collect(
                toUnmodifiableMap(identity(), suiteCaseId -> Expectation.parse(expectations.getProperty(suiteCaseId))));
    }

    private static boolean isSuiteConfigured() {
        return System.getProperty(SUITE_PROPERTY) != null;
    }

    private static List<SuiteSchema> suite() {
        if (!isSuiteConfigured()) {
            return List.of();
        }
        try {
            return JsonSchemaSuite.schemas(Path.of(System.getProperty(SUITE_PROPERTY), "validation", "tests"));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static Stream<SuiteSchema> schemasExpectedAs(Class<? extends Expectation> expectation) {
        return SUITE.stream().filter(schema -> expectation.isInstance(EXPECTATIONS.get(schema.suiteCaseId())));
    }

    @Test
    @DisplayName("The list states an expectation for every schema of the suite and for no other")
    void listsEverySchema() {
        assumeTrue(isSuiteConfigured());
        assertThat(SUITE).isNotEmpty().extracting(SuiteSchema::suiteCaseId)
                .containsExactlyInAnyOrderElementsOf(EXPECTATIONS.keySet());
    }

    static Stream<Arguments> acceptedSchemas() {
        return schemasExpectedAs(Accepted.class)
                .map(schema -> arguments(schema.suiteCaseId(), schema.schema(), schema.examples()));
    }

    @MethodSource("acceptedSchemas")
    @ParameterizedTest(name = "{0}", allowZeroInvocations = true)
    @DisplayName("A schema listed as accepted compiles and gives every example the validity the suite states")
    void validatesExamplesOfAcceptedSchema(String suiteCaseId, Value schema, ArrayValue examples) {
        val compiledSchema = Schema.compile(schema, NO_VARIABLES, SchemaLimits.defaults());
        assertThat(examples).isNotEmpty().allSatisfy(example -> {
            val fields           = (ObjectValue) example;
            val expectedValidity = ((BooleanValue) requireNonNull(fields.get("valid"))).value();
            assertValidity(compiledSchema, fields.get("data"), expectedValidity);
        });
    }

    static Stream<Arguments> schemasWithRustRegex() {
        return schemasExpectedAs(AcceptedWithRustRegex.class)
                .map(schema -> arguments(schema.suiteCaseId(), schema.schema()));
    }

    @MethodSource("schemasWithRustRegex")
    @ParameterizedTest(name = "{0}", allowZeroInvocations = true)
    @DisplayName("A schema whose pattern means something else in Rust than in ECMAScript compiles")
    void compilesSchemaWithRustRegex(String suiteCaseId, Value schema) {
        assertThat(Schema.compile(schema, NO_VARIABLES, SchemaLimits.defaults())).isNotNull();
    }

    static Stream<Arguments> rejectedSchemas() {
        return schemasExpectedAs(Rejected.class).map(schema -> {
            val rejected = (Rejected) EXPECTATIONS.get(schema.suiteCaseId());
            return arguments(schema.suiteCaseId(), schema.schema(), rejected.problem(), rejected.schemaPointer());
        });
    }

    @MethodSource("rejectedSchemas")
    @ParameterizedTest(name = "{0} has {2} at {3}", allowZeroInvocations = true)
    @DisplayName("A schema listed as outside the profile is rejected with the listed problem at the listed pointer")
    void rejectsSchemaOutsideProfile(String suiteCaseId, Value schema, SchemaProblem problem, String schemaPointer) {
        assertRejected(schema, NO_VARIABLES, SchemaLimits.defaults(), problem, schemaPointer);
    }
}
