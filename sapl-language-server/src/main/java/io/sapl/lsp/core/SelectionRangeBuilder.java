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

import static io.sapl.lsp.core.TokenPositions.containingRange;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SelectionRange;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Builds selection range chains from ANTLR parse trees.
 */
@UtilityClass
public class SelectionRangeBuilder {

    /**
     * Builds a selection range chain for the given position in the parse tree.
     *
     * @param root the parse tree root
     * @param position the cursor position (0-based line and character)
     * @return the innermost selection range with parent chain, or null if position
     * is outside the tree
     */
    public static SelectionRange buildSelectionRange(ParseTree root, Position position) {
        return buildSelectionRange(root, position, null);
    }

    private static SelectionRange buildSelectionRange(ParseTree node, Position position, SelectionRange parent) {
        if (!(node instanceof ParserRuleContext context)) {
            return null;
        }
        val range = containingRange(context, position);
        if (range == null) {
            return null;
        }
        val selection = new SelectionRange(range, parent);
        for (var index = 0; index < context.getChildCount(); index++) {
            val child = buildSelectionRange(context.getChild(index), position, selection);
            if (child != null) {
                return child;
            }
        }
        return selection;
    }

}
