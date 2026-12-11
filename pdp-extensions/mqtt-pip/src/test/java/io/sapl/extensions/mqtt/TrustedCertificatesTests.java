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
package io.sapl.extensions.mqtt;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

import static io.sapl.extensions.mqtt.MqttTestUtility.tlsMaterial;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Trusted certificates of an MQTT broker")
class TrustedCertificatesTests {

    private static final String BEGIN           = "-----BEGIN CERTIFICATE-----\n";
    private static final String END             = "\n-----END CERTIFICATE-----\n";
    private static final String AUTHORITY       = tlsMaterial("server.crt");
    private static final String OTHER_AUTHORITY = tlsMaterial("other-authority.crt");
    private static final String PRIVATE_KEY     = tlsMaterial("server.key");

    private static Certificate certificate(String pem) {
        try {
            return CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        } catch (CertificateException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static byte[] der(String pem) {
        try {
            return certificate(pem).getEncoded();
        } catch (CertificateException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static String block(byte[] content) {
        return BEGIN + Base64.getMimeEncoder().encodeToString(content) + END;
    }

    private static String paddedTo(String text, int length) {
        return text + " ".repeat(length - text.length());
    }

    static List<Arguments> valuesThatAreNoTextOfPemCertificates() {
        val authority       = der(AUTHORITY);
        val withBytesBehind = Arrays.copyOf(authority, authority.length + 3);
        return List.of(arguments("a number", Value.of(5)), arguments("null", Value.NULL),
                arguments("an object", ObjectValue.builder().put("pem", Value.of(AUTHORITY)).build()),
                arguments("an array of texts", Value.ofArray(Value.of(AUTHORITY))),
                arguments("an empty text", Value.of("")), arguments("a blank text", Value.of(" \n")),
                arguments("a text without a certificate", Value.of("trust me")),
                arguments("a private key", Value.of(PRIVATE_KEY)),
                arguments("a private key before a certificate", Value.of(PRIVATE_KEY + AUTHORITY)),
                arguments("a private key behind a certificate", Value.of(AUTHORITY + PRIVATE_KEY)),
                arguments("text before the certificate", Value.of("anchor\n" + AUTHORITY)),
                arguments("text between two certificates", Value.of(AUTHORITY + "and\n" + OTHER_AUTHORITY)),
                arguments("text behind the certificate", Value.of(AUTHORITY + "end\n")),
                arguments("a block of another type",
                        Value.of(AUTHORITY.replace("CERTIFICATE-----", "TRUSTED CERTIFICATE-----"))),
                arguments("a header line in the block",
                        Value.of(AUTHORITY.replace(BEGIN, BEGIN + "Comment: mine\n\n"))),
                arguments("a block that does not end",
                        Value.of(BEGIN + Base64.getMimeEncoder().encodeToString(authority))),
                arguments("a block whose content is no Base64", Value.of(BEGIN + "!!!!" + END)),
                arguments("a block without content", Value.of(BEGIN + END)),
                arguments("a block whose content is no certificate",
                        Value.of(block("no certificate".getBytes(StandardCharsets.US_ASCII)))),
                arguments("a certificate with bytes behind it in its block", Value.of(block(withBytesBehind))),
                arguments("a certificate as PEM inside the block",
                        Value.of(block(AUTHORITY.getBytes(StandardCharsets.US_ASCII)))),
                arguments("a text one byte above the largest size",
                        Value.of(paddedTo(AUTHORITY, TrustedCertificates.MAX_TRUSTED_CERTIFICATES_BYTES + 1))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("valuesThatAreNoTextOfPemCertificates")
    @DisplayName("a value that is no text of PEM certificates is refused, and the message does not repeat it")
    void whenTheValueIsNoTextOfPemCertificatesThenItIsRefused(String description, Value trustedCertificates) {
        assertThatThrownBy(() -> TrustedCertificates.trustManagerFactory(trustedCertificates))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(TrustedCertificates.ERROR_TRUSTED_CERTIFICATES_NO_PEM);
    }

    static List<Arguments> textsOfPemCertificates() {
        val authority      = certificate(AUTHORITY);
        val otherAuthority = certificate(OTHER_AUTHORITY);
        return List.of(arguments("one certificate", AUTHORITY, List.of(authority)),
                arguments("two certificates", AUTHORITY + OTHER_AUTHORITY, List.of(authority, otherAuthority)),
                arguments("whitespace before, between and behind the certificates",
                        " \n\t" + AUTHORITY + "\n \r\n" + OTHER_AUTHORITY + " \n", List.of(authority, otherAuthority)),
                arguments("the line ends of Windows", AUTHORITY.replace("\n", "\r\n"), List.of(authority)),
                arguments("the content of a block in one line",
                        BEGIN + Base64.getEncoder().encodeToString(der(AUTHORITY)) + END, List.of(authority)),
                arguments("the same certificate twice", AUTHORITY + AUTHORITY, List.of(authority)),
                arguments("a text of exactly the largest size",
                        paddedTo(AUTHORITY, TrustedCertificates.MAX_TRUSTED_CERTIFICATES_BYTES), List.of(authority)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("textsOfPemCertificates")
    @DisplayName("of a text of PEM certificates only these certificates are trusted")
    void whenTheValueIsATextOfPemCertificatesThenOnlyTheseAreTrusted(String description, String trustedCertificates,
            List<Certificate> expected) {
        val trust = TrustedCertificates.trustManagerFactory(Value.of(trustedCertificates));

        assertThat(trust.getTrustManagers()).singleElement().isInstanceOfSatisfying(X509TrustManager.class,
                manager -> assertThat(List.<Certificate>of(manager.getAcceptedIssuers())).hasSameElementsAs(expected));
    }
}
