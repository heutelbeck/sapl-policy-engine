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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.functions.DefaultLibraries;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Calls the functions of default libraries with the arguments of the
 * conformance cases and compares what each returns with what its case states.
 * The case files are the ones every implementation of SAPL reads.
 */
@DisplayName("Default function libraries against the conformance cases")
class FunctionLibraryConformanceTests {

    private static final List<String> LIBRARIES = List.of("array", "bitwise", "cidr", "csv", "digest", "encoding",
            "filter", "graph", "graphql", "json", "jsonschema", "keys", "mac", "math", "numeral", "object", "patterns",
            "permissions", "reflect", "sanitize", "sapl", "semver", "signature", "standard", "string", "time", "toml",
            "units", "uuid", "x509", "xml", "yaml");

    private static final String CASE_FILE = "/conformance/functions/%s.cases";
    private static final String ERROR     = "error: ";
    private static final String UNDEFINED = "undefined";
    private static final String VALUE     = "value: ";

    private static final String ERRORS        = "errors";
    private static final String VALID         = "valid";
    private static final String VALIDATION    = "validation: ";
    private static final String VALUE_POINTER = "valuePointer";

    private static final int MAX_SHOWN_CHARACTERS = 300;

    private static final String CODE_POINT = "U+";
    private static final String TIMES      = " times ";

    private static final DefaultFunctionBroker BROKER = new DefaultFunctionBroker();

    static {
        DefaultLibraries.defaults().forEach(BROKER::load);
    }

    /**
     * A call of a function and what it returns.
     */
    record FunctionCase(String name, String function, List<String> arguments, String outcome) {

        static FunctionCase of(String library, String text) {
            val parts = text.split("\n---\n", 2);
            val call  = parts[0].lines().toList();
            return new FunctionCase(library + ": " + call.getFirst(), call.get(1), call.subList(2, call.size()),
                    parts[1].strip());
        }

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<FunctionCase> cases() {
        return LIBRARIES.stream().flatMap(FunctionLibraryConformanceTests::casesOf);
    }

    private static Stream<FunctionCase> casesOf(String library) {
        try (val stream = FunctionLibraryConformanceTests.class.getResourceAsStream(CASE_FILE.formatted(library))) {
            val text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return Arrays.stream(text.split("(?:^|\n)=== ")).skip(1).map(written -> FunctionCase.of(library, written));
        } catch (IOException e) {
            return fail("The case file of the library '%s' cannot be read.", library, e);
        }
    }

    @MethodSource("cases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a call returns what its case states")
    void whenFunctionIsCalledThenItReturnsWhatTheCaseStates(FunctionCase functionCase) {
        val arguments = functionCase.arguments().stream().map(FunctionLibraryConformanceTests::valueOf).toList();
        val function  = BROKER.resolve(new FullyQualifiedName(functionCase.function()), arguments.size());
        val outcome   = functionCase.outcome();
        if (function.isEmpty()) {
            // A call that no function takes is refused when its document is compiled.
            // The corpus states such a call as an error.
            assertThat(outcome).startsWith(ERROR);
            return;
        }
        val result = function.get().apply(arguments);
        if (outcome.startsWith(VALUE)) {
            assertAgrees(result, valueOf(outcome.substring(VALUE.length())));
        } else if (outcome.startsWith(ERROR)) {
            assertIsError(result);
        } else if (outcome.startsWith(VALIDATION)) {
            assertValidates(result, outcome.substring(VALIDATION.length()));
        } else {
            fail("The case states no outcome this test knows: %s", outcome);
        }
    }

    /**
     * The value a line of a case writes, as JSON or as {@code undefined}, with
     * each placeholder replaced by the text it stands for.
     */
    private static Value valueOf(String written) {
        val text = withPlaceholdersReplaced(written);
        if (UNDEFINED.equals(text)) {
            return Value.UNDEFINED;
        }
        val value = json(text);
        if (value instanceof ErrorValue) {
            fail("A line of a case is neither JSON nor undefined: %s", written);
        }
        return value;
    }

    /**
     * Compares without the description AssertJ makes of a collection, which
     * takes minutes for a value nested hundreds of levels deep.
     */
    private static void assertAgrees(Value result, Value stated) {
        if (!result.equals(stated)) {
            fail("The function returned %s.", abbreviated(result.toString()));
        }
    }

    private static void assertIsError(Value result) {
        if (!(result instanceof ErrorValue)) {
            fail("The function returned no error but %s.", abbreviated(result.toString()));
        }
    }

    /**
     * A validation result is stated as its validity and the instance locations
     * of its errors, such as {@code false ["", "/a"]}. The messages of the errors
     * come from the validator of each implementation and are not compared.
     */
    private static void assertValidates(Value result, String stated) {
        val separator = stated.indexOf(' ');
        val valid     = Value.of(Boolean.parseBoolean(stated.substring(0, separator)));
        val locations = valueOf(stated.substring(separator + 1));
        if (!(result instanceof ObjectValue validation) || !valid.equals(validation.get(VALID))
                || !(validation.get(ERRORS) instanceof ArrayValue errors)
                || !(locations instanceof ArrayValue statedLocations)
                || !Set.copyOf(statedLocations).equals(locationsOf(errors))) {
            fail("The function returned no validation result that is %s but %s.", stated,
                    abbreviated(result.toString()));
        }
    }

    private static Set<Value> locationsOf(ArrayValue errors) {
        return errors.stream().map(error -> error instanceof ObjectValue object ? object.get(VALUE_POINTER) : error)
                .collect(toSet());
    }

    private static String abbreviated(String text) {
        return text.length() <= MAX_SHOWN_CHARACTERS ? text : text.substring(0, MAX_SHOWN_CHARACTERS) + "...";
    }

    /**
     * {@code <U+00E4>} stands for the character with that code point,
     * {@code <3 times ab>} for {@code ababab}. Every other angle bracket stands
     * for itself.
     */
    private static String withPlaceholdersReplaced(String written) {
        val text = new StringBuilder();
        var rest = written;
        var open = rest.indexOf('<');
        while (open >= 0) {
            text.append(rest, 0, open);
            val inside      = rest.substring(open + 1);
            val close       = inside.indexOf('>');
            val replacement = close < 0 ? null : textOfPlaceholder(inside.substring(0, close));
            if (replacement == null) {
                text.append('<');
                rest = inside;
            } else {
                text.append(replacement);
                rest = inside.substring(close + 1);
            }
            open = rest.indexOf('<');
        }
        return text.append(rest).toString();
    }

    private static String textOfPlaceholder(String inside) {
        if (inside.startsWith(CODE_POINT)) {
            return Character.toString(Integer.parseInt(inside.substring(CODE_POINT.length()), 16));
        }
        val times = inside.indexOf(TIMES);
        if (times <= 0 || !inside.substring(0, times).chars().allMatch(Character::isDigit)) {
            return null;
        }
        return inside.substring(times + TIMES.length()).repeat(Integer.parseInt(inside.substring(0, times)));
    }
}
