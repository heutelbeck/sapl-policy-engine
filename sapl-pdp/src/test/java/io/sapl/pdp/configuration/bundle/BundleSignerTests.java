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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.security.*;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.val;

@DisplayName("BundleSigner")
class BundleSignerTests {

    private static final Instant REFERENCE = Instant.parse("2025-01-01T00:00:00Z");

    private static PrivateKey cultPrivate;
    private static PublicKey  cultPublic;

    private static PrivateKey rsaPrivate;
    private static PublicKey  rsaPublic;

    @BeforeAll
    static void setupKeys() throws NoSuchAlgorithmException {
        val ed25519Generator = KeyPairGenerator.getInstance("Ed25519");
        val cultKeyPair      = ed25519Generator.generateKeyPair();
        cultPrivate = cultKeyPair.getPrivate();
        cultPublic  = cultKeyPair.getPublic();

        val rsaGenerator = KeyPairGenerator.getInstance("RSA");
        rsaGenerator.initialize(2048);
        val rsaKeyPair = rsaGenerator.generateKeyPair();
        rsaPrivate = rsaKeyPair.getPrivate();
        rsaPublic  = rsaKeyPair.getPublic();
    }

    @Test
    @DisplayName("when signing with valid key then manifest contains signature")
    void whenSigningWithValidKeyThenManifestContainsSignature() {
        val unsigned = unsignedManifest(createTestFiles());

        val manifest = BundleSigner.sign(unsigned, cultPrivate, "necronomicon-key");

        assertThat(manifest.signature()).isNotNull().satisfies(sig -> {
            assertThat(sig.algorithm()).isEqualTo("Ed25519");
            assertThat(sig.keyId()).isEqualTo("necronomicon-key");
            assertThat(sig.value()).isNotBlank();
        });
    }

