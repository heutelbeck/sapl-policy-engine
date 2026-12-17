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
package io.sapl.compiler.policy;

import io.sapl.api.model.*;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.ast.*;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.policy.SchemaValidatorCompiler.PrecompiledSchemaValidator;
import io.sapl.compiler.util.LinearRegex;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.compiler.policy.SchemaValidatorCompiler.compileValidator;
import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Compilation of enforced schemas")
class SchemaValidatorCompilerTests {

    private static final Value STRING_SCHEMA  = obj("type", Value.of("string"));
    private static final Value NUMBER_SCHEMA  = obj("type", Value.of("number"));
    private static final Value BOOLEAN_SCHEMA = obj("type", Value.of("boolean"));

    private static SchemaStatement enforcedSchema(SubscriptionElement element, Value schema) {
        return new SchemaStatement(element, true, new Literal(schema, TEST_LOCATION), TEST_LOCATION);
    }

    private static SchemaStatement enforcedVariableSchema(SubscriptionElement element, String variableName) {
        return new SchemaStatement(element, true, new Identifier(variableName, TEST_LOCATION), TEST_LOCATION);
    }

    private static SchemaStatement nonEnforcedSchema(SubscriptionElement element, Value schema) {
        return new SchemaStatement(element, false, new Literal(schema, TEST_LOCATION), TEST_LOCATION);
    }

