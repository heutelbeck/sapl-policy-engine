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
package io.sapl.node;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("TLS defaults of the node JVM")
class JvmTlsDefaultsTests {

    @Test
    @DisplayName("A node started without TLS settings rejects renegotiation started by clients")
    void whenNotSetThenClientInitiatedRenegotiationIsRejected() {
        val properties = new Properties();

        JvmTlsDefaults.applyTo(properties);

        assertThat(properties.getProperty(JvmTlsDefaults.REJECT_CLIENT_RENEGOTIATION)).isEqualTo("true");
    }

    @Test
    @DisplayName("A node started without TLS settings prefers the post-quantum hybrid key exchange")
    void whenNotSetThenPostQuantumHybridGroupComesFirst() {
        val properties = new Properties();

        JvmTlsDefaults.applyTo(properties);

        assertThat(properties.getProperty(JvmTlsDefaults.NAMED_GROUPS)).startsWith("X25519MLKEM768,")
                .doesNotContain("x448", "secp521r1", "ffdhe");
    }

    @Test
    @DisplayName("A node started without TLS settings signs its handshakes with SHA-256 or stronger only")
    void whenNotSetThenNoSignatureWeakerThanSha256() {
        val properties = new Properties();

        JvmTlsDefaults.applyTo(properties);

        assertThat(properties.getProperty(JvmTlsDefaults.SIGNATURE_SCHEMES)).contains("ecdsa_secp256r1_sha256")
                .doesNotContain("sha224", "sha1");
    }

    @ValueSource(strings = { JvmTlsDefaults.REJECT_CLIENT_RENEGOTIATION, JvmTlsDefaults.NAMED_GROUPS,
            JvmTlsDefaults.SIGNATURE_SCHEMES })
    @ParameterizedTest(name = "{0}")
    @DisplayName("A setting the operator made on the command line stays as it is")
    void whenOperatorSetPropertyThenItIsKept(String property) {
        val properties = new Properties();
        properties.setProperty(property, "operator choice");

        JvmTlsDefaults.applyTo(properties);

        assertThat(properties.getProperty(property)).isEqualTo("operator choice");
    }

    @Test
    @DisplayName("The native image is built with the same defaults, since it reads them while it is built")
    void whenNativeImageIsBuiltThenItGetsTheSameDefaults() throws IOException {
        val pom = Files.readString(Path.of("pom.xml"));

        assertThat(JvmTlsDefaults.DEFAULTS).isNotEmpty().allSatisfy((property, value) -> assertThat(pom)
                .contains("<buildArg>-D%s=%s</buildArg>".formatted(property, value)));
    }
}
