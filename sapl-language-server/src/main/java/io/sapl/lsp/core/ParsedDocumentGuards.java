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
package io.sapl.lsp.core;

import static io.sapl.compiler.util.TrojanSourceUtil.bidirectionalControlErrorsInCodeUnits;
import static io.sapl.grammar.antlr.validation.SourcePosition.endOf;
import static io.sapl.grammar.antlr.validation.SyntaxError.documentWide;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import io.sapl.compiler.document.DocumentCompiler;
import io.sapl.grammar.antlr.validation.SyntaxError;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Pre-parse guards shared by the SAPL and SAPL-test parsed documents. The
 * editor compiles arbitrary, untrusted text on every keystroke, so the same
 * protections the bundle/compile path enforces must apply here. Unlike that
 * path, which rejects the document outright, the editor surfaces each problem
 * as an error diagnostic so the author can see and fix it.
 */
@UtilityClass
public class ParsedDocumentGuards {

    static final String ERROR_TOO_LARGE = "Document exceeds the maximum size of %s bytes.";

    /**
     * Checks whether a document is larger than the compiler accepts.
     *
     * @param content the document text
     * @return true if the UTF-8 encoded document exceeds the maximum document size
     */
    public static boolean exceedsMaxLength(String content) {
        return content.getBytes(StandardCharsets.UTF_8).length > DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES;
    }

    /**
     * Diagnostics that can be determined before parsing: oversized input and
     * bidirectional control characters.
     *
     * @param content the document text
     * @return the diagnostics found, or an empty list for clean input
     */
    public static List<SyntaxError> preParseDiagnostics(String content) {
        val diagnostics = new ArrayList<SyntaxError>();
        if (exceedsMaxLength(content)) {
            diagnostics.add(documentWide("document-too-large", endOf(content, true),
                    ERROR_TOO_LARGE.formatted(DocumentCompiler.MAX_DOCUMENT_SIZE_BYTES)));
        }
        for (val error : bidirectionalControlErrorsInCodeUnits(content)) {
            diagnostics.add(new SyntaxError(error.code(), error.start(), error.end(), error.message()));
        }
        return diagnostics;
    }

}
