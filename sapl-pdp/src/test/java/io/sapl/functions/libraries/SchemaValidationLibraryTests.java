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
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.libraries.SchemaValidationLibrary.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema pattern matches any part of the text, and $ only at the end of the text")
    void whenSchemaPatternMatchedThenSemanticsOfJsonSchemaApply(String description, String pattern, String text,
            boolean compliant) {
        val schema = ObjectValue.builder().put("type", Value.of("string")).put("pattern", Value.of(pattern)).build();
        assertThat(isCompliant(Value.of(text), schema)).isEqualTo(Value.of(compliant));
    }

    static Stream<Arguments> whenSchemaPatternMatchedThenSemanticsOfJsonSchemaApply() {
        return Stream.of(arguments("a part of the text", "[0-9]{5}", "zip 12345", true),
                arguments("an anchored pattern", "^[0-9]{5}$", "12345", true),
                arguments("a line feed before the end", "^[0-9]{5}$", "12345\n", false),
                arguments("a long form Unicode property", "^\\p{Letter}+$", "caf\u00e9", true));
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

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "https://json-schema.org/draft/2020-12/schema",
            "https://json-schema.org/draft/2019-09/schema", "http://json-schema.org/draft-07/schema#" })
    @DisplayName("a meta-schema can be named as the dialect of a schema")
    void whenSchemaNamesMetaSchemaAsDialectThenItIsValidated(String dialect) {
        val schema = ObjectValue.builder().put("$schema", Value.of(dialect)).put("type", Value.of("integer")).build();

        assertThat(List.of(isCompliant(Value.of(5), schema), isCompliant(Value.of("text"), schema)))
                .containsExactly(Value.TRUE, Value.FALSE);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that references itself below a part of the value validates recursive structures")
    void whenSchemaReferencesItselfBelowPartOfValueThenRecursiveStructureIsValidated(String subject, boolean complies) {
        val tree = (ObjectValue) json("""
                {
                  "type": "object",
                  "required": ["name"],
                  "properties": {
                    "name": {"type": "string"},
                    "children": {"type": "array", "items": {"$ref": "#"}}
                  }
                }
                """);

        assertThat(isCompliant(json(subject), tree)).isEqualTo(Value.of(complies));
    }

    static Stream<Arguments> whenSchemaReferencesItselfBelowPartOfValueThenRecursiveStructureIsValidated() {
        return Stream.of(arguments("""
                {"name": "root", "children": [{"name": "a", "children": [{"name": "b"}]}]}""", true), arguments("""
                {"name": "root", "children": [{"name": "a", "children": [{"children": []}]}]}""", false), arguments("""
                {"name": "root", "children": [5]}""", false));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { """
            {"$ref": "#"}""", """
            {"not": {"$ref": "#"}}""", """
            {"allOf": [{"type": "string"}, {"$ref": "#"}]}""", """
            {"$defs": {"a": {"$ref": "#/$defs/b"}, "b": {"$ref": "#/$defs/a"}}, "$ref": "#/$defs/a"}""" })
    @DisplayName("a schema that leads back to itself without reading into the value is refused")
    void whenSchemaLeadsBackToItselfWithoutReadingIntoValueThenError(String schema) {
        assertThat(isCompliant(Value.of("text"), (ObjectValue) json(schema))).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("an unresolvable $ref makes the schema un-compilable and yields an ErrorValue, not a false validation result")
    void whenSchemaHasUnresolvableRefThenErrorValue() {
        val brokenSchema = ObjectValue.builder().put("$ref", Value.of("#/$defs/missing")).build();

        val result = validateWithExternalSchemas(Value.of("x"), brokenSchema, Value.EMPTY_ARRAY);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenValidatingCompliantValueThenReturnsTrue() {
        val schema = ObjectValue.builder().put("type", Value.of("boolean")).build();

        val result = isCompliant(Value.TRUE, schema);

        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
    }

    @Test
    void whenValidatingNonCompliantValueThenReturnsFalse() {
        val schema = ObjectValue.builder().put("type", Value.of("boolean")).build();

        val result = isCompliant(Value.of(123), schema);

        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.FALSE);
    }

    @Test
    void whenValidatingUndefinedValueThenReturnsFalse() {
        val schema = ObjectValue.builder().put("type", Value.of("string")).build();

        val result = validate(Value.UNDEFINED, schema);

        assertThat(result).isInstanceOf(ObjectValue.class);
        val resultObj = (ObjectValue) result;
        assertThat(resultObj).satisfies(actual -> assertThat(actual.get("valid")).isNotNull().isEqualTo(Value.FALSE),
                actual -> assertThat((ArrayValue) actual.get("errors")).isEmpty());
    }

    @Test
    void whenValidatingErrorValueThenPropagatesError() {
        val schema     = ObjectValue.builder().put("type", Value.of("string")).build();
        val errorValue = Value.error("test error");

        val result = validate(errorValue, schema);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenValidateReturnsCompliantThenStructuredResultCorrect() {
        val schema = ObjectValue.builder().put("type", Value.of("object"))
                .put("properties",
                        ObjectValue.builder().put("name", ObjectValue.builder().put("type", Value.of("string")).build())
                                .put("age", ObjectValue.builder().put("type", Value.of("integer")).build()).build())
                .build();

        val subject = ObjectValue.builder().put("name", Value.of("Alice")).put("age", Value.of(25)).build();

        val result = validate(subject, schema);

        assertThat(result).isInstanceOf(ObjectValue.class);
        val resultObj = (ObjectValue) result;
        assertThat(resultObj).containsKey("valid").containsKey("errors").satisfies(
                actual -> assertThat(actual.get("valid")).isNotNull().isEqualTo(Value.TRUE),
                actual -> assertThat((ArrayValue) actual.get("errors")).isEmpty());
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
    void whenValidateWithExternalSchemasThenReferencesAreResolved() {
        val coordinatesSchema = ObjectValue.builder().put("$id", Value.of("https://example.com/coordinates"))
                .put("$schema", Value.of("https://json-schema.org/draft/2020-12/schema"))
                .put("type", Value.of("object"))
                .put("properties",
                        ObjectValue.builder().put("x", ObjectValue.builder().put("type", Value.of("integer")).build())
                                .put("y", ObjectValue.builder().put("type", Value.of("integer")).build())
                                .put("z", ObjectValue.builder().put("type", Value.of("integer")).build()).build())
                .build();

        val externals = ArrayValue.builder().add(coordinatesSchema).build();

        val triangleSchema = ObjectValue.builder().put("$id", Value.of("https://example.com/triangle"))
                .put("type", Value.of("object"))
                .put("properties", ObjectValue.builder()
                        .put("A",
                                ObjectValue.builder().put("$ref", Value.of("https://example.com/coordinates")).build())
                        .put("B",
                                ObjectValue.builder().put("$ref", Value.of("https://example.com/coordinates")).build())
                        .put("C",
                                ObjectValue.builder().put("$ref", Value.of("https://example.com/coordinates")).build())
                        .build())
                .build();

        val validTriangle = ObjectValue.builder()
                .put("A",
                        ObjectValue.builder().put("x", Value.of(1)).put("y", Value.of(2)).put("z", Value.of(3)).build())
                .put("B",
                        ObjectValue.builder().put("x", Value.of(1)).put("y", Value.of(2)).put("z", Value.of(3)).build())
                .put("C",
                        ObjectValue.builder().put("x", Value.of(1)).put("y", Value.of(2)).put("z", Value.of(3)).build())
                .build();

        val result = isCompliantWithExternalSchemas(validTriangle, triangleSchema, externals);

        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.TRUE);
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

    @Test
    void whenValidateWithExternalSchemasAndInvalidDataThenReturnsFalse() {
        val coordinatesSchema = ObjectValue.builder().put("$id", Value.of("https://example.com/coordinates"))
                .put("$schema", Value.of("https://json-schema.org/draft/2020-12/schema"))
                .put("type", Value.of("object"))
                .put("properties",
                        ObjectValue.builder().put("x", ObjectValue.builder().put("type", Value.of("integer")).build())
                                .put("y", ObjectValue.builder().put("type", Value.of("integer")).build())
                                .put("z", ObjectValue.builder().put("type", Value.of("integer")).build()).build())
                .build();

        val externals = ArrayValue.builder().add(coordinatesSchema).build();

        val triangleSchema = ObjectValue.builder().put("$id", Value.of("https://example.com/triangle"))
                .put("type", Value.of("object"))
                .put("properties",
                        ObjectValue.builder().put("A",
                                ObjectValue.builder().put("$ref", Value.of("https://example.com/coordinates")).build())
                                .build())
                .build();

        val invalidTriangle = ObjectValue.builder().put("A", ObjectValue.builder().put("x", Value.of("not a number"))
                .put("y", Value.of(2)).put("z", Value.of(3)).build()).build();

        val result = isCompliantWithExternalSchemas(invalidTriangle, triangleSchema, externals);

        assertThat(result).isInstanceOf(BooleanValue.class).isEqualTo(Value.FALSE);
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

    @Test
    @DisplayName("a schema that applies as many schemas within one another as allowed is validated")
    void whenSchemaAppliesAsManySchemasAsAllowedThenItIsValidated() {
        val answers = List.of(isCompliant(Value.of(1), nestedSchema(MAX_SCHEMA_DEPTH, "not")),
                isCompliant(Value.of(1), nestedSchema(MAX_SCHEMA_DEPTH, "allOf")),
                isCompliant(Value.of(1), chainedSchema(MAX_SCHEMA_DEPTH)));
        assertThat(answers).containsExactly(Value.of((MAX_SCHEMA_DEPTH - 1) % 2 == 0), Value.TRUE,
                Value.of((MAX_SCHEMA_DEPTH - 1) / 2 % 2 == 0));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema that applies more schemas within one another than allowed is an error, also through references")
    void whenSchemaAppliesMoreSchemasThanAllowedThenError(String description, ObjectValue schema) {
        val expected = Value.error(ERROR_SCHEMA_TOO_DEEP.formatted(MAX_SCHEMA_DEPTH));
        assertThat(List.of(validate(Value.of(1), schema), isCompliant(Value.of(1), schema))).containsExactly(expected,
                expected);
    }

    private static Stream<Arguments> whenSchemaAppliesMoreSchemasThanAllowedThenError() {
        return Stream.of(arguments("nested by not", nestedSchema(MAX_SCHEMA_DEPTH + 1, "not")),
                arguments("nested by allOf", nestedSchema(MAX_SCHEMA_DEPTH + 1, "allOf")),
                arguments("a chain of references just beyond the limit", chainedSchema(MAX_SCHEMA_DEPTH + 2)),
                arguments("a long chain of references", chainedSchema(5000)));
    }

    @Timeout(30)
    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a schema whose application exhausts the stack is an error that says so, not an escape")
    void whenApplyingSchemaExhaustsStackThenError(String description, Value subject, ObjectValue schema)
            throws InterruptedException {
        val answer = new AtomicReference<Value>();
        val thread = new Thread(null, () -> answer.set(isCompliant(subject, schema)), "small-stack", 1024 * 1024);
        thread.start();
        thread.join();
        assertThat(answer.get()).isEqualTo(Value.error(ERROR_STACK_EXHAUSTED));
    }

    private static Stream<Arguments> whenApplyingSchemaExhaustsStackThenError() {
        val body   = MAX_SCHEMA_DEPTH - 3;
        val levels = 499;
        return Stream.of(
                arguments("a schema that is its own reference", Value.of("x"),
                        ObjectValue.builder().put("$ref", Value.of("#")).build()),
                arguments("a recursive schema on a value as deep as allowed",
                        json("[".repeat(levels) + "1" + "]".repeat(levels)), (ObjectValue) json("""
                                {"$defs": {"a": {"items": %s{"$ref": "#/$defs/a"}%s}}, "$ref": "#/$defs/a"}
                                """.formatted("{\"allOf\": [".repeat(body), "]}".repeat(body)))));
    }

    private static ObjectValue nestedSchema(int depth, String keyword) {
        val open  = "allOf".equals(keyword) ? "{\"allOf\": [" : "{\"not\": ";
        val close = "allOf".equals(keyword) ? "]}" : "}";
        return (ObjectValue) json(open.repeat(depth - 1) + "{}" + close.repeat(depth - 1));
    }

    private static ObjectValue chainedSchema(int depth) {
        val links       = (depth - 1) / 2;
        val definitions = new StringBuilder();
        for (var link = 0; link < links; link++) {
            val next = link + 1 == links ? "{}" : "{\"$ref\": \"#/$defs/d%d\"}".formatted(link + 1);
            if (link > 0) {
                definitions.append(", ");
            }
            definitions.append("\"d%d\": {\"not\": %s}".formatted(link, next));
        }
        return (ObjectValue) json("{\"$defs\": {%s}, \"$ref\": \"#/$defs/d0\"}".formatted(definitions));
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
