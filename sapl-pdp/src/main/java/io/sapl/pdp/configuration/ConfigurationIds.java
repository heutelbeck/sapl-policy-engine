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

import static io.sapl.pdp.configuration.PDPConfigurationWriter.filesOf;
import static java.nio.ByteBuffer.allocate;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.security.MessageDigest.getInstance;
import static java.util.Base64.getEncoder;
import static java.util.HexFormat.of;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import io.sapl.api.pdp.configuration.PDPConfiguration;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * The single content-derivation function for configuration ids and the id
 * validity rule shared by the bundle builder, the bundle manifest, and the
 * command line tooling.
 * <p>
 * A derived id has the form {@code <label>@<hash16>}, where the hash is the
 * 16-hex-character prefix of a SHA-256 digest over the name-sorted,
 * length-prefixed pairs of relative file name and manifest hash text.
 * The label identifies the source and does not enter the digest.
 * </p>
 * <p>
 * A valid configuration id is 1 to {@value #MAX_CONFIGURATION_ID_LENGTH}
 * printable ASCII characters without whitespace and without the separators
 * {@code /} and {@code \}.
 * </p>
 */
@UtilityClass
public class ConfigurationIds {

    /** Maximum length of a configuration id in characters. */
    public static final int MAX_CONFIGURATION_ID_LENGTH = 256;

    /** Human-readable statement of the configuration id validity rule. */
    public static final String VALIDITY_RULE = "A configuration id must be 1 to " + MAX_CONFIGURATION_ID_LENGTH
            + " printable ASCII characters without whitespace, '/' or '\\'.";

    private static final String HASH_ALGORITHM    = "SHA-256";
    private static final int    HASH_PREFIX_CHARS = 16;

    static final String ERROR_CONFIGURATION_ID_INVALID     = "Configuration id '%s' is invalid. " + VALIDITY_RULE;
    static final String ERROR_HASH_ALGORITHM_NOT_AVAILABLE = "%s not available.";

    /**
     * Derives the id of the files representing an embedded configuration.
     *
     * @param configuration the configuration before unsealing
     * @return the derived id with the label {@code embedded}
     * @throws IllegalStateException if SHA-256 is unavailable
     */
    public static String deriveEmbedded(PDPConfiguration configuration) {
        return deriveFromFiles("embedded", filesOf(configuration));
    }

    /**
     * Computes a file hash in the format used by the bundle manifest.
     *
     * @param content the file bytes
     * @return the SHA-256 digest in padded Base64 with the prefix {@code sha256:}
     * @throws IllegalStateException if SHA-256 is unavailable
     */
    public static String fileHash(byte[] content) {
        return "sha256:" + getEncoder().encodeToString(sha256().digest(content));
    }

    /**
     * Derives a configuration id of the form {@code <label>@<hash16>} from the
     * file hashes of a configuration.
     *
     * @param label a short source label, for example {@code bundle} or
     * {@code dir:policies}
     * @param namedContents relative file names to UTF-8 bytes of manifest hash texts
     * @return the derived configuration id
     * @throws IllegalStateException if SHA-256 is unavailable
     */
    public static String derive(String label, Map<String, byte[]> namedContents) {
        return label + "@" + contentHash16(namedContents);
    }

    /**
     * Computes the 16-hex-character content hash over the name-sorted,
     * length-prefixed pairs of file name and hash text.
     *
     * @param namedContents relative file names to UTF-8 bytes of manifest hash texts
     * @return the first 16 lowercase hex characters of the SHA-256 digest
     * @throws IllegalStateException if SHA-256 is unavailable
     */
    public static String contentHash16(Map<String, byte[]> namedContents) {
        val sorted = new TreeMap<>(namedContents);
        val digest = sha256();
        for (val entry : sorted.entrySet()) {
            val nameBytes = entry.getKey().getBytes(UTF_8);
            digest.update(lengthPrefix(nameBytes.length));
            digest.update(nameBytes);
            digest.update(lengthPrefix(entry.getValue().length));
            digest.update(entry.getValue());
        }
        return of().formatHex(digest.digest()).substring(0, HASH_PREFIX_CHARS);
    }

    /**
     * Checks whether a configuration id is valid: 1 to 256 printable ASCII
     * characters without whitespace, {@code /} or {@code \}.
     *
     * @param configurationId the id to check
     * @return true if the id is valid
     */
    public static boolean isValid(String configurationId) {
        if (configurationId == null || configurationId.isEmpty()
                || configurationId.length() > MAX_CONFIGURATION_ID_LENGTH) {
            return false;
        }
        for (var i = 0; i < configurationId.length(); i++) {
            val character = configurationId.charAt(i);
            if (character < 0x21 || character > 0x7E || character == '/' || character == '\\') {
                return false;
            }
        }
        return true;
    }

    /**
     * Validates a configuration id, failing fast on invalid input.
     *
     * @param configurationId the id to validate
     * @throws IllegalArgumentException if the id is invalid
     */
    public static void requireValid(String configurationId) {
        if (!isValid(configurationId)) {
            throw new IllegalArgumentException(ERROR_CONFIGURATION_ID_INVALID.formatted(configurationId));
        }
    }

    static String deriveFromFiles(String label, Map<String, String> files) {
        val hashes = new HashMap<String, byte[]>();
        files.forEach((name, content) -> hashes.put(name, fileHash(content.getBytes(UTF_8)).getBytes(UTF_8)));
        return derive(label, hashes);
    }

    private static byte[] lengthPrefix(long length) {
        return allocate(Long.BYTES).putLong(length).array();
    }

    private static MessageDigest sha256() {
        try {
            return getInstance(HASH_ALGORITHM);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(ERROR_HASH_ALGORITHM_NOT_AVAILABLE.formatted(HASH_ALGORITHM), e);
        }
    }
}
