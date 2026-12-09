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
package io.sapl.api.model.jackson;

import java.util.List;
import java.util.Map;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import lombok.val;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Jackson serializer for PDPConfiguration.
 * <p>
 * Serializes a PDPConfiguration to JSON with the following structure:
 *
 * <pre>{@code
 * {
 *   "pdpId": "production",
 *   "configurationId": "v1.0",
 *   "requiredEngineVersion": ">=5.0.0",
 *   "combiningAlgorithm": {
 *     "votingMode": "PRIORITY_DENY",
 *     "defaultDecision": "ABSTAIN",
 *     "errorHandling": "PROPAGATE"
 *   },
 *   "compilerOptions": {
 *     "indexing": "AUTO",
 *     "unrollInOperator": false,
 *     "minPoliciesForIndexing": 10,
 *     "maxIndexNodes": 500000
 *   },
 *   "saplDocuments": ["policy access-control...", "policy audit-log..."],
 *   "variables": {
 *     "serverUrl": "https://api.example.com",
 *     "maxRetries": 3
 *   },
 *   "secrets": {
 *     "apiKey": "secret-value"
 *   }
 * }
 * }</pre>
 *
 * The optional requiredEngineVersion and attributeRepository fields are
 * omitted when null.
 */
public class PDPConfigurationSerializer extends StdSerializer<PDPConfiguration> {

    private final ValueSerializer valueSerializer = new ValueSerializer();

    /**
     * Default constructor required by Jackson 3.
     */
    public PDPConfigurationSerializer() {
        super(PDPConfiguration.class);
    }

    @Override
    public void serialize(PDPConfiguration configuration, JsonGenerator generator, SerializationContext serializers) {
        generator.writeStartObject();

        generator.writeStringProperty("pdpId", configuration.pdpId());
        generator.writeStringProperty("configurationId", configuration.configurationId());
        if (configuration.requiredEngineVersion() != null) {
            generator.writeStringProperty("requiredEngineVersion", configuration.requiredEngineVersion());
        }
        if (configuration.attributeRepository() != null) {
            generator.writeStringProperty("attributeRepository", configuration.attributeRepository());
        }

        generator.writeName("combiningAlgorithm");
        serializeCombiningAlgorithm(configuration.combiningAlgorithm(), generator);

        if (!configuration.compilerOptions().isEmpty()) {
            generator.writeName("compilerOptions");
            valueSerializer.serialize(configuration.compilerOptions(), generator, serializers);
        }

        generator.writeName("saplDocuments");
        serializeStringList(configuration.saplDocuments(), generator);

        generator.writeName("variables");
        serializeValueMap(configuration.data().variables(), generator, serializers);

        generator.writeName("secrets");
        serializeValueMap(configuration.data().secrets().expose(), generator, serializers);

        if (!configuration.extensions().isEmpty()) {
            generator.writeName("extensions");
            serializeValueMap(configuration.extensions(), generator, serializers);
        }
        if (!configuration.extensionSecrets().isEmpty()) {
            generator.writeName("extensionSecrets");
            serializeValueMap(configuration.extensionSecrets(), generator, serializers);
        }
        if (!configuration.requiredExtensions().isEmpty()) {
            generator.writeName("requiredExtensions");
            serializeStringList(configuration.requiredExtensions().stream().sorted().toList(), generator);
        }

        generator.writeEndObject();
    }

    private void serializeCombiningAlgorithm(CombiningAlgorithm algorithm, JsonGenerator generator) {
        generator.writeStartObject();
        generator.writeStringProperty("votingMode", algorithm.votingMode().name());
        generator.writeStringProperty("defaultDecision", algorithm.defaultDecision().name());
        generator.writeStringProperty("errorHandling", algorithm.errorHandling().name());
        generator.writeEndObject();
    }

    private void serializeStringList(List<String> strings, JsonGenerator generator) {
        generator.writeStartArray();
        for (val string : strings) {
            generator.writeString(string);
        }
        generator.writeEndArray();
    }

    private void serializeValueMap(Map<String, Value> map, JsonGenerator generator, SerializationContext serializers) {
        generator.writeStartObject();
        for (val entry : map.entrySet()) {
            generator.writeName(entry.getKey());
            valueSerializer.serialize(entry.getValue(), generator, serializers);
        }
        generator.writeEndObject();
    }
}
