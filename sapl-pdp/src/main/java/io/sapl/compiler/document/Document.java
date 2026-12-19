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

import io.sapl.ast.SaplDocument;
import io.sapl.grammar.antlr.SAPLParser.PolicyOnlyElementContext;
import io.sapl.grammar.antlr.SAPLParser.PolicySetElementContext;
import io.sapl.grammar.antlr.SAPLParser.SaplContext;
import io.sapl.grammar.antlr.validation.SyntaxError;
import io.sapl.grammar.antlr.validation.ValidationError;

import java.util.List;
import java.util.stream.Stream;

import static java.util.stream.Collectors.joining;

import static io.sapl.compiler.util.StringsUtil.unquoteString;

/**
 * Represents a parsed SAPL document with its parse tree and validation status.
 *
 * @param sapl the ANTLR parse tree
 * @param saplDocument optimized AST
 * @param source the original source text
 * @param syntaxErrors list of syntax errors from parsing
 * @param validationErrors list of semantic validation errors
 */
public record Document(
        SaplContext sapl,
        SaplDocument saplDocument,
        String source,
        List<SyntaxError> syntaxErrors,
        List<ValidationError> validationErrors) {

    static final String NO_ERRORS = "OK";

    /**
     * @return syntax errors followed by validation errors, one per line, or {@code OK} for a valid document
     */
    public String errorMessage() {
        if (!isInvalid()) {
            return NO_ERRORS;
        }
        return Stream.concat(syntaxErrors.stream(), validationErrors.stream()).map(Object::toString)
                .collect(joining("\n"));
    }

    /**
     * @return true if the document has any syntax or validation errors.
     */
    public boolean isInvalid() {
        return !syntaxErrors.isEmpty() || !validationErrors.isEmpty();
    }

    /**
     * @return the document type based on the parse tree content.
     */
    public DocumentType type() {
        if (isInvalid() || sapl == null) {
            return DocumentType.INVALID;
        }
        return switch (sapl.policyElement()) {
        case PolicyOnlyElementContext ignored -> DocumentType.POLICY;
        case PolicySetElementContext ignored  -> DocumentType.POLICY_SET;
        case null, default                    -> DocumentType.INVALID;
        };
    }

    /**
     * Extracts the document name from the parse tree.
     *
     * @return the document name, or null if not available
     */
    public String name() {
        if (sapl == null) {
            return null;
        }
        return switch (sapl.policyElement()) {
        case PolicyOnlyElementContext p when p.policy().saplName != null     ->
            unquoteString(p.policy().saplName.getText());
        case PolicySetElementContext ps when ps.policySet().saplName != null ->
            unquoteString(ps.policySet().saplName.getText());
        case null, default                                                   -> null;
        };
    }
}
