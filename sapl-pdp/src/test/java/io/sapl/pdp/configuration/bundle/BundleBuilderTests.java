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
package io.sapl.pdp.configuration.bundle;

import static io.sapl.pdp.SaplBuildInfo.version;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.pdp.configuration.ConfigurationIds;
import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.secrets.SecretSealing;

import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("BundleBuilder")
class BundleBuilderTests {

    private static final String VALID_PDP_JSON = """
            { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" } }
            """;

    @TempDir
    Path tempDir;

    private static KeyPair cultKeyPair;

    private static PrivateKey rsaPrivate;

    private static BundleSecurityPolicy developmentPolicy;
    private static BundleSecurityPolicy signedPolicy;

    @Nested
    @DisplayName("Only readable bundles may be published")
    class Publication {

        @ParameterizedTest(name = "PDP secrets {0}")
        @ValueSource(strings = { "[]", "1", "null" })
        @DisplayName("PDP secrets must be an object before sealing")
        void whenSecretsAreNotAnObjectThenRejectPublication(String json) {
            val key = SecretSealing.generateRecipientKey("recipient").toPublicJWK();
            assertUnpublished(
                    BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSecrets(json).sealSecretsWith(key));
        }

        @Test
        @DisplayName("Presealed PDP secrets must also be an object")
        void whenSealedSecretsAreAnArrayThenRejectPublication() {
            assertUnpublished(BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSealedSecrets("[]")
                    .withSealingRecipient("recipient"));
        }

        @Test
        @DisplayName("The selected document count limit applies at publication")
        void whenPolicyCountExceedsConfigurationLimitThenRejectPublication() {
            assertUnpublished(BundleBuilder.create().withPdpJson("""
                    {"compilerOptions":{"maxPolicyDocuments":1}}""").withPolicy("p", "policy \"p\" permit")
                    .withPolicy("q", "policy \"q\" deny"));
        }

        @Test
        @DisplayName("The size of policy documents is checked before any bundle bytes are written")
        void whenPolicyBytesExceedConfigurationLimitThenRejectPublication() {
            val text   = new StringBuilder("policy \"access\" permit /*");
            val random = new Random(23);
            for (var i = 0; i < 1024 * 1024; i++) {
                text.append((char) ('a' + random.nextInt(26)));
            }
            assertUnpublished(BundleBuilder.create().withPdpJson("""
                    {"compilerOptions":{"maxTotalSizeMegabytes":1}}""").withPolicy("access", text + "*/"));
        }

