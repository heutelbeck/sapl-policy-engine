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
package io.sapl.node.cli.support;

import static io.sapl.node.cli.support.PolicySourceResolver.SourceKind.BUNDLE_DIRECTORY;
import static io.sapl.node.cli.support.PolicySourceResolver.SourceKind.DIRECTORY;
import static io.sapl.node.cli.support.PolicySourceResolver.SourceKind.SINGLE_BUNDLE;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import io.sapl.node.cli.commands.BundleCommand;
import io.sapl.node.cli.options.BundleVerificationOptions;
import io.sapl.node.cli.options.PolicySourceOptions;
import lombok.val;

@DisplayName("policy source resolver")
class PolicySourceResolverTests {

    @Nested
    @DisplayName("directory source")
    class DirectorySourceTests {

        @Test
        @DisplayName("existing directory resolves to DIRECTORY kind with absolute path")
        void whenExistingDirectoryThenResolvesToDirectory(@TempDir Path tempDir) {
            val result = PolicySourceResolver.resolve(policySourceWithDir(tempDir), null, null, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(DIRECTORY);
                assertThat(r.path()).isEqualTo(tempDir.toAbsolutePath());
                assertThat(r.publicKey()).isNull();
                assertThat(r.allowUnsigned()).isFalse();
            });
        }