    @Test
    @DisplayName("when signing with null private key then throws exception")
    void whenSigningWithNullPrivateKeyThenThrowsException() {
        val unsigned = unsignedManifest(createTestFiles());

        assertThatThrownBy(() -> BundleSigner.sign(unsigned, null, "forbidden-key"))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_PRIVATE_KEY_NULL);
    }

    @Test
    @DisplayName("when signing with non ed25519 key then throws exception")
    void whenSigningWithNonEd25519KeyThenThrowsException() {
        val unsigned = unsignedManifest(createTestFiles());

        assertThatThrownBy(() -> BundleSigner.sign(unsigned, rsaPrivate, "wrong-algorithm-key"))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_PRIVATE_KEY_MUST_BE_ED25519.formatted(rsaPrivate.getAlgorithm()));
    }

    @Test
    @DisplayName("when verifying valid signature then no exception thrown")
    void whenVerifyingValidSignatureThenNoExceptionThrown() {
        val files    = createTestFiles();
        val manifest = BundleSigner.sign(unsignedManifest(files), cultPrivate, "miskatonic-key");

        BundleSigner.verify(manifest, files, cultPublic);
    }

    @Test
    @DisplayName("signature round-trip covers audience and attribution metadata")
    void whenSigningManifestWithAudienceAndAttributionThenVerifiesAndTamperingIsDetected() {
        val files    = createTestFiles();
        val unsigned = BundleManifest.builder().created(REFERENCE).configurationId("release-77")
                .attribution(BundleManifest.parseAttributionJson("{\"publisher\":\"arkham\",\"build\":42}"))
                .audience("recipient-key-2024").files(hashesOf(files)).buildUnsigned();
        val manifest = BundleSigner.sign(unsigned, cultPrivate, "metadata-key");

        BundleSigner.verify(manifest, files, cultPublic);

        val tamperedAttribution = new BundleManifest(manifest.version(), manifest.hashAlgorithm(), manifest.created(),
                manifest.configurationId(), BundleManifest.attributionOfText("mallory"), manifest.audience(),
                manifest.files(), manifest.signature());
        assertThatThrownBy(() -> BundleSigner.verifySignatureOnly(tamperedAttribution, cultPublic))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_SIGNATURE_DOES_NOT_MATCH);

        val tamperedAudience = new BundleManifest(manifest.version(), manifest.hashAlgorithm(), manifest.created(),
                manifest.configurationId(), manifest.attribution(), new BundleManifest.Audience("mallory-key"),
                manifest.files(), manifest.signature());
        assertThatThrownBy(() -> BundleSigner.verifySignatureOnly(tamperedAudience, cultPublic))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_SIGNATURE_DOES_NOT_MATCH);
    }

    @Test
    @DisplayName("when verifying with wrong public key then throws exception")
    void whenVerifyingWithWrongPublicKeyThenThrowsException() {
        val files          = createTestFiles();
        val manifest       = BundleSigner.sign(unsignedManifest(files), cultPrivate, "arkham-key");
        val wrongKeyPair   = generateEd25519KeyPair();
        val wrongPublicKey = wrongKeyPair.getPublic();
        assertThatThrownBy(() -> BundleSigner.verify(manifest, files, wrongPublicKey))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_SIGNATURE_DOES_NOT_MATCH);
    }

    @Test
    @DisplayName("when verifying with null public key then throws exception")
    void whenVerifyingWithNullPublicKeyThenThrowsException() {
        val files    = createTestFiles();
        val manifest = BundleSigner.sign(unsignedManifest(files), cultPrivate, "innsmouth-key");

        assertThatThrownBy(() -> BundleSigner.verify(manifest, files, null))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_PUBLIC_KEY_NULL);
    }

    @Test
    @DisplayName("when verifying with rsa public key then throws exception")
    void whenVerifyingWithRsaPublicKeyThenThrowsException() {
        val files    = createTestFiles();
        val manifest = BundleSigner.sign(unsignedManifest(files), cultPrivate, "dagon-key");

        assertThatThrownBy(() -> BundleSigner.verify(manifest, files, rsaPublic))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_PUBLIC_KEY_MUST_BE_ED25519.formatted(rsaPublic.getAlgorithm()));
    }

    @Test
    @DisplayName("when verifying with tampered file then throws exception")
    void whenVerifyingWithTamperedFileThenThrowsException() {
        val originalFiles = createTestFiles();
        val manifest      = BundleSigner.sign(unsignedManifest(originalFiles), cultPrivate, "cthulhu-key");

        val tamperedFiles = new TreeMap<>(originalFiles);
        tamperedFiles.put("ritual.sapl", "policy \"corrupted\" deny true");

        assertThatThrownBy(() -> BundleSigner.verify(manifest, tamperedFiles, cultPublic))
                .isInstanceOf(BundleSignatureException.class);
    }

    @Test
    @DisplayName("when verifying with missing file then throws exception")
    void whenVerifyingWithMissingFileThenThrowsException() {
        val originalFiles = createTestFiles();
        val manifest      = BundleSigner.sign(unsignedManifest(originalFiles), cultPrivate, "yog-sothoth-key");

        val incompleteFiles = new TreeMap<>(originalFiles);
        incompleteFiles.remove("ritual.sapl");

        assertThatThrownBy(() -> BundleSigner.verify(manifest, incompleteFiles, cultPublic))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_MISSING_FILE_IN_BUNDLE.formatted("ritual.sapl"));
    }

    @Test
    @DisplayName("when verifying with extra file then throws exception")
    void whenVerifyingWithExtraFileThenThrowsException() {
        val originalFiles = createTestFiles();
        val manifest      = BundleSigner.sign(unsignedManifest(originalFiles), cultPrivate, "shub-niggurath-key");

        val expandedFiles = new TreeMap<>(originalFiles);
        expandedFiles.put("forbidden-rite.sapl", "policy \"forbidden\" deny true");

        assertThatThrownBy(() -> BundleSigner.verify(manifest, expandedFiles, cultPublic))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_UNEXPECTED_FILE_IN_BUNDLE.formatted("forbidden-rite.sapl"));
    }

    @Test
    @DisplayName("when verifying signature only then does not check file integrity")
    void whenVerifyingSignatureOnlyThenDoesNotCheckFileIntegrity() {
        val manifest = BundleSigner.sign(unsignedManifest(createTestFiles()), cultPrivate, "quick-check-key");

        BundleSigner.verifySignatureOnly(manifest, cultPublic);
    }

    @Test
    @DisplayName("when checking if manifest is signed then returns correctly")
    void whenCheckingIfManifestIsSignedThenReturnsCorrectly() {
        val signedManifest = BundleSigner.sign(unsignedManifest(createTestFiles()), cultPrivate, "signed-key");

        assertThat(BundleSigner.isSigned(signedManifest)).isTrue();
        assertThat(BundleSigner.isSigned(null)).isFalse();
        assertThat(BundleSigner.isSigned(signedManifest.withoutSignature())).isFalse();
    }

    @Test
    @DisplayName("when verifying null manifest then throws exception")
    void whenVerifyingNullManifestThenThrowsException() {
        val variables = Map.<String, String>of();
        assertThatThrownBy(() -> BundleSigner.verify(null, variables, cultPublic))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_MANIFEST_IS_NULL);
    }

    @Test
    @DisplayName("when verifying unsigned manifest then throws exception")
    void whenVerifyingUnsignedManifestThenThrowsException() {
        val files            = createTestFiles();
        val signedManifest   = BundleSigner.sign(unsignedManifest(files), cultPrivate, "test-key");
        val unsignedManifest = signedManifest.withoutSignature();
        assertThatThrownBy(() -> BundleSigner.verify(unsignedManifest, files, cultPublic))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_MANIFEST_IS_NOT_SIGNED);
    }

    @Test
    @DisplayName("when verifying with empty file list then throws exception")
    void whenVerifyingWithEmptyFileListThenThrowsException() {
        val signedManifest = BundleSigner.sign(unsignedManifest(createTestFiles()), cultPrivate, "test-key");
        val emptyManifest  = manifestOf(Map.of(), signedManifest.signature());
        val variables      = Map.<String, String>of();
        assertThatThrownBy(() -> BundleSigner.verify(emptyManifest, variables, cultPublic))
                .isInstanceOf(BundleSignatureException.class).hasMessage(BundleSigner.ERROR_MANIFEST_NO_FILE_ENTRIES);
    }

    @Test
    @DisplayName("when verifying with invalid base64 signature then throws exception")
    void whenVerifyingWithInvalidBase64SignatureThenThrowsException() {
        val invalidSig  = new BundleManifest.Signature("Ed25519", "bad-key", "not-valid-base64!!!");
        val badManifest = manifestOf(Map.of("test.sapl", BundleManifest.computeHash("test")), invalidSig);
        val variables   = Map.of("test.sapl", "test");
        assertThatThrownBy(() -> BundleSigner.verify(badManifest, variables, cultPublic))
                .isInstanceOf(BundleSignatureException.class);
    }

    @Test
    @DisplayName("when verifying with wrong algorithm then throws exception")
    void whenVerifyingWithWrongAlgorithmThenThrowsException() {
        val wrongAlgSig = new BundleManifest.Signature("RSA", "wrong-alg-key", "abc123");
        val badManifest = manifestOf(Map.of("test.sapl", BundleManifest.computeHash("test")), wrongAlgSig);
        val variables   = Map.of("test.sapl", "test");
        assertThatThrownBy(() -> BundleSigner.verify(badManifest, variables, cultPublic))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_UNSUPPORTED_SIGNATURE_ALGORITHM.formatted("RSA"));
    }

    @Test
    @DisplayName("when verifying with unsupported hash algorithm then throws exception")
    void whenVerifyingWithUnsupportedHashAlgorithmThenThrowsException() {
        val sig         = new BundleManifest.Signature("Ed25519", "hash-alg-key", "abc123");
        val badManifest = new BundleManifest(version(), "SHA-1", REFERENCE, "test-config",
                BundleManifest.attributionOfText("bundle-signer-tests"), null,
                Map.of("test.sapl", BundleManifest.computeHash("test")), sig);
        val variables   = Map.of("test.sapl", "test");
        assertThatThrownBy(() -> BundleSigner.verify(badManifest, variables, cultPublic))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_UNSUPPORTED_HASH_ALGORITHM.formatted("SHA-1"));
    }

    @MethodSource("emptySignatureValueCases")
    @ParameterizedTest(name = "[{index}] {0}")
    @DisplayName("when verifying with empty signature value then throws exception")
    void whenVerifyingWithEmptySignatureValueThenThrowsException(String signatureValue) {
        val emptySig    = new BundleManifest.Signature("Ed25519", "empty-sig-key", signatureValue);
        val badManifest = manifestOf(Map.of("test.sapl", BundleManifest.computeHash("test")), emptySig);
        val variables   = Map.of("test.sapl", "test");
        assertThatThrownBy(() -> BundleSigner.verify(badManifest, variables, cultPublic))
                .isInstanceOf(BundleSignatureException.class)
                .hasMessage(BundleSigner.ERROR_MANIFEST_SIGNATURE_VALUE_EMPTY);
    }

    static Stream<Arguments> emptySignatureValueCases() {
        return Stream.of(arguments((String) null), arguments(""), arguments("   "));
    }

    private static BundleManifest unsignedManifest(Map<String, String> files) {
        return BundleManifest.builder().created(REFERENCE).configurationId("test-config")
                .attribution(BundleManifest.attributionOfText("bundle-signer-tests")).files(hashesOf(files))
                .buildUnsigned();
    }

    private static BundleManifest manifestOf(Map<String, String> fileHashes, BundleManifest.Signature signature) {
        return new BundleManifest(version(), BundleManifest.HASH_ALGORITHM, REFERENCE, "test-config",
                BundleManifest.attributionOfText("bundle-signer-tests"), null, fileHashes, signature);
    }

    private static Map<String, String> hashesOf(Map<String, String> files) {
        val hashes = new TreeMap<String, String>();
        for (val entry : files.entrySet()) {
            hashes.put(entry.getKey(), BundleManifest.computeHash(entry.getValue()));
        }
        return hashes;
    }

    private Map<String, String> createTestFiles() {
        val files = new TreeMap<String, String>();
        files.put("pdp.json",
                """
                        { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" } }
                        """);
        files.put("ritual.sapl", """
                policy "elder-ritual"
                permit subject.cultRank == "elder"
                action.type == "summon"
                """);
        files.put("access-control.sapl", """
                policy "arkham-library"
                deny subject.sanity < 30
                """);
        return files;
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
