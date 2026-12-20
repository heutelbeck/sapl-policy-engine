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
package io.sapl.pdp.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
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
import lombok.val;

@DisplayName("PDPConfigurationLoader")
class PDPConfigurationLoaderTests {

    private static final long MAX_PDP_JSON_BYTES = PDPConfigurationLoader.MAX_PDP_JSON_SIZE_MEBIBYTES * 1024L * 1024L;

    @TempDir
    Path tempDir;

    @MethodSource("unpairedSurrogates")
    @ParameterizedTest(name = "{0} rejects {1}")
    @DisplayName("An unpaired surrogate rejects pdp.json before extension or version checks")
    void whenJsonContainsAnUnpairedSurrogateThenRejectConfiguration(ConfigurationLoadingPath path, String json) {
        assertThatThrownBy(() -> path.load(tempDir, json)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_FAILED_TO_PARSE_PDP_JSON);
    }

    static Stream<Arguments> unpairedSurrogates() {
        return Arrays.stream(ConfigurationLoadingPath.values()).flatMap(path -> Stream.of("""
                {"attributeRepository":"\\uD800"}""", """
                {"attributeRepository":"a\\uDC00b"}""", """
                {"requiredExtensions":["\\uD800"]}""", """
                {"requiredExtensions":["\\uDC00"]}""", """
                {"requiredEngineVersion":"\\uD800"}""", """
                {"variables":{"\\uDC00":1}}""", """
                {"variables":{"x":[{"key":"\\uD800"}]}}""", """
                {"\\uDC00":1}""").map(json -> arguments(path, json)));
    }

    @EnumSource(ConfigurationLoadingPath.class)
    @ParameterizedTest(name = "{0} preserves supplementary characters and literal escapes")
    @DisplayName("Only decoded JSON strings are checked for unpaired surrogates")
    void whenSurrogatesArePairedThenPreserveTheText(ConfigurationLoadingPath path) throws IOException {
        val configuration = path.load(tempDir, """
                {"algorithm":{"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"PROPAGATE"},
                 "attributeRepository":"\\uD836\\uDC00-\\\\uD800"}""");
        assertThat(configuration.attributeRepository()).isEqualTo("\uD836\uDC00-\\uD800");
    }

    @ValueSource(strings = { "\uD800", "\uDC00" })
    @ParameterizedTest(name = "Malformed UTF-16 input {index}")
    @DisplayName("An unpaired code unit supplied directly in a Java string rejects the configuration")
    void whenContentContainsAnUnescapedSurrogateThenRejectConfiguration(String surrogate) {
        val json      = """
                {"attributeRepository":"%s"}""".formatted(surrogate);
        val documents = Map.<String, String>of();
        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromContent(json, documents, "audit", "access"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_FAILED_TO_PARSE_PDP_JSON);
    }

    @Test
    @DisplayName("Identical policies retain all their source file names")
    void whenFilesHaveIdenticalPoliciesThenBothNamesAreAvailable() throws IOException {
        val policy = "policy \"access\" deny";
        Files.writeString(tempDir.resolve("b.sapl"), policy);
        Files.writeString(tempDir.resolve("a.sapl"), policy);

        val configuration = PDPConfigurationLoader.loadFromDirectory(tempDir, "audit");

        assertThat(configuration.saplDocuments()).containsExactly(policy, policy);
        val origin = (DirectoryProvenance) configuration.provenance();
        assertThat(origin.documentFiles()).isEqualTo(Map.of(policy, List.of("a.sapl", "b.sapl")));
    }

    @Test
    @DisplayName("A directory delivers documents in UTF-16 file name order")
    void whenLoadingDirectoryThenPoliciesFollowFileNames() throws IOException {
        for (val name : List.of("\uE000", "c", "a", "\uD800\uDC00", "b")) {
            Files.writeString(tempDir.resolve(name + ".sapl"), name);
        }
        assertThat(PDPConfigurationLoader.loadFromDirectory(tempDir, "audit").saplDocuments()).containsExactly("a", "b",
                "c", "\uD800\uDC00", "\uE000");
    }

