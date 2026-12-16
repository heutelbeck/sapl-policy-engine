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
import io.sapl.grammar.antlr.SAPLParser.ExpressionContext;
import io.sapl.lsp.configuration.LSPConfiguration;
import io.sapl.lsp.sapl.evaluation.ExpressionEvaluator;
import io.sapl.schema.InvalidSchemaException;
import io.sapl.schema.Proposal;
import io.sapl.schema.Schema;
import io.sapl.schema.SchemaLimits;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.util.List;
import java.util.Map;

/**
 * Generates code completion proposals from schemas of the SAPL profile of JSON
 * Schema. A reference {@code sapl:variable:name} in a schema names the schema
 * that the PDP variable {@code name} holds. A schema outside the profile
 * proposes nothing.
 */
@UtilityClass
public class SchemaProposalsGenerator {

    static final int MAX_PATH_DEPTH_LEVELS = 10;

    // An editor cannot show a developer more proposals than these. The search
    // also stops there, below a path as well, as it takes the paths below a
    // path from the paths of the whole schema.
    static final int MAX_PROPOSALS_IN_EDITOR = 100;

    /**
     * Generates code templates from an ANTLR expression parse tree.
     * Evaluates the expression to obtain a schema and generates property paths.
     *
     * @param prefix the prefix to prepend to generated paths
     * @param expression the ANTLR expression context representing a schema
     * @param config the LSP configuration containing brokers and variables
     * @return list of property path proposals
     */
    public static List<String> getCodeTemplates(String prefix, ExpressionContext expression, LSPConfiguration config) {
        if (expression == null) {
            return List.of();
        }
        return ExpressionEvaluator.evaluateExpression(expression, config)
                .map(schema -> getCodeTemplates(prefix, schema, config.variables())).orElseGet(List::of);
    }

    /**
     * Generates code templates from a schema.
     *
     * @param prefix the prefix to prepend to generated paths
     * @param schema the schema
     * @param variables the PDP variables, which hold the variable schemas the
     * schema references
     * @return the paths the schema describes after the prefix, such as
     * {@code prefix.name} or {@code prefix[]}
     */
    public static List<String> getCodeTemplates(String prefix, Value schema, Map<String, Value> variables) {
        return getCodeTemplates(prefix, SchemaAtPath.of(schema), variables);
    }

    /**
     * Generates code templates for the value at a path of a schema.
     *
     * @param prefix the prefix that stands for the value at the path
     * @param schemaAtPath the schema and the path
     * @param variables the PDP variables, which hold the variable schemas the
     * schema references
     * @return the paths below the path after the prefix
     */
    static List<String> getCodeTemplates(String prefix, SchemaAtPath schemaAtPath, Map<String, Value> variables) {
        final Schema schema;
        try {
            schema = Schema.compile(schemaAtPath.schema(), variables, SchemaLimits.defaults());
        } catch (InvalidSchemaException e) {
            // A schema outside the profile proposes nothing.
            return List.of();
        }
        val path = schemaAtPath.path();
        if (path.isEmpty()) {
            return pathsOf(schema.proposals(prefix, MAX_PATH_DEPTH_LEVELS, MAX_PROPOSALS_IN_EDITOR).entries());
        }
        val levels = MAX_PATH_DEPTH_LEVELS + schemaAtPath.depthLevels();
        return pathsOf(schema.proposals("", levels, MAX_PROPOSALS_IN_EDITOR).entries()).stream()
                .filter(proposal -> isBelow(proposal, path)).map(proposal -> prefix + proposal.substring(path.length()))
                .toList();
    }

    private static List<String> pathsOf(List<Proposal> proposals) {
        return proposals.stream().map(Proposal::path).toList();
    }

    private static boolean isBelow(String proposal, String path) {
        if (proposal.length() <= path.length() || !proposal.startsWith(path)) {
            return false;
        }
        val next = proposal.charAt(path.length());
        return next == '.' || next == '[';
    }
}
