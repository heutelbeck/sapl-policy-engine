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
package io.sapl.node.cli.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.node.cli.options.SubscriptionInputOptions;
import lombok.val;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParameterException;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("subscription resolver")
class SubscriptionResolverTests {

    private static final JsonMapper MAPPER = JsonMapper.builder().addModule(new SaplJacksonModule()).build();

    @Nested
    @DisplayName("named subscription")
    class NamedSubscriptionTests {

        @Test
        @DisplayName("JSON string values create valid subscription")
        void whenJsonStringValuesThenSubscriptionCreated() {
            val input        = inputWithNamed("-s", "\"alice\"", "-a", "\"read\"", "-r", "\"document\"");
            val subscription = SubscriptionResolver.resolve(input, MAPPER);
            val json         = MAPPER.writeValueAsString(subscription);
            assertThat(json).contains("\"subject\":\"alice\"", "\"action\":\"read\"", "\"resource\":\"document\"");
        }

        @Test
        @DisplayName("JSON object values create valid subscription")
        void whenJsonObjectValuesThenSubscriptionCreated() {
            val input        = inputWithNamed("-s", "{\"name\":\"alice\"}", "-a", "\"read\"", "-r",
                    "{\"type\":\"doc\",\"id\":42}");
            val subscription = SubscriptionResolver.resolve(input, MAPPER);
            val json         = MAPPER.writeValueAsString(subscription);
            assertThat(json).contains("\"name\":\"alice\"", "\"type\":\"doc\"");
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("a number in a JSON value is kept exactly as written")
        @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
                "123456789012345678901234567890", "1E+30" })
        void whenJsonValueHoldsNumberThenValueIsExact(String literal) {
            val input        = inputWithNamed("-s", "{\"clearance\":%s}".formatted(literal), "-a", "\"read\"", "-r",
                    "\"doc\"", "--secrets", "{\"pin\":%s}".formatted(literal));
            val subscription = SubscriptionResolver.resolve(input, MAPPER);
            assertThat(Stream.of(subscription.subject(), subscription.secrets().expose()))
                    .allSatisfy(part -> assertThat(part).isInstanceOfSatisfying(ObjectValue.class,
                            object -> assertThat(object.values()).singleElement().isInstanceOfSatisfying(
                                    NumberValue.class,
                                    number -> assertThat(number.value()).isEqualTo(new BigDecimal(literal)))));
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "-s", "-a", "-r", "-e", "--secrets" })
        @DisplayName("an element that is no JSON is a usage error, never taken as text")
        void whenElementNoJsonThenUsageError(String option) {
            val arguments = new ArrayList<String>();
            for (val element : List.of("-s", "-a", "-r", "-e", "--secrets")) {
                arguments.addAll(List.of(element, element.equals(option) ? "not-valid-json" : "{}"));
            }
            val commandLine          = new CommandLine(new SubscriptionHolder());
            val commandLineArguments = arguments.toArray(String[]::new);

            assertThatThrownBy(() -> commandLine.parseArgs(commandLineArguments))
                    .isInstanceOf(ParameterException.class);
        }

        @MethodSource("unusableValues")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a value the subscription cannot hold is a usage error")
        void whenValueCannotBeHeldThenUsageError(String description, String[] args) {
            val commandLine = new CommandLine(new SubscriptionHolder());

            assertThatThrownBy(() -> commandLine.parseArgs(args)).isInstanceOf(ParameterException.class);
        }

        static Stream<Arguments> unusableValues() {
            return Stream.of(
                    arguments("a number the value model cannot hold",
                            new String[] { "-s", "{\"clearance\":1E-1000000000}", "-a", "\"read\"", "-r", "\"doc\"" }),
                    arguments("secrets that are not a JSON object", new String[] { "-s", "\"alice\"", "-a", "\"read\"",
                            "-r", "\"doc\"", "--secrets", "\"not-an-object\"" }));
        }

        @Test
        @DisplayName("valid secrets JSON object is accepted")
        void whenSecretsObjectThenSubscriptionCreated() {
            val input = inputWithNamed("-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"", "--secrets",
                    "{\"key\":\"value\"}");
            assertThat(SubscriptionResolver.resolve(input, MAPPER).secrets().expose())
                    .isEqualTo(ObjectValue.builder().put("key", Value.of("value")).build());
        }

        @Test
        @DisplayName("environment is included when provided")
        void whenEnvironmentProvidedThenIncludedInSubscription() {
            val input        = inputWithNamed("-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"", "-e",
                    "{\"time\":\"morning\"}");
            val subscription = SubscriptionResolver.resolve(input, MAPPER);
            val json         = MAPPER.writeValueAsString(subscription);
            assertThat(json).contains("\"time\":\"morning\"");
        }

    }

    @Nested
    @ResourceLock("java.lang.System.in")
    @DisplayName("File and standard input subscriptions")
    class FileSubscriptionTests {

        @Test
        @DisplayName("file subscription is deserialized via SaplJacksonModule")
        void whenFileSubscriptionThenDeserialized(@TempDir Path tempDir) throws IOException {
            val file = tempDir.resolve("request.json");
            Files.writeString(file, """
                    {"subject":"alice","action":"read","resource":"document"}
                    """);
            val input        = inputWithFile(file);
            val subscription = SubscriptionResolver.resolve(input, MAPPER);
            val json         = MAPPER.writeValueAsString(subscription);
            assertThat(json).contains("\"subject\":\"alice\"", "\"action\":\"read\"", "\"resource\":\"document\"");
        }

        @Test
        @DisplayName("missing subscription file throws IllegalArgumentException")
        void whenFileMissingThenThrowsIllegalArgument() {
            val file  = Path.of("nonexistent", "file.json");
            val input = inputWithFile(file);
            assertThatThrownBy(() -> SubscriptionResolver.resolve(input, MAPPER))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(SubscriptionResolver.ERROR_SUBSCRIPTION_FILE_NOT_FOUND.formatted(file));
        }

        @ParameterizedTest(name = "content: {0}")
        @ValueSource(strings = { "not valid json at all", "{\"subject\":\"alice\"}" })
        @DisplayName("invalid JSON or missing required fields in file throws IllegalArgumentException")
        void whenFileHoldsNoSubscriptionThenThrowsIllegalArgument(String content, @TempDir Path tempDir)
                throws IOException {
            val file = tempDir.resolve("subscription.json");
            Files.writeString(file, content);
            val input = inputWithFile(file);
            assertThatThrownBy(() -> SubscriptionResolver.resolve(input, MAPPER))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        static Stream<Arguments> nullSubscriptions() {
            return Stream.of(arguments("file", "null"), arguments("file", " null\n"), arguments("stdin", "null"));
        }

        @MethodSource("nullSubscriptions")
        @ParameterizedTest(name = "JSON null from {0} with content [{1}]")
        @DisplayName("A JSON null is not a subscription, even with surrounding whitespace")
        void whenInputHoldsNullThenRejectSubscription(String source, String content, @TempDir Path tempDir)
                throws IOException {
            val originalIn = System.in;
            try {
                final Path file;
                if ("stdin".equals(source)) {
                    System.setIn(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
                    file = Path.of("-");
                } else {
                    file = Files.writeString(tempDir.resolve("subscription.json"), content);
                }
                val input = inputWithFile(file);
                assertThatThrownBy(() -> SubscriptionResolver.resolve(input, MAPPER))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage(SubscriptionResolver.ERROR_SUBSCRIPTION_NULL);
            } finally {
                System.setIn(originalIn);
            }
        }

        @Test
        @DisplayName("-f - reads subscription from stdin")
        void whenStdinMarkerThenReadsFromStdin() {
            val json       = "{\"subject\":\"alice\",\"action\":\"read\",\"resource\":\"document\"}";
            val originalIn = System.in;
            try {
                System.setIn(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
                val input        = inputWithFile(Path.of("-"));
                val subscription = SubscriptionResolver.resolve(input, MAPPER);
                val output       = MAPPER.writeValueAsString(subscription);
                assertThat(output).contains("\"subject\":\"alice\"", "\"action\":\"read\"",
                        "\"resource\":\"document\"");
            } finally {
                System.setIn(originalIn);
            }
        }

        @Test
        @DisplayName("-f - with invalid JSON from stdin throws IllegalArgumentException")
        void whenStdinInvalidJsonThenThrowsIllegalArgument() {
            val originalIn = System.in;
            try {
                System.setIn(new ByteArrayInputStream("not json".getBytes(StandardCharsets.UTF_8)));
                val input = inputWithFile(Path.of("-"));
                assertThatThrownBy(() -> SubscriptionResolver.resolve(input, MAPPER))
                        .isInstanceOf(IllegalArgumentException.class);
            } finally {
                System.setIn(originalIn);
            }
        }

    }

    @Nested
    @DisplayName("resolve")
    class ResolveTests {

        @Test
        @DisplayName("null input throws IllegalArgumentException with subscription required message")
        void whenNullInputThenThrowsSubscriptionRequired() {
            assertThatThrownBy(() -> SubscriptionResolver.resolve(null, MAPPER))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(SubscriptionResolver.ERROR_SUBSCRIPTION_REQUIRED);
        }

    }

    private static SubscriptionInputOptions inputWithNamed(String... arguments) {
        val holder = new SubscriptionHolder();
        new CommandLine(holder).parseArgs(arguments);
        return holder.input;
    }

    /** Holds the subscription options as a command does. */
    @Command
    static class SubscriptionHolder {
        @ArgGroup(exclusive = true, multiplicity = "1")
        SubscriptionInputOptions input;
    }

    private static SubscriptionInputOptions inputWithFile(Path file) {
        val input = new SubscriptionInputOptions();
        input.file = file;
        return input;
    }

}