    @Test
    @DisplayName("Explicit policy order survives loading from supplied content")
    void whenCallerSpecifiesOrderThenPreserveIt() {
        val files = new LinkedHashMap<String, String>();
        files.put("z.sapl", "first");
        files.put("a.sapl", "second");
        assertThat(PDPConfigurationLoader.loadFromContent("{}", files, "audit", "access").saplDocuments())
                .containsExactly("first", "second");
    }

    @ParameterizedTest(name = "Reject duplicate keys in {0}")
    @DisplayName("A duplicate key anywhere in pdp.json rejects the configuration")
    @ValueSource(strings = { "{\"variables\":3,\"variables\":{}}", "{\"variables\":{\"limit\":1,\"limit\":2}}" })
    void whenPdpJsonRepeatsAKeyThenRejectConfiguration(String json) {
        val documents = Map.<String, String>of();
        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromContent(json, documents, "audit", "access"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_FAILED_TO_PARSE_PDP_JSON);
    }

    @Test
    @DisplayName("when loading from directory without pdp json then uses defaults")
    void whenLoadingFromDirectoryWithoutPdpJsonThenUsesDefaults() {
        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp");

        assertThat(config.combiningAlgorithm()).isEqualTo(CombiningAlgorithm.DEFAULT);
        assertThat(config.configurationId()).matches("^dir:[^@/\\\\]+@[0-9a-f]{16}$");
        assertThat(config.data().variables()).isEmpty();
        assertThat(config.data().secrets().expose()).isEmpty();
    }

