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

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.ValueSealer;
import lombok.val;
import picocli.CommandLine;

@DisplayName("decide-once command")
class DecideOnceCommandTests {

    @Nested
    @DisplayName("argument parsing")
    class ArgumentParsingTests {

        @Test
        @DisplayName("--dir sets policy source directory")
        void whenDirOptionThenPolicySourceDirIsSet() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("--dir", "/tmp/policies");
            assertThat(cmd.pdpOptions.policySource.dir).isEqualTo(Path.of("/tmp/policies"));
        }

        @Test
        @DisplayName("--bundle sets policy source bundle")
        void whenBundleOptionThenPolicySourceBundleIsSet() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("--bundle", "/tmp/my.saplbundle");
            assertThat(cmd.pdpOptions.policySource.bundle).isEqualTo(Path.of("/tmp/my.saplbundle"));
        }

        @MethodSource
        @ParameterizedTest(name = "rejects {0}")
        @DisplayName("mutually exclusive options are rejected")
        void whenMutuallyExclusiveOptionsThenNonZeroExitCode(String description, String[] args) {
            val err = new StringWriter();
            val cmd = new CommandLine(new DecideOnceCommand());
            cmd.setErr(new PrintWriter(err));
            val exitCode = cmd.execute(args);
            assertThat(exitCode).isNotZero();
        }

        static Stream<Arguments> whenMutuallyExclusiveOptionsThenNonZeroExitCode() {
            return Stream.of(arguments("--dir and --bundle", new String[] { "--dir", "/a", "--bundle", "/b" }),
                    arguments("--public-key and --no-verify", new String[] { "--public-key", "/k", "--no-verify" }),
                    arguments("--remote and --secrets-key", new String[] { "--remote", "--secrets-key", "/k" }),
                    arguments("named flags and --file",
                            new String[] { "-s", "\"x\"", "-a", "\"y\"", "-r", "\"z\"", "-f", "input.json" }));
        }

        @Test
        @DisplayName("named flags populate subscription input fields")
        void whenNamedFlagsThenSubscriptionInputPopulated() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("-s", "\"alice\"", "-a", "\"read\"", "-r", "\"doc\"");
            assertThat(cmd.pdpOptions.subscriptionInput.named).satisfies(named -> {
                assertThat(named.subject).isEqualTo(Value.of("alice"));
                assertThat(named.action).isEqualTo(Value.of("read"));
                assertThat(named.resource).isEqualTo(Value.of("doc"));
            });
        }

        @Test
        @DisplayName("-s alone without -a and -r is rejected")
        void whenSubjectOnlyThenNonZeroExitCode() {
            val err = new StringWriter();
            val cmd = new CommandLine(new DecideOnceCommand());
            cmd.setErr(new PrintWriter(err));
            val exitCode = cmd.execute("-s", "\"alice\"");
            assertThat(exitCode).isNotZero();
        }

        @Test
        @DisplayName("-f alone sets file path with named input null")
        void whenFileOnlyThenFilePopulatedAndNamedNull() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("-f", "request.json");
            assertThat(cmd.pdpOptions.subscriptionInput).satisfies(input -> {
                assertThat(input.file).isEqualTo(Path.of("request.json"));
                assertThat(input.named).isNull();
            });
        }

        @Test
        @DisplayName("-f - sets stdin marker path")
        void whenFileDashThenStdinMarkerPath() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("-f", "-");
            assertThat(cmd.pdpOptions.subscriptionInput.file).isEqualTo(Path.of("-"));
        }

        @Test
        @DisplayName("--trace sets trace flag")
        void whenTraceFlagThenTraceIsTrue() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("--trace");
            assertThat(cmd.pdpOptions.trace).isTrue();
        }

        @Test
        @DisplayName("no subscription input leaves subscriptionInput null")
        void whenNoSubscriptionInputThenSubscriptionInputIsNull() {
            val cmd = new DecideOnceCommand();
            new CommandLine(cmd).parseArgs("--dir", "/tmp");
            assertThat(cmd.pdpOptions.subscriptionInput).isNull();
        }

        @Test
        @DisplayName("--help produces help text and exits with code 0")
        void whenHelpThenExitZeroWithHelpText() {
            val out = new StringWriter();
            val cmd = new CommandLine(new DecideOnceCommand());
            cmd.setOut(new PrintWriter(out));
            val exitCode = cmd.execute("--help");
            assertThat(exitCode).isZero();
            assertThat(out.toString()).contains("decide-once", "--dir", "--bundle", "-s", "-f");
        }

    }

    @Test
    @DisplayName("local policies can use the extension libraries of the server")
    void whenPolicyUsesExtensionLibrariesThenItIsEvaluated(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" } }
                        """);
        Files.writeString(dir.resolve("policy.sapl"), """
                policy "extensions"
                permit geo.isValid({ "type": "Point", "coordinates": [1, 2] });
                    mqtt.isMatchingAtLeastOneTopic("a/+", ["a/b"]);
                """);
        val out = new StringWriter();
        val cmd = new CommandLine(new DecideOnceCommand());
        cmd.setOut(new PrintWriter(out));

        val exitCode = cmd.execute("--dir", dir.toString(), "-s", "\"a\"", "-a", "\"b\"", "-r", "\"c\"");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("PERMIT");
    }

    @Nested
    @DisplayName("sealed secrets")
    class SealedSecretsTests {

        private static final OctetKeyPair KEY = SecretSealing.generateRecipientKey();

        @MethodSource("secretsCases")
        @ParameterizedTest(name = "{0}")
        @DisplayName("--secrets-key selects sealed subscription secrets for local evaluation")
        void whenEvaluatingLocallyThenSecretsFollowTheKeySetting(String name, boolean sealedPolicySecrets,
                String subscriptionSecrets, boolean withKey, int expectedExitCode, @TempDir Path dir)
                throws IOException {
            if (sealedPolicySecrets) {
                Files.writeString(dir.resolve("secrets.sealed.json"), ValueJsonMarshaller.toJsonString(sealed()));
            }
            Files.writeString(dir.resolve("permit.sapl"), "policy \"permit\" permit");
            val keyFile = dir.resolve("pdp.jwk");
            Files.writeString(keyFile, KEY.toJSONString());
            val arguments = new ArrayList<>(
                    List.of("--dir", dir.toString(), "-s", "\"a\"", "-a", "\"b\"", "-r", "\"c\""));
            if (subscriptionSecrets != null) {
                arguments.addAll(List.of("--secrets", subscriptionSecrets));
            }
            if (withKey) {
                arguments.addAll(List.of("--secrets-key", keyFile.toString()));
            }
            val out = new StringWriter();
            val cmd = new CommandLine(new DecideOnceCommand());
            cmd.setOut(new PrintWriter(out));
            cmd.setErr(new PrintWriter(new StringWriter()));

            val exitCode = cmd.execute(arguments.toArray(String[]::new));

            assertThat(exitCode).isEqualTo(expectedExitCode);
            if (expectedExitCode == 0) {
                assertThat(out.toString()).contains("PERMIT");
            }
        }

        @Test
        @DisplayName("with --seal-to the secrets of the subscription reach the remote PDP sealed to its key")
        void whenSealToThenRemotePdpReceivesSealedSecrets(@TempDir Path dir) throws IOException {
            val publicKeyFile = dir.resolve("pdp.pub.jwk");
            Files.writeString(publicKeyFile, KEY.toPublicJWK().toJSONString());
            try (val pdp = new AttributeApiStub()) {
                pdp.respondWith(200, "{\"decision\":\"PERMIT\"}");

                new CommandLine(new DecideOnceCommand()).setOut(new PrintWriter(new StringWriter()))
                        .setErr(new PrintWriter(new StringWriter())).execute("--remote", "--insecure", "--url",
                                pdp.url(), "--seal-to", publicKeyFile.toString(), "-s", "\"a\"", "-a", "\"b\"", "-r",
                                "\"c\"", "--secrets", "{\"apiKey\":\"x\"}");

                val sent = ((ObjectValue) Value.ofJson(pdp.lastRequest().body())).get("secrets");
                assertThat(sent).matches(ValueSealer::hasSealedShape)
                        .extracting(value -> ValueSealer.unseal(KEY, value))
                        .isEqualTo(ObjectValue.builder().put("apiKey", Value.of("x")).build());
            }
        }

        @Test
        @DisplayName("with --use-plaintext-subscription-secrets and without --seal-to the secrets reach the remote PDP as given")
        void whenUsingPlaintextSubscriptionSecretsThenRemotePdpReceivesSecretsAsGiven() throws IOException {
            try (val pdp = new AttributeApiStub()) {
                pdp.respondWith(200, "{\"decision\":\"PERMIT\"}");

                val exitCode = new CommandLine(new DecideOnceCommand()).setOut(new PrintWriter(new StringWriter()))
                        .setErr(new PrintWriter(new StringWriter())).execute("--remote", "--insecure", "--url",
                                pdp.url(), "--use-plaintext-subscription-secrets", "-s", "\"a\"", "-a", "\"b\"", "-r",
                                "\"c\"", "--secrets", "{\"apiKey\":\"x\"}");

                val sent = ((ObjectValue) Value.ofJson(pdp.lastRequest().body())).get("secrets");
                assertThat(exitCode).isZero();
                assertThat(sent).isEqualTo(ObjectValue.builder().put("apiKey", Value.of("x")).build());
            }
        }

        static Stream<Arguments> secretsCases() {
            val sealedSubscriptionSecrets = ValueJsonMarshaller.toJsonString(sealed());
            return Stream.of(arguments("sealed policy secrets with the key", true, null, true, 0),
                    arguments("sealed subscription secrets with the key", false, sealedSubscriptionSecrets, true, 0),
                    arguments("token text without a key", false, sealedSubscriptionSecrets, false, 0),
                    arguments("subscription secrets in clear text with a key", false, "{\"apiKey\":\"x\"}", true, 1),
                    arguments("subscription secrets in clear text without a key", false, "{\"apiKey\":\"x\"}", false,
                            0));
        }

        private static ObjectValue sealed() {
            return ValueSealer.seal(KEY.toPublicJWK(), ObjectValue.builder().put("apiKey", Value.of("x")).build());
        }
    }

}
