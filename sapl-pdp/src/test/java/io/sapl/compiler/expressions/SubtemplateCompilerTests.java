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
package io.sapl.compiler.expressions;

import io.sapl.api.model.*;
import lombok.val;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.Stream;

import static io.sapl.util.SaplTesting.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("SubtemplateCompiler")
class SubtemplateCompilerTests {

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when subtemplate expression then returns expected")
    void whenSubtemplateExpressionThenReturnsExpected(String description, String expression, Value expected) {
        val result = evaluateExpression(expression);
        assertThat(result).isEqualTo(expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenSubtemplateExpressionThenReturnsExpected() {
        return Stream.of(
            arguments("array with identity template", "[1, 2, 3] :: @", Value.ofArray(Value.of(1), Value.of(2), Value.of(3))),
            arguments("array with index only", "[10, 20, 30] :: #", Value.ofArray(Value.of(0), Value.of(1), Value.of(2))),
            arguments("empty array with @", "[] :: @", Value.EMPTY_ARRAY),
            arguments("empty array with #", "[] :: #", Value.EMPTY_ARRAY),
            arguments("scalar with @", "5 :: @", Value.of(5)),
            arguments("scalar with #", "5 :: #", Value.UNDEFINED),
            arguments("scalar string with @", "\"hello\" :: @", Value.of("hello")),
            arguments("constant template on array", "[1, 2, 3] :: 99", Value.ofArray(Value.of(99), Value.of(99), Value.of(99))),
            arguments("constant template on object", "{\"a\": 1, \"b\": 2} :: 99", Value.ofArray(Value.of(99), Value.of(99))),
            arguments("null constant template on object", "{\"role\": \"x\"} :: null", Value.ofArray(Value.NULL)),
            arguments("constant template on empty object", "{} :: 99", Value.EMPTY_ARRAY),
            arguments("constant template on scalar", "5 :: 99", Value.of(99)),
            arguments("string array identity", "[\"a\", \"b\"] :: @", Value.ofArray(Value.of("a"), Value.of("b"))),
            arguments("null template", "[1, 2] :: null", Value.ofArray(Value.NULL, Value.NULL)),
            arguments("nested array identity", "[[1, 2], [3, 4]] :: @", Value.ofArray(Value.ofArray(Value.of(1), Value.of(2)), Value.ofArray(Value.of(3), Value.of(4)))),
            arguments("object with value identity", "{\"a\": 1, \"b\": 2} :: @", Value.ofArray(Value.of(1), Value.of(2))),
            arguments("object with key only", "{\"foo\": 1, \"bar\": 2} :: #", Value.ofArray(Value.of("foo"), Value.of("bar"))),
            arguments("empty object with @", "{} :: @", Value.EMPTY_ARRAY),
            arguments("empty object with #", "{} :: #", Value.EMPTY_ARRAY),
            arguments("array multiply each", "[1, 2, 3] :: (@ * 2)", Value.ofArray(Value.of(2), Value.of(4), Value.of(6))),
            arguments("array add constant", "[1, 2, 3] :: (@ + 10)", Value.ofArray(Value.of(11), Value.of(12), Value.of(13))),
            arguments("value plus index", "[10, 20, 30] :: (@ + #)", Value.ofArray(Value.of(10), Value.of(21), Value.of(32))),
            arguments("index times ten", "[5, 5, 5] :: (# * 10)", Value.ofArray(Value.of(0), Value.of(10), Value.of(20))),
            arguments("scalar multiply", "5 :: (@ * 3)", Value.of(15)),
            arguments("extract field from array of objects", "[{\"x\": 1}, {\"x\": 2}, {\"x\": 3}] :: @.x", Value.ofArray(Value.of(1), Value.of(2), Value.of(3))),
            arguments("nested field access", "[{\"a\": {\"b\": 1}}, {\"a\": {\"b\": 2}}] :: @.a.b", Value.ofArray(Value.of(1), Value.of(2))),
            arguments("nested array transform", "[[1, 2], [3, 4]] :: (@ :: (@ * 2))", Value.ofArray(Value.ofArray(Value.of(2), Value.of(4)), Value.ofArray(Value.of(6), Value.of(8)))),
            arguments("compare each to threshold", "[1, 5, 10] :: (@ > 3)", Value.ofArray(Value.FALSE, Value.TRUE, Value.TRUE)),
            arguments("even index check", "[10, 20, 30, 40] :: (# == 0 || # == 2)", Value.ofArray(Value.TRUE, Value.FALSE, Value.TRUE, Value.FALSE)));
    }
    // @formatter:on

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when template starts with a prefix operator then the operator is part of the template")
    void whenTemplateStartsWithPrefixOperatorThenOperatorIsPartOfTemplate(String description, String expression,
            Value expected) {
        assertCompilesTo(expression, expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenTemplateStartsWithPrefixOperatorThenOperatorIsPartOfTemplate() {
        return Stream.of(
            arguments("negation", "[true, false] :: !@", Value.ofArray(Value.FALSE, Value.TRUE)),
            arguments("minus", "[1, 2] :: -@", Value.ofArray(Value.of(-1), Value.of(-2))),
            arguments("plus", "[1, 2] :: +@", Value.ofArray(Value.of(1), Value.of(2))),
            arguments("negative number", "[1, 2] :: -1", Value.ofArray(Value.of(-1), Value.of(-1))),
            arguments("double negation", "[true, false] :: !!@", Value.ofArray(Value.TRUE, Value.FALSE)),
            arguments("minus before a key step", "[{\"x\": 1}, {\"x\": 2}] :: -@.x", Value.ofArray(Value.of(-1), Value.of(-2))),
            arguments("minus applies to the templates that follow", "[1, 2] :: -@ :: (@ + 1)", Value.ofArray(Value.of(-2), Value.of(-3))),
            arguments("minus in the last template", "[[1, 2], [3]] :: @ :: -@", Value.ofArray(Value.ofArray(Value.of(-1), Value.of(-2)), Value.ofArray(Value.of(-3)))),
            arguments("negation of an element of the result", "!([true, false] :: !@)[0]", Value.TRUE));
    }
    // @formatter:on

    @Test
    @DisplayName("when template starts with a prefix operator then a following sum applies to the subtemplate")
    void whenTemplateStartsWithPrefixOperatorThenFollowingSumAppliesToSubtemplate() {
        assertCompilesToError("[1, 2] :: -@ + 1");
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when template result is undefined then the element is left out")
    void whenTemplateResultIsUndefinedThenElementIsLeftOut(String description, String expression, Value expected) {
        assertCompilesTo(expression, expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenTemplateResultIsUndefinedThenElementIsLeftOut() {
        return Stream.of(
            arguments("undefined template on array", "[1, 2] :: undefined", Value.EMPTY_ARRAY),
            arguments("undefined template on object", "{\"a\": 1} :: undefined", Value.EMPTY_ARRAY),
            arguments("key missing in every element", "[1, 2] :: (@.x)", Value.EMPTY_ARRAY),
            arguments("key missing in one element", "[{\"x\": 1}, {\"y\": 2}, {\"x\": 3}] :: (@.x)", Value.ofArray(Value.of(1), Value.of(3))),
            arguments("key missing in one value of an object", "{\"a\": {\"x\": 1}, \"b\": {\"y\": 2}} :: (@.x)", Value.ofArray(Value.of(1))),
            arguments("equal to the array without the element", "([{\"x\": 1}, {\"y\": 2}] :: (@.x)) == [1]", Value.TRUE),
            arguments("undefined template on scalar", "5 :: undefined", Value.UNDEFINED),
            arguments("key missing in scalar", "5 :: (@.x)", Value.UNDEFINED));
    }
    // @formatter:on

    @Test
    @DisplayName("when template result is undefined at evaluation then the element is left out")
    void whenTemplateResultIsUndefinedAtEvaluationThenElementIsLeftOut() {
        val subject = Value.ofArray(obj("x", Value.of(1)), obj("y", Value.of(2)));
        assertPureEvaluatesToWithSubject("subject :: (@.x)", subject, Value.ofArray(Value.of(1)));
    }

    @Test
    @DisplayName("when parent is a scalar at evaluation then it has no relative location")
    void whenParentIsScalarAtEvaluationThenItHasNoRelativeLocation() {
        assertPureEvaluatesToWithSubject("subject :: #", Value.of(7), Value.UNDEFINED);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("when undefined parent then propagates undefined")
    @ValueSource(strings = { "undefined :: 1", "undefined :: @", "undefined :: subject", "undefined :: (@ + subject)" })
    void whenUndefinedParentThenPropagatesUndefined(String source) {
        assertCompilesTo(source, Value.UNDEFINED);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("when template needs no subscription then the subtemplate is a value when compiled")
    @ValueSource(strings = { "[1, 2, 3] :: (@ * 2)", "{\"a\": 1} :: [#, @]", "5 :: (@ * 2)",
            "[[1, 2], [3]] :: (@ :: (@ * 2))" })
    void whenTemplateNeedsNoSubscriptionThenSubtemplateIsValueWhenCompiled(String source) {
        assertCompilesTo(source, Value.class);
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("compiles to an error")
    @MethodSource("whenCompiledThenYieldsErrorCases")
    void whenCompiledThenYieldsError(String description, String source) {
        assertCompilesToError(source);
    }

    static Stream<Arguments> whenCompiledThenYieldsErrorCases() {
        return Stream.of(arguments("when error parent then propagates error", "(1/0) :: 1"),
                arguments("when error template then propagates error", "5 :: (1/0)"));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when parent is an attribute then template is applied to its value")
    void whenParentIsAttributeThenTemplateIsAppliedToItsValue(String description, String expression,
            Value attributeValue, Value expected) {
        val result = evaluate(expression).with("test.attr", attributeValue).value();
        assertThat(result).isEqualTo(expected);
    }

    // @formatter:off
    private static Stream<Arguments> whenParentIsAttributeThenTemplateIsAppliedToItsValue() {
        val numbers = Value.ofArray(Value.of(1), Value.of(2));
        val scores  = obj("x", Value.of(1), "y", Value.of(2));
        return Stream.of(
            arguments("constant template on array", "<test.attr> :: 5", numbers, Value.ofArray(Value.of(5), Value.of(5))),
            arguments("constant template on object", "<test.attr> :: 5", scores, Value.ofArray(Value.of(5), Value.of(5))),
            arguments("constant template on scalar", "<test.attr> :: 5", Value.of(7), Value.of(5)),
            arguments("constant template on empty array", "<test.attr> :: 5", Value.EMPTY_ARRAY, Value.EMPTY_ARRAY),
            arguments("undefined template on array", "<test.attr> :: undefined", numbers, Value.EMPTY_ARRAY),
            arguments("each element doubled", "<test.attr> :: (@ * 2)", numbers, Value.ofArray(Value.of(2), Value.of(4))),
            arguments("scalar doubled", "<test.attr> :: (@ * 2)", Value.of(7), Value.of(14)),
            arguments("indices of array", "<test.attr> :: #", numbers, Value.ofArray(Value.of(0), Value.of(1))),
            arguments("keys of object", "<test.attr> :: #", scores, Value.ofArray(Value.of("x"), Value.of("y"))),
            arguments("no location of a scalar", "<test.attr> :: #", Value.of(7), Value.UNDEFINED),
            arguments("key missing in one element", "<test.attr> :: (@.x)", Value.ofArray(scores, Value.of(3)), Value.ofArray(Value.of(1))),
            arguments("template reading the subscription", "<test.attr> :: [@, subject]", Value.of(7), Value.ofArray(Value.of(7), DEFAULT_SUBSCRIPTION.subject())),
            arguments("subtemplate of a subtemplate", "(<test.attr> :: (@ * 2)) :: (@ + 1)", numbers, Value.ofArray(Value.of(3), Value.of(5))));
    }
    // @formatter:on

    @Test
    @DisplayName("when parent is an attribute without a value then subtemplate is unbound")
    void whenParentIsAttributeWithoutValueThenSubtemplateIsUnbound() {
        assertThat(evaluate("<test.attr> :: (@ * 2)").value()).isInstanceOf(Unbound.class);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when parent is an attribute then errors are the result")
    void whenParentIsAttributeThenErrorsAreTheResult(String description, String expression, Value attributeValue) {
        val result = evaluate(expression).with("test.attr", attributeValue).value();
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    private static Stream<Arguments> whenParentIsAttributeThenErrorsAreTheResult() {
        return Stream.of(arguments("error of the attribute", "<test.attr> :: 5", Value.error("attribute errors")),
                arguments("error of the attribute with pure template", "<test.attr> :: @",
                        Value.error("attribute errors")),
                arguments("template failing for an element", "<test.attr> :: (@ * 2)",
                        Value.ofArray(Value.of(1), Value.of("a"))));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when the template reads an attribute then the expression is refused at the template")
    void whenTheTemplateReadsAnAttributeThenTheExpressionIsRefusedAtTheTemplate(String expression, int start, int end) {
        final ThrowingCallable compile = () -> compileExpression(expression);

        assertThatThrownBy(compile).isInstanceOfSatisfying(SaplCompilerException.class,
                refusal -> assertThat(refusal).hasMessage(SubtemplateCompiler.ERROR_TEMPLATE_READS_ATTRIBUTES)
                        .extracting(SaplCompilerException::getLocation)
                        .satisfies(location -> assertThat(location).isNotNull()
                                .extracting(SourceLocation::start, SourceLocation::end).containsExactly(start, end)));
    }

    private static Stream<Arguments> whenTheTemplateReadsAnAttributeThenTheExpressionIsRefusedAtTheTemplate() {
        return Stream.of(arguments("[1, 2] :: <test.attr>", 10, 21), arguments("subject :: <test.attr>", 11, 22),
                arguments("undefined :: <test.attr>", 13, 24), arguments("(1 / 0) :: <test.attr>", 11, 22),
                arguments("<test.attr> :: <test.other>", 15, 27), arguments("[1] :: [2] :: <test.attr>", 14, 25),
                arguments("[1, 2] :: (@ + <test.attr>)", 11, 26), arguments("[1] :: <test.attr> :: 2", 7, 23));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when apply pure template then returns expected")
    void whenApplyPureTemplateThenReturnsExpected(String description, Value parent, TestPureOperator template,
            Value expected) {
        val result = SubtemplateCompiler.applyPureTemplate(parent, template, evaluationContext());
        if (expected instanceof ErrorValue) {
            assertThat(result).isInstanceOf(ErrorValue.class);
        } else {
            assertThat(result).isEqualTo(expected);
        }
    }

    private static final TestPureOperator LOCATION_TEMPLATE = new TestPureOperator(EvaluationContext::relativeLocation);
    private static final TestPureOperator VALUE_TEMPLATE    = new TestPureOperator(EvaluationContext::relativeValue);
    private static final TestPureOperator ERROR_TEMPLATE    = new TestPureOperator(
            ctx -> Value.error("template errors"));

    private static Stream<Arguments> whenApplyPureTemplateThenReturnsExpected() {
        val array  = Value.ofArray(Value.of(10), Value.of(20), Value.of(30));
        val scalar = Value.of(42);
        val error  = Value.error("parent errors");

        return Stream.of(
                arguments("array with location template returns indices", array, LOCATION_TEMPLATE,
                        Value.ofArray(Value.of(0), Value.of(1), Value.of(2))),
                arguments("array with value template returns values", array, VALUE_TEMPLATE, array),
                arguments("scalar with location template returns undefined", scalar, LOCATION_TEMPLATE,
                        Value.UNDEFINED),
                arguments("undefined parent returns undefined", Value.UNDEFINED, VALUE_TEMPLATE, Value.UNDEFINED),
                arguments("errors parent returns errors", error, VALUE_TEMPLATE, error),
                arguments("template returns errors propagates", Value.ofArray(Value.of(1), Value.of(2)), ERROR_TEMPLATE,
                        Value.error("template errors")));
    }

    @Test
    @DisplayName("when apply pure template with object then sets key correctly")
    void whenApplyPureTemplateWithObjectThenSetsKeyCorrectly() {
        val obj      = obj("alpha", Value.of(1), "beta", Value.of(2));
        val template = new TestPureOperator(EvaluationContext::relativeLocation);

        val result = SubtemplateCompiler.applyPureTemplate(obj, template, evaluationContext());
        assertThat(result).isInstanceOfSatisfying(ArrayValue.class, arr -> assertThat(arr).hasSize(2));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("when apply constant template then returns expected")
    void whenApplyConstantTemplateThenReturnsExpected(String description, Value parent, Value template,
            Value expected) {
        val result = SubtemplateCompiler.applyConstantTemplate(parent, template);
        if (expected instanceof ErrorValue) {
            assertThat(result).isInstanceOf(ErrorValue.class);
        } else {
            assertThat(result).isEqualTo(expected);
        }
    }

    private static Stream<Arguments> whenApplyConstantTemplateThenReturnsExpected() {
        val array  = Value.ofArray(Value.of(10), Value.of(20), Value.of(30));
        val obj    = obj("a", Value.of(1), "b", Value.of(2));
        val error  = Value.error("parent errors");
        val tmpl99 = Value.of(99);

        return Stream.of(
                arguments("array replicates template", array, tmpl99,
                        Value.ofArray(Value.of(99), Value.of(99), Value.of(99))),
                arguments("object replicates template", obj, Value.of("constant"),
                        Value.ofArray(Value.of("constant"), Value.of("constant"))),
                arguments("scalar returns template", Value.of(42), Value.of("replaced"), Value.of("replaced")),
                arguments("undefined parent returns undefined", Value.UNDEFINED, tmpl99, Value.UNDEFINED),
                arguments("errors parent returns errors", error, tmpl99, error),
                arguments("empty array returns empty", Value.EMPTY_ARRAY, tmpl99, Value.EMPTY_ARRAY),
                arguments("empty object returns empty", Value.EMPTY_OBJECT, tmpl99, Value.EMPTY_ARRAY));
    }

    @Test
    @DisplayName("when subtemplate value pure is depending on subscription then delegates to template")
    void whenSubtemplateValuePureIsDependingOnSubscriptionThenDelegatesToTemplate() {
        val parent   = Value.of(5);
        val template = new TestPureOperator(EvaluationContext::relativeValue, true);

        val op = new SubtemplateCompiler.SubtemplateValuePure(parent, template, TEST_LOCATION);
        assertThat(op.isDependingOnSubscription()).isTrue();
    }

    @Test
    @DisplayName("when subtemplate pure value is depending on subscription then delegates to parent")
    void whenSubtemplatePureValueIsDependingOnSubscriptionThenDelegatesToParent() {
        val parent = new TestPureOperator(ctx -> Value.of(5), true);

        val op = new SubtemplateCompiler.SubtemplatePureValue(parent, Value.of(1), TEST_LOCATION);
        assertThat(op.isDependingOnSubscription()).isTrue();
    }

    @MethodSource
    @ParameterizedTest(name = "parent={0}, template={1} -> {2}")
    @DisplayName("when subtemplate pure pure is depending on subscription then combines parent and template")
    void whenSubtemplatePurePureIsDependingOnSubscriptionThenCombinesParentAndTemplate(boolean parentDepends,
            boolean templateDepends, boolean expected) {
        val parent   = new TestPureOperator(ctx -> Value.of(5), parentDepends);
        val template = new TestPureOperator(EvaluationContext::relativeValue, templateDepends);
        val op       = new SubtemplateCompiler.SubtemplatePurePure(parent, template, TEST_LOCATION);

        assertThat(op.isDependingOnSubscription()).isEqualTo(expected);
    }

    private static Stream<Arguments> whenSubtemplatePurePureIsDependingOnSubscriptionThenCombinesParentAndTemplate() {
        return Stream.of(arguments(true, true, true),    // Both depend -> true
                arguments(true, false, true),   // Only parent depends -> true
                arguments(false, true, true),   // Only template depends -> true
                arguments(false, false, false)); // Neither depends -> false
    }

    @Test
    @DisplayName("when subtemplate value pure evaluate then applies template with context")
    void whenSubtemplateValuePureEvaluateThenAppliesTemplateWithContext() {
        val parent   = Value.ofArray(Value.of(10), Value.of(20));
        val template = new TestPureOperator(ctx -> {
                         val value = (NumberValue) ctx.relativeValue();
                         val index = (NumberValue) ctx.relativeLocation();
                         return Value.of(value.value().intValue() + index.value().intValue());
                     });

        val op     = new SubtemplateCompiler.SubtemplateValuePure(parent, template, TEST_LOCATION);
        val result = op.evaluate(evaluationContext());

        assertThat(result).isEqualTo(Value.ofArray(Value.of(10), Value.of(21)));
    }

    @Test
    @DisplayName("when subtemplate pure value evaluate then applies constant template")
    void whenSubtemplatePureValueEvaluateThenAppliesConstantTemplate() {
        val arrayValue = Value.ofArray(Value.of(1), Value.of(2), Value.of(3));
        val parent     = new TestPureOperator(ctx -> arrayValue);

        val op     = new SubtemplateCompiler.SubtemplatePureValue(parent, Value.of(99), TEST_LOCATION);
        val result = op.evaluate(evaluationContext());

        assertThat(result).isEqualTo(Value.ofArray(Value.of(99), Value.of(99), Value.of(99)));
    }

    @Test
    @DisplayName("when subtemplate pure pure evaluate then applies template with context")
    void whenSubtemplatePurePureEvaluateThenAppliesTemplateWithContext() {
        val arrayValue = Value.ofArray(Value.of(5), Value.of(10));
        val parent     = new TestPureOperator(ctx -> arrayValue);

        val template = new TestPureOperator(ctx -> {
            val value = (NumberValue) ctx.relativeValue();
            return Value.of(value.value().intValue() * 2L);
        });

        val op     = new SubtemplateCompiler.SubtemplatePurePure(parent, template, TEST_LOCATION);
        val result = op.evaluate(evaluationContext());

        assertThat(result).isEqualTo(Value.ofArray(Value.of(10), Value.of(20)));
    }

}
