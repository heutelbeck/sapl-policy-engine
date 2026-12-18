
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

import static io.sapl.util.SaplTesting.FUNCTION_BROKER;
import static org.assertj.core.api.Assertions.assertThat;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.compiler.document.CompiledDocument;
import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.Voter;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.pdp.CompiledPdp;
import io.sapl.compiler.pdp.PdpCompiler;
import io.sapl.compiler.policy.CoverageVoter;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads the corpora that all implementations of SAPL share and evaluates the
 * voters of their cases. {@code conformance/README.md} of the Rust engine
 * describes the format.
 */
@UtilityClass
class ConformanceCorpora {

    static final String     DOCUMENT_SEPARATOR = "--- document ---";
    static final String     ERROR_FIELD        = "The corpus entry has no field '%s' of the expected kind.";
    static final String     HEADING            = "=== ";
    static final JsonMapper MAPPER             = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    /**
     * The two ways a voter can be compiled: without and with the low latency
     * mode.
     */
    static final List<Boolean> MODES = List.of(false, true);

    /**
     * One case: the file and line where it begins, its document, and the lines
     * of what is expected.
     */
    record Case(String origin, String document, List<String> expectation) {}

    /**
     * The voter of what a case compiles and the voter that records what it
     * covers.
     */
    record Voters(Voter voter, CoverageVoter coverageVoter) {

        AttributeDependencies named(EvaluationContext evaluation) {
            val named = MultiplexingBlockingPolicyDecisionPoint.evaluateVoter(voter, evaluation)
                    .attributeDependencies();
            named.merge(coverageVoter.evaluate(evaluation).voteResult().attributeDependencies());
            return named;
        }

        /**
         * The evaluation in which the named attributes of the assignments have
         * their values. With othersUndefined, every other attribute the voters name
         * is undefined, as an attribute is that has no value in the repository.
         * Otherwise it has no value yet. A head attribute keeps the first value it
         * is evaluated with.
         */
        EvaluationContext bound(EvaluationContext unbound, Map<String, Value> assignments, boolean othersUndefined) {
            val subscription       = unbound.authorizationSubscription();
            val capturedHeadValues = new CapturedHeadValues();
            var evaluation         = unbound;
            var boundBefore        = 0;
            while (true) {
                val named    = named(evaluation);
                val bindings = new HashMap<AttributeFinderInvocation, AttributeBinding>();
                for (val invocation : named.invocations()) {
                    var value = assignments.entrySet().stream()
                            .filter(assignment -> isAssigned(assignment.getKey(), invocation, subscription))
                            .map(Map.Entry::getValue).findFirst().orElse(null);
                    if (value == null && othersUndefined) {
                        value = Value.UNDEFINED;
                    }
                    if (value != null) {
                        bindings.put(invocation, new AttributeBinding(value, Instant.EPOCH));
                    }
                }
                val captured = capturedHeadValues.capture(named, bindings);
                if (bindings.size() == boundBefore && !captured) {
                    return evaluation;
                }
                boundBefore = bindings.size();
                evaluation  = unbound.withAttributeBindings(bindings).withCapturedHeadValues(capturedHeadValues);
            }
        }

        AuthorizationDecision decided(EvaluationContext evaluation, String at, Map<String, String> failures) {
            val decided = decision(MultiplexingBlockingPolicyDecisionPoint.evaluateVoter(voter, evaluation).vote());
            val covered = decision(coverageVoter.evaluate(evaluation).voteResult().vote());
            if (!Objects.equals(decided, covered)) {
                failures.put(at + " voters",
                        "the voter decided %s, the voter that records what it covers %s".formatted(decided, covered));
            }
            return decided;
        }
    }

    /**
     * Whether an assignment is the value of this read of an attribute. An
     * assignment names an environment attribute, a leading ^ marks the read of
     * its first value, and @element.&lt;name(elements)&gt; names an attribute of
     * an element of the subscription read with elements of the subscription as
     * arguments.
     */
    static boolean isAssigned(String assigned, AttributeFinderInvocation invocation,
            AuthorizationSubscription subscription) {
        val name = assigned.startsWith("^") ? assigned.substring(1) : assigned;
        if (!name.startsWith("@")) {
            return invocation.entity() == null && invocation.attributeName().full().equals(name);
        }
        val entity    = name.substring(1, name.indexOf(".<"));
        val call      = name.substring(name.indexOf(".<") + 2, name.length() - 2);
        val attribute = call.substring(0, call.indexOf('('));
        val arguments = Stream.of(call.substring(call.indexOf('(') + 1).split(","))
                .map(argument -> element(subscription, argument)).toList();
        return invocation.attributeName().full().equals(attribute)
                && element(subscription, entity).equals(invocation.entity())
                && invocation.arguments().equals(arguments);
    }

    static Value element(AuthorizationSubscription subscription, String name) {
        return switch (name) {
        case "subject"     -> subscription.subject();
        case "action"      -> subscription.action();
        case "resource"    -> subscription.resource();
        case "environment" -> subscription.environment();
        default            -> throw new IllegalArgumentException(name);
        };
    }

    static CompilationContext compilationContext(PdpData data, boolean lowLatency) {
        val context = new CompilationContext(data, FUNCTION_BROKER);
        context.setCompilerOptions(
                CompilerOptions.of(ObjectValue.builder().put("lowLatencyMode", Value.of(lowLatency)).build()));
        return context;
    }

    static CompiledDocument compiledDocument(Case documentCase, ObjectValue variables, boolean lowLatency) {
        val data = new PdpData(variables, Value.EMPTY_OBJECT);
        return DocumentCompiler.compileDocument(documentCase.document(), compilationContext(data, lowLatency));
    }

