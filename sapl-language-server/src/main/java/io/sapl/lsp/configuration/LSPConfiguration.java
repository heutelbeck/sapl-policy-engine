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
package io.sapl.lsp.configuration;

import java.util.HashMap;
import java.util.Map;

import lombok.val;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.JsonNode;

import io.sapl.api.documentation.DocumentationBundle;
import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.documentation.EntryType;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.model.Value;

/**
 * Configuration for the SAPL Language Server.
 * Contains function/attribute documentation, environment variables,
 * and the function broker for expression evaluation for a specific PDP
 * configuration.
 *
 * @param configurationId unique identifier for this configuration
 * @param documentationBundle documentation for available functions and
 * attributes
 * @param variables environment variables available in policies
 * @param functionBroker broker for function evaluation during expression
 * analysis
 */
public record LSPConfiguration(
        String configurationId,
        DocumentationBundle documentationBundle,
        Map<String, Value> variables,
        FunctionBroker functionBroker) {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** Cached minimal configuration, loaded once on first access. */
    private static volatile LSPConfiguration minimalInstance;

    /**
     * Creates a configuration with all standard SAPL libraries loaded.
     * The configuration is cached and reused for subsequent calls.
     *
     * @return a configuration with all standard function libraries and PIPs
     */
    public static LSPConfiguration minimal() {
        if (minimalInstance == null) {
            synchronized (LSPConfiguration.class) {
                if (minimalInstance == null) {
                    minimalInstance = StandardLibrariesLoader.loadStandardConfiguration("");
                }
            }
        }
        return minimalInstance;
    }

    /**
     * Builds a map from function code templates to their return type schemas.
     *
     * @return map of code template to schema, or empty map if no schemas defined
     */
    public Map<String, JsonNode> getFunctionSchemas() {
        val schemas = new HashMap<String, JsonNode>();
        for (val library : documentationBundle.functionLibraries()) {
            for (val entry : library.entries()) {
                val schemaString = entry.schema();
                if (schemaString != null && !schemaString.isBlank()) {
                    val jsonSchema = parseSchema(schemaString);
                    if (jsonSchema != null) {
                        schemas.put(entry.codeTemplate(library.name()), jsonSchema);
                    }
                }
            }
        }
        return schemas;
    }

    /**
     * Builds a map from attribute code templates to their return type schemas.
     *
     * @return map of code template to schema, or empty map if no schemas defined
     */
    public Map<String, JsonNode> getAttributeSchemas() {
        val schemas = new HashMap<String, JsonNode>();
        for (val pip : documentationBundle.policyInformationPoints()) {
            addAttributeSchemasFromPip(schemas, pip);
        }
        return schemas;
    }

    private void addAttributeSchemasFromPip(Map<String, JsonNode> schemas, LibraryDocumentation pip) {
        for (val entry : pip.entries()) {
            if (isAttributeEntry(entry)) {
                addSchemaIfPresent(schemas, entry.schema(), entry.codeTemplate(pip.name()));
            }
        }
    }

    private boolean isAttributeEntry(EntryDocumentation entry) {
        return entry.type() == EntryType.ATTRIBUTE || entry.type() == EntryType.ENVIRONMENT_ATTRIBUTE;
    }

    private void addSchemaIfPresent(Map<String, JsonNode> schemas, String schemaString, String codeTemplate) {
        if (schemaString != null && !schemaString.isBlank()) {
            val jsonSchema = parseSchema(schemaString);
            if (jsonSchema != null) {
                schemas.put(codeTemplate, jsonSchema);
            }
        }
    }

    private JsonNode parseSchema(String schemaString) {
        try {
            return MAPPER.readTree(schemaString);
        } catch (Exception e) {
            // A documented schema that is not valid JSON offers no completion
            // proposals. It must not break the configuration.
            return null;
        }
    }

}
