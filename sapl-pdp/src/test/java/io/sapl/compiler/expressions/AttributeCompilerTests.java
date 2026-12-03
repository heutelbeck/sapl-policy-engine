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

import java.time.Instant;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.StreamResult;
import io.sapl.api.model.Unbound;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import io.sapl.ast.AttributeStep;
import io.sapl.ast.EnvironmentAttribute;
import io.sapl.ast.Literal;
import io.sapl.ast.QualifiedName;
import lombok.val;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.compiler.expressions.AttributeCompiler.DEFAULT_OPTIONS;
import static io.sapl.compiler.expressions.AttributeCompiler.compileAttributeStep;
import static io.sapl.compiler.expressions.AttributeCompiler.compileEnvironmentAttribute;
import static io.sapl.util.SaplTesting.TEST_LOCATION;
import static io.sapl.util.SaplTesting.compilationContext;
import static io.sapl.util.SaplTesting.compileExpression;
import static io.sapl.util.SaplTesting.evaluate;
import static io.sapl.util.SaplTesting.evaluationContext;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("AttributeCompiler")
class AttributeCompilerTests {

    @MethodSource("validAttributeAccesses")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Lexer-valid attribute names retain their name and entity during evaluation")
    void whenAttributeNameMatchesLexerThenEvaluationReturnsBoundValue(String source, String attributeName,
            Value entity) {
        val eval = evaluate(source).withSubject(Value.of("alice")).with(attributeName, Value.of("result"));

        assertThat(eval.value()).isEqualTo(Value.of("result"));
        assertThat(eval.onlyInvocation()).satisfies(invocation -> {
            assertThat(invocation.attributeName().full()).isEqualTo(attributeName);
            assertThat(invocation.entity()).isEqualTo(entity);
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidAttributeNames")
    @DisplayName("Invalid attribute finder names abort compilation like invalid function names")
    void whenAttributeNameIsInvalidThenCompilationIsRefused(String description, QualifiedName name,
            boolean withEntity) {
        val                    ctx = compilationContext();
        final ThrowingCallable compile;
        if (withEntity) {
            val attribute = new AttributeStep(new Literal(Value.of("alice"), TEST_LOCATION), name, List.of(), null,
                    false, TEST_LOCATION);
            compile = () -> compileAttributeStep(attribute, ctx);
        } else {
            val attribute = new EnvironmentAttribute(name, List.of(), null, false, TEST_LOCATION);
            compile = () -> compileEnvironmentAttribute(attribute, ctx);
        }

        assertThatThrownBy(compile).isInstanceOfSatisfying(SaplCompilerException.class,
                exception -> assertThat(exception)
                        .hasMessage(AttributeCompiler.ERROR_INVALID_ATTRIBUTE_NAME, name.full())
                        .extracting(SaplCompilerException::getLocation).isEqualTo(TEST_LOCATION));
    }

    static Stream<Arguments> invalidAttributeNames() {
        return Stream.of(
                arguments("environment attribute with invalid library", QualifiedName.of("bad-name", "attr"), false),
                arguments("attribute step with invalid library", QualifiedName.of("user-lib", "role"), true),
                arguments("environment attribute with three segments", QualifiedName.of("a", "b", "c"), false),
                arguments("attribute step with three segments", QualifiedName.of("a", "b", "c"), true));
    }

    static Stream<Arguments> validAttributeAccesses() {
        return Stream.of("test_lib.attr", "test.at_tr", "lib$.attr", "_lib.$attr2")
                .flatMap(name -> Stream.of(arguments("<" + name + ">", name, null),
                        arguments("subject.<" + name + ">", name, Value.of("alice"))));
    }

    @Test
    void whenEnvironmentAttributeWithBrokerThenReturnsResultValue() {
        var eval = evaluate("<test.attr>").with("test.attr", Value.of("result"));

        assertThat(eval.value()).isEqualTo(Value.of("result"));
        assertThat(eval.onlyInvocation().attributeName().full()).isEqualTo("test.attr");
    }

    @Test
    void whenEnvironmentAttributeWithoutBindingThenResultIsNull() {
        // No binding means the attribute has no snapshot value. Evaluate returns null
        // (incomplete) and the attribute dependency is recorded in the result.
        var eval = evaluate("<test.attr>");

        assertThat(eval.value()).isEqualTo(Unbound.INSTANCE);
        assertThat(eval.onlyInvocation().attributeName().full()).isEqualTo("test.attr");
    }

    @Test
    void whenEnvironmentAttributeWithArgumentsThenPassesArguments() {
        var invocation = evaluate("<test.attr(1, \"arg\")>").with("test.attr", Value.of("ok")).onlyInvocation();

        assertThat(invocation.arguments()).containsExactly(Value.of(1), Value.of("arg"));
    }

    @Test
    void whenAHeadAttributeFinderIsEvaluatedForDifferentRelativeValuesThenEachEvaluationHoldsItsOwnFirstValue() {
        // An each filter evaluates one head attribute finder once per element.
        val head     = (StreamOperator) compileExpression("|<test.attr(@)>");
        val captured = new CapturedHeadValues();
        val forX     = evaluationContext().withRelativeValue(Value.of("x"), Value.of(0))
                .withCapturedHeadValues(captured);
        val forY     = evaluationContext().withRelativeValue(Value.of("y"), Value.of(1))
                .withCapturedHeadValues(captured);
        val waitingX = head.evaluate(forX).attributeDependencies();
        val waitingY = head.evaluate(forY).attributeDependencies();
        val x        = waitingX.invocations().iterator().next();
        val y        = waitingY.invocations().iterator().next();

        captured.capture(waitingX, Map.of(x, new AttributeBinding(Value.of(1), Instant.EPOCH)));
        captured.capture(waitingY, Map.of(y, new AttributeBinding(Value.of(2), Instant.EPOCH)));
        val heldX = head.evaluate(forX);
        val heldY = head.evaluate(forY);

        assertThat(List.<Object>of(x.arguments(), y.arguments(), heldX.result(), heldY.result(),
                heldX.attributeDependencies().isEmpty(), heldY.attributeDependencies().isEmpty()))
                .containsExactly(List.of(Value.of("x")), List.of(Value.of("y")), Value.of(1), Value.of(2), true, true);
    }

    @Test
    void whenHeadEnvironmentAttributeThenBoundValueReturnedAndReportedAsHeadDependency() {
        var eval = evaluate("|<test.attr>").with("test.attr", Value.of(1));

        assertThat(eval.value()).isEqualTo(Value.of(1));
        assertThat(eval.result().attributeDependencies().headDependencies().values())
                .containsExactly(eval.onlySubscriptionKey());
    }

    @Test
    void whenEnvironmentAttributeWithOptionsThenPassesOptions() {
        var invocation = evaluate("<test.attr[{initialTimeOutMs: 5000, fresh: true}]>")
                .with("test.attr", Value.of("ok")).onlyInvocation();

        assertThat(invocation.options())
                .isEqualTo(new AttributeOptions(Duration.ofMillis(5000), DEFAULT_OPTIONS.pollInterval(),
                        DEFAULT_OPTIONS.backoff(), DEFAULT_OPTIONS.gracePeriod(), DEFAULT_OPTIONS.retries(), true));
    }

    @Test
    void whenEnvironmentAttributeWithStreamArgumentThenInnerInvocationsCarryArgValuesAcrossRounds() {
        // Drives <outer.attr(<inner.attr>)> through three rounds. Verifies that
        // the inner attribute value flows into the outer attribute's argument
        // list each round, and that both keys appear in the attribute dependency map
        // every round (the outer's invocation key changes when inner changes).
        var driver = evaluate("<outer.attr(<inner.attr>)>");

        // Round 1: empty snapshot. Inner discovered. Outer cannot be invoked yet.
        var r1 = driver.step();
        assertThat(r1.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                .containsExactly("inner.attr");

        // Round 2: bind inner=arg1. Outer now discoverable with arg1 in its arguments.
        driver.with("inner.attr", Value.of("arg1"));
        var r2 = driver.step();
        assertThat(r2.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                .containsExactlyInAnyOrder("inner.attr", "outer.attr");
        var r2Outer = r2.attributeDependencies().invocations().stream()
                .filter(k -> "outer.attr".equals(k.attributeName().full())).findFirst().orElseThrow();
        assertThat(r2Outer.arguments()).containsExactly(Value.of("arg1"));

        // Round 3: bind outer's per-arg1 instance to a result, plus update inner=arg2.
        driver.with("outer.attr", Value.of("result-arg1")).with("inner.attr", Value.of("arg2"));
        var r3 = driver.step();
        // Outer's invocation key now carries arg2. The previous arg1-keyed binding
        // does not match, so result is null until the new outer key is bound.
        var r3Outer = r3.attributeDependencies().invocations().stream()
                .filter(k -> "outer.attr".equals(k.attributeName().full())).findFirst().orElseThrow();
        assertThat(r3Outer.arguments()).containsExactly(Value.of("arg2"));
    }

    @Test
    void whenEnvironmentAttributeWithMixedArgumentsThenStreamArgFlowsIntoOuterInvocation() {
        // Drives <test.attr("fixed", <stream.attr>)> through two rounds. Verifies
        // that pure literal "fixed" and the stream value compose into the outer
        // invocation's argument list as the stream value evolves.
        var driver = evaluate("<test.attr(\"fixed\", <stream.attr>)>");

        // Round 1: stream.attr discovered. Test.attr cannot resolve yet.
        var r1 = driver.step();
        assertThat(r1.attributeDependencies().invocations()).extracting(k -> k.attributeName().full())
                .containsExactly("stream.attr");

        // Round 2: bind stream=10. Outer test.attr discoverable with arguments [fixed,
        // 10].
        driver.with("stream.attr", Value.of(10));
        var r2          = driver.step();
        var outerWith10 = r2.attributeDependencies().invocations().stream()
                .filter(k -> "test.attr".equals(k.attributeName().full())).findFirst().orElseThrow();
        assertThat(outerWith10.arguments()).containsExactly(Value.of("fixed"), Value.of(10));

        // Round 3: change stream value to 20. Outer's invocation key now carries 20.
        driver.with("stream.attr", Value.of(20));
        var r3          = driver.step();
        var outerWith20 = r3.attributeDependencies().invocations().stream()
                .filter(k -> "test.attr".equals(k.attributeName().full())).findFirst().orElseThrow();
        assertThat(outerWith20.arguments()).containsExactly(Value.of("fixed"), Value.of(20));
    }

    @Test
    void whenAttributeStepWithEntityThenPassesEntity() {
        var invocation = evaluate("subject.<user.role>").withSubject(Value.of("alice"))
                .with("user.role", Value.of("role")).onlyInvocation();

        assertThat(invocation.entity()).isEqualTo(Value.of("alice"));
        assertThat(invocation.attributeName().full()).isEqualTo("user.role");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "<user.role(1/0)>", "<user.role(subject.n / 0)>", "<user.role(<failing.attribute>)>",
            "subject.<user.role(\"a\", subject.n / 0)>" })
    @DisplayName("An error in a parameter of an attribute access is the result and the attribute is not accessed")
    void whenParameterOfAttributeAccessIsAnErrorThenTheAttributeIsNotAccessed(String source) {
        val eval = evaluate(source).withSubject(Value.ofObject(Map.of("n", Value.of(1))))
                .with("user.role", Value.of("admin")).with("failing.attribute", Value.error("The attribute failed."));

        assertThat(eval.value()).isInstanceOf(ErrorValue.class);
        assertThat(eval.invocations()).extracting(invocation -> invocation.attributeName().full())
                .doesNotContain("user.role");
    }

    @Test
    void whenAttributeStepWithUndefinedEntityThenReturnsError() {
        var value = evaluate("undefined.<user.role>").with("user.role", Value.of("admin")).value();

        assertThat(value).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) value).message())
                .isEqualTo(AttributeCompiler.ERROR_UNDEFINED_ENTITY_IN_ATTRIBUTE_ACCESS);
    }
}
