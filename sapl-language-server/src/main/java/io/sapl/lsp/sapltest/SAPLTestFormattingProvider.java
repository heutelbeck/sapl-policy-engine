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
package io.sapl.lsp.sapltest;

import static io.sapl.lsp.core.TokenPositions.rangeOf;

import java.util.List;

import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;

import io.sapl.lsp.core.ParsedDocument;
import lombok.val;

/**
 * Provides document formatting for SAPLTest documents.
 * Formats only when there are no parse errors (validation errors are
 * acceptable).
 */
class SAPLTestFormattingProvider {

    /**
     * Provides formatting edits for a SAPLTest document.
     * Returns an empty list if the document has parse errors.
     *
     * @param document the parsed document
     * @return list of text edits to apply
     */
    List<TextEdit> provideFormatting(ParsedDocument document) {
        if (!document.getParseErrors().isEmpty()) {
            return List.of();
        }

        if (!(document instanceof SAPLTestParsedDocument testDocument)) {
            return List.of();
        }

        val visitor   = new SAPLTestFormattingVisitor(testDocument.getTokenStream());
        val formatted = visitor.visitSaplTest(testDocument.getSaplTestParseTree());

        val end   = rangeOf(document.getTokens().getLast()).getStart();
        val range = new Range(new Position(0, 0), end);
        return List.of(new TextEdit(range, formatted));
    }

}
