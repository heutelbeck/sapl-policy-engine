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
package io.sapl.conformance;

import static io.sapl.conformance.ConformanceCorpora.casesOf;
import static io.sapl.conformance.ConformanceCorpora.evaluationContext;
import static io.sapl.conformance.ConformanceCorpora.observed;
import static io.sapl.util.SaplTesting.DEFAULT_SUBSCRIPTION;
import static io.sapl.util.SaplTesting.FUNCTION_BROKER;
import static io.sapl.util.SaplTesting.parseExpression;
import static org.assertj.core.api.Assertions.assertThat;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.CompiledExpression;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.StreamEvaluation;
import io.sapl.api.model.StreamOperator;
import io.sapl.api.model.StreamResult;
import io.sapl.api.model.Unbound;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.ExpressionCompiler;
import io.sapl.conformance.ConformanceCorpora.Case;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Conformance of the evaluation of expressions that read attributes with the
 * corpus {@code stream-rounds} that all implementations of SAPL share. It states,
 * round by round, what an expression comes to for the values of attributes a
 * round gives, and which attributes it reads at which place. The README of the
 * corpus describes the format.
 */
@DisplayName("Stream rounds corpus shared by all implementations of SAPL")
class StreamRoundsConformanceTests {

    private static final EvaluationContext CONTEXT = evaluationContext(DEFAULT_SUBSCRIPTION);

    /**
     * The attribute a name of a round stands for: an environment attribute
     * without arguments by its name, or the invocation of the attribute finder an
     * expression invokes.
     */
    private record Attribute(String name, AttributeFinderInvocation invocation) {

        boolean is(AttributeFinderInvocation candidate) {
            if (invocation != null) {
                return invocation.equals(candidate);
            }
            return candidate.entity() == null && candidate.arguments().isEmpty()
                    && candidate.attributeName().full().equals(name);
        }
    }

    private record Given(List<Map.Entry<Attribute, Value>> live, List<Map.Entry<Attribute, Value>> head) {}

    @Test
    @DisplayName("expressions that read attributes come to what the corpus states in every round")
    void whenExpressionsReadTheAttributeValuesOfARoundThenTheyComeToWhatTheCorpusStates() {
        val failures = new TreeMap<String, String>();
        var rounds   = 0;
        for (val roundCase : casesOf("stream-rounds")) {
            val compiled = compiled(roundCase.document());
            assertThat(compiled).as(roundCase.origin()).isInstanceOf(StreamOperator.class);
            val operator = (StreamOperator) compiled;
            val lines    = roundCase.expectation().iterator();
            while (lines.hasNext()) {
                val givenLine = lines.next();
                rounds++;
                val evaluation = round(operator, given(givenLine, roundCase));
                val stated     = lines.next() + " | " + lines.next();
                val yielded    = resultLine(evaluation.result()) + " | " + readsLine(evaluation, roundCase.document());
                if (!stated.equals(yielded)) {
                    failures.put(roundCase.origin() + " " + givenLine,
                            "stated %s, yielded %s".formatted(stated, yielded));
                }
            }
        }
        assertThat(failures).as("rounds of %d that do not come to what the corpus states", rounds).isEmpty();
    }

    private static CompiledExpression compiled(String source) {
        return ExpressionCompiler.compile(parseExpression(source), new CompilationContext(FUNCTION_BROKER));
    }

    private static Attribute attribute(String name, Case roundCase) {
        if (!name.startsWith("@")) {
            return new Attribute(name, null);
        }
        val compiled = compiled(name.substring(1));
        assertThat(compiled).as(roundCase.origin()).isInstanceOf(StreamOperator.class);
        val invocations = ((StreamOperator) compiled).evaluate(CONTEXT).attributeDependencies().invocations();
        assertThat(invocations).as("%s: %s invokes exactly one attribute finder", roundCase.origin(), name).hasSize(1);
        return new Attribute(name, invocations.iterator().next());
    }

    private static Given given(String line, Case roundCase) {
        assertThat(line).as(roundCase.origin()).startsWith("given");
        val given = new Given(new ArrayList<>(), new ArrayList<>());
        for (val assignment : line.substring("given".length()).trim().split(" ")) {
            if (assignment.isEmpty()) {
                continue;
            }
            val separator = assignment.lastIndexOf('=');
            val name      = assignment.substring(0, separator);
            val value     = observed(assignment.substring(separator + 1));
            if (name.startsWith("^")) {
                given.head().add(Map.entry(attribute(name.substring(1), roundCase), value));
            } else if (name.startsWith("@") && name.contains("|<")) {
                given.head().add(Map.entry(attribute(name, roundCase), value));
            } else {
                given.live().add(Map.entry(attribute(name, roundCase), value));
            }
        }
        return given;
    }

    private static Map<AttributeFinderInvocation, AttributeBinding> bindingsOf(List<Map.Entry<Attribute, Value>> values,
            Collection<AttributeFinderInvocation> invocations) {
        val bindings = new HashMap<AttributeFinderInvocation, AttributeBinding>();
        for (val invocation : invocations) {
            values.stream().filter(entry -> entry.getKey().is(invocation)).findFirst().ifPresent(
                    entry -> bindings.put(invocation, new AttributeBinding(entry.getValue(), Instant.EPOCH)));
        }
        return bindings;
    }

    /**
     * Evaluates until the attributes the evaluation reads hold every value the
     * round gives, as an attribute broker notifies with values.
     */
    private static StreamEvaluation round(StreamOperator operator, Given given) {
        var bindings = new HashMap<AttributeFinderInvocation, AttributeBinding>();
        val heads    = new CapturedHeadValues();
        while (true) {
            val evaluation   = operator
                    .evaluate(CONTEXT.withAttributeBindings(Map.copyOf(bindings)).withCapturedHeadValues(heads));
            val dependencies = evaluation.attributeDependencies();
            val next         = new HashMap<>(bindings);
            next.putAll(bindingsOf(given.live(), dependencies.invocations()));
            val captured = heads.capture(dependencies,
                    bindingsOf(given.head(), dependencies.headDependencies().values()));
            if (next.equals(bindings) && !captured) {
                return evaluation;
            }
            bindings = next;
        }
    }

    private static String resultLine(StreamResult result) {
        return "result " + switch (result) {
        case Unbound ignored        -> "pending";
        case ErrorValue ignored     -> "error";
        case UndefinedValue ignored -> "undefined";
        case Value value            -> ValueJsonMarshaller.toJsonString(value);
        };
    }

    private static String readsLine(StreamEvaluation evaluation, String source) {
        val reads = new ArrayList<String>();
        for (val read : evaluation.attributeDependencies().reads().entrySet()) {
            for (val occurrence : read.getValue()) {
                val start = occurrence.location().start();
                val head  = isHeadAttributeFinder(source, start) ? "^" : "";
                reads.add(head + read.getKey().attributeName().full() + "@" + start);
            }
        }
        reads.sort(null);
        reads.addFirst("reads");
        return String.join(" ", reads);
    }

    /**
     * Whether the place of a read is a head attribute finder, written
     * {@code |<...>}. The place of a finder on a value starts with the dot before
     * it.
     */
    private static boolean isHeadAttributeFinder(String source, int start) {
        val place = source.substring(start);
        return (place.startsWith(".") ? place.substring(1) : place).startsWith("|");
    }
}
