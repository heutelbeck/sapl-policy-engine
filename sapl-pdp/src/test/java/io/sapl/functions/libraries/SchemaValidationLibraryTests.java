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
package io.sapl.functions.libraries;

import com.github.valfirst.slf4jtest.TestLogger;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.keyword.PatternValidator;
import io.sapl.api.model.*;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.compiler.util.SchemaApplicationDepth.MAX_NESTED_APPLICATIONS;
import static io.sapl.compiler.util.SchemaApplicationDepth.applicationOf;
import static io.sapl.compiler.util.SchemaApplicationDepth.problemOfApplying;
import static io.sapl.compiler.util.SchemaDialectCompliance.problemOf;
import static io.sapl.functions.libraries.SchemaValidationLibrary.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SchemaValidationLibrary")
class SchemaValidationLibraryTests {

    private static final String TEXT_BEYOND_LIMIT = "a".repeat(LinearRegex.LIMITS.maxTextBytes() + 1);

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new SchemaValidationLibrary())).doesNotThrowAnyException();
    }

    @Test
    @Timeout(15)
    @DisplayName("a schema pattern that backtracking engines take exponential time for answers in linear time")
    void whenSchemaPatternWouldBacktrackCatastrophicallyThenAnswersQuickly() {
        val schema  = ObjectValue.builder().put("type", Value.of("string")).put("pattern", Value.of("(.*a){30}$"))
                .build();
        val hostile = Value.of("a".repeat(29) + "b".repeat(10_000));

        val result = isCompliant(hostile, schema);

        assertThat(result).isEqualTo(Value.FALSE);
    }

    private static List<Value> resultsOfEveryFunction(Value validationSubject, ObjectValue jsonSchema) {
        return List.of(isCompliant(validationSubject, jsonSchema),
                isCompliantWithExternalSchemas(validationSubject, jsonSchema, Value.EMPTY_ARRAY),
                validate(validationSubject, jsonSchema),
                validateWithExternalSchemas(validationSubject, jsonSchema, Value.EMPTY_ARRAY));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema with a pattern the regex engine refuses is an error in every function, never a compliant subject")
    void whenSchemaPatternRefusedThenEveryFunctionReturnsError(String description, String schema, String subject) {
        assertThat(resultsOfEveryFunction(json(subject), (ObjectValue) json(schema)))
                .allSatisfy(result -> assertThat(result).isInstanceOf(ErrorValue.class));
    }

    static Stream<Arguments> whenSchemaPatternRefusedThenEveryFunctionReturnsError() {
        return Stream.of(arguments("a look-ahead in pattern", """
                {"type": "string", "pattern": "^(?=.*[0-9]).{8,}$"}
                """, "\"password1\""), arguments("a backreference in a nested pattern", """
                {"type": "object", "properties": {"code": {"type": "string", "pattern": "(a)\\\\1"}}}
                """, "{}"), arguments("a look-behind in a patternProperties key", """
                {"type": "object", "patternProperties": {"(?<=x)y": {"type": "number"}}}
                """, "{\"other\": 1}"), arguments("a look-ahead in a branch the subject does not need", """
                {"anyOf": [{"type": "number"}, {"type": "string", "pattern": "(?!admin)"}]}
                """, "1"), arguments("a pattern too large to compile", """
                {"type": "string", "pattern": "(?:a{1000}){1000}"}
                """, "\"a\""));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a subject the regex engine cannot search is an error in every function, never a compliant subject")
    void whenSubjectCannotBeSearchedThenEveryFunctionReturnsError(String description, String schema,
            Value validationSubject) {
        assertThat(resultsOfEveryFunction(validationSubject, (ObjectValue) json(schema)))
                .allSatisfy(result -> assertThat(result).isInstanceOf(ErrorValue.class));
    }

    static Stream<Arguments> whenSubjectCannotBeSearchedThenEveryFunctionReturnsError() {
        return Stream
                .of(arguments("a negated pattern on a text beyond the text limit", """
                        {"not": {"pattern": ".*"}}
                        """, Value.of(TEXT_BEYOND_LIMIT)),
                        arguments("a patternProperties key on a name beyond the text limit", """
                                {"type": "object", "patternProperties": {".*": false}}
                                """, ObjectValue.builder().put(TEXT_BEYOND_LIMIT, Value.of(1)).build()),
                        arguments("a pattern behind a keyword that already failed", """
                                {"type": "number", "pattern": ".*"}
                                """, Value.of(TEXT_BEYOND_LIMIT)),
                        arguments("a pattern behind a subschema that already failed", """
                                {"allOf": [{"type": "number"}, {"pattern": ".*"}]}
                                """, Value.of(TEXT_BEYOND_LIMIT)),
                        arguments("a name beyond the text limit that no pattern of the schema reaches", """
                                {"anyOf": [{"type": "array"}, {"items": {"patternProperties": {".*": false}}}]}
                                """, ArrayValue.builder()
                                .add(ObjectValue.builder().put(TEXT_BEYOND_LIMIT, Value.of(1)).build()).build()),
                        arguments("a name beyond the text limit under a schema without patterns", """
                                {"type": "object"}
                                """, ObjectValue.builder().put(TEXT_BEYOND_LIMIT, Value.of(1)).build()));
    }

    @Test
    @DisplayName("a subject the regex engine cannot search leaves no trace in the log")
    void whenSubjectCannotBeSearchedThenNothingIsLogged() {
        val networkntLogs = List.of(getTestLogger(PatternValidator.class), getTestLogger(Dialect.class));
        networkntLogs.forEach(TestLogger::clearAll);

        val result = validate(Value.of(TEXT_BEYOND_LIMIT), (ObjectValue) json("""
                {"not": {"pattern": ".*"}}
                """));

        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(networkntLogs).allSatisfy(log -> assertThat(log.getAllLoggingEvents()).isEmpty());
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema pattern the regex engine refuses leaves no trace in the log, as subscriptions may supply schemas")
    void whenSchemaPatternRefusedThenNothingIsLogged(String description, String schema, String subject) {
        val jsonSchema    = (ObjectValue) json(schema);
        val networkntLogs = List.of(getTestLogger(PatternValidator.class), getTestLogger(Dialect.class));
        networkntLogs.forEach(TestLogger::clearAll);

        val result = validate(json(subject), jsonSchema);

        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(networkntLogs).allSatisfy(log -> assertThat(log.getAllLoggingEvents()).isEmpty());
    }

    static Stream<Arguments> whenSchemaPatternRefusedThenNothingIsLogged() {
        return Stream.of(arguments("a look-ahead in pattern", """
                {"type": "string", "pattern": "^(?=.*[0-9]).{8,}$"}
                """, "\"text\""), arguments("a look-behind in a patternProperties key", """
                {"type": "object", "patternProperties": {"(?<=x)y": {"type": "number"}}}
                """, "{\"other\": 1}"),
                arguments("a look-behind in a patternProperties key next to additionalProperties",
                        """
                                {"type": "object", "additionalProperties": false, "patternProperties": {"(?<=x)y": {"type": "number"}}}
                                """,
                        "{\"other\": 1}"),
                arguments("a look-ahead in pattern under the draft-07 dialect", """
                        {"$schema": "http://json-schema.org/draft-07/schema#", "type": "string", "pattern": "(?!admin)"}
                        """, "\"text\""));
    }

    @Test
    @DisplayName("an external schema with a pattern the regex engine refuses is an error, never a compliant subject")
    void whenExternalSchemaPatternRefusedThenError() {
        val externals = (ArrayValue) json("""
                [{"$id": "https://example.com/password", "type": "string", "pattern": "^(?=.*[0-9]).{8,}$"}]
                """);
        val schema    = (ObjectValue) json("""
                {"$ref": "https://example.com/password"}
                """);

        assertThat(isCompliantWithExternalSchemas(Value.of("password1"), schema, externals))
                .isInstanceOf(ErrorValue.class);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}: {1}")
    @DisplayName("a schema loads nothing but the schemas handed to it and the meta-schemas")
    void whenSchemaReferencesAnythingElseThenError(String keyword, String reference) {
        val schema          = ObjectValue.builder().put(keyword, Value.of(reference)).build();
        val nested          = (ObjectValue) json("""
                {"properties": {"amount": {"allOf": [{"%s": "%s"}]}}}""".formatted(keyword, reference));
        val handed          = ArrayValue.builder().add(json("""
                {"$id": "https://example.com/amount", "%s": "%s"}""".formatted(keyword, reference))).build();
        val viaHandedSchema = (ObjectValue) json("""
                {"$ref": "https://example.com/amount"}
                """);

        assertThat(List.of(validateWithExternalSchemas(Value.of("text"), schema, Value.EMPTY_ARRAY),
                validateWithExternalSchemas(Value.of(5), schema, Value.EMPTY_ARRAY),
                validateWithExternalSchemas(json("{\"amount\": 5}"), nested, Value.EMPTY_ARRAY),
                validateWithExternalSchemas(Value.of(5), viaHandedSchema, handed)))
                .allSatisfy(result -> assertThat(result).isInstanceOf(ErrorValue.class));
    }

    static Stream<Arguments> whenSchemaReferencesAnythingElseThenError() throws IOException {
        val file = Files.createTempFile("only-integers", ".json");
        Files.writeString(file, """
                {"type": "integer"}""");
        file.toFile().deleteOnExit();
        val references = List.of("classpath:schemas/only-integers.json", "resource:schemas/only-integers.json",
                "classpath:draft/2020-12/schema", "CLASSPATH:schemas/only-integers.json", file.toUri().toString(),
                "jar:file:///tmp/a.jar!/schema.json", "http://127.0.0.1:9/schema", "https://example.com/unknown",
                "mem://other");
        return Stream.of("$ref", "$schema")
                .flatMap(keyword -> references.stream().map(reference -> arguments(keyword, reference)));
    }

    @Test
    @DisplayName("a base of the classpath cannot make a relative reference read a resource of the PDP")
    void whenBaseNamesTheClasspathThenRelativeReferenceIsRefused() {
        val schema = (ObjectValue) json("""
                {"$id": "classpath:schemas/", "$ref": "only-integers.json"}
                """);

        assertThat(List.of(validateWithExternalSchemas(Value.of("text"), schema, Value.EMPTY_ARRAY),
                validateWithExternalSchemas(Value.of(5), schema, Value.EMPTY_ARRAY)))
                .allSatisfy(result -> assertThat(result).isInstanceOf(ErrorValue.class));
    }

    @Test
    void whenValidatingErrorValueThenPropagatesError() {
        val schema     = ObjectValue.builder().put("type", Value.of("string")).build();
        val errorValue = Value.error("test error");

        val result = validate(errorValue, schema);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenValidateReturnsNonCompliantThenStructuredResultWithErrors() {
        val schema = ObjectValue.builder().put("type", Value.of("object"))
                .put("properties",
                        ObjectValue.builder().put("name", ObjectValue.builder().put("type", Value.of("string")).build())
                                .put("age", ObjectValue.builder().put("type", Value.of("integer")).build()).build())
                .build();

        val subject = ObjectValue.builder().put("name", Value.of("Alice")).put("age", Value.of("25")) // Should be
                                                                                                      // integer, not
                                                                                                      // string
                .build();

        val result = validate(subject, schema);

        assertThat(result).isInstanceOf(ObjectValue.class);
        val resultObj = (ObjectValue) result;
        assertThat(resultObj.get("valid")).isNotNull().isEqualTo(Value.FALSE);
        val errors = (ArrayValue) resultObj.get("errors");
        assertThat(errors).isNotEmpty();

        val firstError = (ObjectValue) errors.getFirst();
        assertThat(firstError).satisfies(actual -> assertThat(actual.containsKey("path")).isTrue(),
                actual -> assertThat(actual.containsKey("message")).isTrue(),
                actual -> assertThat(actual.containsKey("type")).isTrue(),
                actual -> assertThat(actual.containsKey("schemaPath")).isTrue());
    }

    @Test
    @Timeout(30)
    @DisplayName("when many array elements are matched against a pattern that would backtrack catastrophically then the validation answers quickly")
    void whenManyElementsMatchBacktrackingPatternThenValidationAnswersQuickly() {
        // A schema "pattern" keyword is matched once per array element. Each match takes
        // time linear in the length of the element, so the whole validation scales
        // linearly with the element count.
        val itemSchema  = ObjectValue.builder().put("type", Value.of("string")).put("pattern", Value.of("(.*a){30}$"))
                .build();
        val arraySchema = ObjectValue.builder().put("type", Value.of("array")).put("items", itemSchema).build();

        val hostileElement = Value.of("a".repeat(24));
        val arrayBuilder   = ArrayValue.builder();
        for (int i = 0; i < 1_000; i++) {
            arrayBuilder.add(hostileElement);
        }
        val hostileArray = arrayBuilder.build();

        val result = isCompliant(hostileArray, arraySchema);

        assertThat(result).isEqualTo(Value.FALSE);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("numeric schema constraints compare exact quantities in subjects and schemas")
    void whenNumbersAreValidatedThenExactQuantitiesDetermineCompliance(String description, Value subject,
            ObjectValue schema, boolean compliant) {
        val external  = ObjectValue.builder().putAll(schema).put("$id", Value.of("https://example.com/exact-number"))
                .build();
        val externals = Value.ofArray(external);
        val reference = ObjectValue.builder().put("$ref", Value.of("https://example.com/exact-number")).build();

        assertThat(List.of(isCompliant(subject, schema), isCompliantWithExternalSchemas(subject, reference, externals)))
                .containsOnly(Value.of(compliant));
        assertThat(List.of(validate(subject, schema), validateWithExternalSchemas(subject, reference, externals)))
                .allSatisfy(result -> assertThat(result).isInstanceOfSatisfying(ObjectValue.class,
                        object -> assertThat(object).containsEntry("valid", Value.of(compliant)).hasEntrySatisfying(
                                "errors", errors -> assertThat(errors).isInstanceOfSatisfying(ArrayValue.class,
                                        entries -> assertThat(entries.isEmpty()).isEqualTo(compliant)))));
    }

    static Stream<Arguments> whenNumbersAreValidatedThenExactQuantitiesDetermineCompliance() {
        return Stream.of(
                numericConstraint("a decimal above a maximum", "0.10000000000000000001", "maximum", "0.1", false),
                numericConstraint("a decimal at a maximum", "0.10000000000000000001", "maximum",
                        "0.10000000000000000001", true),
                numericConstraint("a precise maximum below an integer", "1", "maximum", "0.99999999999999999", false),
                numericConstraint("a decimal below a minimum", "0.09999999999999999999", "minimum", "0.1", false),
                numericConstraint(
                        "a precise minimum above a decimal", "0.1", "minimum", "0.10000000000000000001", false),
                numericConstraint("a decimal at a minimum", "0.1", "minimum", "0.10", true),
                numericConstraint("an integer below an exclusive maximum", "1", "exclusiveMaximum",
                        "1.0000000000000000001", true),
                numericConstraint("a decimal at an exclusive maximum", "1.0000000000000000001", "exclusiveMaximum",
                        "1.0000000000000000001", false),
                numericConstraint("a decimal above an exclusive maximum", "1.0000000000000000002", "exclusiveMaximum",
                        "1.0000000000000000001", false),
                numericConstraint("an integer above an exclusive minimum", "1", "exclusiveMinimum",
                        "0.99999999999999999", true),
                numericConstraint("a decimal at an exclusive minimum", "0.99999999999999999", "exclusiveMinimum",
                        "0.99999999999999999", false),
                numericConstraint("a decimal below an exclusive minimum", "0.99999999999999998", "exclusiveMinimum",
                        "0.99999999999999999", false),
                numericConstraint("a decimal different from an integer const", "1.0000000000000000001", "const", "1",
                        false),
                numericConstraint("an integer different from a decimal const", "1", "const", "1.0000000000000000001",
                        false),
                numericConstraint("equal decimals with different scales", "1.2300", "const", "123e-2", true),
                numericConstraint("adjacent integers beyond u64", "18446744073709551617", "const",
                        "18446744073709551616", false),
                numericConstraint("the integer above u64 maximum", "18446744073709551616", "const",
                        "18446744073709551615", false),
                numericConstraint("the integer above i64 maximum", "9223372036854775808", "const",
                        "9223372036854775807", false),
                numericConstraint("the integer below i64 minimum", "-9223372036854775809", "const",
                        "-9223372036854775808", false),
                numericConstraint("adjacent negative integers beyond i64", "-9223372036854775810", "maximum",
                        "-9223372036854775809", true),
                numericConstraint("a negative integer above a maximum beyond i64", "-9223372036854775809", "maximum",
                        "-9223372036854775810", false),
                numericConstraint("adjacent integers beyond the f64 exact range", "9007199254740993", "const",
                        "9007199254740992", false),
                numericConstraint("adjacent negative integers beyond the f64 exact range", "-9007199254740993", "const",
                        "-9007199254740992", false),
                numericConstraint("an integer above a maximum beyond u64", "18446744073709551617", "maximum",
                        "18446744073709551616", false),
                numericConstraint("an integer below a minimum beyond u64", "18446744073709551616", "minimum",
                        "18446744073709551617", false),
                numericConstraint("an exact decimal multiple", "0.3", "multipleOf", "0.1", true),
                numericConstraint("an inexact decimal multiple", "1.0000000000000000001", "multipleOf", "0.1", false),
                numericConstraint("a precise divisor different from one tenth", "1", "multipleOf",
                        "0.10000000000000000001", false),
                numericConstraint("an odd integer beyond u64", "18446744073709551617", "multipleOf", "2", false),
                numericConstraint("an even integer beyond u64", "18446744073709551616", "multipleOf", "2", true),
                numericConstraint("a positive number at the smallest allowed scale", "1e-1000", "maximum", "0", false),
                numericConstraint("zero below the smallest positive scale", "0", "minimum", "1e-1000", false),
                numericConstraint("equal numbers at the smallest allowed scale", "1e-1000", "const", "1E-1000", true),
                numericConstraint("a negative number at the smallest allowed scale", "-1e-1000", "minimum", "0", false),
                numericConstraint("a number at the largest allowed exponent", "1e1000", "maximum", "9e999", false),
                numericConstraint("a number at the largest allowed exponent equals itself", "1e1000", "const", "1e1000",
                        true),
                arguments("a decimal outside an enum", exactNumber("1.0000000000000000001"),
                        ObjectValue.builder().put("enum", Value.ofArray(exactNumber("1"), exactNumber("2"))).build(),
                        false),
                arguments("an integer outside an enum beyond u64", exactNumber("18446744073709551617"),
                        ObjectValue.builder()
                                .put("enum", Value.ofArray(exactNumber("18446744073709551616"), exactNumber("0")))
                                .build(),
                        false),
                arguments("equal enum members with different scales", exactNumber("1.2300"),
                        ObjectValue.builder().put("enum", Value.ofArray(exactNumber("123e-2"), exactNumber("0")))
                                .build(),
                        true),
                arguments("distinct precise decimals are unique",
                        Value.ofArray(exactNumber("1"), exactNumber("1.0000000000000000001")),
                        ObjectValue.builder().put("uniqueItems", Value.TRUE).build(), true),
                arguments("equal decimals with different scales are not unique",
                        Value.ofArray(exactNumber("1.2300"), exactNumber("123e-2")),
                        ObjectValue.builder().put("uniqueItems", Value.TRUE).build(), false),
                arguments("distinct integers beyond u64 are unique",
                        Value.ofArray(exactNumber("18446744073709551616"), exactNumber("18446744073709551617")),
                        ObjectValue.builder().put("uniqueItems", Value.TRUE).build(), true),
                arguments("nested numeric differences do not equal a const",
                        ObjectValue.builder().put("amount", Value.ofArray(exactNumber("1.0000000000000000001")))
                                .build(),
                        ObjectValue.builder()
                                .put("const",
                                        ObjectValue.builder().put("amount", Value.ofArray(exactNumber("1"))).build())
                                .build(),
                        false),
                arguments("nested equal numbers with different scales are not unique",
                        Value.ofArray(ObjectValue.builder().put("amount", Value.ofArray(exactNumber("1.2300"))).build(),
                                ObjectValue.builder().put("amount", Value.ofArray(exactNumber("123e-2"))).build()),
                        ObjectValue.builder().put("uniqueItems", Value.TRUE).build(), false),
                arguments("a precise fraction is not an integer", exactNumber("1.0000000000000000001"),
                        ObjectValue.builder().put("type", Value.of("integer")).build(), false),
                arguments("a large scaled whole number is an integer", exactNumber("18446744073709551616.00"),
                        ObjectValue.builder().put("type", Value.of("integer")).build(), true),
                arguments("distinct precise decimals in a longer array are unique",
                        Value.ofArray(exactNumber("1"), exactNumber("1.0000000000000000001"), Value.of(0), Value.of(2),
                                Value.of(3), Value.of(4), Value.of(5), Value.of(6), Value.of(7), Value.of(8),
                                Value.of(9), Value.of(10), Value.of(11), Value.of(12), Value.of(13), Value.of(14),
                                Value.of(15)),
                        ObjectValue.builder().put("uniqueItems", Value.TRUE).build(), true),
                arguments("equal decimals in a longer array are not unique",
                        Value.ofArray(exactNumber("1.2300"), exactNumber("123e-2"), Value.of(0), Value.of(2),
                                Value.of(3), Value.of(4), Value.of(5), Value.of(6), Value.of(7), Value.of(8),
                                Value.of(9), Value.of(10), Value.of(11), Value.of(12), Value.of(13), Value.of(14),
                                Value.of(15)),
                        ObjectValue.builder().put("uniqueItems", Value.TRUE).build(), false));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that cannot be applied is an error that says the validation failed, with the reason")
    void whenSchemaCannotBeAppliedThenErrorSaysValidationFailedWithTheReason(String description, String schema) {
        val jsonSchema = (ObjectValue) json(schema);
        val reason     = problemOfApplying(ValueJsonMarshaller.toJsonNode(jsonSchema), Map.of()).orElseThrow();
        assertThat(List.of(validate(Value.of(1), jsonSchema), isCompliant(Value.of(1), jsonSchema)))
                .containsOnly(Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason)));
    }

    private static Stream<Arguments> whenSchemaCannotBeAppliedThenErrorSaysValidationFailedWithTheReason() {
        val nesting = ValueJsonMarshaller.MAX_DEPTH - 1;
        return Stream.of(arguments("a reference that leads back to its own schema", """
                {"allOf": [{"$ref": "#"}]}
                """), arguments("more schemas within one another than allowed",
                "{\"not\": ".repeat(nesting) + "{}" + "}".repeat(nesting)));
    }

    @Test
    @DisplayName("a schema that is no JSON Schema of its dialect is an error that says the validation failed, with the reason")
    void whenSchemaIsNoSchemaOfItsDialectThenErrorSaysValidationFailedWithTheReason() {
        val jsonSchema = (ObjectValue) json("""
                {"type": 5}
                """);
        val registry   = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        val inline     = registry.getSchema(SchemaLocation.of(INLINE_SCHEMA),
                ValueJsonMarshaller.toJsonNode(jsonSchema));
        val reason     = problemOf(registry, inline, INLINE_SCHEMA).orElseThrow();
        assertThat(List.of(validate(Value.of(1), jsonSchema), isCompliant(Value.of(1), jsonSchema)))
                .containsOnly(Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason)));
    }

    @Test
    @DisplayName("a value nested deeper than JSON may be is an error that says the validation failed, with the reason")
    void whenValueIsNestedTooDeeplyThenErrorSaysValidationFailedWithTheReason() {
        Value value = Value.EMPTY_ARRAY;
        for (var level = 0; level <= ValueJsonMarshaller.MAX_DEPTH + 1; level++) {
            value = Value.ofArray(value);
        }
        val tooDeep = value;
        val reason  = catchThrowable(() -> ValueJsonMarshaller.toJsonNode(tooDeep)).getMessage();
        val schema  = (ObjectValue) json("{}");
        assertThat(List.of(validate(tooDeep, schema), isCompliant(tooDeep, schema)))
                .containsOnly(Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason)));
    }

    @Test
    @DisplayName("a schema that applies too many schemas within one another is an error")
    void whenSchemaAppliesTooManySchemasWithinOneAnotherThenError() {
        val nesting = ValueJsonMarshaller.MAX_DEPTH - 1;
        val schema  = (ObjectValue) json("{\"not\": ".repeat(nesting) + "{}" + "}".repeat(nesting));
        assertThat(List.of(validate(Value.of(1), schema), isCompliant(Value.of(1), schema)))
                .allSatisfy(answer -> assertThat(answer).isInstanceOf(ErrorValue.class));
    }

    @Test
    @DisplayName("a schema that references itself for a part of the value validates a value as deep as the limit allows and is an error for a deeper one, whatever it holds")
    void whenRecursiveSchemaAppliesMoreSchemasThanAllowedToAValueThenError() {
        val schema      = (ObjectValue) json(
                """
                        {"$defs": {"a": {"maxLength": 1, "items": {"allOf": [{}, {"allOf": [{}, {"allOf": [{}, {"allOf": [{}, {"$ref": "#/$defs/a"}]}]}]}]}}}, "$ref": "#/$defs/a"}
                        """);
        val application = applicationOf(ValueJsonMarshaller.toJsonNode(schema), Map.of());
        // The schema a, the four schemas of its body and the reference back to a for each
        // level. The schema itself and the schema a for the text come on top of the levels.
        val deepest = (MAX_NESTED_APPLICATIONS - 2) / 6;
        val tooDeep = nestedArrays(deepest + 1, "o");
        val reason  = application.problemOfApplyingTo(ValueJsonMarshaller.toJsonNode(tooDeep)).orElseThrow();
        assertThat(List.of(isCompliant(nestedArrays(deepest, "o"), schema),
                isCompliant(nestedArrays(deepest, "no"), schema), isCompliant(tooDeep, schema),
                validate(tooDeep, schema), isCompliant(nestedArrays(deepest + 1, "no"), schema)))
                .containsExactly(Value.TRUE, Value.FALSE, Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason)),
                        Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason)),
                        Value.error(ERROR_SCHEMA_VALIDATION_FAILED.formatted(reason)));
    }

    // Arrays within one another around a text.
    private static Value nestedArrays(int levels, String text) {
        Value value = Value.of(text);
        for (var level = 0; level < levels; level++) {
            value = Value.ofArray(value);
        }
        return value;
    }

    @Test
    @DisplayName("a provided schema that declares no dialect is read by the dialect of the schema that references it")
    void whenProvidedSchemaDeclaresNoDialectThenItIsReadByTheDialectOfTheReferencingSchema() {
        val schema    = (ObjectValue) json("""
                {"$schema": "http://json-schema.org/draft-04/schema#", "$ref": "urn:ward:age"}
                """);
        val externals = json("""
                [{"$id": "urn:ward:age", "minimum": 18, "exclusiveMinimum": true}]
                """);
        assertThat(List.of(isCompliantWithExternalSchemas(Value.of(18), schema, externals),
                isCompliantWithExternalSchemas(Value.of(19), schema, externals)))
                .containsExactly(Value.FALSE, Value.TRUE);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a provided schema that references a schema only the referencing schema identifies is an error")
    void whenProvidedSchemaReferencesSchemaOnlyTheReferencingSchemaIdentifiesThenError(String description,
            String schema, String externalSchemas) {
        val jsonSchema = (ObjectValue) json(schema);
        val externals  = json(externalSchemas);
        val subject    = json("""
                {"staff": "alice"}
                """);
        assertThat(List.of(validateWithExternalSchemas(subject, jsonSchema, externals),
                isCompliantWithExternalSchemas(subject, jsonSchema, externals)))
                .allSatisfy(answer -> assertThat(answer).isInstanceOf(ErrorValue.class));
    }

    private static Stream<Arguments> whenProvidedSchemaReferencesSchemaOnlyTheReferencingSchemaIdentifiesThenError() {
        return Stream.of(arguments("a schema in the definitions of the referencing schema", """
                {"$defs": {"badge": {"$id": "urn:ward:badge", "type": "string"}}, "$ref": "urn:ward:staff"}
                """, """
                [{"$id": "urn:ward:staff", "$ref": "urn:ward:badge"}]
                """),
                arguments("the referencing schema itself",
                        """
                                {"$id": "urn:ward:record", "$defs": {"badge": {"type": "string"}}, "properties": {"staff": {"$ref": "urn:ward:staff"}}}
                                """,
                        """
                                [{"$id": "urn:ward:staff", "$ref": "urn:ward:record#/$defs/badge"}]
                                """));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema whose reference leads back to its own schema without reading further into the value is an error, also for a value that never reaches the reference")
    void whenReferenceLeadsBackToItsOwnSchemaThenError(String description, String schema, String externalSchemas) {
        val jsonSchema = (ObjectValue) json(schema);
        val externals  = json(externalSchemas);
        val subject    = Value.of("n-17");
        assertThat(List.of(validateWithExternalSchemas(subject, jsonSchema, externals),
                isCompliantWithExternalSchemas(subject, jsonSchema, externals)))
                .allSatisfy(answer -> assertThat(answer).isInstanceOf(ErrorValue.class));
    }

    private static Stream<Arguments> whenReferenceLeadsBackToItsOwnSchemaThenError() {
        return Stream.of(arguments("a schema that is its own reference", """
                {"$ref": "#"}
                """, "[]"), arguments("through anyOf, behind an alternative that accepts the value", """
                {"anyOf": [{"type": "string"}, {"$ref": "#"}]}
                """, "[]"), arguments("through a then the value does not take", """
                {"if": {"type": "number"}, "then": {"$ref": "#"}}
                """, "[]"), arguments("a definition that no reference names", """
                {"type": "string", "$defs": {"staff": {"$ref": "#/$defs/staff"}}}
                """, "[]"), arguments("a definition of a referenced external schema that no reference names", """
                {"$ref": "urn:ward:staff"}
                """, """
                [{"$id": "urn:ward:staff", "type": "string", "$defs": {"nurse": {"$ref": "#/$defs/nurse"}}}]
                """));
    }

    @Test
    @Timeout(30)
    @DisplayName("a recursive schema whose application to a value within the limit exhausts the stack of a thread with a small one is an error that says so, not an escape")
    void whenApplyingSchemaExhaustsStackThenError() throws InterruptedException {
        val body = 4;
        // The schema a, its body and the reference back to a for each level. The schema
        // itself and the schema a for the number come on top of the levels.
        val levels              = (MAX_NESTED_APPLICATIONS - 2) / (1 + body + 1);
        val subject             = json("[".repeat(levels) + "1" + "]".repeat(levels));
        val schema              = (ObjectValue) json("""
                {"$defs": {"a": {"items": %s{"$ref": "#/$defs/a"}%s}}, "$ref": "#/$defs/a"}
                """.formatted("{\"allOf\": [".repeat(body), "]}".repeat(body)));
        val answer              = new AtomicReference<Value>();
        val thread              = new Thread(null, () -> answer.set(isCompliant(subject, schema)), "small-stack",
                64 * 1024);
        val onTheStackOfTheTest = isCompliant(subject, schema);
        thread.start();
        thread.join();
        assertThat(List.of(onTheStackOfTheTest, answer.get())).containsExactly(Value.TRUE,
                Value.error(ERROR_STACK_EXHAUSTED));
    }

    private static Arguments numericConstraint(String description, String subject, String keyword, String operand,
            boolean compliant) {
        val schema = ObjectValue.builder().put(keyword, exactNumber(operand)).build();
        return arguments(description, exactNumber(subject), schema, compliant);
    }

    private static Value exactNumber(String number) {
        return Value.of(new BigDecimal(number));
    }

}