        @Test
        @DisplayName("non-existent directory returns null with error message")
        void whenNonExistentDirectoryThenReturnsNullWithError() {
            val err     = new StringWriter();
            val missing = Path.of("nonexistent", "path");
            val result  = PolicySourceResolver.resolve(policySourceWithDir(missing), null, null, new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_DIRECTORY_NOT_FOUND.formatted(missing));
        }

    }

    @Nested
    @DisplayName("bundle source")
    class BundleSourceTests {

        @Test
        @DisplayName("non-existent bundle file returns null with error message")
        void whenNonExistentBundleThenReturnsNullWithError() {
            val err     = new StringWriter();
            val missing = Path.of("nonexistent", "file.saplbundle");
            val result  = PolicySourceResolver.resolve(policySourceWithBundle(missing), null, null,
                    new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(BundleCommand.ERROR_BUNDLE_NOT_FOUND.formatted(missing));
        }

        @Test
        @DisplayName("single bundle with --no-verify resolves to SINGLE_BUNDLE kind unsigned, keyed on the file itself")
        void whenBundleWithNoVerifyThenResolvesUnsigned(@TempDir Path tempDir) throws IOException {
            val bundle = createFile(tempDir, "test.saplbundle");
            val result = PolicySourceResolver.resolve(policySourceWithBundle(bundle), bundleVerificationNoVerify(),
                    null, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(SINGLE_BUNDLE);
                assertThat(r.path()).isEqualTo(bundle.toAbsolutePath());
                assertThat(r.publicKey()).isNull();
                assertThat(r.allowUnsigned()).isTrue();
            });
        }

        @Test
        @DisplayName("single bundle with a valid public key resolves with the loaded key")
        void whenBundleWithPublicKeyThenResolvesWithKey(@TempDir Path tempDir) throws Exception {
            val bundle = createFile(tempDir, "test.saplbundle");
            val key    = createPublicKey(tempDir, "key.pem");
            val result = PolicySourceResolver.resolve(policySourceWithBundle(bundle), bundleVerificationWithKey(key),
                    null, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(SINGLE_BUNDLE);
                assertThat(r.path()).isEqualTo(bundle.toAbsolutePath());
                assertThat(r.publicKey()).isNotNull();
                assertThat(r.allowUnsigned()).isFalse();
            });
        }

        @Test
        @DisplayName("single bundle with a malformed public key returns null with error")
        void whenBundleWithInvalidPublicKeyThenReturnsNullWithError(@TempDir Path tempDir) throws IOException {
            val err    = new StringWriter();
            val bundle = createFile(tempDir, "test.saplbundle");
            val key    = createFile(tempDir, "key.pem");
            val result = PolicySourceResolver.resolve(policySourceWithBundle(bundle), bundleVerificationWithKey(key),
                    null, new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_PUBLIC_KEY_INVALID.formatted(key));
        }

        @Test
        @DisplayName("single bundle with non-existent public key returns null with error")
        void whenBundleWithMissingPublicKeyThenReturnsNullWithError(@TempDir Path tempDir) throws IOException {
            val err    = new StringWriter();
            val bundle = createFile(tempDir, "test.saplbundle");
            val key    = Path.of("nonexistent", "key.pem");
            val result = PolicySourceResolver.resolve(policySourceWithBundle(bundle), bundleVerificationWithKey(key),
                    null, new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_PUBLIC_KEY_NOT_FOUND.formatted(key));
        }

        @Test
        @DisplayName("single bundle with default key in sapl home resolves with the default key")
        void whenBundleWithDefaultKeyThenResolvesWithDefaultKey(@TempDir Path tempDir) throws Exception {
            val bundle = createFile(tempDir, "test.saplbundle");
            createPublicKey(tempDir, "public-key.pem");
            val result = PolicySourceResolver.resolve(policySourceWithBundle(bundle), null, tempDir, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(SINGLE_BUNDLE);
                assertThat(r.publicKey()).isNotNull();
                assertThat(r.allowUnsigned()).isFalse();
            });
        }

        @Test
        @DisplayName("single bundle without verification and no default key returns null with error")
        void whenBundleWithoutVerificationThenReturnsNullWithError(@TempDir Path tempDir) throws IOException {
            val err    = new StringWriter();
            val bundle = createFile(tempDir, "test.saplbundle");
            val result = PolicySourceResolver.resolve(policySourceWithBundle(bundle), null, tempDir,
                    new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_BUNDLE_VERIFICATION_REQUIRED);
        }

        @Test
        @DisplayName("single bundle with empty verification options and non-existent sapl home returns null with error")
        void whenBundleWithEmptyVerificationAndNoSaplHomeThenReturnsNullWithError(@TempDir Path tempDir)
                throws IOException {
            val err          = new StringWriter();
            val bundle       = createFile(tempDir, "test.saplbundle");
            val verification = new BundleVerificationOptions();
            val result       = PolicySourceResolver.resolve(policySourceWithBundle(bundle), verification,
                    Path.of("nonexistent", "sapl-home"), new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_BUNDLE_VERIFICATION_REQUIRED);
        }

    }

    @Nested
    @DisplayName("auto-detection")
    class AutoDetectionTests {

        private Path unreadableSaplHome;

        @AfterEach
        void restorePermissions() throws IOException {
            if (unreadableSaplHome != null && Files.isDirectory(unreadableSaplHome)) {
                Files.setPosixFilePermissions(unreadableSaplHome, PosixFilePermissions.fromString("rwx------"));
            }
        }

        @Test
        @DisplayName("non-existent sapl home returns null with error")
        void whenSaplHomeNotFoundThenReturnsNullWithError() {
            val err    = new StringWriter();
            val result = PolicySourceResolver.resolve(null, null, Path.of("nonexistent", "sapl-home"),
                    new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_SAPL_HOME_NOT_FOUND);
        }

        @Test
        @DisplayName("sapl home with .sapl files resolves to DIRECTORY kind")
        void whenSaplHomeWithSaplFilesThenResolvesToDirectory(@TempDir Path saplHome) throws IOException {
            createFile(saplHome, "policy.sapl");
            val result = PolicySourceResolver.resolve(null, null, saplHome, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(DIRECTORY);
                assertThat(r.path()).isEqualTo(saplHome.toAbsolutePath());
            });
        }

        @Test
        @DisplayName("sapl home with .saplbundle and --no-verify resolves to BUNDLE_DIRECTORY kind")
        void whenSaplHomeWithBundleAndNoVerifyThenResolvesToBundleDirectory(@TempDir Path saplHome) throws IOException {
            createFile(saplHome, "policies.saplbundle");
            val result = PolicySourceResolver.resolve(null, bundleVerificationNoVerify(), saplHome, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(BUNDLE_DIRECTORY);
                assertThat(r.path()).isEqualTo(saplHome.toAbsolutePath());
                assertThat(r.allowUnsigned()).isTrue();
            });
        }

        @Test
        @DisplayName("sapl home with .saplbundle and default key resolves to BUNDLE_DIRECTORY with the key")
        void whenSaplHomeWithBundleAndDefaultKeyThenResolvesWithKey(@TempDir Path saplHome) throws Exception {
            createFile(saplHome, "policies.saplbundle");
            createPublicKey(saplHome, "public-key.pem");
            val result = PolicySourceResolver.resolve(null, null, saplHome, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(BUNDLE_DIRECTORY);
                assertThat(r.publicKey()).isNotNull();
            });
        }

        @Test
        @DisplayName("sapl home with both .sapl and .saplbundle files returns null with error")
        void whenSaplHomeWithBothTypesThenReturnsNullWithError(@TempDir Path saplHome) throws IOException {
            createFile(saplHome, "policy.sapl");
            createFile(saplHome, "policies.saplbundle");
            val err    = new StringWriter();
            val result = PolicySourceResolver.resolve(null, null, saplHome, new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_BOTH_POLICY_TYPES_FOUND.formatted(saplHome));
        }

        @Test
        @DisplayName("empty sapl home returns null with error")
        void whenSaplHomeEmptyThenReturnsNullWithError(@TempDir Path saplHome) {
            val err    = new StringWriter();
            val result = PolicySourceResolver.resolve(null, null, saplHome, new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).contains(PolicySourceResolver.ERROR_NO_POLICIES_FOUND);
        }

        @Test
        @EnabledOnOs(OS.LINUX)
        @DisplayName("existing sapl home whose contents cannot be listed reports a listing failure with cause, not a missing-directory error")
        void whenSaplHomeListingFailsThenReportsListingFailureWithCause(@TempDir Path tempParent) throws IOException {
            unreadableSaplHome = Files.createDirectory(tempParent.resolve("locked-sapl"),
                    PosixFilePermissions.asFileAttribute(Set.of()));
            val err    = new StringWriter();
            val result = PolicySourceResolver.resolve(null, null, unreadableSaplHome, new PrintWriter(err));
            assertThat(result).isNull();
            assertThat(err.toString()).isNotBlank().doesNotContain(PolicySourceResolver.ERROR_SAPL_HOME_NOT_FOUND);
        }

        @Test
        @DisplayName("policy source with neither dir nor bundle falls through to auto-detection")
        void whenPolicySourceWithoutDirOrBundleThenAutoDetects(@TempDir Path saplHome) throws IOException {
            createFile(saplHome, "policy.sapl");
            val result = PolicySourceResolver.resolve(new PolicySourceOptions(), null, saplHome, discardErr());
            assertThat(result).satisfies(r -> {
                assertThat(r.kind()).isEqualTo(DIRECTORY);
                assertThat(r.path()).isEqualTo(saplHome.toAbsolutePath());
            });
        }

    }

    private static PolicySourceOptions policySourceWithDir(Path dir) {
        val options = new PolicySourceOptions();
        options.dir = dir;
        return options;
    }

    private static PolicySourceOptions policySourceWithBundle(Path bundle) {
        val options = new PolicySourceOptions();
        options.bundle = bundle;
        return options;
    }

    private static BundleVerificationOptions bundleVerificationNoVerify() {
        val options = new BundleVerificationOptions();
        options.noVerify = true;
        return options;
    }

    private static BundleVerificationOptions bundleVerificationWithKey(Path key) {
        val options = new BundleVerificationOptions();
        options.publicKey = key;
        return options;
    }

    private static Path createFile(Path dir, String name) throws IOException {
        val file = dir.resolve(name);
        Files.writeString(file, "dummy");
        return file;
    }

    private static Path createPublicKey(Path dir, String name) throws Exception {
        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        val encoded = Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(keyPair.getPublic().getEncoded());
        val pem     = "-----BEGIN PUBLIC KEY-----\n" + encoded + "\n-----END PUBLIC KEY-----\n";
        val file    = dir.resolve(name);
        Files.writeString(file, pem);
        return file;
    }

    private static PrintWriter discardErr() {
        return new PrintWriter(new StringWriter());
    }

}
