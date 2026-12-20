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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.pdp.configuration.bundle.BundleBuilder;
import lombok.val;

@DisplayName("ConfigurationIds")
class ConfigurationIdsTests {

    private static Map<String, byte[]> contents(String... namesAndValues) {
        val map = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < namesAndValues.length; i += 2) {
            map.put(namesAndValues[i], namesAndValues[i + 1].getBytes(StandardCharsets.UTF_8));
        }
        return map;
    }

    @Nested
    @DisplayName("derivation")
    class Derivation {

        @Test
        @DisplayName("identical content yields the identical id regardless of insertion order")
        void whenSameContentInDifferentInsertionOrdersThenIdenticalId() {
            val firstOrder  = contents("alpha.sapl", "policy \"a\" permit true", "beta.sapl", "policy \"b\" deny true");
            val secondOrder = contents("beta.sapl", "policy \"b\" deny true", "alpha.sapl", "policy \"a\" permit true");

            assertThat(ConfigurationIds.derive("dir:policies", firstOrder))
                    .isEqualTo(ConfigurationIds.derive("dir:policies", secondOrder))
                    .isEqualTo(ConfigurationIds.derive("dir:policies", firstOrder));
        }

        @Test
        @DisplayName("derived id has the format <label>@<16 lowercase hex chars>")
        void whenDerivingThenFormatIsLabelAtSixteenLowercaseHex() {
            val id = ConfigurationIds.derive("dir:x", contents("a.sapl", "policy \"a\" permit true"));

            assertThat(id).matches("^dir:x@[0-9a-f]{16}$");
        }

        @Test
        @DisplayName("changing content flips the id")
        void whenContentChangesThenIdChanges() {
            val before = ConfigurationIds.derive("dir:x", contents("a.sapl", "policy \"a\" permit true"));
            val after  = ConfigurationIds.derive("dir:x", contents("a.sapl", "policy \"a\" deny true"));

            assertThat(before).isNotEqualTo(after);
        }

        static Stream<Arguments> boundaryShiftedContents() {
            return Stream.of(arguments("name/content boundary shift", contents("ab", "c"), contents("a", "bc")),
                    arguments("entry boundary shift", contents("a", "b", "c", "d"), contents("ac", "bd")),
                    arguments("content moved between entries", contents("a", "bc", "d", "e"),
                            contents("a", "b", "d", "ce")),
                    arguments("empty content vs shifted name", contents("ab", ""), contents("a", "b")));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("boundaryShiftedContents")
        @DisplayName("length prefixing keeps the encoding injective across boundary shifts")
        void whenBoundariesShiftBetweenNamesAndContentsThenIdsDiffer(String description, Map<String, byte[]> left,
                Map<String, byte[]> right) {
            assertThat(ConfigurationIds.contentHash16(left)).isNotEqualTo(ConfigurationIds.contentHash16(right));
        }
    }

    @Nested
    @DisplayName("validity")
    class Validity {

        @ParameterizedTest(name = "accepts \"{0}\"")
        @ValueSource(strings = { "bundle@abc", "dir:x@1", "release-77", "a" })
        @DisplayName("when id is valid then accepted by is valid and require valid")
        void whenIdIsValidThenAcceptedByIsValidAndRequireValid(String configurationId) {
            assertThat(ConfigurationIds.isValid(configurationId)).isTrue();
            assertThatCode(() -> ConfigurationIds.requireValid(configurationId)).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("accepts an id of exactly 256 characters")
        void whenIdHasMaximumLengthThenAccepted() {
            val id = "x".repeat(ConfigurationIds.MAX_CONFIGURATION_ID_LENGTH);

            assertThat(ConfigurationIds.isValid(id)).isTrue();
        }

        static Stream<Arguments> invalidIds() {
            return Stream.of(arguments("null", null), arguments("empty", ""), arguments("blank", " "),
                    arguments("above the maximum length", "x".repeat(ConfigurationIds.MAX_CONFIGURATION_ID_LENGTH + 1)),
                    arguments("inner space", "has space"), arguments("tab", "has\ttab"),
                    arguments("forward slash", "has/slash"), arguments("backslash", "has\\backslash"),
                    arguments("non-ASCII", "hasümlaut"), arguments("control character", "has\u0007bell"));
        }

        @MethodSource("invalidIds")
        @ParameterizedTest(name = "rejects {0}")
        @DisplayName("when id is invalid then rejected by is valid and require valid")
        void whenIdIsInvalidThenRejectedByIsValidAndRequireValid(String description, String configurationId) {
            assertThat(ConfigurationIds.isValid(configurationId)).isFalse();
            assertThatThrownBy(() -> ConfigurationIds.requireValid(configurationId))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ConfigurationIds.ERROR_CONFIGURATION_ID_INVALID.formatted(configurationId));
        }
    }

    @Nested
    @DisplayName("embedded configuration files")
    class EmbeddedFiles {

        @CsvSource({ "store-secrets,plain", "store-secrets.sealed,ENC[sealed]" })
        @ParameterizedTest(name = "Configuration {0} collides with secrets containing {1}")
        @DisplayName("An embedded configuration file cannot overwrite an extension secrets file")
        void whenFileNamesCollideThenRejectEmbeddedId(String name, String secret) {
            val configuration = base().withExtensions(Map.of(name, Value.TRUE), Map.of("store", Value.of(secret)));
            assertThatThrownBy(() -> ConfigurationIds.deriveEmbedded(configuration))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage(
                            PDPConfigurationWriter.ERROR_EXTENSION_FILE_COLLISION.formatted("ext-" + name + ".json"));
        }

        private static final String POLICY_A = "policy \"a\" permit";
        private static final String POLICY_B = "policy \"b\" deny";

        private static PDPConfiguration base() {
            return configurationWith(List.of(POLICY_A, POLICY_B), Value.EMPTY_OBJECT);
        }

        private static PDPConfiguration configurationWith(List<String> documents, ObjectValue variables) {
            return new PDPConfiguration("pdp-a", "id-a", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT, documents,
                    new PdpData(variables, Value.EMPTY_OBJECT), Map.of(), Map.of(), Set.of());
        }

        @ParameterizedTest(name = "secrets in {1}")
        @CsvSource({ "plain,secrets.json,ext-store-secrets.json,ext-mail-secrets.json",
                "ENC[sealed],secrets.sealed.json,ext-store-secrets.sealed.json,ext-mail-secrets.sealed.json" })
        @DisplayName("all configuration fields and the hash survive loading the embedded files from a directory")
        void whenEmbeddedFilesAreLoadedThenConfigurationAndHashMatch(String secret, String secretsFile,
                String extensionSecretsFile, String emptySecretsFile, @TempDir Path directory) throws IOException {
            val options       = ObjectValue.builder().put("lowLatencyMode", Value.TRUE).build();
            val variables     = ObjectValue.builder().put("region", Value.of("eu")).build();
            val secrets       = ObjectValue.builder().put("key", Value.of(secret)).build();
            val configuration = new PDPConfiguration("archive", "release",
                    new CombiningAlgorithm(CombiningAlgorithm.VotingMode.UNIQUE,
                            CombiningAlgorithm.DefaultDecision.ABSTAIN, CombiningAlgorithm.ErrorHandling.ABSTAIN),
                    options, List.of(POLICY_B, POLICY_A), new PdpData(variables, secrets), Map.of("geo", variables),
                    Map.of("store", secrets, "mail", Value.EMPTY_OBJECT), Set.of("store", "geo"), null, "^5.0.0",
                    "archive");
            val files         = PDPConfigurationWriter.filesOf(configuration);
            assertThat(files)
                    .containsOnlyKeys("pdp.json", "document-00000.sapl", "document-00001.sapl", "ext-geo.json",
                            secretsFile, extensionSecretsFile, emptySecretsFile)
                    .containsEntry("document-00000.sapl", POLICY_A).containsEntry("document-00001.sapl", POLICY_B);
            for (val file : files.entrySet()) {
                Files.writeString(directory.resolve(file.getKey()), file.getValue());
            }

            val loaded     = PDPConfigurationLoader.loadFromDirectory(directory, configuration.pdpId());
            val expectedId = ConfigurationIds.deriveEmbedded(configuration).replace("embedded@",
                    "dir:" + directory.getFileName() + "@");
            assertThat(loaded).satisfies(actual -> assertThat(actual.configurationId()).isEqualTo(expectedId))
                    .usingRecursiveComparison().ignoringFields("configurationId", "provenance")
                    .ignoringCollectionOrderInFields("saplDocuments").isEqualTo(configuration);
        }

        @Test
        @DisplayName("the embedded id covers pdp.json, the policy and secrets.json")
        void whenConfigurationCarriesSecretsThenIdCoversTheSecretsFile() {
            val secrets       = ObjectValue.builder().put("archiveKey", Value.of("miskatonic-restricted-section-7731"))
                    .build();
            val configuration = new PDPConfiguration("pdp-a", "id-a", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                    List.of(POLICY_A), new PdpData(Value.EMPTY_OBJECT, secrets), Map.of(), Map.of(), Set.of());

            assertThat(ConfigurationIds.deriveEmbedded(configuration)).isEqualTo("embedded@e57119ae7dc1d768");
        }

        @Test
        @DisplayName("variables in an embedded configuration and in a bundle give the same hash")
        void whenVariablesArePresentThenEmbeddedHashMatchesBundle() {
            val value     = """
                    {"region":"eu","limits":[1,2.5]}""";
            val variables = ObjectValue.builder().put("access", Value.ofJson(value)).build();
            val embedded  = configurationWith(List.of(POLICY_A), variables);
            val bundle    = BundleBuilder.create()
                    .withConfiguration(embedded.combiningAlgorithm(), Map.of("access", value))
                    .withPolicy("document-00000.sapl", POLICY_A).buildWithManifest().manifest();

            assertThat(ConfigurationIds.deriveEmbedded(embedded))
                    .isEqualTo(bundle.configurationId().replace("bundle@", "embedded@"));
        }

        private static Stream<Arguments> equivalentConfigurations() {
            val original = base();
            val renamed  = new PDPConfiguration("pdp-b", "id-b", original.combiningAlgorithm(),
                    original.compilerOptions(), original.saplDocuments(), original.data(), original.extensions(),
                    original.extensionSecrets(), original.requiredExtensions());
            return Stream.of(
                    arguments("document order", configurationWith(List.of(POLICY_B, POLICY_A), Value.EMPTY_OBJECT)),
                    arguments("PDP and publication identifiers", renamed));
        }

        @MethodSource("equivalentConfigurations")
        @ParameterizedTest(name = "changing {0} preserves the embedded id")
        @DisplayName("Document order and publication identity do not affect the embedded id")
        void whenContentIsUnchangedThenDerivedIdsAreEqual(String change, PDPConfiguration equivalent) {
            assertThat(ConfigurationIds.deriveEmbedded(equivalent)).isEqualTo(ConfigurationIds.deriveEmbedded(base()));
        }

        @MethodSource("contentMutations")
        @ParameterizedTest(name = "changing {0} changes the derived id")
        @DisplayName("when content component changes then derived id changes")
        void whenContentComponentChangesThenDerivedIdChanges(String description, PDPConfiguration mutated) {
            val baseId    = ConfigurationIds.deriveEmbedded(base());
            val mutatedId = ConfigurationIds.deriveEmbedded(mutated);
            assertThat(mutatedId).isNotEqualTo(baseId);
        }

        static Stream<Arguments> contentMutations() {
            val base      = base();
            val variables = ObjectValue.builder().put("region", Value.of("eu")).build();
            val secrets   = ObjectValue.builder().put("token", Value.of("t")).build();
            return Stream.of(arguments("a document",
                    new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                            base.compilerOptions(), List.of(POLICY_A), base.data(), Map.of(), Map.of(), Set.of())),
                    arguments("the algorithm",
                            new PDPConfiguration(base.pdpId(), base.configurationId(),
                                    new CombiningAlgorithm(CombiningAlgorithm.VotingMode.UNANIMOUS,
                                            CombiningAlgorithm.DefaultDecision.DENY,
                                            CombiningAlgorithm.ErrorHandling.PROPAGATE),
                                    base.compilerOptions(), base.saplDocuments(), base.data(), Map.of(), Map.of(),
                                    Set.of())),
                    arguments("the attribute repository",
                            new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                                    base.compilerOptions(), base.saplDocuments(), base.data(), Map.of(), Map.of(),
                                    Set.of(), base.provenance(), null, "archive")),
                    arguments("the variables",
                            new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                                    base.compilerOptions(), base.saplDocuments(),
                                    new PdpData(variables, Value.EMPTY_OBJECT), Map.of(), Map.of(), Set.of())),
                    arguments("the secrets",
                            new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                                    base.compilerOptions(), base.saplDocuments(),
                                    new PdpData(Value.EMPTY_OBJECT, secrets), Map.of(), Map.of(), Set.of())),
                    arguments("an extension config",
                            new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                                    base.compilerOptions(), base.saplDocuments(), base.data(), Map.of("geo", variables),
                                    Map.of(), Set.of())),
                    arguments("an extension secret",
                            new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                                    base.compilerOptions(), base.saplDocuments(), base.data(), Map.of(),
                                    Map.of("geo", secrets), Set.of())),
                    arguments("the required extensions",
                            new PDPConfiguration(base.pdpId(), base.configurationId(), base.combiningAlgorithm(),
                                    base.compilerOptions(), base.saplDocuments(), base.data(), Map.of("geo", variables),
                                    Map.of(), Set.of("geo"))));
        }
    }
}
