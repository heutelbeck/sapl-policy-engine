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
package io.sapl.schema;

import static io.sapl.api.model.ValueJsonMarshaller.toJsonNode;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.function.Consumer;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** The meta-schema that the module ships, loaded into a validator for JSON Schema 2020-12. */
@UtilityClass
class ProfileMetaSchema {
    static final String RESOURCE_PATH = "/io/sapl/schema/profile/5.0.0/sapl-schema-profile.schema.json";
    static final String ID            = "https://sapl.io/schemas/5.0.0/sapl-schema-profile.schema.json";
    static final String DIALECT       = "https://json-schema.org/draft/2020-12/schema";

    private static final SchemaRegistry REGISTRY = SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private static final JsonNode       DOCUMENT = load();
    private static final Schema         PROFILE  = REGISTRY.getSchema(SchemaLocation.of(ID), DOCUMENT);

    private record PendingCopy(Value source, Consumer<JsonNode> destination) {}

    private static JsonNode load() {
        try (val stream = ProfileMetaSchema.class.getResourceAsStream(RESOURCE_PATH)) {
            return toJsonNode(Value.ofJson(new String(requireNonNull(stream).readAllBytes(), UTF_8)));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static JsonNode document() {
        return DOCUMENT;
    }

    /** @return whether the document is valid under the official meta-schema of JSON Schema 2020-12 */
    static boolean isValidUnderDialect() {
        return REGISTRY.getSchema(SchemaLocation.of(DIALECT)).validate(DOCUMENT).isEmpty();
    }

    static boolean matches(Value schema) {
        return PROFILE.validate(toJsonNode(schema)).isEmpty();
    }

    /**
     * Checks a schema that is nested too deep for the validator, level by
     * level. The schema of a level is checked with its {@code items} replaced by
     * {@code true}, and below the root as the {@code items} of an array schema.
     * So every level is checked in the place it has, and no check descends
     * more than one level.
     *
     * @return whether the schema of every level matches
     */
    static boolean matchesEachItemsSubschema(Value schema) {
        var schemaOfLevel = schema;
        while (schemaOfLevel instanceof ObjectValue keywords && keywords.containsKey("items")) {
            val withoutDeeperLevels = ObjectValue.builder().putAll(keywords).put("items", Value.TRUE).build();
            if (!matchesInItsPlace(withoutDeeperLevels, schemaOfLevel == schema)) {
                return false;
            }
            schemaOfLevel = keywords.get("items");
        }
        return matchesInItsPlace(schemaOfLevel, schemaOfLevel == schema);
    }

    private static boolean matchesInItsPlace(Value schema, boolean isRoot) {
        if (isRoot) {
            return matches(schema);
        }
        return matches(ObjectValue.builder().put("type", Value.of("array")).put("items", schema).build());
    }

    /**
     * Checks a schema that holds a literal nested deeper than the conversion of
     * SAPL values to JSON allows. The schema is converted without recursion.
     */
    static boolean matchesWithDeepLiteral(Value schema) {
        val factory = JsonNodeFactory.instance;
        val holder  = factory.arrayNode();
        val pending = new ArrayDeque<PendingCopy>();
        pending.push(new PendingCopy(schema, holder::add));
        while (!pending.isEmpty()) {
            val copy = pending.pop();
            switch (copy.source()) {
            case ArrayValue elements -> {
                val array = factory.arrayNode();
                copy.destination().accept(array);
                for (var index = elements.size() - 1; index >= 0; index--) {
                    pending.push(new PendingCopy(elements.get(index), array::add));
                }
            }
            case ObjectValue fields  -> {
                val object = factory.objectNode();
                copy.destination().accept(object);
                fields.forEach((name, value) -> pending.push(new PendingCopy(value, field -> object.set(name, field))));
            }
            default                  -> copy.destination().accept(toJsonNode(copy.source()));
            }
        }
        return PROFILE.validate(holder.get(0)).isEmpty();
    }
}
