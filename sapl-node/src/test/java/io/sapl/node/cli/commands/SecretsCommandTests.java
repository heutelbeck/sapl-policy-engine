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
package io.sapl.node.cli.commands;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.node.cli.SaplNodeCli;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.ValueSealer;
import lombok.val;
import picocli.CommandLine;

@DisplayName("sapl secrets seal")
class SecretsCommandTests {

    private static final String SECRETS = """
            {
              "http": {
                "weather": {
                  "headers": { "Authorization": "Bearer weather-token" },
                  "allowedBaseUrls": [ "https://api.weather.example" ]
                }
              },
              "jwt": "eyJhbGciOiJub25lIn0.e30.",
              "retries": 3,
              "enabled": true
            }
            """;

    @TempDir
    Path tempDir;

    private final InputStream originalIn = System.in;
    private StringWriter      out;
    private StringWriter      err;
    private CommandLine       cmd;
    private OctetKeyPair      recipient;
    private Path              publicKeyFile;

    @BeforeEach
    void setUp() throws Exception {
        out = new StringWriter();
        err = new StringWriter();
        cmd = new CommandLine(new SaplNodeCli());
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        recipient     = SecretSealing.generateRecipientKey();
        publicKeyFile = tempDir.resolve("pdp.pub.jwk");
        Files.writeString(publicKeyFile, recipient.toPublicJWK().toJSONString());
    }

    @AfterEach
    void restoreStandardInput() {
        System.setIn(originalIn);
    }

    @Test
    @DisplayName("seals every value of the secrets so that only the PDP can read them and keeps their structure")
    void whenSecretsAreSealedThenEveryValueIsSealedForThePdpAndTheStructureStays() {
        val exitCode = seal(SECRETS, "--seal-to", publicKeyFile.toString());

        val sealed = Value.ofJson(out.toString());
        assertThat(exitCode).isZero();
        assertThat(sealed).isInstanceOf(ObjectValue.class)
                .satisfies(value -> assertThat(ValueSealer.hasSealedShape(value)).isTrue())
                .satisfies(value -> assertThat(ValueSealer.unseal(recipient, value)).isEqualTo(Value.ofJson(SECRETS)));
        assertThat(out.toString()).doesNotContain("weather-token").doesNotContain("api.weather.example")
                .contains("\"Authorization\"").contains("\"allowedBaseUrls\"");
    }

    @Test
    @DisplayName("prints the sealed secrets as one line, ready to be pasted into a subscription")
    void whenSecretsAreSealedThenTheyArePrintedAsOneLine() {
        val exitCode = seal(SECRETS, "--seal-to", publicKeyFile.toString());

        assertThat(exitCode).isZero();
        assertThat(out.toString().strip()).doesNotContain("\n");
    }

    @Test
    @DisplayName("seals no secrets to no secrets")
    void whenThereAreNoSecretsThenNothingIsSealed() {
        val exitCode = seal("{}", "--seal-to", publicKeyFile.toString());

        assertThat(exitCode).isZero();
        assertThat(Value.ofJson(out.toString())).isEqualTo(Value.EMPTY_OBJECT);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("secretsThatAreNoObject")
    @DisplayName("refuses secrets that are no JSON object, because a subscription accepts no others")
    void whenTheSecretsAreNoObjectThenTheyAreRefused(String description, String input) {
        val exitCode = seal(input, "--seal-to", publicKeyFile.toString());

        assertThat(exitCode).isEqualTo(1);
        assertThat(err.toString()).contains(SecretsCommand.ERROR_SECRETS_NOT_OBJECT);
        assertThat(out.toString()).isEmpty();
    }

    static Stream<Arguments> secretsThatAreNoObject() {
        return Stream.of(arguments("an array", "[ \"token\" ]"), arguments("a text", "\"token\""),
                arguments("a number", "42"), arguments("null", "null"));
    }

    @Test
    @DisplayName("refuses input that is no JSON and does not echo it")
    void whenTheInputIsNoJsonThenItIsRefusedWithoutEchoingIt() {
        val exitCode = seal("{ \"token\": secret-without-quotes }", "--seal-to", publicKeyFile.toString());

        assertThat(exitCode).isEqualTo(1);
        assertThat(err.toString()).contains(SecretsCommand.ERROR_SECRETS_NOT_JSON)
                .doesNotContain("secret-without-quotes");
        assertThat(out.toString()).isEmpty();
    }

    @Test
    @DisplayName("refuses a recipient key file that does not exist")
    void whenTheKeyFileDoesNotExistThenSealingIsRefused() {
        val missing  = tempDir.resolve("missing.jwk");
        val exitCode = seal(SECRETS, "--seal-to", missing.toString());

        assertThat(exitCode).isEqualTo(1);
        assertThat(err.toString()).contains(SecretsCommand.ERROR_KEY_NOT_FOUND.formatted(missing));
        assertThat(out.toString()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keysThatCannotSeal")
    @DisplayName("refuses a recipient key that cannot seal")
    void whenTheKeyCannotSealThenSealingIsRefused(String description, String keyContent) throws Exception {
        val keyFile = tempDir.resolve("wrong.jwk");
        Files.writeString(keyFile, keyContent);

        val exitCode = seal(SECRETS, "--seal-to", keyFile.toString());

        assertThat(exitCode).isEqualTo(1);
        assertThat(err.toString()).isNotEmpty().doesNotContain("weather-token");
        assertThat(out.toString()).isEmpty();
    }

    static Stream<Arguments> keysThatCannotSeal() {
        return Stream.of(arguments("no JSON", "not a key"), arguments("an Ed25519 signing key", """
                {"kty":"OKP","crv":"Ed25519","x":"11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo"}
                """));
    }

    @Test
    @DisplayName("needs a recipient key")
    void whenNoRecipientKeyIsGivenThenTheCommandLineIsInvalid() {
        val exitCode = seal(SECRETS);

        assertThat(exitCode).isEqualTo(2);
        assertThat(out.toString()).isEmpty();
    }

    private int seal(String standardInput, String... options) {
        System.setIn(new ByteArrayInputStream(standardInput.getBytes(StandardCharsets.UTF_8)));
        val arguments = Stream.concat(Stream.of("secrets", "seal"), Stream.of(options)).toArray(String[]::new);
        return cmd.execute(arguments);
    }
}
