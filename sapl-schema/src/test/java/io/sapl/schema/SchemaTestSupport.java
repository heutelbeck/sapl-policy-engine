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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.provider.Arguments;

import com.heutelbeck.rustregex4j.RegexLimits;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

@UtilityClass
class SchemaTestSupport {
    static final Map<String, Value> NO_VARIABLES = Map.of();

    /** Reads JSON that is written with single quotes in place of double quotes. */
    static Value json(String singleQuotedJson) {
        return Value.ofJson(singleQuotedJson.replace('\'', '"'));
    }

    static Schema compile(String schema) {
        return compile(schema, SchemaLimits.defaults());
    }

    static Schema compile(String schema, SchemaLimits limits) {
        return Schema.compile(json(schema), NO_VARIABLES, limits);
    }

    static SchemaLimits withMaxValueDepthLevels(int maxValueDepthLevels) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(maxValueDepthLevels, defaults.maxSchemaNodes(), defaults.maxSchemaValues(),
                defaults.maxErrors(), defaults.regexLimits());
    }

    static SchemaLimits withMaxSchemaNodes(int maxSchemaNodes) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(defaults.maxValueDepthLevels(), maxSchemaNodes, defaults.maxSchemaValues(),
                defaults.maxErrors(), defaults.regexLimits());
    }

    static SchemaLimits withMaxSchemaValues(int maxSchemaValues) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(defaults.maxValueDepthLevels(), defaults.maxSchemaNodes(), maxSchemaValues,
                defaults.maxErrors(), defaults.regexLimits());
    }

    static SchemaLimits withMaxErrors(int maxErrors) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(defaults.maxValueDepthLevels(), defaults.maxSchemaNodes(), defaults.maxSchemaValues(),
                maxErrors, defaults.regexLimits());
    }

    static SchemaLimits withRegexLimits(RegexLimits regexLimits) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(defaults.maxValueDepthLevels(), defaults.maxSchemaNodes(), defaults.maxSchemaValues(),
                defaults.maxErrors(), regexLimits);
    }

    /** Puts the requirement that the cases share in front of the arguments of each case. */
    static Stream<Arguments> requirement(String requirement, Arguments... cases) {
        return Arrays.stream(cases).map(
                example -> arguments(Stream.concat(Stream.of(requirement), Arrays.stream(example.get())).toArray()));
    }

    static Stream<Value> nonJsonValues() {
        return Stream.of(Value.UNDEFINED, Value.error("Invalid input."));
    }

    static Value arrayOf(Value... elements) {
        return Value.ofArray(elements);
    }

    static Value objectWithNullName() {
        return ObjectValue.builder().put(null, Value.ONE).build();
    }

    static Value nestedArrays(int levels, Value innermost) {
        var value = innermost;
        for (var level = 0; level < levels; level++) {
            value = arrayOf(value);
        }
        return value;
    }

    /** An error at a keyword that the schema itself holds. */
    static ValidationError error(String valuePointer, String schemaPointer, ValidationReason reason) {
        return new ValidationError(valuePointer, schemaPointer, reason, null, null);
    }

    /** The validity check and the validation report must agree. */
    static void assertValidity(Schema schema, Value value, boolean expectedValidity) {
        assertThat(schema.isValid(value)).as("validity check").isEqualTo(expectedValidity).satisfies(
                isValid -> assertThat(schema.validate(value).isValid()).as("validation report").isEqualTo(isValid));
    }

    static void assertReport(Schema schema, Value value, ValidationReport expectedReport) {
        assertThat(schema.validate(value)).isEqualTo(expectedReport).satisfies(
                report -> assertThat(schema.isValid(value)).as("validity check").isEqualTo(report.isValid()));
    }

    /** The report holds exactly the errors, in their order, and none was left out. */
    static void assertErrors(Schema schema, Value value, ValidationError... expectedErrors) {
        assertReport(schema, value, new ValidationReport(List.of(expectedErrors), false));
    }

    static void assertValidation(String schema, String value, List<ValidationError> expectedErrors) {
        assertReport(compile(schema), json(value), new ValidationReport(expectedErrors, false));
    }

    static void assertRejected(String schema, SchemaProblem problem, String schemaPointer) {
        assertRejected(json(schema), NO_VARIABLES, SchemaLimits.defaults(), problem, schemaPointer);
    }

    /** The schema itself holds the problem. */
    static void assertRejected(Value schema, Map<String, Value> variables, SchemaLimits limits, SchemaProblem problem,
            String schemaPointer) {
        assertRejectedInVariable(schema, variables, limits, problem, schemaPointer, null, null);
    }

    static void assertRejectedInVariable(Value schema, Map<String, Value> variables, SchemaLimits limits,
            SchemaProblem problem, String schemaPointer, String variable, String referencePointer) {
        assertThatExceptionOfType(InvalidSchemaException.class)
                .isThrownBy(() -> Schema.compile(schema, variables, limits))
                .satisfies(failure -> assertThat(failure)
                        .extracting(InvalidSchemaException::problem, InvalidSchemaException::schemaPointer,
                                InvalidSchemaException::variable, InvalidSchemaException::referencePointer)
                        .containsExactly(problem, schemaPointer, variable, referencePointer));
    }

    /** The proposals hold exactly the paths, in their order, and none was left out. */
    static void assertProposalPaths(Schema schema, String pathPrefix, int maxPathDepthLevels, String... expectedPaths) {
        assertThat(schema.allProposals(pathPrefix, maxPathDepthLevels)).satisfies(
                proposals -> assertThat(proposals.entries()).extracting(Proposal::path).containsExactly(expectedPaths),
                proposals -> assertThat(proposals.isTruncated()).isFalse());
    }
}
