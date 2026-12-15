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

import org.jspecify.annotations.Nullable;

/** A JSON Pointer into the schema, into a variable schema or into a value that is checked. */
sealed class Pointer extends SegmentChain<Pointer> {
    private Pointer(@Nullable Pointer parent, String segment) {
        super(parent, segment);
    }

    /** @return the root of a value or of the schema */
    static Pointer root() {
        return new Pointer(null, "");
    }

    /** @return the root of a variable schema, with the reference that first led to it */
    static Pointer rootOfVariable(String variable, Pointer referencePointer) {
        return new VariableSchemaRoot(variable, referencePointer);
    }

    Pointer at(String token) {
        return new Pointer(this, "/" + token.replace("~", "~0").replace("/", "~1"));
    }

    Pointer at(int index) {
        return new Pointer(this, "/" + index);
    }

    /** @return the name of the variable whose schema holds this pointer, or null if the schema holds it */
    @Nullable
    String variable() {
        if (documentRoot() instanceof VariableSchemaRoot root) {
            return root.variable;
        }
        return null;
    }

    /**
     * @return the pointer of the first reference in the schema that led to
     * the variable schema that holds this pointer, or null if the schema
     * holds it
     */
    @Nullable
    String referencePointer() {
        if (!(documentRoot() instanceof VariableSchemaRoot root)) {
            return null;
        }
        var referencePointer = root.referencePointer;
        // A variable schema can be reached through another variable schema.
        while (referencePointer.documentRoot() instanceof VariableSchemaRoot outer) {
            referencePointer = outer.referencePointer;
        }
        return referencePointer.text();
    }

    InvalidSchemaException problem(SchemaProblem problem) {
        return new InvalidSchemaException(problem, text(), variable(), referencePointer());
    }

    private Pointer documentRoot() {
        var pointer = this;
        var parent  = pointer.parent();
        while (parent != null) {
            pointer = parent;
            parent  = pointer.parent();
        }
        return pointer;
    }

    private static final class VariableSchemaRoot extends Pointer {
        private final String  variable;
        private final Pointer referencePointer;

        private VariableSchemaRoot(String variable, Pointer referencePointer) {
            super(null, "");
            this.variable         = variable;
            this.referencePointer = referencePointer;
        }
    }
}
