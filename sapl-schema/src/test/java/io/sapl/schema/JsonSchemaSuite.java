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

import static java.nio.file.Files.readString;
import static java.nio.file.Files.walk;
import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/** Reads the schemas of the JSON Schema Test Suite that apply to 2020-12. */
@UtilityClass
class JsonSchemaSuite {
    private static final int TARGET_DIALECT_YEAR = 2020;

    /**
     * One schema of the suite with its examples.
     *
     * @param suiteCaseId the path of the file below the directory of the suite,
     * followed by the zero-based index of the schema in that file
     * @param schema the schema
     * @param examples objects that hold a value as data and its expected
     * validity as valid
     */
    record SuiteSchema(String suiteCaseId, Value schema, ArrayValue examples) {}

    /** How a constraint of the suite relates the dialects it applies to with the year it names. */
    private enum Applicability {
        UP_TO("<="),
        ONLY("="),
        FROM("");

        private final String prefix;

        Applicability(String prefix) {
            this.prefix = prefix;
        }

        static Applicability of(String constraint) {
            if (constraint.startsWith(UP_TO.prefix)) {
                return UP_TO;
            }
            if (constraint.startsWith(ONLY.prefix)) {
                return ONLY;
            }
            return FROM;
        }

        int yearOf(String constraint) {
            return Integer.parseInt(constraint.substring(prefix.length()));
        }

        boolean includes(int dialectYear, int constraintYear) {
            return switch (this) {
            case UP_TO -> dialectYear <= constraintYear;
            case ONLY  -> dialectYear == constraintYear;
            case FROM  -> dialectYear >= constraintYear;
            };
        }
    }

    static List<SuiteSchema> schemas(Path directory) throws IOException {
        val schemas = new ArrayList<SuiteSchema>();
        try (val files = walk(directory)) {
            for (val file : files.filter(path -> path.toString().endsWith(".json")).sorted().toList()) {
                val name   = directory.relativize(file).toString().replace('\\', '/');
                val groups = (ArrayValue) requireNonNull(((ObjectValue) Value.ofJson(readString(file))).get("tests"));
                for (var index = 0; index < groups.size(); index++) {
                    val group = (ObjectValue) groups.get(index);
                    if (appliesToTargetDialect(group.get("compatibility"))) {
                        schemas.add(new SuiteSchema(name + "/" + index, group.get("schema"),
                                (ArrayValue) requireNonNull(group.get("tests"))));
                    }
                }
            }
        }
        return schemas;
    }

    /**
     * The suite states compatibility as a list of constraints such as
     * {@code 6,<=2019}. A bare year means from that dialect on, {@code =} only
     * that dialect and {@code <=} up to that dialect. The constraints are read
     * in order, and the first one that names the target dialect or a later one
     * decides.
     */
    private static boolean appliesToTargetDialect(Value compatibility) {
        if (compatibility == null) {
            return true;
        }
        var applies = true;
        for (val constraint : ((TextValue) compatibility).value().split(",")) {
            val applicability  = Applicability.of(constraint);
            val constraintYear = applicability.yearOf(constraint);
            applies = applicability.includes(TARGET_DIALECT_YEAR, constraintYear);
            if (TARGET_DIALECT_YEAR <= constraintYear) {
                break;
            }
        }
        return applies;
    }
}