    private static void assertThatCompilingIsRefused(String schema, ObjectValue variables) {
        val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, json(schema)));
        val ctx     = compilationContext(variables);
        assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOfSatisfying(SaplCompilerException.class,
                refusal -> assertThat(refusal.getLocation()).isEqualTo(TEST_LOCATION));
    }

    private static Value validate(String schema, ObjectValue variables, String subscription) {
        val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, json(schema))),
                compilationContext(variables));
        return evaluate(validator, subscriptionContext(subscription));
    }

    private static CompilationContext contextWithOptions(String options) {
        val context = compilationContext();
        context.setCompilerOptions(CompilerOptions.of((ObjectValue) json(options)));
        return context;
    }

    private static CompilationContext shortTextLimit() {
        return contextWithOptions("""
                {"regexMaxTextBytes": 8}""");
    }

    private enum Kleene {
        TRUE,
        FALSE,
        ERROR;

        static Kleene of(Value value) {
            if (value instanceof ErrorValue) {
                return ERROR;
            }
            return Value.TRUE.equals(value) ? TRUE : FALSE;
        }
    }

    /**
     * Evaluates a CompiledExpression, handling both Value and PureOperator.
     * The validator compilation never returns StreamOperator.
     */
    private static Value evaluate(CompiledExpression expression, EvaluationContext ctx) {
        return switch (expression) {
        case Value value             -> value;
        case PureOperator operator   -> operator.evaluate(ctx);
        case StreamOperator operator ->
            throw new IllegalStateException("The validator is a stream operator: %s".formatted(operator));
        };
    }

    @Nested
    @DisplayName("Compiled validators")
    class CompileValidatorTests {

        @Test
        @DisplayName("A document without schemas is applicable for every subscription")
        void whenSchemaConditionIsNullThenReturnsConstantTrue() {
            assertThat(compileValidator((SchemaCondition) null, compilationContext())).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("A schema that is not enforced does not restrict the subscription")
        void whenOnlyNonEnforcedSchemasThenReturnsConstantTrue() {
            val schemas = List.of(nonEnforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA));
            assertThat(compileValidator(schemas, compilationContext())).isEqualTo(Value.TRUE);
        }

        @Test
        @DisplayName("The schema of an enforced statement is compiled once, when the document is compiled")
        void whenSingleEnforcedSchemaThenSchemaIsCompiledAhead() {
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA));
            assertThat(compileValidator(schemas, compilationContext())).isInstanceOfSatisfying(
                    PrecompiledSchemaValidator.class, validator -> assertThat(validator.schema()).isNotNull());
        }

        static Stream<Arguments> validatorsOfSchemas() {
            return Stream.of(arguments("only enforced schemas restrict the subscription",
                    List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                            nonEnforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA)),
                    PrecompiledSchemaValidator.class));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("validatorsOfSchemas")
        @DisplayName("The enforced schemas are compiled into the validator their elements need")
        void whenSchemasAreCompiledThenValidatorFitsTheirElements(String description, List<SchemaStatement> schemas,
                Class<? extends PureOperator> validatorType) {
            assertThat(compileValidator(schemas, compilationContext())).isInstanceOf(validatorType);
        }
    }

    @Nested
    @DisplayName("Schemas refused when the document is compiled")
    class RefusedSchemaTests {

        @Test
        @DisplayName("A schema that is an undefined variable is refused")
        void whenSchemaIsVariableReferenceThenThrowsCompilerException() {
            val schemas = List.of(enforcedVariableSchema(SubscriptionElement.SUBJECT, "mySchema"));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_MUST_BE_OBJECT
                            .formatted(ValueKindNames.of(Value.UNDEFINED)));
        }

        @Test
        @DisplayName("A schema that reads the subscription is refused")
        void whenSchemaReadsTheSubscriptionThenThrowsCompilerException() {
            val schemas = List.of(enforcedVariableSchema(SubscriptionElement.SUBJECT, "resource"));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(SchemaValidatorCompiler.ERROR_SCHEMA_MUST_BE_CONSTANT);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("nonObjectSchemas")
        @DisplayName("A schema that is no object is refused")
        void whenSchemaNotObjectValueThenThrowsCompilerException(String description, Value schema) {
            val schemas = List.of(enforcedSchema(SubscriptionElement.SUBJECT, schema));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class)
                    .hasMessage(
                            SchemaValidatorCompiler.ERROR_SCHEMA_MUST_BE_OBJECT.formatted(ValueKindNames.of(schema)));
        }

        static Stream<Arguments> nonObjectSchemas() {
            return Stream.of(arguments("a text", Value.of("not a schema")), arguments("a number", Value.of(42)),
                    arguments("a Boolean", Value.TRUE), arguments("an array", array(Value.of(1))),
                    arguments("null", Value.NULL));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("A schema outside the SAPL profile of JSON Schema is refused, whatever the subscriptions are")
        @ValueSource(strings = { """
                {"type": 5}""", """
                {"minLength": 1}""", """
                {"type": "string", "not": {}}""", """
                {"$schema": "http://json-schema.org/draft-07/schema#", "type": "string"}""", """
                {"anyOf": [{"type": "integer"}, {"type": "number"}]}""", """
                {"$defs": {"loop": {"$ref": "#"}}, "$ref": "#/$defs/loop"}""", """
                {"type": "object", "properties": {"a": {"$ref": "https://example.com/coordinates"}}}""", """
                {"type": "string", "pattern": "(?=a)"}""", """
                {"type": "string", "format": "email"}""" })
        void whenSchemaIsOutsideProfileThenThrowsCompilerException(String schema) {
            assertThatCompilingIsRefused(schema, Value.EMPTY_OBJECT);
        }

        @Test
        @DisplayName("A schema expression that evaluates to an error is refused")
        void whenSchemaExpressionEvaluatesToErrorThenThrowsCompilerException() {
            val schemas = List.of(new SchemaStatement(SubscriptionElement.SUBJECT, true,
                    new Literal(Value.error("The schema failed."), TEST_LOCATION), TEST_LOCATION));
            val ctx     = compilationContext();
            assertThatThrownBy(() -> compileValidator(schemas, ctx)).isInstanceOf(SaplCompilerException.class);
        }
    }

    @Nested
    @DisplayName("Variable schemas")
    class VariableSchemaTests {

        private static final String ORDER = """
                {"type": "object", "properties": {"shipping": {"$ref": "sapl:variable:address"}}}""";

        private static final ObjectValue ADDRESS = (ObjectValue) json("""
                {"address": {"type": "object", "required": ["city"], "properties": {"city": {"type": "string"}}}}""");

        @MethodSource("orders")
        @ParameterizedTest(name = "{0} is valid = {1}")
        @DisplayName("A reference names the schema that the PDP variable of the name holds")
        void resolvesReferenceToVariableSchema(String subject, boolean isValid) {
            assertThat(validate(ORDER, ADDRESS, """
                    {"subject": %s, "action": "read", "resource": "data"}""".formatted(subject)))
                    .isEqualTo(Value.of(isValid));
        }

        static Stream<Arguments> orders() {
            return Stream.of(arguments("""
                    {"shipping": {"city": "Berlin"}}""", true), arguments("""
                    {"shipping": {"zip": "10115"}}""", false));
        }

        @Test
        @DisplayName("A reference to a PDP variable that does not exist is refused")
        void whenReferencedVariableIsMissingThenThrowsCompilerException() {
            assertThatCompilingIsRefused(ORDER, Value.EMPTY_OBJECT);
        }

        @Test
        @DisplayName("A referenced PDP variable that holds a schema outside the profile is refused")
        void whenReferencedVariableSchemaIsOutsideProfileThenThrowsCompilerException() {
            assertThatCompilingIsRefused(ORDER, (ObjectValue) json("""
                    {"address": {"type": "object", "not": {}}}"""));
        }

        @Test
        @DisplayName("A PDP variable that no schema references is not read as a schema, whatever it holds")
        void whenVariableIsNotReferencedThenItIsNotRead() {
            assertThat(validate("""
                    {"type": "string"}""", (ObjectValue) json("""
                    {"address": {"type": "nope"}}"""), """
                    {"subject": "alice", "action": "read", "resource": "data"}""")).isEqualTo(Value.TRUE);
        }
    }

    @Nested
    @DisplayName("Validation of a subscription element")
    class PrecompiledSchemaValidatorTests {

        private static final String ALL_TEXTS = """
                {"subject": "alice", "action": "read", "resource": "document", "environment": "production"}""";

        private static final String ALL_NUMBERS = """
                {"subject": 123, "action": 456, "resource": 789, "environment": 999}""";

        static Stream<Arguments> elementsOfSubscriptions() {
            return Arrays.stream(SubscriptionElement.values()).flatMap(element -> Stream
                    .of(arguments(element, ALL_TEXTS, Value.TRUE), arguments(element, ALL_NUMBERS, Value.FALSE)));
        }

        @MethodSource("elementsOfSubscriptions")
        @ParameterizedTest(name = "{0} is valid = {2}")
        @DisplayName("An element that the schema allows makes the document applicable, any other element not")
        void whenElementIsValidatedThenSchemaDecides(SubscriptionElement element, String subscription, Value expected) {
            val validator = compileValidator(List.of(enforcedSchema(element, STRING_SCHEMA)), compilationContext());
            assertThat(evaluate(validator, subscriptionContext(subscription))).isEqualTo(expected);
        }

        @Test
        @DisplayName("A validator depends on the subscription and carries the location of its statement")
        void validatorDependsOnSubscriptionAndHasLocation() {
            val validator = (PureOperator) compileValidator(
                    List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA)), compilationContext());
            assertThat(validator).satisfies(v -> assertThat(v.isDependingOnSubscription()).isTrue(),
                    v -> assertThat(v.location()).isSameAs(TEST_LOCATION));
        }

        static Stream<Arguments> pairsOfSchemas() {
            return Stream.of(
                    arguments("the same schema for the same element", SubscriptionElement.SUBJECT, STRING_SCHEMA, true),
                    arguments("the same schema for another element", SubscriptionElement.ACTION, STRING_SCHEMA, false),
                    arguments("another schema for the same element", SubscriptionElement.SUBJECT, NUMBER_SCHEMA,
                            false));
        }

        @MethodSource("pairsOfSchemas")
        @ParameterizedTest(name = "{0} is equal = {3}")
        @DisplayName("The same schema for the same element in another document is the same predicate for the index")
        void whenSchemaIsWrittenInAnotherDocumentThenItIsTheSamePredicate(String label,
                SubscriptionElement otherElement, Value otherSchema, boolean isSame) {
            val otherLocation = new SourceLocation("other", "", 20, 40, 3, 1, 3, 21);
            val validator     = (PureOperator) compileValidator(
                    List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA)), compilationContext());
            val other         = (PureOperator) compileValidator(List.of(
                    new SchemaStatement(otherElement, true, new Literal(otherSchema, otherLocation), otherLocation)),
                    compilationContext());
            assertThat(validator.semanticEquals(other)).isEqualTo(isSame);
        }

        @MethodSource("subjects")
        @ParameterizedTest(name = "{0} is valid = {1}")
        @DisplayName("Required fields, formats and nested schemas decide whether the subject is valid")
        void whenSubjectIsValidatedThenKeywordsDecide(String subject, boolean isValid) {
            assertThat(validate("""
                    {"type": "object", "required": ["username", "email"],
                     "properties": {"username": {"type": "string", "minLength": 3},
                                    "email": {"type": "string", "pattern": "^[^@]+@[^@]+$"},
                                    "since": {"type": "string", "format": "date"}}}""", Value.EMPTY_OBJECT, """
                    {"subject": %s, "action": "read", "resource": "data"}""".formatted(subject)))
                    .isEqualTo(Value.of(isValid));
        }

        static Stream<Arguments> subjects() {
            return Stream.of(arguments("""
                    {"username": "alice", "email": "a@example.com"}""", true), arguments("""
                    {"username": "alice", "email": "a@example.com", "since": "2026-12-16"}""", true), arguments("""
                    {"username": "alice", "email": "a@example.com", "since": "yesterday"}""", false), arguments("""
                    {"username": "al", "email": "a@example.com"}""", false), arguments("""
                    {"username": "alice"}""", false));
        }
    }

    @Nested
    @DisplayName("Limits of the validation")
    class LimitTests {

        @Test
        @Timeout(30)
        @DisplayName("A pattern that backtracking engines take exponential time for answers many elements quickly")
        void whenManyElementsMatchBacktrackingPatternThenValidationAnswersQuickly() {
            val hostileElement = "a".repeat(24);
            val hostileArray   = ("\"" + hostileElement + "\",").repeat(1_000);
            assertThat(validate("""
                    {"type": "array", "items": {"type": "string", "pattern": "(.*a){30}$"}}""", Value.EMPTY_OBJECT, """
                    {"subject": [%s"%s"], "action": "read", "resource": "data"}""".formatted(hostileArray,
                    hostileElement))).isEqualTo(Value.FALSE);
        }

        @Test
        @DisplayName("The regex limits of the compiler options decide whether a pattern of a schema is admitted")
        void whenSizeLimitIsRaisedThenLargerSchemaPatternIsAdmitted() {
            val enforced = List.of(enforcedSchema(SubscriptionElement.SUBJECT,
                    obj("type", Value.of("string"), "pattern", Value.of("^\\w{3,32}$"))));
            val defaults = compilationContext();
            val raised   = contextWithOptions("""
                    {"regexSizeLimitKilobytes": 2048}""");
            assertThatThrownBy(() -> compileValidator(enforced, defaults)).isInstanceOf(SaplCompilerException.class);
            assertThat(evaluate(compileValidator(enforced, raised), subscriptionContext("""
                    {"subject": "Grüße", "action": "read", "resource": "data"}"""))).isEqualTo(Value.TRUE);
        }

        static Stream<Arguments> subjectsBeyondLimits() {
            return Stream.of(arguments("a text longer than a pattern may search", """
                    {"type": "string", "pattern": "^a"}""", "\"%s\"".formatted("a".repeat(9))),
                    arguments("a field name a pattern cannot search is no matter, a text it searches is", """
                            {"type": "object", "additionalProperties": {"type": "string", "pattern": "^a"}}""", """
                            {"Grüße": "aaaaaaaaa"}"""));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("subjectsBeyondLimits")
        @DisplayName("A subject that a limit keeps from being checked is an error, never a subject that is not valid")
        void whenSubjectIsBeyondLimitsThenError(String description, String schema, String subject) {
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT, json(schema))),
                    shortTextLimit());
            assertThat(evaluate(validator, subscriptionContext("""
                    {"subject": %s, "action": "read", "resource": "data"}""".formatted(subject))))
                    .isInstanceOf(ErrorValue.class);
        }

        @CsvSource({ "256, TRUE", "257, ERROR" })
        @ParameterizedTest(name = "{0} levels: {1}")
        @DisplayName("A subject as deep as the depth limit allows is validated, a deeper one is an error")
        void whenSubjectIsNestedThenDepthLimitDecides(int levels, Kleene expected) {
            assertThat(Kleene.of(validate("""
                    {"type": ["array", "integer"], "items": {"$ref": "#"}}""", Value.EMPTY_OBJECT, """
                    {"subject": %s1%s, "action": "read", "resource": "data"}""".formatted("[".repeat(levels),
                    "]".repeat(levels))))).isEqualTo(expected);
        }

        @Test
        @DisplayName("The text limit of the functions does not apply to enforced schemas, the compiler options do")
        void whenTextLimitOfOptionsIsRaisedThenLongerTextIsSearched() {
            val raised    = contextWithOptions("""
                    {"regexMaxTextBytes": %d}""".formatted(2 * LinearRegex.LIMITS.maxTextBytes()));
            val validator = compileValidator(List.of(enforcedSchema(SubscriptionElement.SUBJECT,
                    obj("type", Value.of("string"), "pattern", Value.of("^a+$")))), raised);
            assertThat(
                    evaluate(validator,
                            subscriptionContext("""
                                    {"subject": "%s", "action": "read", "resource": "data"}"""
                                    .formatted("a".repeat(LinearRegex.LIMITS.maxTextBytes() + 1)))))
                    .isEqualTo(Value.TRUE);
        }
    }

    @Nested
    @DisplayName("Predicates for the policy index")
    class IndexPredicateTests {

        @Test
        @DisplayName("Each enforced schema is a predicate of its own: the schemas of one element by OR, the elements by AND")
        void whenSchemasOfSeveralElementsAreCompiledThenEachSchemaIsAPredicateOfTheIndex() {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.SUBJECT, NUMBER_SCHEMA),
                    enforcedSchema(SubscriptionElement.RESOURCE, BOOLEAN_SCHEMA));
            val validator = (PureOperator) compileValidator(schemas, compilationContext());
            assertThat(shape(validator.booleanExpression())).isEqualTo(List.of("AND", List.of(
                    List.of("OR",
                            List.of(predicate(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                                    predicate(SubscriptionElement.SUBJECT, NUMBER_SCHEMA))),
                    predicate(SubscriptionElement.RESOURCE, BOOLEAN_SCHEMA))));
        }

        private static String predicate(SubscriptionElement element, Value schema) {
            return element + " " + schema;
        }

        private static Object shape(BooleanExpression expression) {
            return switch (expression) {
            case BooleanExpression.And(var operands)   ->
                List.of("AND", operands.stream().map(IndexPredicateTests::shape).toList());
            case BooleanExpression.Or(var operands)    ->
                List.of("OR", operands.stream().map(IndexPredicateTests::shape).toList());
            case BooleanExpression.Not(var operand)    -> List.of("NOT", shape(operand));
            case BooleanExpression.Constant(var value) -> value;
            case BooleanExpression.Atom(var predicate) -> predicate
                    .operator() instanceof SchemaValidatorCompiler.PrecompiledSchemaValidator(var element, var source, var ignoredSchema, var ignoredLocation)
                            ? predicate(element, source)
                            : predicate.operator().getClass().getSimpleName();
            };
        }
    }

    @Nested
    @DisplayName("Several schemas of one element")
    class SchemasOfOneElementTests {

        // For a subject text longer than the text limit: its type is still checked, a
        // pattern cannot search it.
        private static final Value ACCEPTING = obj("type", Value.of("string"));
        private static final Value REJECTING = obj("type", Value.of("number"));
        private static final Value FAILING   = obj("type", Value.of("string"), "pattern", Value.of("^1"));

        @MethodSource("kleeneCells")
        @ParameterizedTest(name = "{0}")
        @DisplayName("The schemas of one element combine by Kleene OR")
        void whenOneElementHasTwoSchemasThenResultFollowsKleeneOr(String label, Value firstSchema, Value secondSchema,
                Kleene expected) {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, firstSchema),
                    enforcedSchema(SubscriptionElement.SUBJECT, secondSchema));
            val validator = compileValidator(schemas, shortTextLimit());
            val ctx       = subscriptionContext("""
                    {"subject": "123456789", "action": "read", "resource": "data"}""");
            assertThat(Kleene.of(evaluate(validator, ctx))).isEqualTo(expected);
        }

        static Stream<Arguments> kleeneCells() {
            return Stream.of(arguments("accepting, accepting", ACCEPTING, ACCEPTING, Kleene.TRUE),
                    arguments("accepting, rejecting", ACCEPTING, REJECTING, Kleene.TRUE),
                    arguments("accepting, failing", ACCEPTING, FAILING, Kleene.TRUE),
                    arguments("rejecting, accepting", REJECTING, ACCEPTING, Kleene.TRUE),
                    arguments("rejecting, rejecting", REJECTING, REJECTING, Kleene.FALSE),
                    arguments("rejecting, failing", REJECTING, FAILING, Kleene.ERROR),
                    arguments("failing, accepting", FAILING, ACCEPTING, Kleene.TRUE),
                    arguments("failing, rejecting", FAILING, REJECTING, Kleene.ERROR),
                    arguments("failing, failing", FAILING, FAILING, Kleene.ERROR));
        }

        @Test
        @DisplayName("The schemas of one element are no alternative for another element")
        void whenTwoElementsHaveSchemasThenAnAlternativeOfOneDoesNotValidateTheOther() {
            val schemas   = List.of(enforcedSchema(SubscriptionElement.SUBJECT, ACCEPTING),
                    enforcedSchema(SubscriptionElement.SUBJECT, REJECTING),
                    enforcedSchema(SubscriptionElement.ACTION, REJECTING));
            val validator = compileValidator(schemas, compilationContext());
            assertThat(evaluate(validator, subscriptionContext("""
                    {"subject": "alice", "action": "read", "resource": "data"}"""))).isEqualTo(Value.FALSE);
        }
    }

    @Nested
    @DisplayName("Schemas of several elements")
    class SchemasOfSeveralElementsTests {

        private static final String COMPLIANT    = "\"1\"";
        private static final String VIOLATING    = "1";
        private static final String UNSEARCHABLE = "\"123456789\"";

        private static final SourceLocation FIRST_LOCATION  = new SourceLocation("test", "", 0, 10, 1, 1, 1, 11);
        private static final SourceLocation SECOND_LOCATION = new SourceLocation("test", "", 11, 21, 2, 1, 2, 11);

        @MethodSource("elementTypes")
        @ParameterizedTest(name = "{0}")
        @DisplayName("Every element must be valid for the document to be applicable")
        void whenElementsAreValidatedThenAllMustBeValid(String subscription, Value expected) {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, NUMBER_SCHEMA),
                    enforcedSchema(SubscriptionElement.RESOURCE, BOOLEAN_SCHEMA));
            val combined = compileValidator(schemas, compilationContext());
            assertThat(evaluate(combined, subscriptionContext(subscription))).isEqualTo(expected);
        }

        static Stream<Arguments> elementTypes() {
            return Stream.of(arguments("""
                    {"subject": "alice", "action": 42, "resource": true}""", Value.TRUE), arguments("""
                    {"subject": "alice", "action": "read", "resource": true}""", Value.FALSE), arguments("""
                    {"subject": 1, "action": 42, "resource": true}""", Value.FALSE));
        }

        @Test
        @DisplayName("The validator of several elements depends on the subscription and has the location of the first")
        void combinedValidatorDependsOnSubscriptionAndHasLocation() {
            val schemas  = List.of(enforcedSchema(SubscriptionElement.SUBJECT, STRING_SCHEMA),
                    enforcedSchema(SubscriptionElement.ACTION, STRING_SCHEMA));
            val combined = (PureOperator) compileValidator(schemas, compilationContext());
            assertThat(combined).satisfies(c -> assertThat(c.isDependingOnSubscription()).isTrue(),
                    c -> assertThat(c.location()).isSameAs(TEST_LOCATION));
        }

        @MethodSource("kleeneCells")
        @ParameterizedTest(name = "{0}")
        @DisplayName("The schemas of two elements combine by Kleene AND, whichever element is declared first")
        void whenTwoElementsAreValidatedThenResultFollowsKleeneAnd(String label, SubscriptionElement declaredFirst,
                String subjectJson, String actionJson, Kleene expected) {
            val combined = compileValidator(patternSchemasDeclaring(declaredFirst), shortTextLimit());
            val ctx      = subscriptionOf(subjectJson, actionJson);
            assertThat(Kleene.of(evaluate(combined, ctx))).isEqualTo(expected);
        }

        static Stream<Arguments> kleeneCells() {
            record Cell(String subject, String subjectJson, String action, String actionJson, Kleene expected) {}
            val table = List.of(new Cell("compliant", COMPLIANT, "compliant", COMPLIANT, Kleene.TRUE),
                    new Cell("compliant", COMPLIANT, "violating", VIOLATING, Kleene.FALSE),
                    new Cell("compliant", COMPLIANT, "error", UNSEARCHABLE, Kleene.ERROR),
                    new Cell("violating", VIOLATING, "compliant", COMPLIANT, Kleene.FALSE),
                    new Cell("violating", VIOLATING, "violating", VIOLATING, Kleene.FALSE),
                    new Cell("violating", VIOLATING, "error", UNSEARCHABLE, Kleene.FALSE),
                    new Cell("error", UNSEARCHABLE, "compliant", COMPLIANT, Kleene.ERROR),
                    new Cell("error", UNSEARCHABLE, "violating", VIOLATING, Kleene.FALSE),
                    new Cell("error", UNSEARCHABLE, "error", UNSEARCHABLE, Kleene.ERROR));
            val args  = new ArrayList<Arguments>();
            for (val cell : table) {
                for (val declaredFirst : List.of(SubscriptionElement.SUBJECT, SubscriptionElement.ACTION)) {
                    args.add(arguments(
                            "subject " + cell.subject() + ", action " + cell.action() + ", " + declaredFirst
                                    + " declared first",
                            declaredFirst, cell.subjectJson(), cell.actionJson(), cell.expected()));
                }
            }
            return args.stream();
        }

        @ParameterizedTest(name = "{0} declared first")
        @EnumSource(value = SubscriptionElement.class, names = { "SUBJECT", "ACTION" })
        @DisplayName("When two elements cannot be validated, the error of the schema declared first is reported")
        void whenTwoElementsCannotBeValidatedThenErrorOfFirstDeclaredSchemaIsReported(
                SubscriptionElement declaredFirst) {
            val combined = compileValidator(patternSchemasDeclaring(declaredFirst), shortTextLimit());
            val ctx      = subscriptionOf(UNSEARCHABLE, UNSEARCHABLE);
            assertThat(evaluate(combined, ctx)).isInstanceOfSatisfying(ErrorValue.class,
                    error -> assertThat(error.location()).isEqualTo(FIRST_LOCATION));
        }

        private static List<SchemaStatement> patternSchemasDeclaring(SubscriptionElement declaredFirst) {
            val declaredSecond = declaredFirst == SubscriptionElement.SUBJECT ? SubscriptionElement.ACTION
                    : SubscriptionElement.SUBJECT;
            val patternSchema  = new Literal(obj("type", Value.of("string"), "pattern", Value.of("^1")), TEST_LOCATION);
            return List.of(new SchemaStatement(declaredFirst, true, patternSchema, FIRST_LOCATION),
                    new SchemaStatement(declaredSecond, true, patternSchema, SECOND_LOCATION));
        }

        private static EvaluationContext subscriptionOf(String subjectJson, String actionJson) {
            return subscriptionContext("""
                    {"subject": %s, "action": %s, "resource": "data"}""".formatted(subjectJson, actionJson));
        }
    }
}
