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

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.util.stream.Stream;

import javax.net.ssl.SSLException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.node.cli.options.PdpOptions;
import io.sapl.node.cli.options.RemoteConnectionOptions;
import io.sapl.node.cli.options.TransportOptions;
import lombok.val;

/**
 * Specifications for {@link PdpSetup} remote-URL resolution.
 * <p>
 * The documented precedence for the remote PDP URL is: an explicit
 * {@code --url} flag wins over the {@code SAPL_URL} environment variable,
 * which in turn wins over the built-in default. The operator-visible
 * contract (SaplNodeCli help and the Getting Started precedence table) is
 * "flags take precedence over environment variables". These tests pin that
 * precedence across the full matrix, including the collision case where the
 * operator explicitly types a value that happens to equal the literal
 * default.
 */
@DisplayName("PdpSetup")
class PdpSetupTests {

    @Nested
    @DisplayName("remote URL precedence (flag over env over default)")
    class RemoteUrlPrecedence {

        private static final String DEFAULT = "http://localhost:8080";

        @MethodSource("urlSources")
        @ParameterizedTest(name = "{0}")
        @DisplayName("the URL comes from the flag, then the environment, then the default")
        void whenUrlIsResolvedThenFlagWinsOverEnvironmentOverDefault(String description, String flag,
                String environment, String expected) {
            assertThat(PdpSetup.resolveUrl(flag, environment, DEFAULT)).isEqualTo(expected);
        }

        static Stream<Arguments> urlSources() {
            return Stream.of(
                    arguments("explicit flag wins when set to a non-default value, ignoring the environment",
                            "http://flag-host:9000", "http://env-host:8888", "http://flag-host:9000"),
                    arguments("explicit flag wins even when its value equals the literal default", DEFAULT,
                            "http://env-host:8888", DEFAULT),
                    arguments("environment variable is used when the flag is absent", null, "http://env-host:8888",
                            "http://env-host:8888"),
                    arguments("built-in default is used when neither flag nor environment is set", null, null,
                            DEFAULT));
        }
    }

    @Nested
    @DisplayName("remote transport security (plaintext credentials fail closed unless --insecure)")
    class RemoteTransportSecurity {

        private static PdpOptions remoteOptions(boolean rsocket, boolean insecure) {
            val auth = new RemoteConnectionOptions.AuthOptions();
            auth.token = "a-token";
            val remote = new RemoteConnectionOptions();
            remote.remote            = true;
            remote.transport         = new TransportOptions();
            remote.transport.rsocket = rsocket;
            remote.insecure          = insecure;
            if (rsocket) {
                remote.rsocketHost = "localhost";
                remote.rsocketPort = 7000;
            } else {
                remote.url = "http://localhost:8080";
            }
            remote.auth = auth;
            val options = new PdpOptions();
            options.remoteConnection = remote;
            return options;
        }

        private static PrintWriter discardingWriter() {
            return new PrintWriter(Writer.nullWriter());
        }

        @ValueSource(booleans = { false, true })
        @ParameterizedTest(name = "rsocket: {0}")
        @DisplayName("options of the other transport are refused")
        void whenOptionsOfTheOtherTransportAreGivenThenNoConnectionIsOpened(boolean rsocket) throws SSLException {
            val options = remoteOptions(rsocket, true);
            options.remoteConnection.url         = "http://localhost:8080";
            options.remoteConnection.rsocketHost = "localhost";
            val err = new StringWriter();
            assertThat(PdpSetup.open(options, new PrintWriter(err, true))).isNull();
            assertThat(err.toString().strip()).isEqualTo(rsocket ? RemoteConnectionOptions.ERROR_URL_WITH_RSOCKET
                    : RemoteConnectionOptions.ERROR_RSOCKET_OPTION_WITHOUT_RSOCKET);
        }

        @ValueSource(booleans = { false, true })
        @ParameterizedTest(name = "rsocket: {0}")
        @DisplayName("credentials over plaintext are refused without --insecure")
        void whenCredentialsWithoutInsecureThenFailsClosed(boolean rsocket) {
            val options = remoteOptions(rsocket, false);
            val err     = discardingWriter();
            assertThatThrownBy(() -> PdpSetup.open(options, err)).isInstanceOf(IllegalStateException.class);
        }

        @ValueSource(booleans = { false, true })
        @ParameterizedTest(name = "rsocket: {0}")
        @DisplayName("credentials over plaintext are permitted with --insecure")
        void whenCredentialsWithInsecureThenBuilds(boolean rsocket) throws SSLException {
            assertThat(PdpSetup.open(remoteOptions(rsocket, true), discardingWriter())).isNotNull();
        }
    }
}