    static CompiledPdp compiledConfiguration(Case configurationCase, boolean lowLatency) {
        val split  = configurationCase.document().split("\n", 2);
        val header = (ObjectValue) json(split[0]);
        if (!(header.get("algorithm") instanceof ObjectValue algorithmField)) {
            throw new IllegalArgumentException(ERROR_FIELD.formatted("algorithm"));
        }
        val algorithm = combiningAlgorithm(algorithmField);
        val variables = header.get("variables") instanceof ObjectValue object ? object : Value.EMPTY_OBJECT;
        val documents = new ArrayList<String>();
        if (split.length > 1) {
            for (val document : split[1].substring(DOCUMENT_SEPARATOR.length())
                    .split("\n" + DOCUMENT_SEPARATOR + "\n")) {
                documents.add(document.stripLeading());
            }
        }
        val data          = new PdpData(variables, Value.EMPTY_OBJECT);
        val configuration = new PDPConfiguration("pdp", "config", algorithm, documents, data);
        return PdpCompiler.compilePDPConfiguration(configuration, compilationContext(data, lowLatency));
    }

    static EvaluationContext evaluationContext(AuthorizationSubscription subscription) {
        return EvaluationContext.of("pdp", "config", "subscription-1", subscription);
    }

    static Map<String, Value> assignments(String line) {
        val assignments = new HashMap<String, Value>();
        Stream.of(line.split(" ")).skip(1).forEach(assignment -> {
            val parts = assignment.split("=", 2);
            assignments.put(parts[0], observed(parts[1]));
        });
        return assignments;
    }

    static Value observed(String text) {
        return switch (text) {
        case "error"     -> Value.error("Fixture source error.");
        case "undefined" -> Value.UNDEFINED;
        default          -> json(text);
        };
    }

    static AuthorizationDecision decision(Vote vote) {
        return vote == null ? null : unordered(vote.authorizationDecision());
    }

    @SneakyThrows
    static AuthorizationDecision decision(String text) {
        return "pending".equals(text) ? null : unordered(MAPPER.readValue(text, AuthorizationDecision.class));
    }

    /**
     * The decision with its obligations and its advice each in one order. A
     * decision carries them as a multiset, their order has no meaning.
     */
    private static AuthorizationDecision unordered(AuthorizationDecision decision) {
        return new AuthorizationDecision(decision.decision(), sorted(decision.obligations()), sorted(decision.advice()),
                decision.resource());
    }

    private static ArrayValue sorted(ArrayValue constraints) {
        return Value.ofArray(constraints.stream().sorted(Comparator.comparing(ConformanceCorpora::written)).toList());
    }

    @SneakyThrows
    static Value json(String text) {
        return MAPPER.readValue(text, Value.class);
    }

    @SneakyThrows
    static String written(Value value) {
        return MAPPER.writeValueAsString(value);
    }

    static CombiningAlgorithm combiningAlgorithm(ObjectValue algorithm) {
        return new CombiningAlgorithm(VotingMode.valueOf(text(algorithm, "votingMode")),
                DefaultDecision.valueOf(text(algorithm, "defaultDecision")),
                ErrorHandling.valueOf(text(algorithm, "errorHandling")));
    }

    private static String text(ObjectValue object, String key) {
        if (object.get(key) instanceof TextValue(var value)) {
            return value;
        }
        throw new IllegalArgumentException(ERROR_FIELD.formatted(key));
    }

    /**
     * Fails unless the voters disagree with the corpus exactly where it is
     * recorded. A recorded line that ends with the name of a mode in brackets
     * holds in that mode only.
     */
    static void assertOnlyRecorded(String corpus, boolean lowLatency, Set<String> recorded,
            Map<String, String> failures) {
        val directory  = "conformance/" + corpus + "/";
        val mode       = "lowLatencyMode " + lowLatency;
        val inThisMode = " [" + mode + "]";
        val expected   = new HashSet<String>();
        for (val at : recorded) {
            if (!at.startsWith(directory)) {
                continue;
            }
            if (at.endsWith(inThisMode)) {
                expected.add(at.substring(0, at.length() - inThisMode.length()));
            } else if (!at.endsWith("]")) {
                expected.add(at);
            }
        }
        assertThat(failures)
                .allSatisfy((at, detail) -> assertThat(expected).as("%s: %s: %s", mode, at, detail).contains(at));
        assertThat(failures.keySet()).as("%s: recorded disagreements that no longer occur", mode).containsAll(expected);
    }

    static List<Case> casesOf(String corpus) {
        val cases = new ArrayList<Case>();
        try (val files = Files.list(Path.of("src/test/resources/conformance", corpus))) {
            for (val file : files.sorted().toList()) {
                cases.addAll(casesIn("conformance/" + corpus + "/" + file.getFileName(), Files.readString(file)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        assertThat(cases).isNotEmpty();
        return cases;
    }

    private static List<Case> casesIn(String name, String text) {
        val cases = new ArrayList<Case>();
        val lines = text.split("\n", -1);
        var i     = 0;
        while (i < lines.length && !lines[i].startsWith(HEADING)) {
            i++;
        }
        while (i < lines.length) {
            val origin   = "%s:%d".formatted(name, i + 1);
            val document = new StringBuilder();
            i++;
            while (!"---".equals(lines[i])) {
                document.append(lines[i]).append('\n');
                i++;
            }
            i++;
            val expectation = new ArrayList<String>();
            while (i < lines.length && !lines[i].startsWith(HEADING)) {
                if (!lines[i].isEmpty()) {
                    expectation.add(lines[i]);
                }
                i++;
            }
            cases.add(new Case(origin, document.toString().stripTrailing(), expectation));
        }
        return cases;
    }
}
