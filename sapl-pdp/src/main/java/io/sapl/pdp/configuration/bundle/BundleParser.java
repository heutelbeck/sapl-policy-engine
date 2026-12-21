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

import static io.sapl.pdp.configuration.ExtensionFiles.SEALED_SECRETS_FILE;
import static io.sapl.pdp.configuration.ExtensionFiles.SECRETS_FILE;
import static io.sapl.pdp.configuration.ExtensionFiles.extensionNameOf;
import static io.sapl.pdp.configuration.ExtensionFiles.extensionSecretsNameOf;
import static io.sapl.pdp.configuration.ExtensionFiles.isExtensionFile;
import static io.sapl.pdp.configuration.ExtensionFiles.isExtensionSecretsFile;
import static io.sapl.pdp.configuration.ExtensionFiles.isSealedExtensionSecretsFile;
import static io.sapl.pdp.configuration.ExtensionFiles.sealedExtensionSecretsNameOf;
import static java.lang.String.format;
import static java.nio.channels.Channels.newInputStream;
import static java.nio.channels.FileChannel.open;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.secrets.ValueSealer;
import org.jspecify.annotations.Nullable;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Parser for SAPL bundle files (.saplbundle).
 * <p>
 * A SAPL bundle is a ZIP archive containing policy documents, a pdp.json
 * configuration file, and a manifest carrying the required configurationId.
 * This parser extracts bundle contents from various input sources while
 * enforcing security constraints.
 * </p>
 * <h2>Security Model</h2>
 * <p>
 * This parser enforces a <b>secure-by-default</b> approach. All parse methods
 * require a {@link BundleSecurityPolicy}
 * that defines how signature verification should be handled.
 * {@link #readArchive(Path)} exposes untrusted files for inspection only.
 * </p>
 * <h2>Bundle Structure</h2>
 *
 * <pre>
 * my-policies.saplbundle (ZIP archive):
 *   .sapl-manifest.json               (required: configurationId, file hashes, optional signature)
 *   pdp.json                          (configuration, never secrets, no configurationId)
 *   secrets.sealed.json               (optional, sealed PDP-level secrets)
 *   access-control.sapl
 *   audit.sapl
 *   ext-upstreams.json                (optional, cleartext extension data)
 *   ext-upstreams-secrets.sealed.json (optional, sealed extension secrets)
 * </pre>
 * <p>
 * Bundle entries must be root-level UTF-8 files. Subdirectories and symbolic links are rejected.
 * Secrets files carry their sealing state in the name. A {@code .sealed.json} name must hold sealed content, and a
 * bundle never mixes
 * sealed and plaintext secrets files. Plaintext secrets files
 * ({@code secrets.json}, {@code ext-<name>-secrets.json}) are accepted for
 * development setups only, gated by the consumer's
 * {@code acceptUnencryptedSecrets} opt-in.
 * </p>
 * <h2>Archive Security</h2>
 * <p>
 * This parser enforces multiple layers of protection against malicious
 * archives:
 * </p>
 * <ul>
 * <li><b>ZIP bomb protection:</b> Limits on uncompressed size (1 GiB),
 * compression ratio (100:1), entry count (1000),
 * and entry name length (255 UTF-16 code units).</li>
 * <li><b>Path traversal prevention:</b> Entries containing "..", or starting
 * with "/" or "\" are rejected.</li>
 * <li><b>Nested archive rejection:</b> Entries ending in .zip, .jar, .war, or
 * .saplbundle are rejected to prevent
 * recursive decompression attacks.</li>
 * </ul>
 * <h2>Signature Verification</h2>
 * <p>
 * Bundles should be cryptographically signed using Ed25519 signatures. When a
 * bundle contains a
 * {@code .sapl-manifest.json} file, its signature is verified to ensure
 * authenticity and integrity:
 * </p>
 * <ul>
 * <li><b>Authenticity:</b> Confirms the bundle was signed by a trusted
 * key.</li>
 * <li><b>Integrity:</b> Verifies no files were added, removed, or
 * modified.</li>
 * </ul>
 * <h2>Usage</h2>
 * <h3>Production (Recommended)</h3>
 *
 * <pre>{@code
 * // Load trusted public key
 * PublicKey trustedKey = loadFromKeyStore();
 *
 * // Create security policy requiring signatures
 * BundleSecurityPolicy policy = BundleSecurityPolicy.builder(trustedKey).build();
 *
 * // Parse bundle with signature verification
 * PDPConfiguration security = BundleParser.parse(bundlePath, "production", policy);
 *
 * }</pre>
 *
 * <h3>Development Only</h3>
 *
 * <pre>{@code
 * // Only for isolated development environments
 * BundleSecurityPolicy policy = BundleSecurityPolicy.builder().disableSignatureVerification().build();
 *
 * PDPConfiguration security = BundleParser.parse(bundlePath, "dev", policy);
 * }</pre>
 *
 * @see BundleBuilder
 * @see BundleSecurityPolicy
 * @see BundleManifest
 */
@UtilityClass
public class BundleParser {

    private static final String PDP_JSON          = "pdp.json";
    private static final String SAPL_EXTENSION    = ".sapl";
    private static final String MANIFEST_FILENAME = BundleManifest.MANIFEST_FILENAME;
    static final String         SOURCE_BYTE_ARRAY = "byte array";
    static final String         SOURCE_STREAM     = "stream";

    private static final Set<String> NESTED_ARCHIVE_EXTENSIONS = Set.of(".zip", ".saplbundle", ".jar", ".war");

    // ZIP bomb protection limits
    private static final long MAX_UNCOMPRESSED_SIZE_BYTES = 1024L * 1024 * 1024;
    static final double       MAX_COMPRESSION_RATIO       = 100.0;
    static final int          MAX_ENTRY_COUNT             = 1000;
    static final int          MAX_ENTRY_NAME_LENGTH       = 255;

    private static final int READ_BUFFER_SIZE = 4096;

    static final String ERROR_COMPRESSED_SIZE_EXCEEDED          = "The bundle exceeds the supplied compressed size of %d bytes.";
    static final String ERROR_COMPRESSION_RATIO_EXCEEDS         = "Compression ratio exceeds %d:1.";
    static final String ERROR_COMPRESSION_RATIO_EXCEEDS_MAXIMUM = "Compression ratio %.1f:1 exceeds maximum %d:1.";
    static final String ERROR_DUPLICATE_ENTRY                   = "The bundle contains more than one entry named '%s'.";
    static final String ERROR_EMPTY_ARCHIVE                     = "The bundle contains no files.";
    static final String ERROR_ENTRY_NAME_CONTAINS_NUL           = "A bundle entry name contains a NUL character.";
    static final String ERROR_ENTRY_NAME_TOO_LONG               = "Entry name too long (>%d).";
    static final String ERROR_FAILED_TO_PARSE_BUNDLE            = "Failed to parse bundle from %s.";
    static final String ERROR_FAILED_TO_READ_BUNDLE             = "Failed to read bundle file.";
    static final String ERROR_MIXED_SEALING_IN_BUNDLE           = "The bundle mixes sealed and plaintext secrets files. Seal all secrets or none.";
    static final String ERROR_NESTED_ARCHIVE_DETECTED           = "Nested archive detected.";
    static final String ERROR_PATH_TRAVERSAL_ATTEMPT            = "ZIP security violation: Path traversal attempt in bundle from %s.";
    static final String ERROR_SEALED_CONTENT_NOT_SEALED         = "Bundle entry '%s' is named sealed but its content is not sealed.";
    static final String ERROR_TOO_MANY_ENTRIES                  = "Too many entries (>%d).";
    static final String ERROR_UNCOMPRESSED_SIZE_EXCEEDS         = "Uncompressed size exceeds %d MB.";
    static final String ERROR_UNEXPECTED_FILE_IN_BUNDLE         = "Unexpected file in bundle from %s: %s. Bundles may only contain pdp.json, the manifest, root-level .sapl files, secrets files, ext-*.json extension files.";
    static final String ERROR_ZIP_BOMB_DETECTED                 = "ZIP bomb detected: %s Source: %s.";

    /**
     * Parses a bundle from a filesystem path with security policy enforcement.
     * <p>
     * The bundle must contain a pdp.json file (which must not carry a
     * {@code configurationId}) and a {@code .sapl-manifest.json} recording the
     * required {@code configurationId}.
     * </p>
     *
     * @param bundlePath
     * the path to the .saplbundle file
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy defining signature verification requirements
     *
     * @return the PDP configuration
     *
     * @throws PDPConfigurationException
     * if parsing fails, pdp.json is missing, or the manifest is missing or invalid
     * @throws BundleSignatureException
     * if signature verification fails or security policy is violated
     */
    public PDPConfiguration parse(Path bundlePath, String pdpId, BundleSecurityPolicy securityPolicy) {
        return toBundleContent(readArchive(bundlePath)).toPDPConfiguration(pdpId, securityPolicy);
    }

    /**
     * Reads the original files for inspection or extraction. Archive and secrets
     * checks apply even when the manifest is absent or unreadable. The files are
     * untrusted. To load a configuration with a security policy, use
     * {@link #parse(Path, String, BundleSecurityPolicy)}.
     *
     * @param bundlePath the archive to read
     * @return a caller-owned map of file names to UTF-8 text, including any manifest
     * @throws PDPConfigurationException if the archive is unreadable, empty or unsafe
     */
    public Map<String, String> readArchive(Path bundlePath) {
        try (val file = open(bundlePath)) {
            return readEntries(newInputStream(file), new BundleDirectory(file), bundlePath.toString(),
                    MAX_UNCOMPRESSED_SIZE_BYTES);
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_READ_BUNDLE, e);
        }
    }

    /**
     * Parses a bundle from an input stream with security policy enforcement.
     * <p>
     * The compression ratio is checked against the number of bytes actually read.
     * </p>
     * <p>
     * The bundle must contain a pdp.json file (which must not carry a
     * {@code configurationId}) and a {@code .sapl-manifest.json} recording the
     * required {@code configurationId}.
     * </p>
     *
     * @param inputStream
     * the input stream containing bundle data
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy defining signature verification requirements
     *
     * @return the PDP configuration
     *
     * @throws PDPConfigurationException
     * if parsing fails, pdp.json is missing, or the manifest is missing or invalid
     * @throws BundleSignatureException
     * if signature verification fails or security policy is violated
     */
    public PDPConfiguration parse(InputStream inputStream, String pdpId, BundleSecurityPolicy securityPolicy) {
        return parse(inputStream, -1, pdpId, securityPolicy);
    }

    /**
     * Parses a bundle from an input stream with known compressed size and security
     * policy enforcement.
     * <p>
     * A nonnegative compressed size bounds the input. The actual stream length
     * determines the compression ratio.
     * </p>
     * <p>
     * The bundle must contain a pdp.json file (which must not carry a
     * {@code configurationId}) and a {@code .sapl-manifest.json} recording the
     * required {@code configurationId}.
     * </p>
     *
     * @param inputStream
     * the input stream containing bundle data
     * @param compressedSize
     * the maximum compressed size in bytes, or a negative value if unknown
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy defining signature verification requirements
     *
     * @return the PDP configuration
     *
     * @throws PDPConfigurationException
     * if parsing fails, pdp.json is missing, or the manifest is missing or invalid
     * @throws BundleSignatureException
     * if signature verification fails or security policy is violated
     */
    public PDPConfiguration parse(InputStream inputStream, long compressedSize, String pdpId,
            BundleSecurityPolicy securityPolicy) {
        try (inputStream) {
            val bounded = compressedSize >= 0 && compressedSize < Integer.MAX_VALUE;
            val bytes   = bounded ? inputStream.readNBytes((int) compressedSize + 1) : inputStream.readAllBytes();
            if (bounded && bytes.length > compressedSize) {
                throw new PDPConfigurationException(
                        format(Locale.ROOT, ERROR_COMPRESSED_SIZE_EXCEEDED, compressedSize));
            }
            return parseInternal(bytes, SOURCE_STREAM, MAX_UNCOMPRESSED_SIZE_BYTES).toPDPConfiguration(pdpId,
                    securityPolicy);
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_PARSE_BUNDLE.formatted(SOURCE_STREAM), e);
        }
    }

    /**
     * Parses a bundle from a byte array with security policy enforcement.
     * <p>
     * The bundle must contain a pdp.json file (which must not carry a
     * {@code configurationId}) and a {@code .sapl-manifest.json} recording the
     * required {@code configurationId}.
     * </p>
     *
     * @param bundleBytes
     * the bundle data as byte array
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy defining signature verification requirements
     *
     * @return the PDP configuration
     *
     * @throws PDPConfigurationException
     * if parsing fails, pdp.json is missing, or the manifest is missing or invalid
     * @throws BundleSignatureException
     * if signature verification fails or security policy is violated
     */
    public PDPConfiguration parse(byte[] bundleBytes, String pdpId, BundleSecurityPolicy securityPolicy) {
        return parse(bundleBytes, pdpId, securityPolicy, MAX_UNCOMPRESSED_SIZE_BYTES);
    }

    /**
     * A parsed bundle together with the signing time from its manifest.
     *
     * @param configuration the PDP configuration extracted from the bundle
     * @param signedAt the manifest's signature-covered creation time, or null for
     * an unsigned bundle
     */
    public record ParsedBundle(PDPConfiguration configuration, @Nullable Instant signedAt) {}

    /**
     * Parses a bundle from a byte array like {@link #parse(byte[], String,
     * BundleSecurityPolicy)} and additionally returns the manifest's signing time.
     * The signing time is covered by the bundle signature, so consumers can use it
     * for freshness checks, for example to reject the replay of an older, validly
     * signed bundle at a mutable URL.
     *
     * @param bundleBytes
     * the bundle data as byte array
     * @param pdpId
     * the PDP identifier
     * @param securityPolicy
     * the security policy defining signature verification requirements
     *
     * @return the PDP configuration together with the signing time
     *
     * @throws PDPConfigurationException
     * if parsing fails, pdp.json is missing, or the manifest is missing or invalid
     * @throws BundleSignatureException
     * if signature verification fails or security policy is violated
     */
    public ParsedBundle parseWithMetadata(byte[] bundleBytes, String pdpId, BundleSecurityPolicy securityPolicy) {
        val bundle        = parseInternal(bundleBytes, SOURCE_BYTE_ARRAY, MAX_UNCOMPRESSED_SIZE_BYTES);
        val configuration = bundle.toPDPConfiguration(pdpId, securityPolicy);
        // Only expose the signing time when the signature was actually verified. With
        // verification disabled, or for an unsigned bundle, the manifest's created time is
        // unauthenticated and must not be used as a freshness or replay signal.
        val verified = securityPolicy.signatureRequired() && bundle.manifest() != null
                && BundleSigner.isSigned(bundle.manifest());
        val signedAt = verified ? bundle.manifest().created() : null;
        return new ParsedBundle(configuration, signedAt);
    }

    /**
     * Records a ZIP entry name before its contents are processed or skipped.
     *
     * @param names the names already encountered in this bundle
     * @param name the next entry name
     * @throws PDPConfigurationException if the name occurs more than once
     */
    public static void registerEntryName(Set<String> names, String name) {
        if (!names.add(name)) {
            throw new PDPConfigurationException(ERROR_DUPLICATE_ENTRY.formatted(name));
        }
    }

    PDPConfiguration parse(byte[] bundleBytes, String pdpId, BundleSecurityPolicy securityPolicy,
            long maxUncompressedBytes) {
        return parseInternal(bundleBytes, SOURCE_BYTE_ARRAY, maxUncompressedBytes).toPDPConfiguration(pdpId,
                securityPolicy);
    }

    static void requireAllowedEntry(String entryName, String sourceDescription) {
        val normalizedName = entryName.replace('\\', '/');
        if (normalizedName.contains("/") || !isAllowedFile(normalizedName)) {
            throw new PDPConfigurationException(
                    ERROR_UNEXPECTED_FILE_IN_BUNDLE.formatted(sourceDescription, normalizedName));
        }
    }

    static void validateEntryName(String entryName, String sourceDescription) {
        if (entryName.indexOf('\0') >= 0) {
            throw new PDPConfigurationException(ERROR_ENTRY_NAME_CONTAINS_NUL);
        }
        if (entryName.length() > MAX_ENTRY_NAME_LENGTH) {
            throw zipBombException(format(Locale.ROOT, ERROR_ENTRY_NAME_TOO_LONG, MAX_ENTRY_NAME_LENGTH),
                    sourceDescription);
        }

        if (isNestedArchive(entryName)) {
            throw zipBombException(ERROR_NESTED_ARCHIVE_DETECTED, sourceDescription);
        }

        if (isPathTraversalAttempt(entryName)) {
            throw new PDPConfigurationException(ERROR_PATH_TRAVERSAL_ATTEMPT.formatted(sourceDescription));
        }
    }

    static void validateEntryCount(int count, String sourceDescription) {
        if (count > MAX_ENTRY_COUNT) {
            throw zipBombException(format(Locale.ROOT, ERROR_TOO_MANY_ENTRIES, MAX_ENTRY_COUNT), sourceDescription);
        }
    }

    static void validateOutputSize(long compressed, long uncompressed, String sourceDescription) {
        validateUncompressedSize(uncompressed, sourceDescription, MAX_UNCOMPRESSED_SIZE_BYTES);
        validateCompressionRatio(compressed, uncompressed, sourceDescription);
    }

    private Bundle parseInternal(byte[] bytes, String sourceDescription, long maxUncompressedBytes) {
        return toBundleContent(readEntries(new ByteArrayInputStream(bytes), new BundleDirectory(bytes),
                sourceDescription, maxUncompressedBytes));
    }

    private Map<String, String> readEntries(InputStream input, BundleDirectory directory, String sourceDescription,
            long maxUncompressedBytes) {
        val compressedSize    = directory.size();
        val content           = new HashMap<String, String>();
        val entryNames        = new HashSet<String>();
        var totalUncompressed = 0L;

        try (val zipStream = new ZipInputStream(input)) {
            ZipEntry entry;
            while ((entry = zipStream.getNextEntry()) != null) {
                val entryName = entry.getName();
                registerEntryName(entryNames, entryName);
                validateEntryCount(entryNames.size(), sourceDescription);
                validateEntryName(entryName, sourceDescription);

                // Read and count every entry before deciding whether to keep it, so a zip
                // bomb hidden in a rejected entry cannot bypass the uncompressed-size and
                // compression-ratio limits.
                val entryContent = readZipEntryContent(zipStream, sourceDescription, totalUncompressed, compressedSize,
                        maxUncompressedBytes);
                totalUncompressed += entryContent.uncompressedBytes();

                directory.recordEntry(entry);
                requireAllowedEntry(entryName, sourceDescription);
                content.put(entryName, entryContent.text());
            }
            directory.verify();
        } catch (IOException | IllegalArgumentException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_PARSE_BUNDLE.formatted(sourceDescription), e);
        }

        if (content.isEmpty()) {
            throw new PDPConfigurationException(ERROR_EMPTY_ARCHIVE);
        }
        validateSecrets(content);
        return content;
    }

    private void validateSecrets(Map<String, String> content) {
        var hasPlaintext = false;
        var hasSealed    = false;
        for (val entry : content.entrySet()) {
            val name = entry.getKey();
            if (isSealedSecretsFile(name)) {
                hasSealed = true;
                requireSealedContent(name, entry.getValue());
            } else if (isPlaintextSecretsFile(name)) {
                hasPlaintext = true;
            }
        }
        if (hasPlaintext && hasSealed) {
            throw new PDPConfigurationException(ERROR_MIXED_SEALING_IN_BUNDLE);
        }
    }

    private Bundle toBundleContent(Map<String, String> content) {
        val manifestJson           = content.remove(MANIFEST_FILENAME);
        val pdpJson                = content.remove(PDP_JSON);
        val plaintextSecrets       = content.remove(SECRETS_FILE);
        val sealedSecrets          = content.remove(SEALED_SECRETS_FILE);
        val saplFiles              = new HashMap<String, String>();
        val extensions             = new HashMap<String, String>();
        val extensionSecrets       = new HashMap<String, String>();
        val sealedExtensionSecrets = new HashMap<String, String>();

        for (val entry : content.entrySet()) {
            val name = entry.getKey();
            if (name.endsWith(SAPL_EXTENSION)) {
                saplFiles.put(name, entry.getValue());
            } else if (isSealedExtensionSecretsFile(name)) {
                sealedExtensionSecrets.put(sealedExtensionSecretsNameOf(name), entry.getValue());
            } else if (isExtensionSecretsFile(name)) {
                extensionSecrets.put(extensionSecretsNameOf(name), entry.getValue());
            } else if (isExtensionFile(name)) {
                extensions.put(extensionNameOf(name), entry.getValue());
            }
        }

        BundleManifest manifest = null;
        if (manifestJson != null) {
            manifest = BundleManifest.fromJson(manifestJson);
        }

        val secretsJson = sealedSecrets != null ? sealedSecrets : plaintextSecrets;
        return new Bundle(pdpJson, secretsJson, sealedSecrets != null, saplFiles, extensions, extensionSecrets,
                sealedExtensionSecrets, manifest);
    }

    private static void requireSealedContent(String name, String content) {
        if (!ValueSealer.hasSealedShape(Value.ofJson(content))) {
            throw new PDPConfigurationException(ERROR_SEALED_CONTENT_NOT_SEALED.formatted(name));
        }
    }

    private boolean isAllowedFile(String name) {
        return PDP_JSON.equals(name) || MANIFEST_FILENAME.equals(name) || name.endsWith(SAPL_EXTENSION)
                || isExtensionFile(name) || isPlaintextSecretsFile(name) || isSealedSecretsFile(name);
    }

    private boolean isPlaintextSecretsFile(String name) {
        return SECRETS_FILE.equals(name) || isExtensionSecretsFile(name);
    }

    private boolean isSealedSecretsFile(String name) {
        return SEALED_SECRETS_FILE.equals(name) || isSealedExtensionSecretsFile(name);
    }

    private boolean isNestedArchive(String entryName) {
        val lowerName = entryName.toLowerCase();
        return NESTED_ARCHIVE_EXTENSIONS.stream().anyMatch(lowerName::endsWith);
    }

    private boolean isPathTraversalAttempt(String entryName) {
        return entryName.contains("..") || entryName.startsWith("/") || entryName.startsWith("\\");
    }

    private PDPConfigurationException zipBombException(String reason, String sourceDescription) {
        return new PDPConfigurationException(ERROR_ZIP_BOMB_DETECTED.formatted(reason, sourceDescription));
    }

    private EntryContent readZipEntryContent(ZipInputStream zipStream, String sourceDescription, long currentTotal,
            long compressedSize, long maxUncompressedBytes) throws IOException {
        val buffer    = new ByteArrayOutputStream();
        val data      = new byte[READ_BUFFER_SIZE];
        var entrySize = 0L;
        int bytesRead;

        while ((bytesRead = zipStream.read(data)) != -1) {
            entrySize += bytesRead;
            val runningTotal = currentTotal + entrySize;

            validateUncompressedSize(runningTotal, sourceDescription, maxUncompressedBytes);

            validateCompressionRatioDuringRead(compressedSize, runningTotal, sourceDescription);

            buffer.write(data, 0, bytesRead);
        }

        val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buffer.toByteArray()));
        return new EntryContent(text.toString(), entrySize);
    }

    /**
     * Decoded entry text together with its decompressed byte count. The byte count
     * feeds the cumulative ZIP-bomb size and compression-ratio limits, which must
     * track decompressed bytes rather than the UTF-16 char count of the decoded
     * text (the two differ for multibyte UTF-8 content).
     */
    private record EntryContent(String text, long uncompressedBytes) {}

    private void validateUncompressedSize(long totalUncompressed, String sourceDescription, long maxUncompressedBytes) {
        if (totalUncompressed > maxUncompressedBytes) {
            throw zipBombException(
                    format(Locale.ROOT, ERROR_UNCOMPRESSED_SIZE_EXCEEDS, maxUncompressedBytes / 1024 / 1024),
                    sourceDescription);
        }
    }

    private void validateCompressionRatioDuringRead(long compressedSize, long uncompressedSize,
            String sourceDescription) {
        if (exceedsCompressionRatio(compressedSize, uncompressedSize)) {
            throw zipBombException(format(Locale.ROOT, ERROR_COMPRESSION_RATIO_EXCEEDS, (int) MAX_COMPRESSION_RATIO),
                    sourceDescription);
        }
    }

    private void validateCompressionRatio(long compressedSize, long uncompressedSize, String sourceDescription) {
        if (exceedsCompressionRatio(compressedSize, uncompressedSize)) {
            val ratio = (double) uncompressedSize / compressedSize;
            throw zipBombException(
                    format(Locale.ROOT, ERROR_COMPRESSION_RATIO_EXCEEDS_MAXIMUM, ratio, (int) MAX_COMPRESSION_RATIO),
                    sourceDescription);
        }
    }

    private boolean exceedsCompressionRatio(long compressedSize, long uncompressedSize) {
        return (double) uncompressedSize / compressedSize > MAX_COMPRESSION_RATIO;
    }

}
