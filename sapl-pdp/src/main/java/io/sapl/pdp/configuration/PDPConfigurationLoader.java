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

import static io.sapl.pdp.configuration.ConfigurationIds.deriveFromFiles;
import static io.sapl.pdp.configuration.ExtensionFiles.validateIntegrity;
import static java.lang.Character.MAX_SURROGATE;
import static java.lang.Character.MIN_SURROGATE;
import static java.lang.String.format;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.ConfigurationProvenance;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.secrets.ValueSealer;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Utility for loading PDP configurations from filesystem paths and raw content.
 * <p>
 * This loader handles the parsing of pdp.json configuration files and SAPL
 * policy documents. It also derives configuration IDs for audit and
 * correlation purposes.
 * </p>
 * <h2>Configuration ID Strategy</h2>
 * <p>
 * The configuration ID uniquely identifies a specific publication of a PDP
 * configuration. This ID is available during policy evaluation and enables
 * correlation of authorization decisions with the exact policy set that
 * produced them. Explicit IDs exist only in bundle manifests. The pdp.json never
 * carries a configuration ID, and a pdp.json still containing one is rejected.
 * </p>
 * <ul>
 * <li><b>Bundle sources:</b> The ID is read from the bundle manifest and
 * supplied by the caller of {@link #loadFromBundle}.</li>
 * <li><b>Directory sources:</b> The ID is derived from content on every
 * (re)load as {@code dir:<dirName>@<hash16>}, where the hash covers every file
 * the loader reads (pdp.json, SAPL documents, secrets, and extension
 * files).</li>
 * <li><b>Resource sources:</b> The ID is derived the same way as
 * {@code res:<name>@<hash16>}.</li>
 * </ul>
 * <p>
 * Derived IDs are recomputed on every load and never persisted. Identical
 * content always yields the identical ID.
 * </p>
 * <h2>Security: TOCTOU Mitigation</h2>
 * <p>
 * Directory loading validates size limits on actual file content, not pre-read
 * metadata. This prevents time-of-check to
 * time-of-use attacks where an attacker replaces a small file with a large one
 * between size check and content read.
 * </p>
 */
@Slf4j
@UtilityClass
public class PDPConfigurationLoader {

    private static final String      FIELD_ATTRIBUTE_REPOSITORY = "attributeRepository";
    private static final String      FIELD_COMPILER_OPTIONS     = "compilerOptions";
    private static final Set<String> PDP_JSON_FIELDS            = Set.of("algorithm", FIELD_ATTRIBUTE_REPOSITORY,
            FIELD_COMPILER_OPTIONS, "variables", "requiredEngineVersion", "requiredExtensions");
    private static final String      PDP_JSON                   = "pdp.json";
    private static final String      SAPL_EXTENSION             = ".sapl";
    private static final String      SECRETS_SECTION            = "secrets";

    static final int          MAX_PDP_JSON_SIZE_MEBIBYTES = 1024;
    private static final long MAX_PDP_JSON_BYTES          = MAX_PDP_JSON_SIZE_MEBIBYTES * 1024L * 1024L;
    private static final int  READ_BUFFER_SIZE            = 8192;

    static final String ERROR_BUNDLE_CONFIGURATION_ID_REQUIRED   = "Bundle '%s' requires a non-blank configurationId from the bundle manifest.";
    static final String ERROR_BUNDLE_MISSING_PDP_JSON            = "Bundle '%s' is missing pdp.json. Bundles require a pdp.json configuration file.";
    static final String ERROR_CONFIG_FILE_SIZE_EXCEEDS_MAXIMUM   = "%s exceeds maximum size of %d MiB.";
    static final String ERROR_FAILED_TO_LIST_EXTENSION_FILES     = "Failed to list extension files in directory.";
    static final String ERROR_FAILED_TO_LIST_SAPL_FILES          = "Failed to list SAPL files in directory.";
    static final String ERROR_FAILED_TO_PARSE_PDP_JSON           = "Failed to parse pdp.json content.";
    static final String ERROR_FAILED_TO_READ_EXTENSION_FILE      = "Failed to read extension file '%s'.";
    static final String ERROR_FAILED_TO_READ_PDP_JSON            = "Failed to read pdp.json from '%s'.";
    static final String ERROR_FAILED_TO_READ_SAPL_DOCUMENT       = "Failed to read SAPL document '%s'.";
    static final String ERROR_FILE_COUNT_EXCEEDS_MAXIMUM         = "File count exceeds maximum of %d files.";
    static final String ERROR_MIXED_SEALING_IN_DIRECTORY         = "The directory mixes sealed and plaintext secrets files. Seal all secrets or none.";
    static final String ERROR_PDP_JSON_ATTRIBUTE_REPOSITORY_TYPE = "The pdp.json field 'attributeRepository' must be a string or null.";
    static final String ERROR_PDP_JSON_CONFIGURATION_ID_REMOVED  = "The pdp.json must not contain a 'configurationId' field. The configurationId moved to the bundle manifest and is derived from content for directory and resource sources. Remove the field.";
    static final String ERROR_PDP_JSON_CONTENT_REQUIRED          = "The pdp.json content must not be empty.";
    static final String ERROR_PDP_JSON_ENGINE_VERSION_TYPE       = "The pdp.json field 'requiredEngineVersion' must be a string or null.";
    static final String ERROR_PDP_JSON_EXPECTED_OBJECT           = "The pdp.json must contain a JSON object.";
    static final String ERROR_PDP_JSON_FIRST_NOT_ALLOWED         = "FIRST is not allowed as combining algorithm at PDP level. It implies an ordering not present here.";
    static final String ERROR_PDP_JSON_REQUIRED_EXTENSIONS_TYPE  = "The pdp.json field 'requiredExtensions' must be an array of extension name strings.";
    static final String ERROR_PDP_JSON_SECRETS_NOT_ALLOWED       = "The pdp.json must not contain a 'secrets' section. Move the secrets object to 'secrets.json' (sealed: 'secrets.sealed.json').";
    static final String ERROR_PDP_JSON_SECTION_TYPE              = "The pdp.json field '%s' must be an object.";
    static final String ERROR_PDP_JSON_UNKNOWN_FIELD             = "Unknown pdp.json field '%s'.";
    static final String ERROR_SEALED_CONTENT_NOT_SEALED          = "File '%s' is named sealed but its content is not sealed.";
    static final String ERROR_SECRETS_FILE_NOT_OBJECT            = "Secrets file '%s' must contain a JSON object.";
    static final String ERROR_TOTAL_SIZE_EXCEEDS_MAXIMUM         = "Total size of SAPL documents exceeds maximum of %d MB.";

    static final String WARN_DOCUMENT_WITHOUT_FILENAME  = "Skipping SAPL document with no filename: {}.";
    static final String WARN_PDP_JSON_MISSING_ALGORITHM = "The pdp.json does not contain an 'algorithm' field. Using default: {}.";
    static final String WARN_PDP_JSON_NOT_FOUND         = "The pdp.json was not found at '{}'. Using default algorithm: {}.";

    private static final JsonMapper MAPPER = createMapper();

    /**
     * Loads a PDP configuration from a directory path.
     * <p>
     * If pdp.json is present, its {@code algorithm} is used. If pdp.json is
     * absent, the default algorithm {@link CombiningAlgorithm#DEFAULT} is
     * applied. If pdp.json is present but has no {@code algorithm} field, the
     * default algorithm is used with a warning.
     * </p>
     * <p>
     * The configuration ID is derived from the directory content on every
     * (re)load in the format {@code dir:<dirName>@<hash16>}, covering every file
     * this loader reads.
     * </p>
     *
     * @param path
     * the directory containing pdp.json and *.sapl files
     * @param pdpId
     * the PDP identifier to use
     *
     * @return the loaded configuration
     *
     * @throws PDPConfigurationException
     * if loading fails
     */
    public static PDPConfiguration loadFromDirectory(Path path, String pdpId) {
        val pdpJsonPath  = path.resolve(PDP_JSON);
        val pdpJsonFile  = loadPdpJson(pdpJsonPath);
        val pdpJson      = pdpJsonFile.parsed();
        val saplContents = loadSaplDocumentsAsMap(path, pdpJson.validatedCompilerOptions());
        val documents    = new ArrayList<>(saplContents.values());
        val supplements  = loadSupplementsFromDirectory(path);
        validateIntegrity(pdpJson.requiredExtensions(), supplements.extensions().keySet(),
                supplements.extensionSecrets().keySet());

        val files = new HashMap<>(saplContents);
        if (pdpJsonFile.raw() != null) {
            files.put(PDP_JSON, pdpJsonFile.raw());
        }
        files.putAll(supplements.rawFiles());
        val configurationId = deriveFromFiles("dir:" + directoryName(path), files);

        val documentFiles = new HashMap<String, List<String>>();
        saplContents.forEach(
                (name, source) -> documentFiles.computeIfAbsent(source, ignored -> new ArrayList<>()).add(name));
        val pdpJsonProvenancePath = pdpJsonFile.raw() != null ? pdpJsonPath.toString() : null;
        val provenance            = new DirectoryProvenance(path.toString(), pdpJsonProvenancePath, documentFiles);

        return createConfiguration(pdpId, configurationId, pdpJson, documents, supplements, provenance);
    }

    /**
     * Loads a PDP configuration from raw content.
     * <p>
     * The configuration ID is derived from the content in the format
     * {@code res:<sourceName>@<hash16>}, covering the pdp.json content and every
     * SAPL document.
     * </p>
     *
     * @param pdpJsonContent
     * the content of pdp.json (required, must contain algorithm)
     * @param saplDocuments
     * map of filename to SAPL document content
     * @param pdpId
     * the PDP identifier to use
     * @param sourceName
     * the source name for the derived ID (e.g., a resource directory name)
     *
     * @return the loaded configuration
     *
     * @throws PDPConfigurationException
     * if loading fails
     */
    public static PDPConfiguration loadFromContent(String pdpJsonContent, Map<String, String> saplDocuments,
            String pdpId, String sourceName) {
        val pdpJson   = parsePdpJson(pdpJsonContent);
        val documents = validatedDocuments(saplDocuments, pdpJson.validatedCompilerOptions());
        validateIntegrity(pdpJson.requiredExtensions(), Set.of(), Set.of());

        val files = new HashMap<>(saplDocuments);
        files.put(PDP_JSON, pdpJsonContent);
        val configurationId = deriveFromFiles("res:" + sourceName, files);

        return createConfiguration(pdpId, configurationId, pdpJson, documents,
                supplementsWithSecrets(Value.EMPTY_OBJECT), UnknownProvenance.INSTANCE);
    }

    /**
     * Loads a PDP configuration from raw content for bundles.
     * <p>
     * The configuration ID is supplied by the caller from the bundle manifest and
     * is required.
     * </p>
     *
     * @param pdpJsonContent
     * the content of pdp.json (required for bundles)
     * @param secretsJsonContent
     * the content of the bundle's secrets file, or null if the bundle carries none
     * @param saplDocuments
     * map of filename to SAPL document content
     * @param pdpId
     * the PDP identifier to use
     * @param configurationId
     * the configuration ID from the bundle manifest
     *
     * @return the loaded configuration
     *
     * @throws PDPConfigurationException
     * if pdp.json is missing or the configuration ID is blank
     */
    public static PDPConfiguration loadFromBundle(String pdpJsonContent, String secretsJsonContent,
            Map<String, String> saplDocuments, String pdpId, String configurationId) {
        if (pdpJsonContent == null || pdpJsonContent.isBlank()) {
            throw new PDPConfigurationException(ERROR_BUNDLE_MISSING_PDP_JSON.formatted(pdpId));
        }
        if (configurationId == null || configurationId.isBlank()) {
            throw new PDPConfigurationException(ERROR_BUNDLE_CONFIGURATION_ID_REQUIRED.formatted(pdpId));
        }

        val pdpJson = parsePdpJson(pdpJsonContent);

        val secrets = secretsJsonContent != null ? parseSecretsObject(ExtensionFiles.SECRETS_FILE, secretsJsonContent)
                : Value.EMPTY_OBJECT;

        val documents = validatedDocuments(saplDocuments, pdpJson.validatedCompilerOptions());
        return createConfiguration(pdpId, configurationId, pdpJson, documents, supplementsWithSecrets(secrets),
                UnknownProvenance.INSTANCE);
    }

    private static JsonMapper createMapper() {
        return JsonMapper.builder().enable(JsonReadFeature.ALLOW_JAVA_COMMENTS, JsonReadFeature.ALLOW_YAML_COMMENTS)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .addModule(new SaplJacksonModule()).build();
    }

    private static String directoryName(Path path) {
        val fileName = path.toAbsolutePath().normalize().getFileName();
        return fileName != null ? fileName.toString() : "root";
    }

    private static ConfigurationSupplements loadSupplementsFromDirectory(Path directory) {
        val extensions       = new LinkedHashMap<String, Value>();
        val extensionSecrets = new LinkedHashMap<String, Value>();
        val rawFiles         = new LinkedHashMap<String, String>();
        var secrets          = Value.EMPTY_OBJECT;
        var hasPlaintext     = false;
        var hasSealed        = false;

        List<Path> files;
        try (Stream<Path> paths = Files.list(directory)) {
            files = paths.filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_LIST_EXTENSION_FILES, e);
        }

        for (val path : files) {
            val fileNamePath = path.getFileName();
            if (fileNamePath == null) {
                continue;
            }
            val name = fileNamePath.toString();
            if (ExtensionFiles.SECRETS_FILE.equals(name)) {
                hasPlaintext = true;
                val raw = readExtensionFileContent(path);
                rawFiles.put(name, raw);
                secrets = parseSecretsObject(name, raw);
            } else if (ExtensionFiles.SEALED_SECRETS_FILE.equals(name)) {
                hasSealed = true;
                val raw = readExtensionFileContent(path);
                rawFiles.put(name, raw);
                secrets = parseSecretsObject(name, raw);
                requireSealedContent(name, secrets);
            } else if (ExtensionFiles.isSealedExtensionSecretsFile(name)) {
                hasSealed = true;
                val raw = readExtensionFileContent(path);
                rawFiles.put(name, raw);
                val sealedValue = Value.ofJson(raw);
                requireSealedContent(name, sealedValue);
                extensionSecrets.put(ExtensionFiles.sealedExtensionSecretsNameOf(name), sealedValue);
            } else if (ExtensionFiles.isExtensionSecretsFile(name)) {
                hasPlaintext = true;
                val raw = readExtensionFileContent(path);
                rawFiles.put(name, raw);
                extensionSecrets.put(ExtensionFiles.extensionSecretsNameOf(name), ExtensionFiles.valueOf(name, raw));
            } else if (ExtensionFiles.isExtensionFile(name)) {
                val raw = readExtensionFileContent(path);
                rawFiles.put(name, raw);
                extensions.put(ExtensionFiles.extensionNameOf(name), ExtensionFiles.valueOf(name, raw));
            }
        }

        if (hasPlaintext && hasSealed) {
            throw new PDPConfigurationException(ERROR_MIXED_SEALING_IN_DIRECTORY);
        }

        return new ConfigurationSupplements(secrets, extensions, extensionSecrets, rawFiles);
    }

    private static ObjectValue parseSecretsObject(String fileName, String content) {
        if (Value.ofJson(content) instanceof ObjectValue secrets) {
            return secrets;
        }
        throw new PDPConfigurationException(ERROR_SECRETS_FILE_NOT_OBJECT.formatted(fileName));
    }

    private static void requireSealedContent(String fileName, Value value) {
        if (!ValueSealer.hasSealedShape(value)) {
            throw new PDPConfigurationException(ERROR_SEALED_CONTENT_NOT_SEALED.formatted(fileName));
        }
    }

    private record ConfigurationSupplements(
            ObjectValue secrets,
            Map<String, Value> extensions,
            Map<String, Value> extensionSecrets,
            Map<String, String> rawFiles) {}

    private static ConfigurationSupplements supplementsWithSecrets(ObjectValue secrets) {
        return new ConfigurationSupplements(secrets, Map.of(), Map.of(), Map.of());
    }

    private static PDPConfiguration createConfiguration(String pdpId, String configurationId, PdpJsonContent pdpJson,
            List<String> documents, ConfigurationSupplements supplements, ConfigurationProvenance provenance) {
        try {
            return new PDPConfiguration(pdpId, configurationId, pdpJson.algorithm(), pdpJson.compilerOptions(),
                    documents, new PdpData(pdpJson.variables(), supplements.secrets()), supplements.extensions(),
                    supplements.extensionSecrets(), pdpJson.requiredExtensions(), provenance,
                    pdpJson.requiredEngineVersion(), pdpJson.attributeRepository());
        } catch (IllegalArgumentException exception) {
            throw new PDPConfigurationException(exception.getMessage(), exception);
        }
    }

    private static PdpJsonFile loadPdpJson(Path pdpJsonPath) {
        if (!Files.exists(pdpJsonPath)) {
            log.warn(WARN_PDP_JSON_NOT_FOUND, pdpJsonPath, CombiningAlgorithm.DEFAULT.toCanonicalString());
            return new PdpJsonFile(null, new PdpJsonContent(CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                    CompilerOptions.DEFAULTS, Value.EMPTY_OBJECT, null, Set.of(), null));
        }
        try {
            val content = readCappedText(pdpJsonPath);
            return new PdpJsonFile(content, parsePdpJson(content));
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_READ_PDP_JSON.formatted(pdpJsonPath), e);
        }
    }

    private static PdpJsonContent parsePdpJson(String content) {
        if (content == null || content.isBlank()) {
            throw new PDPConfigurationException(ERROR_PDP_JSON_CONTENT_REQUIRED);
        }
        try {
            val node = MAPPER.readTree(content);

            // The migration rejection comes first so a legacy pdp.json always surfaces
            // the migration message, even when other fields are also invalid.
            if (node.has("configurationId")) {
                throw new PDPConfigurationException(ERROR_PDP_JSON_CONFIGURATION_ID_REMOVED);
            }

            if (!node.isObject()) {
                throw new PDPConfigurationException(ERROR_PDP_JSON_EXPECTED_OBJECT);
            }
            validateJsonStrings(node);
            for (val fieldName : node.propertyNames()) {
                if (!PDP_JSON_FIELDS.contains(fieldName) && !SECRETS_SECTION.equals(fieldName)) {
                    throw new PDPConfigurationException(ERROR_PDP_JSON_UNKNOWN_FIELD.formatted(fieldName));
                }
            }

            val algorithm = parseCombiningAlgorithm(node);

            if (node.has(SECRETS_SECTION)) {
                throw new PDPConfigurationException(ERROR_PDP_JSON_SECRETS_NOT_ALLOWED);
            }

            val compilerOptions = parseValueSection(node, FIELD_COMPILER_OPTIONS);
            val variables       = parseValueSection(node, "variables");

            return new PdpJsonContent(algorithm, compilerOptions, validate(compilerOptions), variables,
                    parseRequiredEngineVersion(node), parseRequiredExtensions(node), parseAttributeRepository(node));
        } catch (JacksonException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_PARSE_PDP_JSON, e);
        }
    }

    private static void validateJsonStrings(JsonNode node) {
        if (node.isString()) {
            requireUnicode(node.stringValue());
        } else if (node.isContainer()) {
            node.propertyNames().forEach(PDPConfigurationLoader::requireUnicode);
            node.forEach(PDPConfigurationLoader::validateJsonStrings);
        }
    }

    private static void requireUnicode(String text) {
        // codePoints combines valid pairs, leaving only unpaired surrogates in this range.
        if (text.codePoints().anyMatch(codePoint -> codePoint >= MIN_SURROGATE && codePoint <= MAX_SURROGATE)) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_PARSE_PDP_JSON);
        }
    }

    private static CompilerOptions validate(ObjectValue compilerOptions) {
        try {
            return CompilerOptions.of(compilerOptions);
        } catch (SaplCompilerException invalid) {
            throw new PDPConfigurationException(invalid.getMessage(), invalid);
        }
    }

    private static CombiningAlgorithm parseCombiningAlgorithm(JsonNode node) {
        val algorithmNode = node.get("algorithm");
        if (algorithmNode == null || algorithmNode.isNull()) {
            log.warn(WARN_PDP_JSON_MISSING_ALGORITHM, CombiningAlgorithm.DEFAULT.toCanonicalString());
            return CombiningAlgorithm.DEFAULT;
        }
        if (algorithmNode.has("votingMode") && "FIRST".equals(algorithmNode.path("votingMode").asString())) {
            throw new PDPConfigurationException(ERROR_PDP_JSON_FIRST_NOT_ALLOWED);
        }
        return MAPPER.treeToValue(algorithmNode, CombiningAlgorithm.class);
    }

    private static Set<String> parseRequiredExtensions(JsonNode node) {
        val declaration = node.get("requiredExtensions");
        if (declaration == null) {
            return Set.of();
        }
        if (!declaration.isArray()) {
            throw new PDPConfigurationException(ERROR_PDP_JSON_REQUIRED_EXTENSIONS_TYPE);
        }
        val names = new LinkedHashSet<String>();
        for (val name : declaration) {
            if (!name.isString()) {
                throw new PDPConfigurationException(ERROR_PDP_JSON_REQUIRED_EXTENSIONS_TYPE);
            }
            names.add(name.asString());
        }
        return Set.copyOf(names);
    }

    private static @Nullable String parseRequiredEngineVersion(JsonNode node) {
        val requirement = node.get("requiredEngineVersion");
        if (requirement == null || requirement.isNull()) {
            return null;
        }
        if (!requirement.isString()) {
            throw new PDPConfigurationException(ERROR_PDP_JSON_ENGINE_VERSION_TYPE);
        }
        return requirement.asString();
    }

    private static @Nullable String parseAttributeRepository(JsonNode node) {
        val choice = node.get(FIELD_ATTRIBUTE_REPOSITORY);
        if (choice == null || choice.isNull()) {
            return null;
        }
        if (!choice.isString()) {
            throw new PDPConfigurationException(ERROR_PDP_JSON_ATTRIBUTE_REPOSITORY_TYPE);
        }
        return choice.asString();
    }

    private static ObjectValue parseValueSection(JsonNode node, String sectionName) throws JacksonException {
        val builder = ObjectValue.builder();
        if (node.has(sectionName)) {
            val sectionNode = node.get(sectionName);
            if (!sectionNode.isObject()) {
                throw new PDPConfigurationException(ERROR_PDP_JSON_SECTION_TYPE.formatted(sectionName));
            }
            for (val property : sectionNode.properties()) {
                val value = MAPPER.treeToValue(property.getValue(), Value.class);
                builder.put(property.getKey(), value);
            }
        }
        return builder.build();
    }

    private static List<String> validatedDocuments(Map<String, String> documents, CompilerOptions options) {
        val limits = new DocumentLimits(documents.size(), options);
        documents.values().forEach(limits::checkSize);
        val ordered = documents.entrySet().spliterator().hasCharacteristics(Spliterator.ORDERED);
        return new ArrayList<>(ordered ? documents.values() : new TreeMap<>(documents).values());
    }

    private static Map<String, String> loadSaplDocumentsAsMap(Path directory, CompilerOptions options) {
        List<Path> saplPaths;
        try (Stream<Path> paths = Files.list(directory)) {
            saplPaths = paths.filter(p -> p.toString().endsWith(SAPL_EXTENSION)).filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_LIST_SAPL_FILES, e);
        }

        val limits    = new DocumentLimits(saplPaths.size(), options);
        val documents = new TreeMap<String, String>();
        for (val path : saplPaths) {
            val content = readSaplDocument(path);
            limits.checkSize(content);
            val fileNamePath = path.getFileName();
            if (fileNamePath == null) {
                log.warn(WARN_DOCUMENT_WITHOUT_FILENAME, path);
                continue;
            }
            documents.put(fileNamePath.toString(), content);
        }
        return documents;
    }

    private static final class DocumentLimits {
        private final int maxTotalSizeMegabytes;
        private long      totalSizeBytes;

        private DocumentLimits(int count, CompilerOptions options) {
            if (count > options.maxPolicyDocuments()) {
                throw new PDPConfigurationException(
                        format(Locale.ROOT, ERROR_FILE_COUNT_EXCEEDS_MAXIMUM, options.maxPolicyDocuments()));
            }
            maxTotalSizeMegabytes = options.maxTotalSizeMegabytes();
        }

        private void checkSize(String content) {
            totalSizeBytes += content.getBytes(StandardCharsets.UTF_8).length;
            if (totalSizeBytes > maxTotalSizeMegabytes * 1024L * 1024) {
                throw new PDPConfigurationException(
                        format(Locale.ROOT, ERROR_TOTAL_SIZE_EXCEEDS_MAXIMUM, maxTotalSizeMegabytes));
            }
        }
    }

    private static String readSaplDocument(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_READ_SAPL_DOCUMENT.formatted(path.getFileName()), e);
        }
    }

    private static String readExtensionFileContent(Path path) {
        try {
            return readCappedText(path);
        } catch (IOException e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_READ_EXTENSION_FILE.formatted(path.getFileName()), e);
        }
    }

    private static String readCappedText(Path path) throws IOException {
        enforceConfigFileSize(path, Files.size(path));
        try (val input = Files.newInputStream(path); val output = new ByteArrayOutputStream()) {
            val buffer = new byte[READ_BUFFER_SIZE];
            var total  = 0L;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                enforceConfigFileSize(path, total);
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    private static void enforceConfigFileSize(Path path, long size) {
        if (size > MAX_PDP_JSON_BYTES) {
            throw new PDPConfigurationException(format(Locale.ROOT, ERROR_CONFIG_FILE_SIZE_EXCEEDS_MAXIMUM,
                    path.getFileName(), MAX_PDP_JSON_SIZE_MEBIBYTES));
        }
    }

    private record PdpJsonContent(
            CombiningAlgorithm algorithm,
            ObjectValue compilerOptions,
            CompilerOptions validatedCompilerOptions,
            ObjectValue variables,
            @Nullable String requiredEngineVersion,
            Set<String> requiredExtensions,
            @Nullable String attributeRepository) {}

    private record PdpJsonFile(String raw, PdpJsonContent parsed) {}

}
