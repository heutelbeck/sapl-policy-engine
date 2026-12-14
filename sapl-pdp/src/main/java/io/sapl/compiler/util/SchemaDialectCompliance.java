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
package io.sapl.compiler.util;

import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaException;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.dialect.Dialect;
import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;

/**
 * Tells whether a JSON schema is a schema of its dialect, which it is if it
 * complies with the meta-schema of that dialect. The schema validator reads a
 * schema that does not comply and ignores or misreads the keywords at fault,
 * so a mistake in a schema would accept or reject values unnoticed.
 */
@UtilityClass
public class SchemaDialectCompliance {

    static final String ERROR_INVALID_SCHEMA = "The schema '%s' does not comply with '%s' at '%s'.";

    // The text of a draft 4 schema is read again, so its numbers must stay exact.
    private static final JsonMapper EXACT_MAPPER = JsonMapper.builder()
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    // The meta-schemas of JSON Schema are the same for every schema, so they are read
    // once. Their patterns are no patterns of a policy, so the default limits of regular
    // expressions hold for them, whatever limits hold for the schema.
    private static final SchemaRegistry META_SCHEMAS = SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_2020_12, builder -> {
                builder.nodeReader(reader -> reader.jsonMapper(EXACT_MAPPER));
                LinearRegularExpressionFactory.applyTo(builder);
            });

    /**
     * Describes the first place where a schema does not comply with the
     * meta-schema of its dialect.
     *
     * @param registry the registry the schema was read with. It loads the
     * meta-schema of a dialect that is none of JSON Schema itself.
     * @param schema the schema
     * @param name the name of the schema in the description
     * @return the reason as a sentence for a message to end with, or empty if the
     * schema complies
     * @throws SchemaException if the meta-schema cannot be loaded or applied
     */
    public static Optional<String> problemOf(SchemaRegistry registry, Schema schema, String name) {
        val dialect = schema.getSchemaContext().getDialect();
        val errors  = violationsOfMetaSchema(metaSchemaOf(dialect, registry), dialect, schema);
        if (errors.isEmpty()) {
            return Optional.empty();
        }
        return Optional
                .of(ERROR_INVALID_SCHEMA.formatted(name, dialect.getId(), errors.getFirst().getInstanceLocation()));
    }

    private static List<Error> violationsOfMetaSchema(Schema metaSchema, Dialect dialect, Schema schema) {
        val node = schema.getSchemaNode();
        try {
            // Draft 4 tells an integer from a decimal by how the number is written, and a
            // value holds both alike. So the text of the schema is validated there.
            if (dialect.getSpecificationVersion() == SpecificationVersion.DRAFT_4) {
                return metaSchema.validate(node.toString(), InputFormat.JSON);
            }
            return metaSchema.validate(node);
        } catch (SchemaException e) {
            throw e;
        } catch (RuntimeException e) {
            // The validator fails on a number it cannot read as the meta-schema demands.
            throw new SchemaException(e);
        }
    }

    private static Schema metaSchemaOf(Dialect dialect, SchemaRegistry registry) {
        val id       = dialect.getId();
        val location = SchemaLocation.of(id);
        if (SpecificationVersion.fromDialectId(id).isPresent()) {
            return META_SCHEMAS.getSchema(location);
        }
        return registry.getSchema(location);
    }
}
