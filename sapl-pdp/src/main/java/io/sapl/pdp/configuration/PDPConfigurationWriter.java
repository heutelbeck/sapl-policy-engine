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

import static io.sapl.api.model.ValueJsonMarshaller.toJsonNode;
import static io.sapl.api.model.ValueJsonMarshaller.toJsonString;
import static io.sapl.secrets.ValueSealer.hasSealedShape;
import static java.lang.String.format;
import static tools.jackson.databind.json.JsonMapper.builder;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.secrets.ValueSealer;
import lombok.experimental.UtilityClass;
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
 * Writes the configuration files used by embedded PDPs and bundles.
 */
@UtilityClass
public class PDPConfigurationWriter {

    static final String ERROR_EXTENSION_FILE_COLLISION = "Extension configuration and secrets both use the file '%s'.";
    static final String ERROR_VARIABLE_JSON_INVALID    = "The value of variable '%s' must be exactly one JSON value.";

    private static final JsonMapper MAPPER = builder()
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS, JsonReadFeature.ALLOW_YAML_COMMENTS)
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private static final ObjectReader VARIABLE_READER = MAPPER.reader(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /**
     * Writes a pdp.json containing the combining algorithm.
     *
     * @param algorithm the combining algorithm
     * @return the JSON document
     */
    public static String writePdpJson(CombiningAlgorithm algorithm) {
        return MAPPER.writeValueAsString(configurationWithAlgorithm(algorithm));
    }

    /**
     * Writes a pdp.json containing the combining algorithm and variables.
     *
     * @param algorithm the combining algorithm
     * @param variables the JSON text of each variable by name
     * @return the JSON document
     * @throws IllegalArgumentException if a variable is not exactly one JSON value
     */
    public static String writePdpJson(CombiningAlgorithm algorithm, Map<String, String> variables) {
        val values = MAPPER.createObjectNode();
        variables.forEach((name, json) -> values.set(name, parseVariable(name, json)));
        return MAPPER.writeValueAsString(configurationWithVariables(algorithm, values));
    }

    /**
     * Replaces the required extensions of a pdp.json.
     *
     * @param pdpJson the configuration document
     * @param requiredExtensions the extension names
     * @return the JSON document with the sorted extension names
     * @throws JacksonException if the document cannot be parsed
     * @throws ClassCastException if the JSON value is not an object
     */
    public static String withRequiredExtensions(String pdpJson, Set<String> requiredExtensions) {
        val configuration = (ObjectNode) MAPPER.readTree(pdpJson);
        setRequiredExtensions(configuration, requiredExtensions);
        return MAPPER.writeValueAsString(configuration);
    }

    static Map<String, String> filesOf(PDPConfiguration configuration) {
        val files = new HashMap<String, String>();
        files.put("pdp.json", writePdpJson(configuration));
        val documents = configuration.saplDocuments().stream().sorted().toList();
        for (var i = 0; i < documents.size(); i++) {
            files.put(format(Locale.ROOT, "document-%05d.sapl", i), documents.get(i));
        }

        // Empty objects fit either form, so choose the suffix for all secrets together.
        val secrets       = configuration.data().secrets().expose();
        val sealedSecrets = hasSealedShape(secrets)
                && configuration.extensionSecrets().values().stream().allMatch(ValueSealer::hasSealedShape);
        if (!secrets.isEmpty()) {
            val name = sealedSecrets ? ExtensionFiles.SEALED_SECRETS_FILE : ExtensionFiles.SECRETS_FILE;
            files.put(name, toJsonString(secrets));
        }
        val suffix = sealedSecrets ? ExtensionFiles.SEALED_EXTENSION_SECRETS_SUFFIX
                : ExtensionFiles.EXTENSION_SECRETS_SUFFIX;
        configuration.extensionSecrets().forEach((name, value) -> {
            val fileName = ExtensionFiles.EXTENSION_PREFIX + name + suffix;
            if (configuration.extensions().containsKey(ExtensionFiles.extensionNameOf(fileName))) {
                throw new IllegalArgumentException(ERROR_EXTENSION_FILE_COLLISION.formatted(fileName));
            }
            files.put(fileName, toJsonString(value));
        });
        configuration.extensions().forEach((name, value) -> files
                .put(ExtensionFiles.EXTENSION_PREFIX + name + ExtensionFiles.EXTENSION_SUFFIX, toJsonString(value)));
        return files;
    }

    private static String writePdpJson(PDPConfiguration configuration) {
        val variables = configuration.data().variables();
        val algorithm = configuration.combiningAlgorithm();
        val document  = variables.isEmpty() ? configurationWithAlgorithm(algorithm)
                : configurationWithVariables(algorithm, toJsonNode(variables));
        if (!configuration.compilerOptions().isEmpty()) {
            document.set("compilerOptions", toJsonNode(configuration.compilerOptions()));
        }
        if (configuration.attributeRepository() != null) {
            document.put("attributeRepository", configuration.attributeRepository());
        }
        if (configuration.requiredEngineVersion() != null) {
            document.put("requiredEngineVersion", configuration.requiredEngineVersion());
        }
        if (!configuration.requiredExtensions().isEmpty()) {
            setRequiredExtensions(document, configuration.requiredExtensions());
        }
        return MAPPER.writeValueAsString(document);
    }

    private static void setRequiredExtensions(ObjectNode document, Set<String> requiredExtensions) {
        val names = document.putArray("requiredExtensions");
        requiredExtensions.stream().sorted().forEach(names::add);
    }

    private static ObjectNode configurationWithVariables(CombiningAlgorithm algorithm, JsonNode variables) {
        val configuration = configurationWithAlgorithm(algorithm);
        configuration.set("variables", variables);
        return configuration;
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
