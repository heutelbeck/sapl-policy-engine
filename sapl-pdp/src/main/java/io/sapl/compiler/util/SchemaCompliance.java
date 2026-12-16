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

import com.heutelbeck.rustregex4j.RegexLimits;
import io.sapl.api.model.Value;
import io.sapl.schema.Schema;
import io.sapl.schema.SchemaLimits;
import io.sapl.schema.ValidationReason;
import io.sapl.schema.ValidationReport;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Answers whether a value complies with a compiled schema, with an error for a
 * value that could not be checked. Such a value is never reported as
 * not compliant, so that a negated check cannot let it through.
 */
@UtilityClass
public class SchemaCompliance {

    static final String ERROR_VALUE_UNCHECKED = "The value at '%s' was not checked against the keyword at '%s'. Reason: %s.";

    private static final Set<ValidationReason> UNCHECKED_REASONS = EnumSet.of(ValidationReason.DEPTH,
            ValidationReason.REGEX_FAILURE, ValidationReason.REGEX_LIMIT);

    /**
     * Returns the default schema limits with the given regex limits.
     *
     * @param regexLimits the limits for compiling a pattern and searching a text
     * @return the schema limits
     */
    public static SchemaLimits limitsWith(RegexLimits regexLimits) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(defaults.maxValueDepthLevels(), defaults.maxSchemaNodes(), defaults.maxSchemaValues(),
                defaults.maxErrors(), regexLimits);
    }

    /**
     * Checks the value against the schema.
     *
     * @param schema the compiled schema
     * @param value the value to check
     * @return {@code true} if the value complies, {@code false} if it does not,
     * an error if a part of the value could not be checked
     */
    public static Value complianceOf(Schema schema, Value value) {
        if (schema.isValid(value)) {
            return Value.TRUE;
        }
        return uncheckedErrorOf(schema.validate(value)).orElse(Value.FALSE);
    }

    /**
     * Finds the first error that kept a part of the value from being checked.
     *
     * @param report the validation report of the value
     * @return the error that names the part of the value and the reason, or empty
     * if every part was checked
     */
    public static Optional<Value> uncheckedErrorOf(ValidationReport report) {
        return report.errors().stream().filter(error -> UNCHECKED_REASONS.contains(error.reason())).findFirst()
                .map(error -> Value.error(ERROR_VALUE_UNCHECKED, error.valuePointer(), error.schemaPointer(),
                        error.reason()));
    }
}
