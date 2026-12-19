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
import static io.sapl.pdp.configuration.ExtensionFiles.validateIntegrity;
import static io.sapl.pdp.configuration.ExtensionFiles.valueOf;
import static io.sapl.pdp.configuration.bundle.BundleParser.requireAllowedEntry;
import static io.sapl.pdp.configuration.bundle.BundleParser.validateEntryName;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.util.*;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.nimbusds.jose.jwk.OctetKeyPair;

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.pdp.configuration.ConfigurationIds;
import io.sapl.pdp.configuration.ExtensionFiles;
import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.pdp.configuration.PDPConfigurationLoader;
import io.sapl.pdp.configuration.source.BundlePDPConfigurationSource;
import io.sapl.secrets.SecretSealingException;
import io.sapl.secrets.ValueSealer;

import lombok.val;

import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builder for creating SAPL bundle files (.saplbundle).
 * <p>
 * A SAPL bundle is a ZIP archive containing policy documents, a required
 * pdp.json configuration file, and a manifest. This builder provides a fluent
 * API to construct bundles programmatically, serving as the inverse of
 * {@link BundleParser}.
 * </p>
 * <h2>Bundle Structure</h2>
 *
 * <pre>
 * my-policies.saplbundle (ZIP archive):
 *   .sapl-manifest.json             (always present, carries the configurationId)
 *   pdp.json                        (required, never secrets)
 *   secrets.sealed.json             (optional, sealed PDP-level secrets)
 *   access-control.sapl
 *   audit.sapl
 *   ext-upstreams.json              (optional, cleartext extension data)
 *   ext-upstreams-secrets.sealed.json (optional, sealed extension secrets)
 * </pre>
 *
 * <h2>Manifest and Configuration Id</h2>
 * <p>
 * Every built bundle carries a {@code .sapl-manifest.json}, signed or not. The
 * manifest is the carrier of the bundle's {@code configurationId}: set it
 * explicitly with {@link #withConfigurationId}, or a content-derived default of
 * the form {@code bundle@<hash16>} is computed from the per-file hashes. The
 * manifest also records an {@code attribution} value (see
 * {@link #withAttribution}) and, when the bundle carries sealed content, the
 * {@code audience.sealingRecipient} key id.
 * </p>
 *
 * <h2>Secrets</h2>
 * <p>
 * Secrets are set via {@link #withSecrets} / {@link #withExtensionSecrets}
 * (cleartext input, sealed at build with the key from {@link #sealSecretsWith})
 * or via {@link #withSealedSecrets} / {@link #withSealedExtensionSecrets}
 * (already-sealed input, stored verbatim, no key needed). Either way the bundle
 * only ever contains sealed secrets files, and pdp.json is written unchanged.
 * </p>
 *
 * <h2>Usage Examples</h2>
 *
 * <pre>{@code
 * // Create a bundle with explicit pdp.json content
 * byte[] bundle = BundleBuilder.create().withPdpJson("""
 *         { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" } }
 *         """).withPolicy("access-control.sapl", """
 *         policy "admin-access"
 *         permit subject.role == "admin";
 *         """).withPolicy("audit.sapl", """
 *         policy "audit-logging"
 *         permit true
 *         advice { "action": "log" }
 *         """).build();
 *
 * // Create a bundle using combining algorithm record
 * var algorithm = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT, ErrorHandling.ABSTAIN);
 * byte[] bundle = BundleBuilder.create().withCombiningAlgorithm(algorithm)
 *         .withPolicy("permissive.sapl", "policy \"allow-all\" permit true").build();
 *
 * // Write bundle directly to a file using default algorithm
 * BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT)
 *         .withPolicy("strict.sapl", "policy \"deny-default\" deny true")
 *         .writeTo(Path.of("/policies/production.saplbundle"));
 *
 * // Create a signed bundle with Ed25519
 * PrivateKey signingKey = loadPrivateKey();
 * byte[] signedBundle = BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT)
 *         .withPolicy("secure.sapl", "policy \"secure\" permit subject.verified == true")
 *         .signWith(signingKey, "production-key-2024").build();
 * }</pre>
 *
 * <h2>Deployment Scenarios</h2>
 * <p>
 * Bundle files are useful for:
 * </p>
 * <ul>
 * <li><b>Policy distribution:</b> Package policies for deployment to remote
 * PDPs.</li>
 * <li><b>Policy export:</b> Export policies from a policy administration
 * point.</li>
 * <li><b>Testing:</b> Create test fixtures for bundle parsing tests.</li>
 * <li><b>Backup:</b> Archive policy configurations for disaster recovery.</li>
 * </ul>
 *
 * @see BundleParser
 * @see BundlePDPConfigurationSource
 * @see BundleSigner
 */
public final class BundleBuilder {

    private static final String PDP_JSON            = "pdp.json";
    private static final String SAPL_EXTENSION      = ".sapl";
    private static final String SECRETS_NAME_SUFFIX = "-secrets";
    private static final String SOURCE_BUILDER      = "the bundle builder";
    // No repeated groups. Group repetition recurses per iteration in the JDK regex
    // engine and can overflow the stack on large inputs.
    private static final Pattern SLUG = Pattern.compile("^(?!-)(?!.*--)[a-z0-9-]+(?<!-)$");

    static final String ERROR_AMBIGUOUS_SECRETS                        = "Both cleartext and sealed PDP-level secrets were set. Use withSecrets or withSealedSecrets, not both.";
    static final String ERROR_ATTRIBUTION_JSON_INVALID                 = "Attribution must be valid JSON text.";
    static final String ERROR_BUNDLE_MISSING_PDP_JSON                  = "Bundle is missing pdp.json. Bundles require a pdp.json configuration file.";
    static final String ERROR_EXTENSION_NAME_NOT_SLUG                  = "Extension name '%s' must be a slug (lowercase letters, digits, and single hyphens).";
    static final String ERROR_EXTENSION_NAME_RESERVED                  = "Extension name '%s' must not end with '-secrets'. Use withExtensionSecrets for sealed data.";
    static final String ERROR_EXTENSION_SECRETS_NOT_SEALED             = "Extension secrets '%s' must already be sealed. Use withExtensionSecrets to seal cleartext.";
    static final String ERROR_FAILED_TO_CREATE_BUNDLE                  = "Failed to create bundle.";
    static final String ERROR_FAILED_TO_WRITE_BUNDLE                   = "Failed to write bundle to path: %s.";
    static final String ERROR_INVALID_ENTRY_NAME                       = "The bundle entry name '%s' is invalid.";
    static final String ERROR_POLICY_FILENAME_NULL_EMPTY               = "Policy filename must not be null or empty.";
    static final String ERROR_POLICY_SYNTAX_ERRORS                     = "Bundle contains policies with syntax errors:%n%s";
    static final String ERROR_SEALED_CONTENT_REQUIRES_RECIPIENT        = "Sealed content requires a sealing recipient key id. Use sealSecretsWith with a keyed recipient or withSealingRecipient.";
    static final String ERROR_SEALED_CONTENT_USES_MULTIPLE_RECIPIENTS  = "All sealed bundle leaves must use the same recipient named by the manifest audience.";
    static final String ERROR_SEALING_RECIPIENT_WITHOUT_SEALED_CONTENT = "A sealing recipient is set but the bundle carries no sealed content. Remove withSealingRecipient or add sealed secrets.";
    static final String ERROR_SECRETS_NOT_SEALED                       = "Secrets must already be sealed. Use withSecrets to seal cleartext.";
    static final String ERROR_SECRETS_REQUIRE_KEY                      = "Secrets require a sealing key. Call sealSecretsWith before building.";
    static final String ERROR_VARIABLE_JSON_INVALID                    = "The value of variable '%s' must be exactly one JSON value.";

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS, JsonReadFeature.ALLOW_YAML_COMMENTS)
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private static final ObjectReader VARIABLE_READER = MAPPER.reader(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private String                    pdpJson;
    private String                    configurationId;
    private JsonNode                  attribution;
    private String                    sealingRecipient;
    private String                    secrets;
    private String                    sealedSecrets;
    private final Map<String, String> policies                     = new LinkedHashMap<>();
    private final Map<String, String> extensions                   = new LinkedHashMap<>();
    private final Map<String, String> extensionSecrets             = new LinkedHashMap<>();
    private final Map<String, String> sealedExtensionSecrets       = new LinkedHashMap<>();
    private final Set<String>         additionalRequiredExtensions = new LinkedHashSet<>();

    private PrivateKey   signingKey;
    private String       signingKeyId;
    private OctetKeyPair secretsSealingKey;

    private BundleBuilder() {
        // Use create() factory method
    }

    /**
     * Creates a new bundle builder instance.
     *
     * @return a new builder
     */
    public static BundleBuilder create() {
        return new BundleBuilder();
    }

    /**
     * Sets the raw pdp.json content for the bundle.
     * <p>
     * Use this method when you need full control over the pdp.json content,
     * including custom variables or other
     * configuration options.
     * </p>
     *
     * @param pdpJsonContent
     * the JSON content for pdp.json
     *
     * @return this builder for method chaining
     */
    public BundleBuilder withPdpJson(String pdpJsonContent) {
        this.pdpJson = pdpJsonContent;
        return this;
    }

    /**
     * Sets the combining algorithm for the bundle.
     * <p>
     * This is a convenience method that generates a pdp.json with the algorithm.
     * If you need to include variables or other settings, use
     * {@link #withPdpJson(String)} instead.
     * </p>
     *
     * @param algorithm
     * the combining algorithm
     *
     * @return this builder for method chaining
     */
    public BundleBuilder withCombiningAlgorithm(CombiningAlgorithm algorithm) {
        this.pdpJson = MAPPER.writeValueAsString(configurationWithAlgorithm(algorithm));
        return this;
    }

    /**
     * Sets the combining algorithm and variables for the bundle.
     * <p>
     * This method generates a pdp.json with algorithm and variables settings. The
     * variables map is serialized as a JSON object.
     * </p>
     *
     * @param algorithm
     * the combining algorithm
     * @param variables
     * the policy variables by name, each value supplied as JSON text
     *
     * @return this builder for method chaining
     * @throws IllegalArgumentException if a variable does not contain exactly one JSON value
     */
    public BundleBuilder withConfiguration(CombiningAlgorithm algorithm, Map<String, String> variables) {
        val configuration = configurationWithAlgorithm(algorithm);
        val values        = configuration.putObject("variables");
        variables.forEach((name, json) -> values.set(name, parseVariable(name, json)));
        this.pdpJson = MAPPER.writeValueAsString(configuration);
        return this;
    }

    /**
     * Sets the configuration id recorded in the bundle manifest.
     * <p>
     * When not set, a content-derived default of the form
     * {@code bundle@<hash16>} is computed from the per-file hashes at build time.
     * </p>
     *
     * @param configurationId
     * the configuration id (1 to 256 printable ASCII characters without
     * whitespace, {@code /} or {@code \})
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the configuration id is invalid
     */
    public BundleBuilder withConfigurationId(String configurationId) {
        ConfigurationIds.requireValid(configurationId);
        this.configurationId = configurationId;
        return this;
    }

    /**
     * Sets the manifest attribution to a plain string tag, for example
     * {@code "my-publisher/1.0"}.
     * <p>
     * When no attribution is set, the library default
     * {@code "sapl-pdp/<version>"} is recorded. The engine never interprets the
     * attribution value.
     * </p>
     *
     * @param attributionTag
     * the attribution string
     *
     * @return this builder for method chaining
     */
    public BundleBuilder withAttribution(String attributionTag) {
        this.attribution = BundleManifest.attributionOfText(attributionTag);
        return this;
    }

    /**
     * Sets the manifest attribution from arbitrary JSON text. The value must be a
     * JSON string or object no larger than
     * {@link BundleManifest#MAX_ATTRIBUTION_BYTES} bytes when serialized. This is
     * enforced at build time.
     *
     * @param attributionJson
     * the attribution as JSON text
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the text is not valid JSON
     */
    public BundleBuilder withAttributionJson(String attributionJson) {
        try {
            this.attribution = BundleManifest.parseAttributionJson(attributionJson);
        } catch (JacksonException e) {
            throw new IllegalArgumentException(ERROR_ATTRIBUTION_JSON_INVALID, e);
        }
        return this;
    }

    /**
     * Sets the sealing recipient key id recorded in the manifest's audience
     * block.
     * <p>
     * Usually the recipient is resolved automatically: from the
     * {@link #sealSecretsWith} key's key id, or from the JWE header of
     * already-sealed input. Use this method to state it explicitly, for example
     * when re-bundling sealed content whose tokens carry no key id. Building
     * fails when a recipient is set but the bundle carries no sealed content.
     * </p>
     *
     * @param sealingRecipientKeyId
     * the recipient key id
     *
     * @return this builder for method chaining
     */
    public BundleBuilder withSealingRecipient(String sealingRecipientKeyId) {
        this.sealingRecipient = sealingRecipientKeyId;
        return this;
    }

    /**
     * Adds a policy document to the bundle.
     * <p>
     * The filename should end with ".sapl". If it does not, the extension will be
     * appended automatically.
     * </p>
     *
     * @param filename
     * the policy filename (e.g., "access-control.sapl")
     * @param content
     * the SAPL policy content
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the filename is blank or invalid for a bundle entry
     */
    public BundleBuilder withPolicy(String filename, String content) {
        if (filename == null || filename.isBlank()) {
            throw new IllegalArgumentException(ERROR_POLICY_FILENAME_NULL_EMPTY);
        }

        val normalizedFilename = filename.endsWith(SAPL_EXTENSION) ? filename : filename + SAPL_EXTENSION;
        requireValidEntryName(normalizedFilename);

        policies.put(normalizedFilename, content != null ? content : "");
        return this;
    }

    /**
     * Adds multiple policy documents to the bundle.
     *
     * @param policyMap
     * a map of filename to policy content
     *
     * @return this builder for method chaining
     */
    public BundleBuilder withPolicies(Map<String, String> policyMap) {
        for (val entry : policyMap.entrySet()) {
            withPolicy(entry.getKey(), entry.getValue());
        }
        return this;
    }

    /**
     * Configures the bundle to be signed with an Ed25519 private key.
     * <p>
     * When signing is enabled, the bundle's {@code .sapl-manifest.json} carries
     * an Ed25519 signature over the manifest, including the SHA-256 hashes of
     * all files. This allows consumers to verify bundle integrity and
     * authenticity.
     * </p>
     *
     * @param privateKey
     * Ed25519 private key for signing
     * @param keyId
     * identifier for the signing key (for key rotation support)
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if privateKey is null or not Ed25519
     */
    public BundleBuilder signWith(PrivateKey privateKey, String keyId) {
        if (privateKey == null) {
            throw new IllegalArgumentException(BundleSigner.ERROR_PRIVATE_KEY_NULL);
        }
        if (!Set.of("Ed25519", "EdDSA").contains(privateKey.getAlgorithm())) {
            throw new IllegalArgumentException(
                    BundleSigner.ERROR_PRIVATE_KEY_MUST_BE_ED25519.formatted(privateKey.getAlgorithm()));
        }
        this.signingKey   = privateKey;
        this.signingKeyId = keyId != null ? keyId : "default";
        return this;
    }

    /**
     * Seals every cleartext secrets document to the given recipient before the
     * bundle is signed.
     * <p>
     * Each scalar leaf is replaced by an {@code ENC[...]} token (see
     * {@link ValueSealer}) while the structure and keys remain in cleartext. The
     * sealed documents are written under their sealed file names
     * ({@code secrets.sealed.json}, {@code ext-<name>-secrets.sealed.json}).
     * Sealing runs before signing, so the sealed values are covered by the bundle
     * signature. The recipient key holder unseals the secrets when the bundle is
     * consumed.
     *
     * @param recipientPublicKey
     * the X25519 recipient public key that seals the secrets
     *
     * @return this builder for method chaining
     */
    public BundleBuilder sealSecretsWith(OctetKeyPair recipientPublicKey) {
        this.secretsSealingKey = recipientPublicKey;
        return this;
    }

    /**
     * Sets the bundle's cleartext PDP-level secrets, sealed at build time and
     * written as {@code secrets.sealed.json}.
     * <p>
     * Building fails if no sealing key is configured via {@link #sealSecretsWith}.
     *
     * @param jsonContent
     * the secrets JSON object content
     *
     * @return this builder for method chaining
     */
    public BundleBuilder withSecrets(String jsonContent) {
        this.secrets = jsonContent;
        return this;
    }

    /**
     * Sets the bundle's already-sealed PDP-level secrets, stored verbatim as
     * {@code secrets.sealed.json}.
     * <p>
     * Unlike {@link #withSecrets}, the content is stored byte for byte without
     * sealing and needs no sealing key. The content must already be sealed, so
     * plaintext cannot be stored as if it were sealed.
     *
     * @param sealedJsonContent
     * the already-sealed secrets content
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the content is not sealed
     */
    public BundleBuilder withSealedSecrets(String sealedJsonContent) {
        if (sealedJsonContent == null || !ValueSealer.hasSealedShape(Value.ofJson(sealedJsonContent))) {
            throw new IllegalArgumentException(ERROR_SECRETS_NOT_SEALED);
        }
        this.sealedSecrets = sealedJsonContent;
        return this;
    }

    /**
     * Adds a cleartext extension data file to the bundle as
     * {@code ext-<name>.json}.
     * <p>
     * Extension data lets consumers other than the PDP carry arbitrary named JSON in
     * the bundle. The name must be a slug (lowercase letters, digits, single
     * hyphens) and must not end with {@code -secrets} (reserved for sealed data).
     *
     * @param name
     * the extension name (a slug, e.g. {@code paratron-gateway})
     * @param jsonContent
     * the extension's JSON content, the build fails if it is null or not JSON of
     * the value model
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the name is not a slug, ends with {@code -secrets}, or makes the filename too long
     */
    public BundleBuilder withExtension(String name, String jsonContent) {
        validateExtensionName(name);
        if (name.endsWith(SECRETS_NAME_SUFFIX)) {
            throw new IllegalArgumentException(ERROR_EXTENSION_NAME_RESERVED.formatted(name));
        }
        requireValidEntryName(extensionFileName(name));
        extensions.put(name, jsonContent != null ? jsonContent : "");
        return this;
    }

    /**
     * Adds a cleartext extension secrets file to the bundle, sealed at build time
     * and written as {@code ext-<name>-secrets.sealed.json}.
     * <p>
     * The whole document is sealed (SOPS style) to the recipient configured via
     * {@link #sealSecretsWith}, so structure and keys stay in cleartext while scalar
     * leaves become {@code ENC[...]} tokens. Building fails if no sealing key is
     * configured.
     *
     * @param name
     * the extension name (a slug, e.g. {@code paratron-gateway})
     * @param jsonContent
     * the extension's secret JSON content, the build fails if it is null or not
     * JSON of the value model
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the name is not a slug or makes the sealed filename too long
     */
    public BundleBuilder withExtensionSecrets(String name, String jsonContent) {
        validateExtensionName(name);
        requireValidEntryName(sealedExtensionSecretsFileName(name));
        extensionSecrets.put(name, jsonContent != null ? jsonContent : "");
        return this;
    }

    /**
     * Adds an already-sealed extension secrets file to the bundle verbatim as
     * {@code ext-<name>-secrets.sealed.json}.
     * <p>
     * Unlike {@link #withExtensionSecrets}, the content is stored byte for byte
     * without sealing and needs no sealing key. This is the path for re-bundling
     * content that is already sealed, for example from {@code sapl bundle unpack}
     * without unsealing. The content must already be sealed, so plaintext cannot be
     * stored as if it were sealed.
     *
     * @param name
     * the extension name (a slug, e.g. {@code upstreams})
     * @param sealedJsonContent
     * the already-sealed extension secret content
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the name is not a slug, the filename is too long, or the content is not sealed
     */
    public BundleBuilder withSealedExtensionSecrets(String name, String sealedJsonContent) {
        validateExtensionName(name);
        requireValidEntryName(sealedExtensionSecretsFileName(name));
        if (sealedJsonContent == null || !ValueSealer.hasSealedShape(Value.ofJson(sealedJsonContent))) {
            throw new IllegalArgumentException(ERROR_EXTENSION_SECRETS_NOT_SEALED.formatted(name));
        }
        sealedExtensionSecrets.put(name, sealedJsonContent);
        return this;
    }

    /**
     * Adds an extension name to the requiredExtensions field in pdp.json.
     * <p>
     * A required extension must be understood by the consumer. A consumer without a
     * registered processor for it rejects the whole configuration. Building fails if
     * a name is required without a matching {@link #withExtension} configuration or
     * extension secrets. Names already declared in pdp.json are retained.
     *
     * @param name
     * the extension name (a slug, e.g. {@code upstreams})
     *
     * @return this builder for method chaining
     *
     * @throws IllegalArgumentException
     * if the name is not a slug
     */
    public BundleBuilder withRequiredExtension(String name) {
        validateExtensionName(name);
        additionalRequiredExtensions.add(name);
        return this;
    }

    private static void validateExtensionName(String name) {
        if (name == null || !SLUG.matcher(name).matches()) {
            throw new IllegalArgumentException(ERROR_EXTENSION_NAME_NOT_SLUG.formatted(name));
        }
    }

    private static void requireValidEntryName(String name) {
        try {
            validateEntryName(name, SOURCE_BUILDER);
            requireAllowedEntry(name, SOURCE_BUILDER);
        } catch (PDPConfigurationException e) {
            throw new IllegalArgumentException(ERROR_INVALID_ENTRY_NAME.formatted(name), e);
        }
    }

    private static String extensionFileName(String name) {
        return ExtensionFiles.EXTENSION_PREFIX + name + ExtensionFiles.EXTENSION_SUFFIX;
    }

    private static String sealedExtensionSecretsFileName(String name) {
        return ExtensionFiles.EXTENSION_PREFIX + name + ExtensionFiles.SEALED_EXTENSION_SECRETS_SUFFIX;
    }

    /**
     * A built bundle together with the manifest that was written into it.
     *
     * @param bytes the bundle as a byte array
     * @param manifest the manifest written into the bundle
     */
    public record BuildResult(byte[] bytes, BundleManifest manifest) {

        @Override
        public boolean equals(Object other) {
            return other instanceof BuildResult(byte[] otherBytes, BundleManifest otherManifest)
                    && Arrays.equals(bytes, otherBytes) && manifest.equals(otherManifest);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(bytes) + manifest.hashCode();
        }

        @Override
        public String toString() {
            return "BuildResult[bytes=%d bytes, manifest=%s]".formatted(bytes.length, manifest);
        }
    }

    /**
     * Builds the bundle and returns it as a byte array.
     *
     * @return the bundle as a byte array
     *
     * @throws PDPConfigurationException
     * if bundle creation fails
     */
    public byte[] build() {
        return buildWithManifest().bytes();
    }

    /**
     * Builds the bundle and returns both the bundle bytes and the manifest that
     * was written into it. Use this when the resulting configuration id or other
     * manifest metadata is needed, since sealing is nondeterministic and the
     * manifest cannot be recomputed from the inputs.
     *
     * @return the bundle bytes together with the written manifest
     *
     * @throws PDPConfigurationException
     * if bundle creation fails
     */
    public BuildResult buildWithManifest() {
        val outputStream = new ByteArrayOutputStream();
        val manifest     = writeTo(outputStream);
        return new BuildResult(outputStream.toByteArray(), manifest);
    }

    /**
     * Builds the bundle and writes it to the specified path.
     *
     * @param path
     * the target file path
     *
     * @return the manifest that was written into the bundle
     *
     * @throws PDPConfigurationException
     * if bundle creation or writing fails
     */
    public BundleManifest writeTo(Path path) {
        val result = buildWithManifest();
        try {
            val parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(path, result.bytes());
            return result.manifest();
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_WRITE_BUNDLE.formatted(path), e);
        }
    }

    /**
     * Builds the bundle and writes it to the specified output stream.
     * <p>
     * The output stream is not closed by this method. The caller is responsible for
     * closing it.
     * </p>
     *
     * @param outputStream
     * the target output stream
     *
     * @return the manifest that was written into the bundle
     *
     * @throws PDPConfigurationException
     * if bundle creation fails
     */
    public BundleManifest writeTo(OutputStream outputStream) {
        val configuration      = validatePdpJson();
        val requiredExtensions = new TreeSet<>(configuration.requiredExtensions());
        requiredExtensions.addAll(additionalRequiredExtensions);
        validatePolicies();
        if (secrets != null && sealedSecrets != null) {
            throw new PDPConfigurationException(ERROR_AMBIGUOUS_SECRETS);
        }
        if ((secrets != null || !extensionSecrets.isEmpty()) && secretsSealingKey == null) {
            throw new PDPConfigurationException(ERROR_SECRETS_REQUIRE_KEY);
        }
        val allSecretNames = new LinkedHashSet<>(extensionSecrets.keySet());
        allSecretNames.addAll(sealedExtensionSecrets.keySet());
        validateIntegrity(requiredExtensions, extensions.keySet(), allSecretNames);
        val allFiles = assembleFiles(resolvePdpJson(requiredExtensions));
        try (val zipStream = new ZipOutputStream(outputStream)) {
            val manifest = buildManifest(allFiles);

            for (val entry : allFiles.entrySet()) {
                writeEntry(zipStream, entry.getKey(), entry.getValue());
            }
            writeEntry(zipStream, BundleManifest.MANIFEST_FILENAME, manifest.toJson());
            return manifest;
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_CREATE_BUNDLE, e);
        }
    }

    private TreeMap<String, String> assembleFiles(String resolvedPdpJson) {
        val allFiles = new TreeMap<String, String>();

        allFiles.put(PDP_JSON, resolvedPdpJson);

        allFiles.putAll(policies);

        if (secrets != null) {
            allFiles.put(ExtensionFiles.SEALED_SECRETS_FILE, sealDocument(ExtensionFiles.SECRETS_FILE, secrets));
        }
        if (sealedSecrets != null) {
            allFiles.put(ExtensionFiles.SEALED_SECRETS_FILE, sealedSecrets);
        }
        for (val entry : extensions.entrySet()) {
            val fileName = extensionFileName(entry.getKey());
            valueOf(fileName, entry.getValue());
            allFiles.put(fileName, entry.getValue());
        }
        for (val entry : extensionSecrets.entrySet()) {
            val fileName = ExtensionFiles.EXTENSION_PREFIX + entry.getKey() + ExtensionFiles.EXTENSION_SECRETS_SUFFIX;
            allFiles.put(sealedExtensionSecretsFileName(entry.getKey()), sealDocument(fileName, entry.getValue()));
        }
        for (val entry : sealedExtensionSecrets.entrySet()) {
            allFiles.put(sealedExtensionSecretsFileName(entry.getKey()), entry.getValue());
        }
        return allFiles;
    }

    private BundleManifest buildManifest(Map<String, String> allFiles) {
        val fileHashes = new TreeMap<String, String>();
        for (val entry : allFiles.entrySet()) {
            fileHashes.put(entry.getKey(), BundleManifest.computeHash(entry.getValue()));
        }

        val resolvedId          = configurationId != null ? configurationId : deriveDefaultConfigurationId(fileHashes);
        val resolvedAttribution = attribution != null ? attribution
                : BundleManifest.attributionOfText("sapl-pdp/" + version());
        val resolvedRecipient   = resolveSealingRecipient(allFiles);

        val unsignedManifest = BundleManifest.builder().configurationId(resolvedId).attribution(resolvedAttribution)
                .audience(resolvedRecipient).files(fileHashes).buildUnsigned();

        if (signingKey != null) {
            return BundleSigner.sign(unsignedManifest, signingKey, signingKeyId);
        }
        return unsignedManifest;
    }

    private static String deriveDefaultConfigurationId(Map<String, String> fileHashes) {
        val hashContents = new TreeMap<String, byte[]>();
        for (val entry : fileHashes.entrySet()) {
            hashContents.put(entry.getKey(), entry.getValue().getBytes(StandardCharsets.UTF_8));
        }
        return ConfigurationIds.derive("bundle", hashContents);
    }

    private String resolveSealingRecipient(Map<String, String> allFiles) {
        val hasSealedContent = secrets != null || sealedSecrets != null || !extensionSecrets.isEmpty()
                || !sealedExtensionSecrets.isEmpty();
        if (!hasSealedContent) {
            if (sealingRecipient != null) {
                throw new PDPConfigurationException(ERROR_SEALING_RECIPIENT_WITHOUT_SEALED_CONTENT);
            }
            return null;
        }
        val recipients = new HashSet<String>();
        try {
            for (val entry : allFiles.entrySet()) {
                if (isSealedFileName(entry.getKey())) {
                    recipients.addAll(ValueSealer.recipientKeyIdsOf(Value.ofJson(entry.getValue())));
                }
            }
        } catch (SecretSealingException e) {
            throw new PDPConfigurationException(ERROR_SEALED_CONTENT_REQUIRES_RECIPIENT, e);
        }
        val configuredRecipient = configuredSealingRecipient();
        if (recipients.size() > 1
                || configuredRecipient != null && !recipients.isEmpty() && !recipients.contains(configuredRecipient)) {
            throw new PDPConfigurationException(ERROR_SEALED_CONTENT_USES_MULTIPLE_RECIPIENTS);
        }
        if (configuredRecipient != null) {
            return configuredRecipient;
        }
        if (recipients.size() == 1) {
            return recipients.iterator().next();
        }
        throw new PDPConfigurationException(ERROR_SEALED_CONTENT_REQUIRES_RECIPIENT);
    }

    private String configuredSealingRecipient() {
        if (sealingRecipient != null) {
            return sealingRecipient;
        }
        if (secretsSealingKey != null) {
            return secretsSealingKey.getKeyID();
        }
        return null;
    }

    private static boolean isSealedFileName(String fileName) {
        return ExtensionFiles.SEALED_SECRETS_FILE.equals(fileName)
                || ExtensionFiles.isSealedExtensionSecretsFile(fileName);
    }

    /**
     * Checks if this builder is configured to sign the bundle.
     *
     * @return true if signing is enabled
     */
    public boolean isSigned() {
        return signingKey != null;
    }

    private void writeEntry(ZipOutputStream zipStream, String name, String content) throws IOException {
        val entry = new ZipEntry(name);
        zipStream.putNextEntry(entry);
        zipStream.write(content.getBytes(StandardCharsets.UTF_8));
        zipStream.closeEntry();
    }

    private String resolvePdpJson(Set<String> requiredExtensions) {
        if (additionalRequiredExtensions.isEmpty()) {
            return pdpJson;
        }
        val configuration = (ObjectNode) MAPPER.readTree(pdpJson);
        val names         = configuration.putArray("requiredExtensions");
        requiredExtensions.forEach(names::add);
        return MAPPER.writeValueAsString(configuration);
    }

    private PDPConfiguration validatePdpJson() {
        if (pdpJson == null || pdpJson.isBlank()) {
            throw new PDPConfigurationException(ERROR_BUNDLE_MISSING_PDP_JSON);
        }
        return PDPConfigurationLoader.loadFromBundle(pdpJson, null, Map.of(), "build-validation", "build-validation");
    }

    private void validatePolicies() {
        val errors = new ArrayList<String>();
        for (val entry : policies.entrySet()) {
            val document = DocumentCompiler.parseDocument(entry.getValue());
            if (document.isInvalid()) {
                errors.add("  %s: %s".formatted(entry.getKey(), document.errorMessage()));
            }
        }
        if (!errors.isEmpty()) {
            throw new PDPConfigurationException(ERROR_POLICY_SYNTAX_ERRORS.formatted(String.join("\n", errors)));
        }
    }

    private String sealDocument(String fileName, String jsonContent) {
        return ValueJsonMarshaller.toJsonString(ValueSealer.seal(secretsSealingKey, valueOf(fileName, jsonContent)));
    }

    private static ObjectNode configurationWithAlgorithm(CombiningAlgorithm algorithm) {
        val configuration = MAPPER.createObjectNode();
        configuration.putObject("algorithm").put("votingMode", algorithm.votingMode().name())
                .put("defaultDecision", algorithm.defaultDecision().name())
                .put("errorHandling", algorithm.errorHandling().name());
        return configuration;
    }

    private static JsonNode parseVariable(String name, String json) {
        try {
            val value = json == null ? null : VARIABLE_READER.readTree(json);
            if (value == null || value.isMissingNode()) {
                throw new IllegalArgumentException(ERROR_VARIABLE_JSON_INVALID.formatted(name));
            }
            return value;
        } catch (JacksonException e) {
            throw new IllegalArgumentException(ERROR_VARIABLE_JSON_INVALID.formatted(name), e);
        }
    }

}