    @Test
    @DisplayName("extension files in the directory are loaded into the configuration")
    void whenDirectoryHasExtensionFilesThenLoadedIntoConfiguration() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve("ext-upstreams.json"), """
                { "servers": [] }""");
        Files.writeString(tempDir.resolve("ext-upstreams-secrets.json"), """
                { "apiKey": "ENC[value]" }""");
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"requiredExtensions": ["upstreams"]}""");

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp");

        assertThat(config.extensions()).containsKey("upstreams");
        assertThat(config.extensionSecrets()).containsKey("upstreams");
        assertThat(config.requiredExtensions()).containsExactly("upstreams");
    }

    @ParameterizedTest(name = "the name \"{0}\"")
    @ValueSource(strings = { "", "subject", "@" })
    @DisplayName("a variable in pdp.json with the empty name or a reserved name rejects the configuration")
    void whenVariableNameIsEmptyOrReservedThenThrows(String name) throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"variables": {"%s": 1}}""".formatted(name));

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp"))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @MethodSource
    @ParameterizedTest(name = "{0}: {1}")
    @DisplayName("an extension file or extension secrets file without a JSON value rejects the configuration")
    void whenExtensionFileHoldsNoValueThenThrows(String fileName, String content) throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve(fileName), content);

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(ExtensionFiles.ERROR_FILE_WITHOUT_VALUE.formatted(fileName));
    }

    static Stream<Arguments> whenExtensionFileHoldsNoValueThenThrows() {
        return Stream.of("ext-upstreams.json", "ext-upstreams-secrets.json")
                .flatMap(fileName -> Stream.of("{\"servers\":", "", "{\"limit\":1E-1001}", "[\"\\uD83D\"]")
                        .map(content -> arguments(fileName, content)));
    }

    @Test
    @DisplayName("a secrets.json file is loaded into the PDP data")
    void whenDirectoryHasSecretsFileThenLoaded() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve("secrets.json"), """
                { "apiKey": "cleartext-value" }""");

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp");

        assertThat(config.data().secrets().expose()).containsKey("apiKey");
    }

    @Test
    @DisplayName("a secrets.sealed.json file with sealed content is loaded into the PDP data")
    void whenDirectoryHasSealedSecretsFileThenLoaded() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve("secrets.sealed.json"), """
                { "apiKey": "ENC[ciphertext]" }""");

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp");

        assertThat(config.data().secrets().expose()).containsKey("apiKey");
    }

    @Test
    @DisplayName("a sealed-named secrets file with plaintext content is rejected")
    void whenSealedNamedSecretsFileHasPlaintextThenThrows() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve("secrets.sealed.json"), """
                { "apiKey": "cleartext-value" }""");

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_SEALED_CONTENT_NOT_SEALED.formatted("secrets.sealed.json"));
    }

    @Test
    @DisplayName("a directory mixing sealed and plaintext secrets files is rejected")
    void whenDirectoryMixesSealingThenThrows() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve("secrets.sealed.json"), """
                { "apiKey": "ENC[ciphertext]" }""");
        Files.writeString(tempDir.resolve("ext-upstreams.json"), "{}");
        Files.writeString(tempDir.resolve("ext-upstreams-secrets.json"), """
                { "apiKey": "cleartext" }""");

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_MIXED_SEALING_IN_DIRECTORY);
    }

    @Test
    @DisplayName("a pdp.json with an inline secrets section is rejected")
    void whenPdpJsonHasInlineSecretsThenThrows() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                { "secrets": { "k": "v" } }""");

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_SECRETS_NOT_ALLOWED);
    }

    @Test
    @DisplayName("a required extension without any payload file is rejected")
    void whenDirectoryRequiredExtensionMissingPayloadThenThrows() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{}");
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"requiredExtensions": ["upstreams"]}""");

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "arkham-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(ExtensionFiles.ERROR_REQUIRED_WITHOUT_PAYLOAD.formatted("upstreams"));
    }

    @Test
    @DisplayName("an explicit null algorithm degrades gracefully to the default, like an absent field (run2-078)")
    void whenLoadingWithExplicitNullAlgorithmThenFallsBackToDefault() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"algorithm": null}
                """);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.combiningAlgorithm()).isEqualTo(CombiningAlgorithm.DEFAULT);
    }

    @Test
    @DisplayName("when loading with pdp json then parses algorithm and variables")
    void whenLoadingWithPdpJsonThenParsesAlgorithmAndVariables() throws IOException {
        val pdpJson = """
                {
                  "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN" },
                  "variables": {
                    "cultName": "Esoteric Order of Dagon",
                    "memberCount": 42,
                    "isActive": true
                  }
                }
                """;
        Files.writeString(tempDir.resolve("pdp.json"), pdpJson);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "innsmouth-pdp");

        assertThat(config.combiningAlgorithm()).isEqualTo(
                new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.PERMIT, ErrorHandling.ABSTAIN));
        assertThat(config.configurationId()).matches("^dir:[^@]+@[0-9a-f]{16}$");
        assertThat(config.data().variables()).containsEntry("cultName", Value.of("Esoteric Order of Dagon"))
                .containsEntry("memberCount", Value.of(42)).containsEntry("isActive", Value.TRUE);
    }

    @MethodSource("algorithmCases")
    @ParameterizedTest(name = "{0}")
    @DisplayName("when loading with different algorithms then parses correctly")
    void whenLoadingWithDifferentAlgorithmsThenParsesCorrectly(String algorithmJson, CombiningAlgorithm expected)
            throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"algorithm": %s}
                """.formatted(algorithmJson));

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.combiningAlgorithm()).isEqualTo(expected);
    }

    static Stream<Arguments> algorithmCases() {
        return Stream.of(
                arguments("""
                        { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" }""",
                        new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY,
                                ErrorHandling.PROPAGATE)),
                arguments("""
                        { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN" }""",
                        new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                                ErrorHandling.ABSTAIN)),
                arguments("""
                        { "votingMode": "UNANIMOUS", "defaultDecision": "ABSTAIN", "errorHandling": "PROPAGATE" }""",
                        new CombiningAlgorithm(VotingMode.UNANIMOUS, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE)),
                arguments("""
                        { "votingMode": "UNIQUE", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" }""",
                        new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.DENY, ErrorHandling.ABSTAIN)));
    }

    @Test
    @DisplayName("when loading with sapl files then loads all documents")
    void whenLoadingWithSaplFilesThenLoadsAllDocuments() throws IOException {
        writePdpJson(tempDir);
        Files.writeString(tempDir.resolve("access.sapl"), """
                policy "grant access to deep ones"
                permit subject.species == "deep_one"
                """);
        Files.writeString(tempDir.resolve("deny.sapl"), """
                policy "deny outsiders"
                deny subject.origin != "innsmouth"
                """);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.saplDocuments()).hasSize(2).anyMatch(doc -> doc.contains("grant access to deep ones"))
                .anyMatch(doc -> doc.contains("deny outsiders"));
    }

    @Test
    @DisplayName("when loading with mixed files then only loads sapl files")
    void whenLoadingWithMixedFilesThenOnlyLoadsSaplFiles() throws IOException {
        Files.writeString(tempDir.resolve("valid.sapl"), "policy \"valid\" permit");
        Files.writeString(tempDir.resolve("readme.md"), "# Documentation");
        Files.writeString(tempDir.resolve("security.json"), "{}");
        writePdpJson(tempDir);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.saplDocuments()).hasSize(1).first().asString().contains("valid");
    }

    @Test
    @DisplayName("when loading with nested variables then parses correctly")
    void whenLoadingWithNestedVariablesThenParsesCorrectly() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"),
                """
                        {
                          "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" },
                          "variables": {
                            "shrine": {
                              "location": "Devil Reef",
                              "depth": 100,
                              "guardians": ["shoggoth", "deep_one"]
                            }
                          }
                        }
                        """);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.data().variables()).containsKey("shrine");
        assertThat(config.data().variables().get("shrine")).isInstanceOf(ObjectValue.class);
    }

    @Test
    @DisplayName("when loading with invalid json then throws exception")
    void whenLoadingWithInvalidJsonThenThrowsException() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), "{ invalid json }");

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_FAILED_TO_PARSE_PDP_JSON);
    }

    @Test
    @DisplayName("a directory pdp.json larger than one GiB is rejected before parsing")
    void whenDirectoryPdpJsonExceedsMaximumSizeThenFailsBeforeParsing() throws IOException {
        val pdpJson = tempDir.resolve("pdp.json");
        try (val channel = FileChannel.open(pdpJson, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.position(MAX_PDP_JSON_BYTES);
            channel.write(ByteBuffer.wrap(new byte[] { '\n' }));
        }

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_CONFIG_FILE_SIZE_EXCEEDS_MAXIMUM.formatted("pdp.json",
                        PDPConfigurationLoader.MAX_PDP_JSON_SIZE_MEBIBYTES));
    }

    @Test
    @DisplayName("when loading with first algorithm then throws exception")
    void whenLoadingWithFirstAlgorithmThenThrowsException() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"algorithm": { "votingMode": "FIRST", "defaultDecision": "PERMIT", "errorHandling": "PROPAGATE" }}
                """);

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_FIRST_NOT_ALLOWED);
    }

    @Test
    @DisplayName("when loading with invalid algorithm then throws exception")
    void whenLoadingWithInvalidAlgorithmThenThrowsException() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {"algorithm": { "votingMode": "INVALID", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" }}
                """);

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp"))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("when loading from content then creates configuration")
    void whenLoadingFromContentThenCreatesConfiguration() {
        val pdpJsonContent = """
                {
                  "algorithm": { "votingMode": "UNIQUE", "defaultDecision": "ABSTAIN", "errorHandling": "PROPAGATE" },
                  "variables": {"ritual": "summoning"}
                }
                """;
        val saplDocuments  = Map.of("summon.sapl", "policy \"summon\" permit action == \"summon\"", "banish.sapl",
                "policy \"banish\" permit action == \"banish\"");

        val config = PDPConfigurationLoader.loadFromContent(pdpJsonContent, saplDocuments, "ritual-pdp", "rituals");

        assertThat(config.pdpId()).isEqualTo("ritual-pdp");
        assertThat(config.configurationId()).matches("^res:rituals@[0-9a-f]{16}$");
        assertThat(config.combiningAlgorithm())
                .isEqualTo(new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE));
        assertThat(config.data().variables()).containsEntry("ritual", Value.of("summoning"));
        assertThat(config.saplDocuments()).hasSize(2);
    }

    @NullAndEmptySource
    @ValueSource(strings = "   \n\t  ")
    @ParameterizedTest(name = "pdpJson = \"{0}\" should throw for empty content")
    @DisplayName("when loading from content with null or blank pdp json then throws exception")
    void whenLoadingFromContentWithNullOrBlankPdpJsonThenThrowsException(String pdpJson) {
        val saplDocuments = Map.of("test.sapl", "policy \"test\" permit");

        assertThatThrownBy(
                () -> PDPConfigurationLoader.loadFromContent(pdpJson, saplDocuments, "test-pdp", "/test/policies"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_CONTENT_REQUIRED);
    }

    @Test
    @DisplayName("when loading from content with missing algorithm then uses default")
    void whenLoadingFromContentWithMissingAlgorithmThenUsesDefault() {
        val saplDocuments = Map.of("test.sapl", "policy \"test\" permit");

        val config = PDPConfigurationLoader.loadFromContent("{}", saplDocuments, "test-pdp", "/test/policies");

        assertThat(config.combiningAlgorithm()).isEqualTo(CombiningAlgorithm.DEFAULT);
    }

    @Test
    @DisplayName("when loading from content with only algorithm then variables are empty")
    void whenLoadingFromContentWithOnlyAlgorithmThenVariablesAreEmpty() {
        val config = PDPConfigurationLoader.loadFromContent(
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN" } }
                        """,
                Map.of(), "test-pdp", "test");

        assertThat(config.combiningAlgorithm()).isEqualTo(
                new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT, ErrorHandling.ABSTAIN));
        assertThat(config.data().variables()).isEmpty();
        assertThat(config.configurationId()).matches("^res:test@[0-9a-f]{16}$");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "42", "[1]", "null", "false", "\"value\"" })
    @DisplayName("a variables field that is not an object rejects the configuration")
    void whenVariablesAreNotAnObjectThenConfigurationIsRejected(String variables) {
        val pdpJson   = """
                { "variables": %s }""".formatted(variables);
        val documents = Map.<String, String>of();

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromContent(pdpJson, documents, "test-pdp", "policies"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_SECTION_TYPE.formatted("variables"));
    }

    @MethodSource("documentLimits")
    @ParameterizedTest(name = "{0}")
    @DisplayName("resources exceeding a document limit are rejected")
    void whenResourcesExceedDocumentLimitThenRejected(String option, Map<String, String> documents, String error) {
        val pdpJson = """
                { "compilerOptions": { "%s": 1 } }""".formatted(option);

        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromContent(pdpJson, documents, "test-pdp", "policies"))
                .isInstanceOf(PDPConfigurationException.class).hasMessage(error);
    }

    @MethodSource("documentLimits")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a bundle exceeding a document limit is rejected")
    void whenBundleExceedsDocumentLimitThenRejected(String option, Map<String, String> documents, String error) {
        val pdpJson = """
                { "compilerOptions": { "%s": 1 } }""".formatted(option);

        assertThatThrownBy(
                () -> PDPConfigurationLoader.loadFromBundle(pdpJson, null, documents, "test-pdp", "bundle-v1"))
                .isInstanceOf(PDPConfigurationException.class).hasMessage(error);
    }

    static Stream<Arguments> documentLimits() {
        val padding = " ".repeat(512 * 1024);
        return Stream.of(
                arguments("maxPolicyDocuments",
                        Map.of("one.sapl", "policy \"one\" permit", "two.sapl", "policy \"two\" deny"),
                        PDPConfigurationLoader.ERROR_FILE_COUNT_EXCEEDS_MAXIMUM.formatted(1)),
                arguments("maxTotalSizeMegabytes",
                        Map.of("one.sapl", "policy \"one\" permit" + padding, "two.sapl",
                                "policy \"two\" deny" + padding),
                        PDPConfigurationLoader.ERROR_TOTAL_SIZE_EXCEEDS_MAXIMUM.formatted(1)));
    }

    @ValueSource(strings = { """
            { "maxPolicyDocuments": 0 }""", """
            { "maxPolicyDocuments": 2.9 }""", """
            { "maxTotalSizeMegabytes": 4294967297 }""", """
            { "indexing": "BOGUS" }""", """
            { "lowLatencyMode": "yes" }""", """
            { "indexng": "AUTO" }""" })
    @ParameterizedTest(name = "{0}")
    @DisplayName("a bundle whose pdp.json holds an invalid compiler option is not loaded")
    void whenCompilerOptionIsInvalidThenBundleIsRejected(String compilerOptions) {
        val pdpJson       = """
                { "compilerOptions": %s }""".formatted(compilerOptions);
        val saplDocuments = Map.of("one.sapl", "policy \"one\" permit");

        assertThatThrownBy(
                () -> PDPConfigurationLoader.loadFromBundle(pdpJson, null, saplDocuments, "test-pdp", "bundle-v1"))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "5", "null", "true", "\"AUTO\"", "[]" })
    @DisplayName("a bundle whose pdp.json holds compilerOptions that are not an object is not loaded")
    void whenCompilerOptionsAreNotAnObjectThenBundleIsRejected(String compilerOptions) {
        val pdpJson       = """
                { "compilerOptions": %s }""".formatted(compilerOptions);
        val saplDocuments = Map.of("one.sapl", "policy \"one\" permit");

        assertThatThrownBy(
                () -> PDPConfigurationLoader.loadFromBundle(pdpJson, null, saplDocuments, "test-pdp", "bundle-v1"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_SECTION_TYPE.formatted("compilerOptions"));
    }

    @Test
    @DisplayName("the resource id covers the hashes of pdp.json and the policy")
    void whenLoadingFromContentThenIdCoversBothFiles() {
        val pdpJsonContent = """
                { "algorithm": { "votingMode": "UNIQUE", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" } }
                """;
        val saplDocuments  = Map.of("test.sapl", "policy \"test\" permit");

        val config = PDPConfigurationLoader.loadFromContent(pdpJsonContent, saplDocuments, "test-pdp", "arkham");

        assertThat(config.configurationId()).isEqualTo("res:arkham@3b56a152cf2b59e2");
    }

    @Test
    @DisplayName("resource configs differing only in variables get different derived ids")
    void whenTwoResourceConfigsDifferOnlyInVariablesThenDerivedIdsDiffer() {
        val saplDocuments = Map.of("test.sapl", "policy \"test\" permit");
        val benign        = PDPConfigurationLoader.loadFromContent("""
                { "variables": { "cultName": "benign" } }
                """, saplDocuments, "test-pdp", "cult");
        val malicious     = PDPConfigurationLoader.loadFromContent("""
                { "variables": { "cultName": "malicious" } }
                """, saplDocuments, "test-pdp", "cult");

        assertThat(benign.configurationId()).isNotEqualTo(malicious.configurationId());
    }

    @Test
    @DisplayName("when loading from content with only variables then uses default algorithm")
    void whenLoadingFromContentWithOnlyVariablesThenUsesDefaultAlgorithm() {
        val config = PDPConfigurationLoader.loadFromContent("""
                { "variables": { "realm": "arkham" } }
                """, Map.of(), "test-pdp", "/policies/arkham");

        assertThat(config.combiningAlgorithm()).isEqualTo(CombiningAlgorithm.DEFAULT);
        assertThat(config.data().variables()).containsEntry("realm", Value.of("arkham"));
    }

    @Test
    @DisplayName("when loading from content with invalid json then throws exception")
    void whenLoadingFromContentWithInvalidJsonThenThrowsException() {
        val emptyMap = Map.<String, String>of();
        assertThatThrownBy(
                () -> PDPConfigurationLoader.loadFromContent("not valid {{{", emptyMap, "test-pdp", "/invalid"))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_FAILED_TO_PARSE_PDP_JSON);
    }

    @Test
    @DisplayName("when loading with subdirectory then subdirectory is ignored")
    void whenLoadingWithSubdirectoryThenSubdirectoryIsIgnored() throws IOException {
        writePdpJson(tempDir);
        Files.writeString(tempDir.resolve("root.sapl"), "policy \"root\" permit true;");
        val subdir = tempDir.resolve("subdir");
        Files.createDirectory(subdir);
        Files.writeString(subdir.resolve("nested.sapl"), "policy \"nested\" deny true;");

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.saplDocuments()).hasSize(1).first().asString().contains("root");
    }

    @Test
    @DisplayName("when loading from directory with valid pdp json but no sapl files then succeeds")
    void whenLoadingFromDirectoryWithValidPdpJsonButNoSaplFilesThenSucceeds() throws IOException {
        writePdpJson(tempDir);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.saplDocuments()).isEmpty();
        assertThat(config.combiningAlgorithm()).isEqualTo(CombiningAlgorithm.DEFAULT);
    }

    @Test
    @DisplayName("when loading from content with first algorithm then throws exception")
    void whenLoadingFromContentWithFirstAlgorithmThenThrowsException() {
        val emptyMap = Map.<String, String>of();
        assertThatThrownBy(() -> PDPConfigurationLoader.loadFromContent("""
                {"algorithm": { "votingMode": "FIRST", "defaultDecision": "PERMIT", "errorHandling": "PROPAGATE" }}
                """, emptyMap, "test-pdp", "/test/policies")).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_FIRST_NOT_ALLOWED);
    }

    @Test
    @DisplayName("when pdp json contains null and array values then they are handled")
    void whenPdpJsonContainsNullAndArrayValuesThenTheyAreHandled() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {
                  "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" },
                  "variables": {
                    "nullValue": null,
                    "realValue": "test",
                    "roles": ["admin", "user", "guest"],
                    "permissions": [1, 2, 3]
                  }
                }
                """);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.data().variables()).containsKey("nullValue").containsEntry("realValue", Value.of("test"))
                .containsKey("roles").containsKey("permissions");
    }

    @ParameterizedTest(name = "variable {0}")
    @DisplayName("a number in the variables of pdp.json is kept exactly as written")
    @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
            "123456789012345678901234567890", "1E+30" })
    void whenPdpJsonVariableIsNumberThenValueIsExact(String literal) {
        val config = PDPConfigurationLoader.loadFromContent("""
                {
                  "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" },
                  "variables": { "sanity": %s }
                }
                """.formatted(literal), Map.of(), "test-pdp", "/test/policies");

        assertThat(config.data().variables().get("sanity")).isInstanceOfSatisfying(NumberValue.class,
                number -> assertThat(number.value()).isEqualTo(new BigDecimal(literal)));
    }

    @Test
    @DisplayName("when loading pdp json with java comments then parses successfully")
    void whenLoadingPdpJsonWithJavaCommentsThenParsesSuccessfully() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {
                  // This is a line comment
                  "algorithm": {
                    "votingMode": "PRIORITY_DENY", /* inline comment */
                    "defaultDecision": "DENY",
                    "errorHandling": "PROPAGATE"
                  }
                }
                """);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.combiningAlgorithm()).isEqualTo(CombiningAlgorithm.DEFAULT);
    }

    @Test
    @DisplayName("when loading pdp json with yaml comments then parses successfully")
    void whenLoadingPdpJsonWithYamlCommentsThenParsesSuccessfully() throws IOException {
        Files.writeString(tempDir.resolve("pdp.json"), """
                {
                  # YAML-style comment
                  "algorithm": {
                    "votingMode": "PRIORITY_PERMIT",
                    "defaultDecision": "PERMIT",
                    "errorHandling": "ABSTAIN"
                  }
                }
                """);

        val config = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

        assertThat(config.combiningAlgorithm()).isEqualTo(
                new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT, ErrorHandling.ABSTAIN));
    }

    @Nested
    @DisplayName("legacy configurationId rejection")
    class LegacyConfigurationIdRejection {

        private static final String LEGACY_PDP_JSON = """
                { "configurationId": "legacy-v1" }""";

        @Test
        @DisplayName("a directory pdp.json still carrying configurationId is rejected with the migration message")
        void whenDirectoryPdpJsonCarriesConfigurationIdThenRejected() throws IOException {
            Files.writeString(tempDir.resolve("pdp.json"), LEGACY_PDP_JSON);

            assertThatThrownBy(() -> PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp"))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(PDPConfigurationLoader.ERROR_PDP_JSON_CONFIGURATION_ID_REMOVED);
        }
    }

    @Nested
    @DisplayName("derived directory ids")
    class DerivedDirectoryIds {

        @Test
        @DisplayName("the directory id uses the directory name, not the path")
        void whenLoadingFromDirectoryThenIdUsesDirectoryName() throws IOException {
            val policies = Files.createDirectory(tempDir.resolve("policies"));
            Files.writeString(policies.resolve("access.sapl"), "policy \"access\" permit true");

            val config = PDPConfigurationLoader.loadFromDirectory(policies, "test-pdp");

            assertThat(config.configurationId()).matches("^dir:policies@[0-9a-f]{16}$");
        }

        @Test
        @DisplayName("identical content in equally named directories at different paths yields the identical id")
        void whenSameContentInSameNamedDirectoriesAtDifferentPathsThenSameId() throws IOException {
            val firstParent  = Files.createDirectory(tempDir.resolve("host-a"));
            val secondParent = Files.createDirectory(tempDir.resolve("host-b"));
            val firstDir     = Files.createDirectory(firstParent.resolve("policies"));
            val secondDir    = Files.createDirectory(secondParent.resolve("policies"));
            for (val dir : new Path[] { firstDir, secondDir }) {
                Files.writeString(dir.resolve("access.sapl"), "policy \"access\" permit true");
            }

            val firstConfig  = PDPConfigurationLoader.loadFromDirectory(firstDir, "test-pdp");
            val secondConfig = PDPConfigurationLoader.loadFromDirectory(secondDir, "test-pdp");

            assertThat(firstConfig.configurationId()).isEqualTo(secondConfig.configurationId());
        }

        @Test
        @DisplayName("reloading an unchanged directory yields the identical id")
        void whenReloadingUnchangedDirectoryThenIdenticalId() throws IOException {
            writePdpJson(tempDir);
            Files.writeString(tempDir.resolve("access.sapl"), "policy \"access\" permit true");

            val firstLoad  = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");
            val secondLoad = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

            assertThat(firstLoad.configurationId()).isEqualTo(secondLoad.configurationId());
        }

        @Test
        @DisplayName("a secrets file change flips the derived id")
        void whenSecretsFileChangesThenIdChanges() throws IOException {
            writePdpJson(tempDir);
            Files.writeString(tempDir.resolve("secrets.json"), """
                    { "apiKey": "first-value" }""");
            val firstLoad = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

            Files.writeString(tempDir.resolve("secrets.json"), """
                    { "apiKey": "second-value" }""");
            val secondLoad = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

            assertThat(firstLoad.configurationId()).isNotEqualTo(secondLoad.configurationId());
        }

        @Test
        @DisplayName("a policy content change flips the derived id")
        void whenPolicyContentChangesThenIdChanges() throws IOException {
            writePdpJson(tempDir);
            Files.writeString(tempDir.resolve("access.sapl"), "policy \"access\" permit true");
            val firstLoad = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

            Files.writeString(tempDir.resolve("access.sapl"), "policy \"access\" deny true");
            val secondLoad = PDPConfigurationLoader.loadFromDirectory(tempDir, "test-pdp");

            assertThat(firstLoad.configurationId()).isNotEqualTo(secondLoad.configurationId());
        }
    }

    @NullAndEmptySource
    @ValueSource(strings = "   ")
    @ParameterizedTest(name = "configurationId = \"{0}\" is rejected")
    @DisplayName("loadFromBundle requires a non-blank configurationId")
    void whenLoadingFromBundleWithBlankConfigurationIdThenThrows(String configurationId) {
        val emptyMap = Map.<String, String>of();

        assertThatThrownBy(
                () -> PDPConfigurationLoader.loadFromBundle("{}", null, emptyMap, "test-pdp", configurationId))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(PDPConfigurationLoader.ERROR_BUNDLE_CONFIGURATION_ID_REQUIRED.formatted("test-pdp"));
    }

    private void writePdpJson(Path directory) throws IOException {
        Files.writeString(directory.resolve("pdp.json"),
                """
                        {"algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" }}
                        """);
    }

}
