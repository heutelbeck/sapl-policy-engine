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
import static io.sapl.schema.SchemaTestSupport.NO_VARIABLES;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Generated schemas and values against a validator for all of JSON Schema 2020-12")
class ReferenceValidatorComparisonTests {
    private static final int SCHEMAS_PER_SEED          = 400;
    private static final int VALUES_PER_SCHEMA         = 10;
    private static final int FEWEST_SCHEMAS_IN_PROFILE = SCHEMAS_PER_SEED / 2;

    private static final SchemaRegistry REFERENCE_VALIDATOR = SchemaRegistry
            .withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    private record Disagreement(
            Value schema,
            Value value,
            boolean validityCheck,
            boolean validationReport,
            boolean referenceValidator) {}

    @ValueSource(longs = { 1, 2, 3 })
    @ParameterizedTest(name = "Seed {0}")
    @DisplayName("The validity check, the validation report and the other validator give every value the same validity")
    void agreesWithReferenceValidator(long seed) {
        val generator        = new RandomSchemas(seed);
        val disagreements    = new ArrayList<Disagreement>();
        var schemasInProfile = 0;
        for (var schemaIndex = 0; schemaIndex < SCHEMAS_PER_SEED; schemaIndex++) {
            val schema         = generator.nextSchema();
            val compiledSchema = compileIfInProfile(schema);
            if (compiledSchema.isPresent()) {
                schemasInProfile++;
                disagreements.addAll(disagreementsOn(schema, compiledSchema.get(), generator, schemaIndex));
            }
        }
        val comparedSchemas = schemasInProfile;
        assertThat(disagreements).satisfies(found -> assertThat(found).isEmpty(),
                found -> assertThat(comparedSchemas).isGreaterThan(FEWEST_SCHEMAS_IN_PROFILE));
    }

    private static Optional<Schema> compileIfInProfile(Value schema) {
        try {
            return Optional.of(Schema.compile(schema, NO_VARIABLES, SchemaLimits.defaults()));
        } catch (InvalidSchemaException outsideProfile) {
            return Optional.empty();
        }
    }

    private static List<Disagreement> disagreementsOn(Value schema, Schema compiledSchema, RandomSchemas generator,
            int schemaIndex) {
        val location        = SchemaLocation.of("https://example.org/generated/" + schemaIndex);
        val referenceSchema = REFERENCE_VALIDATOR.getSchema(location, toJsonNode(schema));
        val disagreements   = new ArrayList<Disagreement>();
        for (var valueIndex = 0; valueIndex < VALUES_PER_SCHEMA; valueIndex++) {
            val value              = generator.nextValueFor(schema);
            val validityCheck      = compiledSchema.isValid(value);
            val validationReport   = compiledSchema.validate(value).isValid();
            val referenceValidator = referenceSchema.validate(toJsonNode(value)).isEmpty();
            if (validityCheck != validationReport || validityCheck != referenceValidator) {
                disagreements.add(new Disagreement(schema, value, validityCheck, validationReport, referenceValidator));
            }
        }
        return disagreements;
    }
}
