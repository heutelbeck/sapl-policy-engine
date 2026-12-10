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
package io.sapl.extensions.attributerepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.stream.Stream;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundleKey;
import org.springframework.boot.ssl.SslOptions;
import org.springframework.boot.ssl.SslStoreBundle;

import lombok.val;

@DisplayName("OptionsSslContext")
class OptionsSslContextTests {

    private static final String      PROTOCOL = "TLSv1.2";
    private static final String      CIPHER   = "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256";
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    /** Creates a socket of a factory towards a server that listens on the loopback device. */
    @FunctionalInterface
    interface SocketCreation {
        Socket create(SSLSocketFactory factory, int port) throws IOException;
    }

    @MethodSource("socketCreations")
    @ParameterizedTest(name = "{0}")
    @DisplayName("Every socket enables only the cipher suites and protocols the options of the bundle name")
    void whenSocketCreatedThenOnlyOptionsOfBundleEnabled(String description, SocketCreation creation)
            throws IOException {
        val factory = OptionsSslContext.of(bundle(SslOptions.of(Set.of(CIPHER), Set.of(PROTOCOL)))).getSocketFactory();
        try (val server = new ServerSocket(0, 1, LOOPBACK);
                val socket = (SSLSocket) creation.create(factory, server.getLocalPort())) {
            assertThat(socket.getSSLParameters()).returns(new String[] { CIPHER }, SSLParameters::getCipherSuites)
                    .returns(new String[] { PROTOCOL }, SSLParameters::getProtocols);
        }
    }

    static Stream<Arguments> socketCreations() {
        val host = LOOPBACK.getHostAddress();
        return Stream.of(
                arguments("that is not connected yet", (SocketCreation) (factory, port) -> factory.createSocket()),
                arguments("to a host", (SocketCreation) (factory, port) -> factory.createSocket(host, port)),
                arguments("to a host from a local address",
                        (SocketCreation) (factory, port) -> factory.createSocket(host, port, LOOPBACK, 0)),
                arguments("to an address", (SocketCreation) (factory, port) -> factory.createSocket(LOOPBACK, port)),
                arguments("to an address from a local address",
                        (SocketCreation) (factory, port) -> factory.createSocket(LOOPBACK, port, LOOPBACK, 0)),
                arguments("over a connected socket", (SocketCreation) (factory, port) -> factory
                        .createSocket(new Socket(LOOPBACK, port), host, port, true)));
    }

    @Test
    @DisplayName("Every engine and the default parameters enable only the cipher suites and protocols the options name")
    void whenEngineCreatedThenOnlyOptionsOfBundleEnabled() {
        val context = OptionsSslContext.of(bundle(SslOptions.of(Set.of(CIPHER), Set.of(PROTOCOL))));

        assertThat(Stream.of(context.createSSLEngine().getSSLParameters(),
                context.createSSLEngine(LOOPBACK.getHostAddress(), 1).getSSLParameters(),
                context.getDefaultSSLParameters()))
                .allSatisfy(parameters -> assertThat(parameters)
                        .returns(new String[] { CIPHER }, SSLParameters::getCipherSuites)
                        .returns(new String[] { PROTOCOL }, SSLParameters::getProtocols));
        assertThat(context.getSocketFactory().getDefaultCipherSuites()).containsExactly(CIPHER);
    }

    @Test
    @DisplayName("Options that name only protocols leave the cipher suites of the JVM, and options that name only cipher suites its protocols")
    void whenOnlyProtocolsOrOnlyCiphersNamedThenTheOtherStaysAsTheJvmHasIt() throws Exception {
        val jvm           = SSLContext.getDefault().getDefaultSSLParameters();
        val onlyProtocols = OptionsSslContext.of(bundle(SslOptions.of(null, Set.of(PROTOCOL))));
        val onlyCiphers   = OptionsSslContext.of(bundle(SslOptions.of(Set.of(CIPHER), null)));

        assertThat(onlyProtocols.getDefaultSSLParameters())
                .returns(new String[] { PROTOCOL }, SSLParameters::getProtocols)
                .returns(jvm.getCipherSuites(), SSLParameters::getCipherSuites);
        assertThat(onlyProtocols.getSocketFactory().getDefaultCipherSuites()).isEqualTo(jvm.getCipherSuites());
        assertThat(onlyCiphers.getDefaultSSLParameters())
                .returns(new String[] { CIPHER }, SSLParameters::getCipherSuites)
                .returns(jvm.getProtocols(), SSLParameters::getProtocols);
    }

    @Test
    @DisplayName("A bundle without options gets the SSL context it creates itself")
    void whenNoOptionsThenContextOfTheBundle() {
        assertThat(OptionsSslContext.of(bundle(SslOptions.NONE))).isNotInstanceOf(OptionsSslContext.class);
    }

    @Test
    @DisplayName("Everything but the enabled cipher suites and protocols is as the SSL context of the bundle has it")
    void whenOptionsThenTheRestIsOfTheContextOfTheBundle() {
        val context = OptionsSslContext.of(bundle(SslOptions.of(null, Set.of(PROTOCOL))));

        assertThat(context).satisfies(
                bundled -> assertThat(bundled.getSupportedSSLParameters().getProtocols()).contains(PROTOCOL, "TLSv1.3"),
                bundled -> assertThat(bundled.getSocketFactory().getSupportedCipherSuites()).contains(CIPHER),
                bundled -> assertThat(bundled.getServerSocketFactory()).isNotNull(),
                bundled -> assertThat(bundled.getClientSessionContext()).isNotNull(),
                bundled -> assertThat(bundled.getServerSessionContext()).isNotNull());
        assertThatCode(() -> context.init(null, null, null)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsupportedOptions")
    @DisplayName("Options that name what the JVM does not support are refused")
    void whenOptionsUnsupportedThenRefused(String description, SslOptions options) {
        val bundle = bundle(options);

        assertThatExceptionOfType(InvalidSettingsException.class).isThrownBy(() -> OptionsSslContext.of(bundle))
                .withMessage(OptionsSslContext.ERROR_UNSUPPORTED_OPTIONS);
    }

    static Stream<Arguments> unsupportedOptions() {
        return Stream.of(arguments("an unknown protocol", SslOptions.of(null, Set.of("TLSv9"))),
                arguments("an unknown cipher suite", SslOptions.of(Set.of("TLS_NO_SUCH_CIPHER"), null)));
    }

    private static SslBundle bundle(SslOptions options) {
        return SslBundle.of(SslStoreBundle.NONE, SslBundleKey.NONE, options);
    }
}