        @Test
        @DisplayName("Archive entry counts include the manifest and pdp.json")
        void whenManifestExceedsEntryLimitThenRejectPublication() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON);
            for (int i = 0; i < BundleParser.MAX_ENTRY_COUNT - 1; i++) {
                builder.withExtension("store" + i, "0");
            }
            assertUnpublished(builder);
        }

        @Test
        @DisplayName("A bundle exceeding the reader's compression ratio is never written")
        void whenArchiveExceedsCompressionLimitThenRejectPublication() {
            assertUnpublished(BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("store",
                    "\"" + "a".repeat(200_000) + "\""));
        }

        private static void assertUnpublished(BundleBuilder builder) {
            val output = new ByteArrayOutputStream();
            assertThatThrownBy(() -> builder.writeTo(output)).isInstanceOf(PDPConfigurationException.class);
            assertThat(output.size()).isZero();
        }
    }

    @BeforeAll
    static void setupKeys() throws NoSuchAlgorithmException {
        val ed25519Generator = KeyPairGenerator.getInstance("Ed25519");
        cultKeyPair = ed25519Generator.generateKeyPair();

        val rsaGenerator = KeyPairGenerator.getInstance("RSA");
        rsaGenerator.initialize(2048);
        val rsaKeyPair = rsaGenerator.generateKeyPair();
        rsaPrivate = rsaKeyPair.getPrivate();

        developmentPolicy = BundleSecurityPolicy.builder().disableSignatureVerification().build();

        signedPolicy = BundleSecurityPolicy.builder(cultKeyPair.getPublic()).build();
    }

    @Nested
    @DisplayName("PDP JSON validation")
    class PdpJsonValidation {

        @Test
        @DisplayName("when building without pdp json then throws exception")
        void whenBuildingWithoutPdpJsonThenThrowsException() {
            val builder = BundleBuilder.create();

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_BUNDLE_MISSING_PDP_JSON);
        }

        @Test
        @DisplayName("when adding pdp json then bundle contains pdp json")
        void whenAddingPdpJsonThenBundleContainsPdpJson() throws IOException {
            val pdpJsonContent = """
                    { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" } }
                    """;
            val bundle         = BundleBuilder.create().withPdpJson(pdpJsonContent).build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("pdp.json").extractingByKey("pdp.json").asString()
                    .contains("PRIORITY_DENY");
        }

        @Test
        @DisplayName("when adding pdp json with invalid algorithm then throws exception")
        void whenAddingPdpJsonWithInvalidAlgorithmThenThrowsException() {
            val pdpJsonContent = """
                    { "algorithm": { "votingMode": "NONSENSE", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" } }
                    """;
            val builder        = BundleBuilder.create().withPdpJson(pdpJsonContent);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class);
        }
    }

    @Nested
    @DisplayName("Combining algorithm")
    class CombiningAlgorithmTests {

        @MethodSource("algorithmCases")
        @ParameterizedTest(name = "{0}")
        @DisplayName("when setting combining algorithm then pdp json contains algorithm")
        void whenSettingCombiningAlgorithmThenPdpJsonContainsAlgorithm(CombiningAlgorithm algorithm,
                String expectedContent) throws IOException {
            val bundle = BundleBuilder.create().withCombiningAlgorithm(algorithm).build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("pdp.json").extractingByKey("pdp.json").asString()
                    .contains(expectedContent);
        }

        static Stream<Arguments> algorithmCases() {
            return Stream.of(
                    arguments(new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY,
                            ErrorHandling.PROPAGATE), "PRIORITY_DENY"),
                    arguments(new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                            ErrorHandling.ABSTAIN), "PRIORITY_PERMIT"),
                    arguments(new CombiningAlgorithm(VotingMode.PRIORITY_SUSPEND, DefaultDecision.SUSPEND,
                            ErrorHandling.PROPAGATE), "PRIORITY_SUSPEND"),
                    arguments(new CombiningAlgorithm(VotingMode.UNANIMOUS, DefaultDecision.ABSTAIN,
                            ErrorHandling.PROPAGATE), "UNANIMOUS"),
                    arguments(new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.DENY, ErrorHandling.ABSTAIN),
                            "UNIQUE"));
        }

        @Test
        @DisplayName("when building with first algorithm then throws exception")
        void whenBuildingWithFirstAlgorithmThenThrowsException() {
            val algorithm = new CombiningAlgorithm(VotingMode.FIRST, DefaultDecision.PERMIT, ErrorHandling.PROPAGATE);
            val builder   = BundleBuilder.create().withCombiningAlgorithm(algorithm);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class);
        }
    }

    @Nested
    @DisplayName("Policy addition")
    class PolicyAddition {

        @MethodSource("invalidPolicyNames")
        @ParameterizedTest(name = "{0}")
        @DisplayName("a policy with an invalid bundle entry name is rejected when added")
        void whenPolicyEntryNameIsInvalidThenRejectsOnAdd(String filename) {
            val builder   = BundleBuilder.create();
            val entryName = filename.endsWith(".sapl") ? filename : filename + ".sapl";

            assertThatThrownBy(() -> builder.withPolicy(filename, "policy \"test\" permit"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_INVALID_ENTRY_NAME.formatted(entryName));
        }

        static Stream<String> invalidPolicyNames() {
            return Stream.of("../abc.sapl", "a/.sapl", "a\\b.sapl", "a..b.sapl", "a".repeat(251),
                    "a".repeat(251) + ".sapl");
        }

        @Test
        @DisplayName("when adding policy then bundle contains policy")
        void whenAddingPolicyThenBundleContainsPolicy() throws IOException {
            val policyContent = """
                    policy "elder-access"
                    permit subject.cultRank == "elder";
                    """;
            val bundle        = BundleBuilder.create().withPdpJson(VALID_PDP_JSON)
                    .withPolicy("access.sapl", policyContent).build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("access.sapl").extractingByKey("access.sapl").asString()
                    .contains("elder-access");
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "ritual", "ritual.sapl" })
        @DisplayName("when adding policy with or without extension then extension is normalized")
        void whenAddingPolicyWithOrWithoutExtensionThenExtensionIsNormalized(String filename) throws IOException {
            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy(filename, """
                    policy "ritual" permit true;
                    """).build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("ritual.sapl");
        }

        @Test
        @DisplayName("when adding multiple policies then bundle contains all")
        void whenAddingMultiplePoliciesThenBundleContainsAll() throws IOException {
            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("forbidden-tome.sapl", """
                    policy "tome" deny true;
                    """).withPolicy("altar-access.sapl", """
                    policy "altar" permit subject.initiated == true;
                    """).withPolicy("deep-one-greeting.sapl", """
                    policy "greeting" permit resource.location == "Innsmouth";
                    """).build();

            val entries = extractEntries(bundle);
            assertThat(entries).hasSize(5).containsKeys("pdp.json", BundleManifest.MANIFEST_FILENAME,
                    "forbidden-tome.sapl", "altar-access.sapl", "deep-one-greeting.sapl");
        }

        @Test
        @DisplayName("when adding policies as map then bundle contains all")
        void whenAddingPoliciesAsMapThenBundleContainsAll() throws IOException {
            val policies = new LinkedHashMap<String, String>();
            policies.put("shoggoth-containment.sapl", """
                    policy "containment" deny subject.sanity < 20;
                    """);
            policies.put("mi-go-trade.sapl", """
                    policy "trade" permit resource.type == "brain_cylinder";
                    """);

            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicies(policies).build();

            val entries = extractEntries(bundle);
            assertThat(entries).hasSize(4).containsKeys("pdp.json", BundleManifest.MANIFEST_FILENAME,
                    "shoggoth-containment.sapl", "mi-go-trade.sapl");
        }

        @NullAndEmptySource
        @ParameterizedTest(name = "[{index}] {0}")
        @ValueSource(strings = { "   ", "\t", "\n" })
        @DisplayName("when adding policy with invalid filename then throws exception")
        void whenAddingPolicyWithInvalidFilenameThenThrowsException(String filename) {
            val builder = BundleBuilder.create();

            assertThatThrownBy(() -> builder.withPolicy(filename, """
                    policy "test" permit true;
                    """)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_POLICY_FILENAME_NULL_EMPTY);
        }

        @Test
        @DisplayName("when adding same policy twice then last content wins")
        void whenAddingSamePolicyTwiceThenLastContentWins() throws IOException {
            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("duplicate.sapl", """
                    policy "first" permit true;
                    """).withPolicy("duplicate.sapl", """
                    policy "second" deny true;
                    """).build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("duplicate.sapl").extractingByKey("duplicate.sapl").asString()
                    .contains("second");
        }
    }

    @Nested
    @DisplayName("Build and write")
    class BuildAndWrite {

        @Test
        @DisplayName("a failed build leaves an existing bundle unchanged")
        void whenBuildFailsThenExistingBundleIsUnchanged() throws IOException {
            val original = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).build();
            val target   = Files.write(tempDir.resolve("existing.saplbundle"), original);
            val builder  = BundleBuilder.create();

            assertThatThrownBy(() -> builder.writeTo(target)).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_BUNDLE_MISSING_PDP_JSON);
            assertThat(target).hasBinaryContent(original);
        }

        @Test
        @DisplayName("the parser accepts a signed bundle with maximum length entry names")
        void whenEntryNamesReachLimitThenBundleRoundTrips() {
            val policy    = "p".repeat(250);
            val extension = "e".repeat(246);
            val secrets   = "s".repeat(231);
            val recipient = SecretSealing.generateRecipientKey();
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON)
                    .withPolicy(policy, "policy \"test\" permit").withExtension(extension, "{}")
                    .withExtensionSecrets(secrets, "{}").sealSecretsWith(recipient.toPublicJWK())
                    .signWith(cultKeyPair.getPrivate(), "test").build();

            assertThat(BundleParser.parse(bundle, "test", signedPolicy)).satisfies(configuration -> {
                assertThat(configuration.saplDocuments()).hasSize(1);
                assertThat(configuration.extensions()).containsOnlyKeys(extension);
                assertThat(configuration.extensionSecrets()).containsOnlyKeys(secrets);
            });
        }

        @Test
        @DisplayName("when building complete bundle then contains pdp json and policies")
        void whenBuildingCompleteBundleThenContainsPdpJsonAndPolicies() throws IOException {
            val algorithm = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.DENY,
                    ErrorHandling.ABSTAIN);
            val bundle    = BundleBuilder.create().withCombiningAlgorithm(algorithm)
                    .withPolicy("necronomicon-access.sapl", """
                            policy "necronomicon"
                            deny subject.sanity < 50;
                            obligation { "action": "summon_librarian" }
                            """).withPolicy("miskatonic-library.sapl", """
                            policy "library"
                            permit subject.affiliation == "Miskatonic University";
                            """).build();

            val entries = extractEntries(bundle);
            assertThat(entries).hasSize(4)
                    .containsKeys("pdp.json", BundleManifest.MANIFEST_FILENAME, "necronomicon-access.sapl",
                            "miskatonic-library.sapl")
                    .extractingByKey("pdp.json").asString().contains("PRIORITY_PERMIT");
        }

        @Test
        @DisplayName("when writing to path then file is created")
        void whenWritingToPathThenFileIsCreated() throws IOException {
            val bundlePath = tempDir.resolve("cthulhu-cult.saplbundle");
            val algorithm  = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                    ErrorHandling.ABSTAIN);

            BundleBuilder.create().withCombiningAlgorithm(algorithm).withPolicy("summoning.sapl", """
                    policy "summon" permit subject.stars == "right";
                    """).writeTo(bundlePath);

            assertThat(bundlePath).exists();

            val content = Files.readAllBytes(bundlePath);
            val entries = extractEntries(content);
            assertThat(entries).hasSize(3).containsKeys("pdp.json", BundleManifest.MANIFEST_FILENAME, "summoning.sapl");
        }

        @Test
        @DisplayName("when writing to output stream then stream contains bundle")
        void whenWritingToOutputStreamThenStreamContainsBundle() throws IOException {
            val outputStream = new ByteArrayOutputStream();
            val algorithm    = new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.DENY, ErrorHandling.PROPAGATE);

            BundleBuilder.create().withCombiningAlgorithm(algorithm).withPolicy("yog-sothoth.sapl", """
                    policy "gate" permit resource.dimension == "outer";
                    """).writeTo(outputStream);

            val entries = extractEntries(outputStream.toByteArray());
            assertThat(entries).hasSize(3).containsKeys("pdp.json", BundleManifest.MANIFEST_FILENAME,
                    "yog-sothoth.sapl");
        }

        @Test
        @DisplayName("when writing to path with missing parent then creates parent directory")
        void whenWritingToPathWithMissingParentThenCreatesParentDirectory() throws IOException {
            val bundlePath = tempDir.resolve("new-dir/nested/bundle.saplbundle");

            BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("test.sapl", """
                    policy "test" permit true;
                    """).writeTo(bundlePath);

            assertThat(bundlePath).exists();
            assertThat(bundlePath.getParent()).isDirectory();
        }

        @Test
        @DisplayName("when writing to path whose parent is a file then throws exception")
        void whenWritingToPathWhoseParentIsAFileThenThrowsException() throws IOException {
            val blockingFile = Files.createFile(tempDir.resolve("blocker"));
            val invalidPath  = blockingFile.resolve("bundle.saplbundle");

            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("test.sapl", """
                    policy "test" permit true;
                    """);

            assertThatThrownBy(() -> builder.writeTo(invalidPath)).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_FAILED_TO_WRITE_BUNDLE.formatted(invalidPath));
        }

        @Test
        @DisplayName("when building and parsing then roundtrip preserves content")
        void whenBuildingAndParsingThenRoundtripPreservesContent() {
            val originalPolicy = """
                    policy "arkham-asylum"
                    permit subject.role == "doctor";
                    resource.ward != "forbidden";
                    """;
            val algorithm      = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.DENY,
                    ErrorHandling.ABSTAIN);

            val bundle = BundleBuilder.create().withCombiningAlgorithm(algorithm)
                    .withPolicy("arkham.sapl", originalPolicy).build();

            val config = BundleParser.parse(bundle, "arkham-pdp", developmentPolicy);

            assertThat(config).satisfies(c -> {
                assertThat(c.pdpId()).isEqualTo("arkham-pdp");
                assertThat(c.configurationId()).matches("^bundle@[0-9a-f]{16}$");
                assertThat(c.combiningAlgorithm()).isEqualTo(algorithm);
                assertThat(c.saplDocuments()).hasSize(1).first().asString().contains("arkham-asylum");
            });
        }

        @Test
        @DisplayName("when parsing signed bundle with verification disabled then succeeds")
        void whenParsingSignedBundleWithVerificationDisabledThenSucceeds() {
            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON)
                    .signWith(cultKeyPair.getPrivate(), "necronomicon-key").build();

            val config = BundleParser.parse(bundle, "arkham-pdp", developmentPolicy);

            assertThat(config).isNotNull();
            assertThat(config.pdpId()).isEqualTo("arkham-pdp");
        }
    }

    @Nested
    @DisplayName("Configuration")
    class ConfigurationTests {

        @Test
        @DisplayName("when building with configuration then pdp json contains variables")
        void whenBuildingWithConfigurationThenPdpJsonContainsVariables() throws IOException {
            val variables = new LinkedHashMap<String, String>();
            variables.put("maxSanity", "100");
            variables.put("cultName", "\"Esoteric Order of Dagon\"");

            val bundle = BundleBuilder.create().withConfiguration(CombiningAlgorithm.DEFAULT, variables).build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("pdp.json").extractingByKey("pdp.json").asString().contains("PRIORITY_DENY")
                    .contains("variables").contains("maxSanity").contains("cultName");
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "a\"b", "a\\b", "x\": 1, \"y" })
        @DisplayName("a variable name with JSON syntax stays a single literal name in the parsed bundle")
        void whenVariableNameContainsJsonSyntaxThenNameIsPreserved(String name) {
            val bundle = BundleBuilder.create().withConfiguration(CombiningAlgorithm.DEFAULT, Map.of(name, "2"))
                    .build();

            val configuration = BundleParser.parse(bundle, "arkham-pdp", developmentPolicy);

            assertThat(configuration.data().variables()).hasSize(1).containsEntry(name, Value.of(2));
        }

        @NullAndEmptySource
        @ParameterizedTest(name = "input {index}")
        @ValueSource(strings = { "   ", "/* no value */", "{", "no", "1 2", "[] {}", "1, \"extra\": 2" })
        @DisplayName("a variable without exactly one JSON value is rejected when setting the configuration")
        void whenVariableIsNotOneJsonValueThenConfigurationIsRejected(String json) {
            val builder   = BundleBuilder.create();
            val variables = singletonMap("limit", json);

            assertThatThrownBy(() -> builder.withConfiguration(CombiningAlgorithm.DEFAULT, variables))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("a variable keeps its JSON type and value through a bundle round trip")
        @ValueSource(strings = { "null", "true", "\"text\"", "12345678901234567890.50", "[1,2]", "{\"a\":1}" })
        void whenVariableIsOneJsonValueThenBundlePreservesValue(String json) {
            val bundle = BundleBuilder.create().withConfiguration(CombiningAlgorithm.DEFAULT, Map.of("limit", json))
                    .build();

            val configuration = BundleParser.parse(bundle, "arkham-pdp", developmentPolicy);

            assertThat(configuration.data().variables()).hasSize(1).containsEntry("limit", Value.ofJson(json));
        }

        @Test
        @DisplayName("when building with empty variables map then pdp json contains empty object")
        void whenBuildingWithEmptyVariablesMapThenPdpJsonContainsEmptyObject() throws IOException {
            val algorithm = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                    ErrorHandling.ABSTAIN);
            val bundle    = BundleBuilder.create().withConfiguration(algorithm, Map.of()).build();

            val entries = extractEntries(bundle);
            assertThat(entries.get("pdp.json")).contains("\"variables\":").containsPattern("\\{\\s*}");
        }

        @Test
        @DisplayName("when overwriting pdp json then last value wins")
        void whenOverwritingPdpJsonThenLastValueWins() throws IOException {
            val bundle = BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT)
                    .withPdpJson(
                            """
                                    { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN" } }
                                    """)
                    .build();

            val entries = extractEntries(bundle);
            assertThat(entries.get("pdp.json")).contains("PRIORITY_PERMIT");
        }
    }

    @Nested
    @DisplayName("Signing")
    class SigningTests {

        @Test
        @DisplayName("when signing bundle then manifest is included")
        void whenSigningBundleThenManifestIsIncluded() throws IOException {
            val bundle = BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT)
                    .withPolicy("elder-ritual.sapl", """
                            policy "ritual" permit subject.initiated == true;
                            """).signWith(cultKeyPair.getPrivate(), "necronomicon-key").build();

            val entries = extractEntries(bundle);
            assertThat(entries).containsKey(BundleManifest.MANIFEST_FILENAME).containsKey("pdp.json")
                    .containsKey("elder-ritual.sapl");
        }

        @Test
        @DisplayName("when signing bundle then manifest contains valid signature")
        void whenSigningBundleThenManifestContainsValidSignature() throws IOException {
            val algorithm = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                    ErrorHandling.ABSTAIN);
            val bundle    = BundleBuilder.create().withCombiningAlgorithm(algorithm).withPolicy("deep-one.sapl", """
                    policy "greeting" permit resource.location == "Innsmouth";
                    """).signWith(cultKeyPair.getPrivate(), "dagon-key").build();

            val entries      = extractEntries(bundle);
            val manifestJson = entries.get(BundleManifest.MANIFEST_FILENAME);
            val manifest     = BundleManifest.fromJson(manifestJson);

            assertThat(manifest).satisfies(m -> {
                assertThat(m.signature()).isNotNull().satisfies(sig -> {
                    assertThat(sig.algorithm()).isEqualTo("Ed25519");
                    assertThat(sig.keyId()).isEqualTo("dagon-key");
                });
                assertThat(m.files()).hasSize(2);
            });
        }

        @Test
        @DisplayName("when signing with null key then throws exception")
        void whenSigningWithNullKeyThenThrowsException() {
            val builder = BundleBuilder.create().withPolicy("forbidden.sapl", """
                    policy "forbidden" deny true;
                    """);

            assertThatThrownBy(() -> builder.signWith(null, "null-key")).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleSigner.ERROR_PRIVATE_KEY_NULL);
        }

        @Test
        @DisplayName("when signing with non ed25519 key then throws exception")
        void whenSigningWithNonEd25519KeyThenThrowsException() {
            val builder = BundleBuilder.create().withPolicy("wrong-key.sapl", """
                    policy "wrong" deny true;
                    """);

            assertThatThrownBy(() -> builder.signWith(rsaPrivate, "rsa-key"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleSigner.ERROR_PRIVATE_KEY_MUST_BE_ED25519.formatted(rsaPrivate.getAlgorithm()));
        }

        @Test
        @DisplayName("when signing with null key id then default key id is used")
        void whenSigningWithNullKeyIdThenDefaultKeyIdIsUsed() throws IOException {
            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("default-key.sapl", """
                    policy "default" permit true;
                    """).signWith(cultKeyPair.getPrivate(), null).build();

            val entries      = extractEntries(bundle);
            val manifestJson = entries.get(BundleManifest.MANIFEST_FILENAME);
            val manifest     = BundleManifest.fromJson(manifestJson);

            assertThat(manifest.signature().keyId()).isEqualTo("default");
        }

        @Test
        @DisplayName("when checking if builder is signed then returns correctly")
        void whenCheckingIfBuilderIsSignedThenReturnsCorrectly() {
            val unsignedBuilder = BundleBuilder.create().withPolicy("unsigned.sapl", """
                    policy "unsigned" permit true;
                    """);

            val signedBuilder = BundleBuilder.create().withPolicy("signed.sapl", """
                    policy "signed" permit true;
                    """).signWith(cultKeyPair.getPrivate(), "test-key");

            assertThat(unsignedBuilder.isSigned()).isFalse();
            assertThat(signedBuilder.isSigned()).isTrue();
        }

        @Test
        @DisplayName("when signing and parsing then verification succeeds")
        void whenSigningAndParsingThenVerificationSucceeds() {
            val algorithm = new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.DENY, ErrorHandling.PROPAGATE);
            val bundle    = BundleBuilder.create().withCombiningAlgorithm(algorithm).withPolicy("mi-go.sapl", """
                    policy "brain-cylinder" permit resource.type == "specimen";
                    """).signWith(cultKeyPair.getPrivate(), "yuggoth-key").build();

            val config = BundleParser.parse(bundle, "cult-pdp", signedPolicy);

            assertThat(config).satisfies(c -> {
                assertThat(c.pdpId()).isEqualTo("cult-pdp");
                assertThat(c.combiningAlgorithm()).isEqualTo(algorithm);
            });
        }

        @Test
        @DisplayName("when signing and parsing with wrong key then verification fails")
        void whenSigningAndParsingWithWrongKeyThenVerificationFails() {
            val bundle = BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT)
                    .withPolicy("cthulhu.sapl", """
                            policy "awakening" deny subject.stars != "right";
                            """).signWith(cultKeyPair.getPrivate(), "rlyeh-key").build();

            val wrongKeyPair = generateEd25519KeyPair();
            val wrongPolicy  = BundleSecurityPolicy.builder(wrongKeyPair.getPublic()).build();

            assertThatThrownBy(() -> BundleParser.parse(bundle, "cult-pdp", wrongPolicy))
                    .isInstanceOf(BundleSignatureException.class);
        }
    }

    @Nested
    @DisplayName("Policy syntax validation")
    class PolicySyntaxValidation {

        @Test
        @DisplayName("when building with invalid sapl syntax then throws exception")
        void whenBuildingWithInvalidSaplSyntaxThenThrowsException() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("invalid.sapl",
                    "this is not valid SAPL at all");

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageContaining("invalid.sapl");
        }

        @Test
        @DisplayName("when building with multiple invalid policies then error contains all")
        void whenBuildingWithMultipleInvalidPoliciesThenErrorContainsAll() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON)
                    .withPolicy("bad-one.sapl", "not valid sapl").withPolicy("bad-two.sapl", "also not valid");

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageContaining("bad-one.sapl").hasMessageContaining("bad-two.sapl");
        }

        @Test
        @DisplayName("when policies hold bidirectional control characters then the error names each of them")
        void whenPoliciesHoldBidirectionalControlsThenErrorNamesEachDocument() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON)
                    .withPolicy("override.sapl", "policy \"a\u202Eb\" permit")
                    .withPolicy("isolate.sapl", "policy \"p\" permit // \u2067x\u2069");

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageContaining("override.sapl").hasMessageContaining("isolate.sapl");
        }

        @Test
        @DisplayName("when building with mix of valid and invalid policies then error reports only invalid")
        void whenBuildingWithMixOfValidAndInvalidPoliciesThenErrorReportsOnlyInvalid() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("good.sapl", """
                    policy "good" permit true;
                    """).withPolicy("broken.sapl", "not valid sapl");

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageContaining("broken.sapl").hasMessageNotContaining("good.sapl");
        }

        @Test
        @DisplayName("when adding policy with null content then build rejects empty policy")
        void whenAddingPolicyWithNullContentThenBuildRejectsEmptyPolicy() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("empty.sapl", null);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageContaining("empty.sapl");
        }
    }

    @Nested
    @DisplayName("secrets sealing")
    class SecretsSealing {

        private static final String SECRETS_JSON = """
                { "http": { "weather-api": { "headers": { "X-API-Key": "TOP-SECRET-VALUE" } } } }
                """;

        @Test
        @DisplayName("secret values are sealed to secrets.sealed.json while pdp.json stays untouched")
        void whenSealingKeyProvidedThenSecretsAreSealed() throws IOException {
            val recipient = SecretSealing.generateRecipientKey();
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSecrets(SECRETS_JSON)
                    .sealSecretsWith(recipient.toPublicJWK()).build();
            val entries   = extractEntries(bundle);
            assertThat(entries.get("secrets.sealed.json")).contains("http", "weather-api", "X-API-Key", "ENC[")
                    .doesNotContain("TOP-SECRET-VALUE");
            assertThat(entries.get("pdp.json")).isEqualTo(VALID_PDP_JSON);
        }

        @Test
        @DisplayName("a pdp.json with an inline secrets section is rejected")
        void whenPdpJsonHasInlineSecretsThenBuildFails() {
            val builder = BundleBuilder.create().withPdpJson("""
                    { "secrets": { "k": "v" } }""");
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class);
        }

        @Test
        @DisplayName("cleartext secrets without a sealing key are rejected")
        void whenSecretsWithoutKeyThenThrows() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSecrets(SECRETS_JSON);
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_SECRETS_REQUIRE_KEY);
        }

        @Test
        @DisplayName("already-sealed secrets are stored verbatim without a key")
        void whenSealedSecretsThenStoredVerbatim() throws IOException {
            val recipient = SecretSealing.generateRecipientKey("legacy-recipient-key");
            val sealed    = """
                    { "apiKey": "ENC[%s]" }""".formatted(SecretSealing.seal(recipient.toPublicJWK(), "\"secret\""));
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSealedSecrets(sealed)
                    .withSealingRecipient("legacy-recipient-key").build();
            assertThat(extractEntries(bundle).get("secrets.sealed.json")).isEqualTo(sealed);
        }

        @Test
        @DisplayName("plaintext content passed as sealed secrets is rejected")
        void whenSealedSecretsNotSealedThenThrows() {
            val builder   = BundleBuilder.create();
            val cleartext = """
                    { "apiKey": "cleartext" }""";
            assertThatThrownBy(() -> builder.withSealedSecrets(cleartext)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_SECRETS_NOT_SEALED);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = { "{\"apiKey\":", "{\"limit\":1E-1001}" })
        @DisplayName("secrets without a JSON value of the value model refuse the build")
        void whenSecretsHoldNoValueThenBuildIsRefused(String content) {
            val recipient = SecretSealing.generateRecipientKey();
            val builder   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(recipient.toPublicJWK())
                    .withSecrets(content);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class);
        }

        @Test
        @DisplayName("setting both cleartext and sealed secrets is rejected")
        void whenBothSecretsVariantsThenBuildFails() {
            val recipient = SecretSealing.generateRecipientKey();
            val builder   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(recipient.toPublicJWK())
                    .withSecrets(SECRETS_JSON).withSealedSecrets("""
                            { "apiKey": "ENC[x]" }""");
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_AMBIGUOUS_SECRETS);
        }
    }

    @Nested
    @DisplayName("extensions")
    class Extensions {

        private static final String CONTENT_MARKER = "TOP-SECRET-VALUE";

        @MethodSource("overlongExtensionNames")
        @ParameterizedTest(name = "{0}")
        @DisplayName("an overlong extension filename is rejected when added")
        void whenExtensionEntryNameIsTooLongThenRejectsOnAdd(String name, BiConsumer<BundleBuilder, String> add) {
            val builder = BundleBuilder.create();

            assertThatThrownBy(() -> add.accept(builder, name)).isInstanceOf(IllegalArgumentException.class);
        }

        static Stream<Arguments> overlongExtensionNames() {
            return Stream.of(
                    arguments("e".repeat(247), (BiConsumer<BundleBuilder, String>) (b, n) -> b.withExtension(n, "{}")),
                    arguments("s".repeat(232),
                            (BiConsumer<BundleBuilder, String>) (b, n) -> b.withExtensionSecrets(n, "{}")),
                    arguments("t".repeat(232),
                            (BiConsumer<BundleBuilder, String>) (b, n) -> b.withSealedExtensionSecrets(n, "{}")));
        }

        @ValueSource(booleans = { true, false })
        @ParameterizedTest(name = "Sealed input first = {0}")
        @DisplayName("An extension cannot supply both cleartext and sealed secrets")
        void whenBothFormsOfExtensionSecretsAreSetThenBuildFails(boolean sealedFirst) {
            val key     = SecretSealing.generateRecipientKey("recipient").toPublicJWK();
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(key);
            if (sealedFirst) {
                builder.withSealedExtensionSecrets("orders", "{}").withExtensionSecrets("orders", "1");
            } else {
                builder.withExtensionSecrets("orders", "1").withSealedExtensionSecrets("orders", "{}");
            }
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_AMBIGUOUS_EXTENSION_SECRETS.formatted("orders"));
        }

        @Test
        @DisplayName("a cleartext extension is written as ext-<name>.json")
        void whenExtensionAddedThenWrittenAsExtJson() throws IOException {
            val bundle  = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("paratron-gateway", """
                    { "route": "/api" }""").build();
            val entries = extractEntries(bundle);
            assertThat(entries).containsKey("ext-paratron-gateway.json");
            assertThat(entries.get("ext-paratron-gateway.json")).contains("route");
        }

        @Test
        @DisplayName("an extension-secrets file is sealed as ext-<name>-secrets.json")
        void whenExtensionSecretsAddedThenSealed() throws IOException {
            val recipient = SecretSealing.generateRecipientKey();
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(recipient.toPublicJWK())
                    .withExtensionSecrets("paratron-gateway", """
                            { "apiKey": "TOP-SECRET-VALUE" }""").build();
            val entries   = extractEntries(bundle);
            assertThat(entries).containsKey("ext-paratron-gateway-secrets.sealed.json");
            assertThat(entries.get("ext-paratron-gateway-secrets.sealed.json")).contains("apiKey", "ENC[")
                    .doesNotContain("TOP-SECRET-VALUE");
        }

        @Test
        @DisplayName("extension secrets without a sealing key are rejected")
        void whenExtensionSecretsWithoutKeyThenThrows() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtensionSecrets("paratron-gateway",
                    """
                            { "k": "v" }""");
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_SECRETS_REQUIRE_KEY);
        }

        @Test
        @DisplayName("already-sealed extension secrets are stored verbatim without a key")
        void whenSealedExtensionSecretsAddedThenStoredVerbatim() throws IOException {
            val recipient = SecretSealing.generateRecipientKey("legacy-recipient-key");
            val sealed    = """
                    { "apiKey": "ENC[%s]" }""".formatted(SecretSealing.seal(recipient.toPublicJWK(), "\"secret\""));
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("upstreams", "{}")
                    .withSealedExtensionSecrets("upstreams", sealed).withSealingRecipient("legacy-recipient-key")
                    .build();
            val entries   = extractEntries(bundle);
            assertThat(entries.get("ext-upstreams-secrets.sealed.json")).isEqualTo(sealed);
        }

        @Test
        @DisplayName("plaintext content passed as sealed extension secrets is rejected")
        void whenSealedExtensionSecretsNotSealedThenThrows() {
            val builder   = BundleBuilder.create();
            val cleartext = """
                    { "apiKey": "cleartext" }""";
            assertThatThrownBy(() -> builder.withSealedExtensionSecrets("upstreams", cleartext))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_EXTENSION_SECRETS_NOT_SEALED.formatted("upstreams"));
        }

        @NullAndEmptySource
        @ParameterizedTest(name = "\"{0}\"")
        @DisplayName("a non-slug extension name is rejected")
        @ValueSource(strings = { "Paratron", "para_tron", "para tron", "-para", "para-", "para--tron" })
        void whenExtensionNameNotSlugThenThrows(String name) {
            val builder = BundleBuilder.create();
            assertThatThrownBy(() -> builder.withExtension(name, "{}")).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_EXTENSION_NAME_NOT_SLUG.formatted(name));
        }

        @Test
        @DisplayName("a plain extension name ending in -secrets is rejected")
        void whenPlainExtensionNameReservedThenThrows() {
            val builder = BundleBuilder.create();
            assertThatThrownBy(() -> builder.withExtension("my-secrets", "{}"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_EXTENSION_NAME_RESERVED.formatted("my-secrets"));
        }

        @Test
        @DisplayName("a signed bundle's extension files are covered by the signature")
        void whenSignedBundleWithExtensionsThenSignatureCoversThem() {
            val recipient = SecretSealing.generateRecipientKey();
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(recipient.toPublicJWK())
                    .withExtension("paratron-gateway", """
                            { "route": "/api" }""").withExtensionSecrets("paratron-gateway", """
                            { "apiKey": "x" }""").signWith(cultKeyPair.getPrivate(), "elder-key").build();
            val config    = BundleParser.parse(bundle, "pdp", signedPolicy);
            assertThat(config.extensions()).containsKey("paratron-gateway");
            assertThat(config.extensionSecrets()).containsKey("paratron-gateway");
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("inadmissibleExtensionContents")
        @DisplayName("an extension without a JSON value of the value model refuses the build without disclosing the content")
        void whenExtensionHoldsNoValueThenBuildIsRefused(String description, String content) {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("upstreams", content);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageNotContaining(CONTENT_MARKER).hasNoCause();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("inadmissibleExtensionContents")
        @DisplayName("extension secrets without a JSON value of the value model refuse the build without disclosing the content")
        void whenExtensionSecretsHoldNoValueThenBuildIsRefused(String description, String content) {
            val recipient = SecretSealing.generateRecipientKey();
            val builder   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(recipient.toPublicJWK())
                    .withExtensionSecrets("upstreams", content);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessageNotContaining(CONTENT_MARKER).hasNoCause();
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("inadmissibleExtensionContents")
        @DisplayName("sealed extension secrets without a JSON value of the value model are refused")
        void whenSealedExtensionSecretsHoldNoValueThenRefused(String description, String content) {
            val builder = BundleBuilder.create();

            assertThatThrownBy(() -> builder.withSealedExtensionSecrets("upstreams", content))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_EXTENSION_SECRETS_NOT_SEALED.formatted("upstreams"));
        }

        @Test
        @DisplayName("a refused build leaves nothing in the output")
        void whenExtensionHoldsNoValueThenNothingIsWritten() {
            val output  = new ByteArrayOutputStream();
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("upstreams", null);

            assertThatThrownBy(() -> builder.writeTo(output)).isInstanceOf(PDPConfigurationException.class);
            assertThat(output.size()).isZero();
        }

        static Stream<Arguments> inadmissibleExtensionContents() {
            return Stream.of(arguments("null", null), arguments("empty", ""), arguments("blank", "  "),
                    arguments("truncated JSON", "{\"" + CONTENT_MARKER + "\":"),
                    arguments("text that is not JSON", CONTENT_MARKER),
                    arguments("trailing content", "{} " + CONTENT_MARKER),
                    arguments("number out of bounds", "{\"" + CONTENT_MARKER + "\":1E-1001}"),
                    arguments("unpaired surrogate", "{\"" + CONTENT_MARKER + "\":\"\\ud800\"}"));
        }
    }

    @Nested
    @DisplayName("required extensions")
    class RequiredExtensions {

        @Test
        @DisplayName("Builder additions retain the existing pdp.json requirements and settings")
        void whenBuilderAddsRequiredExtensionThenExistingDeclarationAndSettingsArePreserved() throws IOException {
            val builder = BundleBuilder.create().withRequiredExtension("audit").withPdpJson("""
                    {"requiredExtensions":["upstreams"], "requiredEngineVersion":">=5.0.0-0",
                     "variables":{"tenant":"arkham"}}
                    """).withRequiredExtension("upstreams").withExtension("upstreams", "{}").withExtension("audit",
                    "{}");

            val entries  = extractEntries(builder.build());
            val document = JsonMapper.builder().build().readTree(entries.get("pdp.json"));
            assertThatObject(document).satisfies(configuration -> {
                assertThat(configuration.path("requiredExtensions").toString()).isEqualTo("[\"audit\",\"upstreams\"]");
                assertThat(configuration.path("requiredEngineVersion").asString()).isEqualTo(">=5.0.0-0");
                assertThat(configuration.path("variables").path("tenant").asString()).isEqualTo("arkham");
            });
        }

        @ParameterizedTest(name = "variable {0}")
        @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
                "123456789012345678901234567890", "1E+30" })
        @DisplayName("Builder additions keep the numbers of pdp.json exactly as written")
        void whenBuilderAddsRequiredExtensionThenNumbersOfPdpJsonAreExact(String literal) throws IOException {
            val bundle  = BundleBuilder.create().withPdpJson("""
                    {"variables":{"sanity":%s}}
                    """.formatted(literal)).withExtension("upstreams", "{}").withRequiredExtension("upstreams").build();
            val pdpJson = Value.ofJson(extractEntries(bundle).get("pdp.json"));

            assertThat(pdpJson).isInstanceOfSatisfying(ObjectValue.class,
                    configuration -> assertThat(configuration.get("variables")).isInstanceOfSatisfying(
                            ObjectValue.class,
                            variables -> assertThat(variables.get("sanity")).isInstanceOfSatisfying(NumberValue.class,
                                    number -> assertThat(number.value()).isEqualTo(new BigDecimal(literal)))));
        }

        @Test
        @DisplayName("Required extension names are written into pdp.json")
        void whenRequiredExtensionMarkedThenWrittenToFile() throws IOException {
            val bundle  = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("upstreams", """
                    { "servers": [] }""").withRequiredExtension("upstreams").build();
            val entries = extractEntries(bundle);
            assertThat(entries).containsOnlyKeys(".sapl-manifest.json", "pdp.json", "ext-upstreams.json");
            assertThat(JsonMapper.builder().build().readTree(entries.get("pdp.json")).path("requiredExtensions")
                    .toString()).isEqualTo("[\"upstreams\"]");
        }

        @Test
        @DisplayName("a required extension without any payload fails the build")
        void whenRequiredExtensionMissingPayloadThenBuildFails() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withRequiredExtension("upstreams");
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class);
        }

        @Test
        @DisplayName("a required extension with only sealed secrets builds")
        void whenRequiredExtensionHasOnlySecretsThenBuilds() {
            val recipient = SecretSealing.generateRecipientKey();
            val builder   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).sealSecretsWith(recipient.toPublicJWK())
                    .withExtensionSecrets("upstreams", """
                            { "apiKey": "x" }""").withRequiredExtension("upstreams");
            assertThat(builder.build()).isNotEmpty();
        }

        @Test
        @DisplayName("a signed bundle's required set survives a parse round-trip")
        void whenSignedBundleWithRequiredExtensionThenParsedFromConfig() {
            val bundle = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withExtension("upstreams", "{}")
                    .withRequiredExtension("upstreams").signWith(cultKeyPair.getPrivate(), "elder-key").build();
            val config = BundleParser.parse(bundle, "pdp", signedPolicy);
            assertThat(config.requiredExtensions()).containsExactly("upstreams");
        }
    }

    @Nested
    @DisplayName("manifest metadata")
    class ManifestMetadata {

        @Test
        @DisplayName("an unsigned build always contains a parseable manifest whose default id is content-derived")
        void whenBuildingUnsignedThenManifestIsPresentWithDerivedDefaultId() throws IOException {
            val result = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withPolicy("altar.sapl", """
                    policy "altar" permit true;
                    """).buildWithManifest();

            val entries  = extractEntries(result.bytes());
            val manifest = BundleManifest.fromJson(entries.get(BundleManifest.MANIFEST_FILENAME));

            val hashContents = new TreeMap<String, byte[]>();
            for (val entry : manifest.files().entrySet()) {
                hashContents.put(entry.getKey(), entry.getValue().getBytes(StandardCharsets.UTF_8));
            }
            val expectedId = ConfigurationIds.derive("bundle", hashContents);

            assertThat(manifest.configurationId()).isEqualTo(expectedId).isEqualTo(result.manifest().configurationId());
            assertThat(manifest.signature()).isNull();
            assertThat(manifest.files()).containsKeys("pdp.json", "altar.sapl")
                    .doesNotContainKey(BundleManifest.MANIFEST_FILENAME);
        }

        @Test
        @DisplayName("an explicit configuration id is honored and an invalid one rejected")
        void whenSettingConfigurationIdThenHonoredAndValidated() throws IOException {
            val bundle   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withConfigurationId("release-77").build();
            val manifest = BundleManifest.fromJson(extractEntries(bundle).get(BundleManifest.MANIFEST_FILENAME));

            assertThat(manifest.configurationId()).isEqualTo("release-77");

            val builder = BundleBuilder.create();
            assertThatThrownBy(() -> builder.withConfigurationId("has space"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("the default attribution is sapl-pdp/<engine version>")
        void whenNoAttributionSetThenLibraryDefaultIsRecorded() throws IOException {
            val bundle   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).build();
            val manifest = BundleManifest.fromJson(extractEntries(bundle).get(BundleManifest.MANIFEST_FILENAME));

            assertThat(manifest.attribution().asString()).isEqualTo("sapl-pdp/" + version());
        }

        @Test
        @DisplayName("string and JSON object attribution round-trip through the manifest")
        void whenSettingAttributionThenRoundTripsThroughManifest() throws IOException {
            val withTag     = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withAttribution("acme/9.9").build();
            val tagManifest = BundleManifest.fromJson(extractEntries(withTag).get(BundleManifest.MANIFEST_FILENAME));
            assertThat(tagManifest.attribution().asString()).isEqualTo("acme/9.9");

            val withObject     = BundleBuilder.create().withPdpJson(VALID_PDP_JSON)
                    .withAttributionJson("{\"publisher\":\"arkham\",\"chain\":{\"stage\":1}}").build();
            val objectManifest = BundleManifest
                    .fromJson(extractEntries(withObject).get(BundleManifest.MANIFEST_FILENAME));
            assertThat(objectManifest.attribution().isObject()).isTrue();
            assertThat(objectManifest.attribution().get("publisher").asString()).isEqualTo("arkham");

            val builder = BundleBuilder.create();
            assertThatThrownBy(() -> builder.withAttributionJson("{ not json"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(BundleBuilder.ERROR_ATTRIBUTION_JSON_INVALID);
        }

        @Test
        @DisplayName("sealSecretsWith records the recipient key id as the manifest audience")
        void whenSealingSecretsThenAudienceRecipientIsSealingKeyId() throws IOException {
            val recipient = SecretSealing.generateRecipientKey();
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSecrets("""
                    { "apiKey": "TOP-SECRET-VALUE" }""").sealSecretsWith(recipient.toPublicJWK()).build();

            val manifest = BundleManifest.fromJson(extractEntries(bundle).get(BundleManifest.MANIFEST_FILENAME));

            assertThat(manifest.audience()).isNotNull();
            assertThat(manifest.audience().sealingRecipient()).isEqualTo(recipient.getKeyID());
        }

        @Test
        @DisplayName("already-sealed input resolves the audience from the JWE token key id")
        void whenPreSealedInputThenAudienceResolvedFromTokenKeyId() throws IOException {
            val recipient = SecretSealing.generateRecipientKey();
            val sealedDoc = "{ \"apiKey\": \"ENC[%s]\" }"
                    .formatted(SecretSealing.seal(recipient.toPublicJWK(), "\"v\""));
            val bundle    = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSealedSecrets(sealedDoc).build();

            val manifest = BundleManifest.fromJson(extractEntries(bundle).get(BundleManifest.MANIFEST_FILENAME));

            assertThat(manifest.audience()).isNotNull();
            assertThat(manifest.audience().sealingRecipient()).isEqualTo(recipient.getKeyID());
        }

        @Test
        @DisplayName("sealed content with no determinable recipient fails the build")
        void whenSealedContentWithoutDeterminableRecipientThenBuildFails() {
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSealedSecrets("""
                    { "apiKey": "ENC[not-a-parseable-jwe]" }""");

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_SEALED_CONTENT_REQUIRES_RECIPIENT);
        }

        @Test
        @DisplayName("sealed leaves for multiple recipients cannot be published in one bundle")
        void whenSealedContentUsesMultipleRecipientsThenBuildFails() {
            val first   = SecretSealing.generateRecipientKey("first");
            val second  = SecretSealing.generateRecipientKey("second");
            val sealed  = "{\"first\":\"ENC[%s]\",\"second\":\"ENC[%s]\"}".formatted(
                    SecretSealing.seal(first.toPublicJWK(), "\"one\""),
                    SecretSealing.seal(second.toPublicJWK(), "\"two\""));
            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSealedSecrets(sealed);

            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_SEALED_CONTENT_USES_MULTIPLE_RECIPIENTS);
        }

        @Test
        @DisplayName("the audience block is absent when the bundle carries no sealed content")
        void whenNoSealedContentThenNoAudienceAndExplicitRecipientIsRejected() throws IOException {
            val bundle   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).build();
            val manifest = BundleManifest.fromJson(extractEntries(bundle).get(BundleManifest.MANIFEST_FILENAME));
            assertThat(manifest.audience()).isNull();

            val builder = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withSealingRecipient("some-key");
            assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(BundleBuilder.ERROR_SEALING_RECIPIENT_WITHOUT_SEALED_CONTENT);
        }

        @Test
        @DisplayName("writeTo and buildWithManifest return the manifest that was written")
        void whenWritingThenWrittenManifestIsReturned() throws IOException {
            val bundlePath = tempDir.resolve("returned-manifest.saplbundle");
            val returned   = BundleBuilder.create().withPdpJson(VALID_PDP_JSON).withConfigurationId("write-check")
                    .writeTo(bundlePath);

            val entries = extractEntries(Files.readAllBytes(bundlePath));
            val written = BundleManifest.fromJson(entries.get(BundleManifest.MANIFEST_FILENAME));

            assertThat(returned.configurationId()).isEqualTo("write-check");
            assertThat(written.toCanonicalBytes()).isEqualTo(returned.toCanonicalBytes());
        }
    }

    private Map<String, String> extractEntries(byte[] bundle) throws IOException {
        val entries = new HashMap<String, String>();
        try (val zipStream = new ZipInputStream(new ByteArrayInputStream(bundle))) {
            ZipEntry entry;
            while ((entry = zipStream.getNextEntry()) != null) {
                val content = new String(zipStream.readAllBytes(), StandardCharsets.UTF_8);
                entries.put(entry.getName(), content);
            }
        }
        return entries;
    }

    private KeyPair generateEd25519KeyPair() {
        try {
            val generator = KeyPairGenerator.getInstance("Ed25519");
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Ed25519 not available.", e);
        }
    }

}
