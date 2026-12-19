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
package io.sapl.compiler.document;

import java.io.Serial;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.SourceLocation;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.grammar.antlr.validation.Problem;

/** A validation problem found while constructing or checking a document's syntax tree. */
final class DocumentValidationException extends SaplCompilerException {

    @Serial
    private static final long serialVersionUID = SaplVersion.VERSION_UID;

    static final String INVALID_PARSE_TREE = "invalid-parse-tree";

    private final String code;

    DocumentValidationException(String code, String message, SourceLocation location) {
        this(code, message, null, location);
    }

    DocumentValidationException(String code, String message, Throwable cause, SourceLocation location) {
        super(message, cause, location);
        this.code = code;
    }

    DocumentValidationException(Problem problem, SourceLocation location) {
        this(problem.code(), problem.message(), location);
    }

    String code() {
        return code;
    }

}
