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

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.secrets.SecretSealing;
import lombok.val;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.lang.String.format;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("BundleParser")
class BundleParserTests {

    private static final String TEST_PDP_ID    = "cthulhu-pdp";
    private static final String TEST_CONFIG_ID = "eldritch-v1";

    private static final String DEFAULT_PDP_JSON = """
            {"algorithm":{"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"PROPAGATE"}}""";

    private static final CombiningAlgorithm PERMIT_OVERRIDES = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT,
            DefaultDecision.PERMIT, ErrorHandling.ABSTAIN);
    private static final CombiningAlgorithm DENY_OVERRIDES   = new CombiningAlgorithm(VotingMode.PRIORITY_DENY,
            DefaultDecision.DENY, ErrorHandling.ABSTAIN);

    private static BundleSecurityPolicy developmentPolicy;
    private static BundleSecurityPolicy signedPolicy;
    private static KeyPair              signingKeyPair;

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Bundle documents follow relative file names in UTF-16 order")
    void whenArchiveOrderDiffersThenPoliciesFollowFileNames() throws IOException {
        val bytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "b.sapl", "second", "c.sapl", "third",
                "a.sapl", "first", "\uE000.sapl", "last", "\uD800\uDC00.sapl", "fourth"));
        assertThat(BundleParser.parse(bytes, TEST_PDP_ID, developmentPolicy).saplDocuments()).containsExactly("first",
                "second", "third", "fourth", "last");
    }

    @Test
    @DisplayName("A publisher can store files without compression and attach an archive comment")
    void whenArchiveHasStoredFilesAndCommentThenReadItFromDisk() throws IOException {
        val path     = tempDir.resolve("published.saplbundle");
        val manifest = settingsManifest();
        try (val archive = new ZipOutputStream(Files.newOutputStream(path))) {
            archive.setComment("Published policies");
            val content  = DEFAULT_PDP_JSON.getBytes(StandardCharsets.UTF_8);
            val checksum = new CRC32();
            checksum.update(content);
            val settings = new ZipEntry("pdp.json");
            settings.setMethod(ZipEntry.STORED);
            settings.setSize(content.length);
            settings.setCrc(checksum.getValue());
            archive.putNextEntry(settings);
            archive.write(content);
            archive.closeEntry();
            archive.putNextEntry(new ZipEntry(BundleManifest.MANIFEST_FILENAME));
            archive.write(manifest.toJson().getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
        }
        assertThat(BundleParser.parse(path, TEST_PDP_ID, developmentPolicy).configurationId())
                .isEqualTo(TEST_CONFIG_ID);
    }

    @Test
    @DisplayName("A publisher may use ZIP64 end records for a small bundle")
    void whenPublisherUsesZip64ThenLoadTheBundle() throws IOException {
        val path     = tempDir.resolve("extended.saplbundle");
        val manifest = settingsManifest();
        try (val archive = FileSystems.newFileSystem(path, Map.of("create", "true", "forceZIP64End", "true"))) {
            Files.writeString(archive.getPath("pdp.json"), DEFAULT_PDP_JSON);
            Files.writeString(archive.getPath(BundleManifest.MANIFEST_FILENAME), manifest.toJson());
        }
        assertThat(BundleParser.parse(path, TEST_PDP_ID, developmentPolicy).configurationId())
                .isEqualTo(TEST_CONFIG_ID);
    }

    private static BundleManifest settingsManifest() {
        return BundleManifest.builder().configurationId(TEST_CONFIG_ID)
                .attribution(BundleManifest.attributionOfText("issuer")).addFile("pdp.json", DEFAULT_PDP_JSON)
                .buildUnsigned();
    }

    @Test
    @DisplayName("An embedded NUL cannot become part of a policy file name")
    void whenEntryNameContainsNulThenRejectBundle() throws IOException {
        val bytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "access\0.sapl", "policy \"access\" permit"));
        assertThatThrownBy(() -> BundleParser.parse(bytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class).hasMessage(BundleParser.ERROR_ENTRY_NAME_CONTAINS_NUL);
    }

    @Test
    @DisplayName("The settings document must start without a byte order mark")
    void whenPdpJsonHasByteOrderMarkThenRejectBundle() throws IOException {
        val bytes = manifestedBundle(Map.of("pdp.json", "\uFEFF" + DEFAULT_PDP_JSON));
        assertThatThrownBy(() -> BundleParser.parse(bytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("An archive without a central directory cannot publish policies")
    void whenCentralDirectoryIsMissingThenRejectBundle() throws IOException {
        val bytes     = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON));
        val truncated = Arrays.copyOf(bytes, firstCentralHeader(bytes));
        assertThatThrownBy(() -> BundleParser.parse(truncated, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_FAILED_TO_PARSE_BUNDLE.formatted(BundleParser.SOURCE_BYTE_ARRAY));
    }

    @ParameterizedTest(name = "Inconsistent ZIP {0}")
    @ValueSource(strings = { "name", "size", "count", "offset", "method", "link", "crc" })
    @DisplayName("Central metadata must describe the actual, regular files in the archive")
    void whenDirectoryDisagreesWithLocalEntriesThenRejectBundle(String field) throws IOException {
        val bytes   = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON));
        val central = firstCentralHeader(bytes);
        val zip     = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        switch (field) {
        case "name"   -> bytes[central + ZipEntry.CENHDR] = 'x';
        case "size"   -> zip.putInt(central + ZipEntry.CENLEN, 0);
        case "count"  -> zip.putShort(bytes.length - ZipEntry.ENDHDR + ZipEntry.ENDTOT, (short) 1);
        case "offset" -> zip.putInt(central + ZipEntry.CENOFF, 1);
        case "method" -> zip.putShort(central + ZipEntry.CENHOW, (short) ZipEntry.STORED);
        case "link"   -> {
            bytes[central + ZipEntry.CENVEM + 1] = 3;
            zip.putInt(central + ZipEntry.CENATX, 0120777 << 16);
        }
        case "crc"    -> zip.putInt(central + ZipEntry.CENCRC, 0);
        default       -> throw new AssertionError(field);
        }
        assertThatThrownBy(() -> BundleParser.parse(bytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_FAILED_TO_PARSE_BUNDLE.formatted(BundleParser.SOURCE_BYTE_ARRAY));
    }

    private static int firstCentralHeader(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .getInt(bytes.length - ZipEntry.ENDHDR + ZipEntry.ENDOFF);
    }

    @Test
    @DisplayName("Invalid UTF-8 in a policy cannot be replaced silently")
    void whenPolicyContainsInvalidUtf8ThenRejectBundle() throws IOException {
        val output = new ByteArrayOutputStream();
        try (val zip = new ZipOutputStream(output)) {
            addPdpJsonEntry(zip);
            zip.putNextEntry(new ZipEntry("access.sapl"));
            zip.write(0xff);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(BundleManifest.MANIFEST_FILENAME));
            val manifest = BundleManifest.builder().configurationId(TEST_CONFIG_ID)
                    .attribution(BundleManifest.attributionOfText("issuer")).addFile("pdp.json", DEFAULT_PDP_JSON)
                    .addFile("access.sapl", new byte[] { (byte) 0xff }).buildUnsigned();
            zip.write(manifest.toJson().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        val bytes = output.toByteArray();
        assertThatThrownBy(() -> BundleParser.parse(bytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_FAILED_TO_PARSE_BUNDLE.formatted(BundleParser.SOURCE_BYTE_ARRAY));
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "Caller supplies inflated size = {0}")
    @DisplayName("The actual stream length determines the compression ratio")
    void whenStreamIsTooCompressedThenRejectIt(boolean sizeSupplied) throws IOException {
        val bytes   = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "access.sapl", "a".repeat(200_000)));
        val input   = new ByteArrayInputStream(bytes);
        val reason  = format(Locale.ROOT, BundleParser.ERROR_COMPRESSION_RATIO_EXCEEDS,
                (int) BundleParser.MAX_COMPRESSION_RATIO);
        val message = BundleParser.ERROR_ZIP_BOMB_DETECTED.formatted(reason, BundleParser.SOURCE_STREAM);
        assertThatThrownBy(() -> {
            if (sizeSupplied) {
                BundleParser.parse(input, 200_000L, TEST_PDP_ID, developmentPolicy);
            } else {
                BundleParser.parse(input, TEST_PDP_ID, developmentPolicy);
            }
        }).isInstanceOf(PDPConfigurationException.class).hasMessage(message);
    }

    @Test
    @DisplayName("A stream cannot exceed its declared compressed size")
    void whenStreamExceedsBoundThenRejectIt() throws IOException {
        val bytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON));
        val input = new ByteArrayInputStream(bytes);
        val bound = bytes.length - 1L;
        assertThatThrownBy(() -> BundleParser.parse(input, bound, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(format(Locale.ROOT, BundleParser.ERROR_COMPRESSED_SIZE_EXCEEDED, bound));
    }

    @BeforeAll
    static void setupSecurityPolicy() throws NoSuchAlgorithmException {
        developmentPolicy = BundleSecurityPolicy.builder().disableSignatureVerification().build();
        signingKeyPair    = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        signedPolicy      = BundleSecurityPolicy.builder(signingKeyPair.getPublic()).build();
    }

    @Test
    @DisplayName("signedAt is exposed only when the signature was actually verified")
    void whenSignatureNotVerifiedThenSignedAtIsNull() {
        val signedBundle = BundleBuilder.create().withCombiningAlgorithm(DENY_OVERRIDES)
                .withPolicy("test.sapl", "policy \"p\" permit true;").signWith(signingKeyPair.getPrivate(), "test-key")
                .build();

        // Verified against the trusted key: the signing time is authenticated and exposed.
        assertThat(BundleParser.parseWithMetadata(signedBundle, TEST_PDP_ID, signedPolicy).signedAt()).isNotNull();
        // Verification disabled: the same signing time is unauthenticated and withheld.
        assertThat(BundleParser.parseWithMetadata(signedBundle, TEST_PDP_ID, developmentPolicy).signedAt()).isNull();
    }

    @Test
    @DisplayName("when parsing valid bundle then manifest id lands in configuration")
    void whenParsingValidBundleThenManifestIdLandsInConfiguration() throws IOException {
        val bundleBytes = manifestedBundle(Map.of("pdp.json",
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN" } }
                        """,
                "elder-sign.sapl", "policy \"elder-sign\" permit true;"));

        val config = BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy);

        assertThat(config.pdpId()).isEqualTo(TEST_PDP_ID);
        assertThat(config.configurationId()).isEqualTo(TEST_CONFIG_ID);
        assertThat(config.combiningAlgorithm()).isEqualTo(PERMIT_OVERRIDES);
        assertThat(config.saplDocuments()).hasSize(1);
    }

    @Test
    @DisplayName("when parsing bundle without pdp json then throws exception")
    void whenParsingBundleWithoutPdpJsonThenThrowsException() throws IOException {
        val bundleBytes = manifestedBundle(Map.of("cultist.sapl", "policy \"cultist\" deny true;"));

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("a bundle without a manifest is rejected fail-closed")
    void whenParsingBundleWithoutManifestThenRejected() throws IOException {
        val bundleBytes = rawZip(Map.of("pdp.json", DEFAULT_PDP_JSON, "cultist.sapl", "policy \"cultist\" deny true;"));

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class).hasMessage(Bundle.ERROR_MANIFEST_REQUIRED);
    }

    @Test
    @DisplayName("when parsing bundle with multiple policies then all policies extracted")
    void whenParsingBundleWithMultiplePoliciesThenAllPoliciesExtracted() throws IOException {
        val files = new LinkedHashMap<String, String>();
        files.put("pdp.json", DEFAULT_PDP_JSON);
        for (val name : List.of("access.sapl", "audit.sapl", "logging.sapl")) {
            files.put(name, "policy \"" + name + "\" permit true;");
        }
        val bundleBytes = manifestedBundle(files);

        val config = BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy);

        assertThat(config.saplDocuments()).hasSize(3);
    }

    @Test
    @DisplayName("when parsing from path then configuration is extracted")
    void whenParsingFromPathThenConfigurationIsExtracted() throws IOException {
        val bundlePath = tempDir.resolve("test.saplbundle");
        Files.write(bundlePath,
                manifestedBundle(Map.of("pdp.json",
                        """
                                { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" } }
                                """,
                        "shoggoth.sapl", "policy \"shoggoth\" deny true;")));

        val config = BundleParser.parse(bundlePath, TEST_PDP_ID, developmentPolicy);

        assertThat(config.combiningAlgorithm()).isEqualTo(DENY_OVERRIDES);
        assertThat(config.saplDocuments()).hasSize(1);
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "parse from InputStream with size known = {0}")
    @DisplayName("when parsing from input stream then configuration is extracted")
    void whenParsingFromInputStreamThenConfigurationIsExtracted(boolean sizeKnown) throws IOException {
        val bundleBytes = manifestedBundle(
                Map.of("pdp.json", DEFAULT_PDP_JSON, "dagon.sapl", "policy \"dagon\" permit true;"));
        val inputStream = new ByteArrayInputStream(bundleBytes);

        val config = sizeKnown ? BundleParser.parse(inputStream, bundleBytes.length, TEST_PDP_ID, developmentPolicy)
                : BundleParser.parse(inputStream, TEST_PDP_ID, developmentPolicy);

        assertThat(config.saplDocuments()).hasSize(1);
    }

    @Nested
    @DisplayName("audience possession pre-check")
    class AudiencePossessionPreCheck {

        private byte[] sealedBundle() {
            val recipient = SecretSealing.generateRecipientKey("recipient");
            return BundleBuilder.create().withPdpJson(DEFAULT_PDP_JSON).withSecrets("""
                    { "apiKey": "TOP-SECRET-VALUE" }""").sealSecretsWith(recipient.toPublicJWK()).build();
        }

        @Test
        @DisplayName("A recipient header with only a key id is reported without exposing its contents")
        void whenRecipientHeaderIsIncompleteThenRejectBundle() throws IOException {
            val bytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "secrets.sealed.json", """
                    {"token":"ENC[eyJraWQiOiJyIn0....]"}"""), "r");
            assertThatThrownBy(() -> BundleParser.parse(bytes, TEST_PDP_ID, developmentPolicy))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(Bundle.ERROR_SEALED_RECIPIENT_UNREADABLE.formatted("secrets.sealed.json"));
        }

        @Test
        @DisplayName("a sealed bundle whose recipient key is not held is rejected before any unseal attempt")
        void whenSealingRecipientNotHeldThenFailFast() {
            val bundleBytes    = sealedBundle();
            val mismatchPolicy = BundleSecurityPolicy.builder().disableSignatureVerification()
                    .withSealingKeyIds(Set.of("other-key")).build();

            assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, mismatchPolicy))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(Bundle.ERROR_SEALING_RECIPIENT_NOT_HELD.formatted(Set.of("other-key")));
        }

        @Test
        @DisplayName("a sealed bundle whose recipient key is held is accepted")
        void whenSealingRecipientHeldThenAccepted() {
            val bundleBytes = sealedBundle();
            val matchPolicy = BundleSecurityPolicy.builder().disableSignatureVerification()
                    .withSealingKeyIds(Set.of("recipient")).build();

            val config = BundleParser.parse(bundleBytes, TEST_PDP_ID, matchPolicy);

            assertThat(config.data().secrets().expose()).containsKey("apiKey");
        }

        @Test
        @DisplayName("an empty sealing key set skips the possession pre-check")
        void whenNoSealingKeyIdsDeclaredThenPossessionCheckIsSkipped() {
            val bundleBytes = sealedBundle();

            val config = BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy);

            assertThat(config.data().secrets().expose()).containsKey("apiKey");
        }

        @Test
        @DisplayName("sealed content without a manifest audience is rejected")
        void whenSealedContentWithoutAudienceThenRejected() throws IOException {
            val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "secrets.sealed.json", """
                    { "apiKey": "ENC[ciphertext]" }"""), null);

            assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(Bundle.ERROR_SEALED_CONTENT_REQUIRES_AUDIENCE);
        }

        @Test
        @DisplayName("a manifest audience without sealed content is rejected")
        void whenAudienceWithoutSealedContentThenRejected() throws IOException {
            val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON), "orphan-recipient-key");

            assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(Bundle.ERROR_AUDIENCE_WITHOUT_SEALED_CONTENT);
        }

        @Test
        @DisplayName("a sealed leaf addressed to a recipient other than the manifest audience is rejected")
        void whenLeafRecipientDiffersFromAudienceThenRejected() throws IOException {
            val recipient   = SecretSealing.generateRecipientKey("actual-recipient");
            val sealed      = SecretSealing.seal(recipient.toPublicJWK(), "\"secret\"");
            val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "secrets.sealed.json", """
                    { "apiKey": "ENC[%s]" }""".formatted(sealed)), "claimed-recipient");

            assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                    .isInstanceOf(PDPConfigurationException.class)
                    .hasMessage(Bundle.ERROR_SEALED_RECIPIENT_MISMATCH.formatted("secrets.sealed.json"));
        }

        @Test
        @DisplayName("an empty sealed object with an explicit audience is accepted")
        void whenSealedObjectIsEmptyThenExplicitAudienceIsAccepted() throws IOException {
            val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "secrets.sealed.json", "{}"),
                    "recipient");

            val configuration = BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy);

            assertThat(configuration.data().secrets().expose()).isEmpty();
        }
    }

    @Test
    @DisplayName("a bundle with a subdirectory entry is rejected")
    void whenBundleContainsNestedDirectoriesThenRejected() throws IOException {
        val bundleBytes = createBundleWithNestedDirectory();

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("a second entry with the same name is rejected even when the last entry matches the signature")
    void whenBundleContainsDuplicateEntryThenRejected() throws IOException {
        val manifest = BundleBuilder.create().withPdpJson(DEFAULT_PDP_JSON)
                .signWith(signingKeyPair.getPrivate(), "test").buildWithManifest().manifest();
        val entries  = new LinkedHashMap<String, String>();
        entries.put("alt.json", "{}");
        entries.put("pdp.json", DEFAULT_PDP_JSON);
        entries.put(BundleManifest.MANIFEST_FILENAME, manifest.toJson());
        // ZipOutputStream requires unique names. Rename the first entry in both ZIP headers.
        val bundle = new String(rawZip(entries), StandardCharsets.ISO_8859_1).replace("alt.json", "pdp.json")
                .getBytes(StandardCharsets.ISO_8859_1);

        assertThatThrownBy(() -> BundleParser.parse(bundle, TEST_PDP_ID, signedPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_DUPLICATE_ENTRY.formatted("pdp.json"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "ext-secrets.json", "ext-secrets.sealed.json" })
    @DisplayName("an extension secrets file without an extension name is rejected")
    void whenBundleContainsExtensionSecretsWithoutNameThenRejected(String entryName) throws IOException {
        val entries = new LinkedHashMap<String, String>();
        entries.put("pdp.json", DEFAULT_PDP_JSON);
        entries.put(entryName, "{}");
        val bundle = rawZip(entries);

        assertThatThrownBy(() -> BundleParser.parse(bundle, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("pathTraversalAttempts")
    @DisplayName("when bundle contains path traversal then throws exception")
    void whenBundleContainsPathTraversalThenThrowsException(String maliciousPath) throws IOException {
        val bundleBytes = createBundleWithEntryAndConfig(maliciousPath, "malicious content");

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    static Stream<Arguments> pathTraversalAttempts() {
        return Stream.of(arguments("../../../etc/passwd"), arguments("..\\..\\windows\\system32\\security"),
                arguments("/etc/passwd"), arguments("\\windows\\system32"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("nestedArchiveExtensions")
    @DisplayName("when bundle contains nested archive then throws exception")
    void whenBundleContainsNestedArchiveThenThrowsException(String archiveName) throws IOException {
        val bundleBytes = createBundleWithEntryAndConfig(archiveName, "PK\003\004");

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    static Stream<Arguments> nestedArchiveExtensions() {
        return Stream.of(arguments("nested.zip"), arguments("nested.saplbundle"), arguments("nested.jar"),
                arguments("nested.war"), arguments("NESTED.ZIP"), arguments("archive.JAR"));
    }

    @Test
    @DisplayName("when bundle has too many entries then throws exception")
    void whenBundleHasTooManyEntriesThenThrowsException() throws IOException {
        val bundleBytes = createBundleWithManyEntries(1001);

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("when bundle exceeds compression ratio then throws exception")
    void whenBundleExceedsCompressionRatioThenThrowsException() throws IOException {
        val largeRepetitiveContent = "A".repeat(50_000);
        val bundleBytes            = createBundleWithEntryAndConfig("eldritch-tome.sapl",
                "policy \"forbidden-knowledge\" permit true; /* " + largeRepetitiveContent + " */");

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("a compression bomb hidden in a subdirectory entry is still counted toward the ratio limit")
    void whenSubdirectoryEntryExceedsCompressionRatioThenThrowsException() throws IOException {
        val largeRepetitiveContent = "A".repeat(500_000);
        val baos                   = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);
            // A skipped subdirectory entry must still have its bytes counted against the
            // bomb limits.
            zos.putNextEntry(new ZipEntry("nested/eldritch-tome.sapl"));
            zos.write(("policy \"forbidden-knowledge\" permit true; /* " + largeRepetitiveContent + " */")
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        val bundleBytes = baos.toByteArray();
        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("when uncompressed size exceeds configured limit then throws exception")
    void whenUncompressedSizeExceedsConfiguredLimitThenThrowsException() throws IOException {
        val largeContent = "X".repeat(2 * 1024 * 1024);
        val bundleBytes  = createBundleWithEntryAndConfig("necronomicon.sapl", largeContent);

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy, 1024L * 1024))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("the cumulative uncompressed-size limit counts decompressed bytes, not UTF-16 chars, for multibyte content")
    void whenEarlierEntryIsMultibyteThenCumulativeSizeLimitCountsBytesNotChars() throws IOException {
        // first.sapl holds 120000 chars that each encode to two UTF-8 bytes, so it
        // decompresses to 240000 bytes while its String char count is only 120000.
        // The content is pseudo-random across the two-byte UTF-8 range so it does not
        // compress, keeping the compression-ratio guard out of the way and isolating
        // the cumulative uncompressed-size guard. Together with the 40000-byte ascii
        // second.sapl the byte-accurate total is 280000 (> the 260000 cap, so parsing
        // must be rejected), while a char-based total would be only 160000 and would
        // wrongly accept the bundle.
        val firstEntry  = pseudoRandomTwoByteUtf8(120_000);
        val secondEntry = "X".repeat(40_000);
        val baos        = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            zos.putNextEntry(new ZipEntry("first.sapl"));
            zos.write(firstEntry.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("second.sapl"));
            zos.write(secondEntry.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        val bundleBytes = baos.toByteArray();

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy, 260_000L))
                .isInstanceOf(PDPConfigurationException.class);
    }

    private static String pseudoRandomTwoByteUtf8(int charCount) {
        val random  = new Random(7L);
        val builder = new StringBuilder(charCount);
        for (int i = 0; i < charCount; i++) {
            builder.append((char) (0x00A1 + random.nextInt(0x07FF - 0x00A1)));
        }
        return builder.toString();
    }

    @Test
    @DisplayName("when bundle has entry with long name then throws exception")
    void whenBundleHasEntryWithLongNameThenThrowsException() throws IOException {
        val longName    = "a".repeat(256) + ".sapl";
        val bundleBytes = createBundleWithEntryAndConfig(longName, "policy \"test\" permit true;");

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("when bundle contains only pdp json then returns empty documents")
    void whenBundleContainsOnlyPdpJsonThenReturnsEmptyDocuments() throws IOException {
        val pdpJsonBundle = manifestedBundle(Map.of("pdp.json", """
                {"algorithm":{"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"ABSTAIN"}}
                """));

        val pdpJsonConfig = BundleParser.parse(pdpJsonBundle, TEST_PDP_ID, developmentPolicy);

        assertThat(pdpJsonConfig.saplDocuments()).isEmpty();
        assertThat(pdpJsonConfig.combiningAlgorithm()).isEqualTo(DENY_OVERRIDES);
    }

    @Test
    @DisplayName("a bundle with a Windows-style nested path is rejected")
    void whenBundleHasWindowsStylePathsThenRejected() throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            zos.putNextEntry(new ZipEntry("windows\\style\\path.sapl"));
            zos.write("policy \"test\" permit true;".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        val bundleBytes = baos.toByteArray();

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("when parsing non existent file then throws exception")
    void whenParsingNonExistentFileThenThrowsException() {
        val nonExistentPath = tempDir.resolve("non-existent.saplbundle");

        assertThatThrownBy(() -> BundleParser.parse(nonExistentPath, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class).hasMessage(BundleParser.ERROR_FAILED_TO_READ_BUNDLE);
    }

    @Test
    @DisplayName("Arbitrary bytes are rejected as an invalid archive")
    void whenInputIsNotAnArchiveThenRejectItBeforeReadingManifest() {
        val invalidData = "This is not a ZIP file".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> BundleParser.parse(invalidData, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_FAILED_TO_PARSE_BUNDLE.formatted(BundleParser.SOURCE_BYTE_ARRAY));
    }

    @Test
    @DisplayName("a non-.sapl file at the bundle root is rejected")
    void whenBundleContainsNonSaplRootFileThenRejected() throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            zos.putNextEntry(new ZipEntry("policy.sapl"));
            zos.write("policy \"test\" permit true;".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("readme.txt"));
            zos.write("This is a readme".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        val bundleBytes = baos.toByteArray();

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("a file inside a subdirectory is rejected")
    void whenBundleContainsSubdirectoryFileThenRejected() throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            zos.putNextEntry(new ZipEntry("nested/policy.sapl"));
            zos.write("policy \"test\" permit true;".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        val bundleBytes = baos.toByteArray();

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("Omitting requiredExtensions from pdp.json leaves no required extensions")
    void whenRequiredExtensionsAreAbsentThenTheSetIsEmpty() throws IOException {
        val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON));

        val config = BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy);

        assertThat(config.requiredExtensions()).isEmpty();
    }

    @Test
    @DisplayName("a bundle mixing sealed and plaintext secrets files is rejected")
    void whenBundleMixesSealingThenRejected() throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);
            zos.putNextEntry(new ZipEntry("secrets.sealed.json"));
            zos.write("""
                    { "apiKey": "ENC[ciphertext]" }""".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("ext-upstreams-secrets.json"));
            zos.write("""
                    { "apiKey": "cleartext" }""".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        val bundleBytes = baos.toByteArray();

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class).hasMessage(BundleParser.ERROR_MIXED_SEALING_IN_BUNDLE);
    }

    @Test
    @DisplayName("a sealed-named entry with plaintext content is rejected")
    void whenSealedNamedEntryHasPlaintextThenRejected() throws IOException {
        val bundleBytes = createBundleWithEntryAndConfig("secrets.sealed.json", """
                { "apiKey": "cleartext" }""");

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class)
                .hasMessage(BundleParser.ERROR_SEALED_CONTENT_NOT_SEALED.formatted("secrets.sealed.json"));
    }

    @Test
    @DisplayName("a bundle's secrets file is loaded into the PDP data")
    void whenBundleHasSecretsFileThenLoaded() throws IOException {
        val recipient   = SecretSealing.generateRecipientKey("recipient-key");
        val sealed      = SecretSealing.seal(recipient.toPublicJWK(), "\"secret\"");
        val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "secrets.sealed.json", """
                { "apiKey": "ENC[%s]" }""".formatted(sealed)), "recipient-key");

        val config = BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy);

        assertThat(config.data().secrets().expose()).containsKey("apiKey");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "{\"route\":", "{\"limit\":1E-1001}" })
    @DisplayName("a bundle with an extension file without a JSON value is rejected")
    void whenExtensionHoldsNoValueThenBundleIsRejected(String content) throws IOException {
        val bundleBytes = manifestedBundle(Map.of("pdp.json", DEFAULT_PDP_JSON, "ext-upstreams.json", content));

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("a required extension without any payload is rejected at parse time")
    void whenRequiredExtensionMissingPayloadThenRejected() throws IOException {
        val bundleBytes = manifestedBundle(Map.of("pdp.json", """
                {"requiredExtensions": ["upstreams"]}"""));

        assertThatThrownBy(() -> BundleParser.parse(bundleBytes, TEST_PDP_ID, developmentPolicy))
                .isInstanceOf(PDPConfigurationException.class);
    }

    private static byte[] manifestedBundle(Map<String, String> files) throws IOException {
        return manifestedBundle(files, null);
    }

    private static byte[] manifestedBundle(Map<String, String> files, String sealingRecipient) throws IOException {
        val hashes = new TreeMap<String, String>();
        for (val entry : files.entrySet()) {
            hashes.put(entry.getKey(), BundleManifest.computeHash(entry.getValue()));
        }
        val manifest = BundleManifest.builder().configurationId(TEST_CONFIG_ID)
                .attribution(BundleManifest.attributionOfText("bundle-parser-tests")).audience(sealingRecipient)
                .files(hashes).buildUnsigned();

        val allEntries = new LinkedHashMap<String, String>(files);
        allEntries.put(BundleManifest.MANIFEST_FILENAME, manifest.toJson());
        return rawZip(allEntries);
    }

    private static byte[] rawZip(Map<String, String> entries) throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            for (val entry : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(entry.getKey()));
                zos.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private void addPdpJsonEntry(ZipOutputStream zos) throws IOException {
        zos.putNextEntry(new ZipEntry("pdp.json"));
        zos.write(DEFAULT_PDP_JSON.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private byte[] createBundleWithNestedDirectory() throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            zos.putNextEntry(new ZipEntry("root.sapl"));
            zos.write("policy \"root\" permit true;".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("subdir/"));
            zos.closeEntry();

            zos.putNextEntry(new ZipEntry("subdir/nested.sapl"));
            zos.write("policy \"nested\" deny true;".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private byte[] createBundleWithEntryAndConfig(String entryName, String content) throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private byte[] createBundleWithManyEntries(int count) throws IOException {
        val baos = new ByteArrayOutputStream();
        try (val zos = new ZipOutputStream(baos)) {
            addPdpJsonEntry(zos);

            for (int i = 0; i < count; i++) {
                zos.putNextEntry(new ZipEntry("policy" + i + ".sapl"));
                zos.write(("policy \"p" + i + "\" permit true;").getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

}
