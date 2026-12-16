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
package io.sapl.lsp.sapl.completion;

import io.sapl.api.model.Value;
import lombok.val;

/**
 * A schema and a path into the values it describes, such as the schema of the
 * subject and the path {@code .address} for an expression that reads the
 * address of the subject.
 *
 * @param schema the schema of the value at the root of the path
 * @param path the path in the syntax of the completion proposals, empty for the
 * root
 * @param depthLevels the number of fields and elements on the path
 */
record SchemaAtPath(Value schema, String path, int depthLevels) {

    private static final String ELEMENTS = "[]";

    /**
     * @param schema a schema
     * @return the schema at its root
     */
    static SchemaAtPath of(Value schema) {
        return new SchemaAtPath(schema, "", 0);
    }

    /**
     * @param name the name of a field of the value at the path
     * @return the schema at the path of the field
     */
    SchemaAtPath field(String name) {
        return new SchemaAtPath(schema, path + fieldStep(name), depthLevels + 1);
    }

    /**
     * @return the schema at the path of the elements of the array at the path
     */
    SchemaAtPath elements() {
        return new SchemaAtPath(schema, path + ELEMENTS, depthLevels + 1);
    }

    /**
     * Writes the step to a field as the proposals write it.
     *
     * @param name the name of the field
     * @return the step, such as {@code .name} or {@code .'first name'}
     */
    private static String fieldStep(String name) {
        val escaped = name.replace("\\", "\\\\").replace("\t", "\\t").replace("\b", "\\b").replace("\n", "\\n")
                .replace("\r", "\\r").replace("\f", "\\f").replace("\"", "\\\"").replace("'", "\\'");
        if (escaped.contains(" ")) {
            return ".'" + escaped + "'";
        }
        return "." + escaped;
    }
}
