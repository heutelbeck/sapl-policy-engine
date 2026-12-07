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
package io.sapl.node.cli.options;

import static io.sapl.node.cli.options.JsonOptions.ERROR_NOT_AN_ARRAY;
import static io.sapl.node.cli.options.JsonOptions.ERROR_NOT_AN_OBJECT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@DisplayName("JSON options")
class JsonOptionsTests {

    private static final int USAGE_ERROR = 2;

    @MethodSource("jsonValues")
    @ParameterizedTest(name = "{0}")
    @DisplayName("an option that takes JSON is exactly that JSON value, numbers with every digit")
    void whenJsonThenThatValue(String text, Value expected) {
        val probe = new Probe();

        assertThat(new CommandLine(probe).execute("--value", text)).isZero();
        assertThat(probe.value).isEqualTo(expected);
    }

    static Stream<Arguments> jsonValues() {
        val exact = new BigDecimal("0.1000000000000000000000000000001");
        return Stream.of(arguments("true", Value.TRUE), arguments("null", Value.NULL),
                arguments("\"42\"", Value.of("42")), arguments("0.1000000000000000000000000000001", Value.of(exact)),
                arguments("{\"level\":[1,\"eu\"]}",
                        ObjectValue.builder().put("level", Value.ofArray(Value.of(1), Value.of("eu"))).build()));
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = { "admin", "TRUE", "42 eu", "{\"level\":3", "", "1E-1000000000" })
    @DisplayName("an option that takes JSON rejects anything else as a usage error, tells why as the parser does, and never takes it as text")
    void whenNoJsonThenUsageError(String text) {
        val probe  = new Probe();
        val err    = new StringWriter();
        val cli    = new CommandLine(probe);
        val reason = ((ErrorValue) ValueJsonMarshaller.json(text)).message();
        cli.setErr(new PrintWriter(err));

        assertThat(cli.execute("--value", text)).isEqualTo(USAGE_ERROR);
        assertThat(probe.value).isNull();
        assertThat(err.toString()).contains("'--value': " + reason);
    }

    @Test
    @DisplayName("an option that takes a JSON array rejects any other JSON value as a usage error")
    void whenArrayExpectedAndObjectGivenThenUsageError() {
        val err = new StringWriter();
        val cli = new CommandLine(new Probe());
        cli.setErr(new PrintWriter(err));

        assertThat(cli.execute("--array", "{}")).isEqualTo(USAGE_ERROR);
        assertThat(err.toString()).contains(ERROR_NOT_AN_ARRAY);
    }

    @Test
    @DisplayName("an option that takes a JSON object rejects any other JSON value as a usage error")
    void whenObjectExpectedAndArrayGivenThenUsageError() {
        val err = new StringWriter();
        val cli = new CommandLine(new Probe());
        cli.setErr(new PrintWriter(err));

        assertThat(cli.execute("--object", "[1]")).isEqualTo(USAGE_ERROR);
        assertThat(err.toString()).contains(ERROR_NOT_AN_OBJECT);
    }

    @Test
    @DisplayName("an option that takes a JSON array or object takes one")
    void whenArrayAndObjectGivenThenTaken() {
        val probe = new Probe();

        assertThat(new CommandLine(probe).execute("--array", "[1]", "--object", "{\"a\":1}")).isZero();
        assertThat(probe).satisfies(actual -> {
            assertThat(actual.array).isEqualTo(Value.ofArray(Value.of(1)));
            assertThat(actual.object).isEqualTo(ObjectValue.builder().put("a", Value.of(1)).build());
        });
    }

    @Command
    static class Probe implements Callable<Integer> {

        @Option(names = "--value", converter = JsonOptions.JsonValue.class)
        Value value;

        @Option(names = "--array", converter = JsonOptions.JsonArray.class)
        Value array;

        @Option(names = "--object", converter = JsonOptions.JsonObject.class)
        Value object;

        @Override
        public Integer call() {
            return 0;
        }
    }
}
