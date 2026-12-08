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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;
import picocli.CommandLine;
import picocli.CommandLine.MutuallyExclusiveArgsException;

/**
 * Specifications for {@link RemoteConnectionOptions}.
 * <p>
 * The CLI exposes RSocket TLS as an opt-in flag because the server
 * defaults to plain TCP. These tests pin the operator-visible defaults
 * (TLS off) and the four flag combinations: rsocket plain, rsocket TLS
 * with default trust store, rsocket TLS with skip-verify, and the
 * orthogonal HTTP --insecure path.
 */
@DisplayName("RemoteConnectionOptions")
class RemoteConnectionOptionsTests {

    private static RemoteConnectionOptions parse(String... args) {
        val opts = new RemoteConnectionOptions();
        new CommandLine(opts).parseArgs(args);
        return opts;
    }

    @Nested
    @DisplayName("transport and payload format")
    class TransportAndFormat {

        @Test
        @DisplayName("without a transport option the connection is HTTP")
        void whenNoTransportOptionThenHttp() {
            assertThat(parse("--remote").transport().usesRsocket()).isFalse();
        }

        @Test
        @DisplayName("--json keeps the connection on HTTP")
        void whenJsonThenHttp() {
            assertThat(parse("--remote", "--json").transport()).satisfies(transport -> {
                assertThat(transport.json).isTrue();
                assertThat(transport.usesRsocket()).isFalse();
            });
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "--rsocket", "--protobuf", "--binary" })
        @DisplayName("each RSocket option selects RSocket and only its own format")
        void whenRsocketOptionThenRsocketWithItsFormat(String option) {
            assertThat(parse("--remote", option).transport()).satisfies(transport -> {
                assertThat(transport.usesRsocket()).isTrue();
                assertThat(transport.rsocket).isEqualTo("--rsocket".equals(option));
                assertThat(transport.protobuf).isEqualTo("--protobuf".equals(option));
                assertThat(transport.binary).isEqualTo("--binary".equals(option));
            });
        }

        @ParameterizedTest(name = "{0} {1}")
        @CsvSource({ "--json, --rsocket", "--json, --protobuf", "--json, --binary", "--rsocket, --protobuf",
                "--rsocket, --binary", "--protobuf, --binary" })
        @DisplayName("two transport options exclude each other")
        void whenTwoTransportOptionsThenParsingFails(String first, String second) {
            assertThatThrownBy(() -> parse("--remote", first, second))
                    .isInstanceOf(MutuallyExclusiveArgsException.class);
        }
    }

    @Nested
    @DisplayName("options that depend on the transport")
    class TransportDependentOptions {

        @ParameterizedTest(name = "{0} {1}")
        @CsvSource({ "--host, pdp.example.org", "--port, 7001" })
        @DisplayName("an RSocket address requires an RSocket option")
        void whenRsocketAddressWithoutRsocketOptionThenConflict(String option, String value) {
            assertThat(parse("--remote", option, value).transportConflict())
                    .isEqualTo(RemoteConnectionOptions.ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "--rsocket-tls", "--no-rsocket-tls" })
        @DisplayName("--rsocket-tls and --no-rsocket-tls require an RSocket option")
        void whenRsocketTlsWithoutRsocketOptionThenConflict(String option) {
            assertThat(parse("--remote", "--json", option).transportConflict())
                    .isEqualTo(RemoteConnectionOptions.ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "--rsocket", "--protobuf", "--binary" })
        @DisplayName("--url conflicts with each RSocket option, which takes host, port and TLS")
        void whenUrlWithRsocketOptionThenConflict(String option) {
            assertThat(List
                    .of(String.valueOf(parse("--remote", option, "--url", "http://localhost:8080").transportConflict()),
                            String.valueOf(parse("--remote", option, "--host", "pdp.example.org", "--port", "7001",
                                    "--rsocket-tls").transportConflict())))
                    .containsExactly(RemoteConnectionOptions.ERROR_URL_WITH_RSOCKET, "null");
        }

        @Test
        @DisplayName("the RSocket address defaults to the local server")
        void whenNoRsocketAddressThenDefaults() {
            assertThat(parse("--remote", "--binary")).satisfies(options -> {
                assertThat(options.rsocketHost()).isEqualTo(RemoteConnectionOptions.DEFAULT_RSOCKET_HOST);
                assertThat(options.rsocketPort()).isEqualTo(RemoteConnectionOptions.DEFAULT_RSOCKET_PORT);
            });
        }
    }

    @Nested
    @DisplayName("RSocket TLS flag wiring")
    class RsocketTlsFlag {

        @ParameterizedTest(name = "{0}")
        @MethodSource("tlsChoices")
        @DisplayName("RSocket uses TLS unless --no-rsocket-tls turns it off, and --insecure does not turn it off")
        void whenRsocketTlsOptionsThenTlsAsChosen(String name, String[] options, boolean tls, boolean insecure) {
            assertThat(parse(options)).satisfies(
                    o -> assertThat(new boolean[] { o.rsocketTls(), o.insecure }).containsExactly(tls, insecure));
        }

        static Stream<Arguments> tlsChoices() {
            return Stream.of(arguments("--rsocket", new String[] { "--remote", "--rsocket" }, true, false),
                    arguments("--rsocket --rsocket-tls", new String[] { "--remote", "--rsocket", "--rsocket-tls" },
                            true, false),
                    arguments("--rsocket --insecure", new String[] { "--remote", "--rsocket", "--insecure" }, true,
                            true),
                    arguments("--rsocket --no-rsocket-tls",
                            new String[] { "--remote", "--rsocket", "--no-rsocket-tls" }, false, false),
                    arguments("--rsocket --no-rsocket-tls --insecure",
                            new String[] { "--remote", "--rsocket", "--no-rsocket-tls", "--insecure" }, false, true));
        }
    }
}
