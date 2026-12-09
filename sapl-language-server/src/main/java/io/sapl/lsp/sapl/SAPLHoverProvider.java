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
package io.sapl.lsp.sapl;

import static java.util.Comparator.comparingInt;
import static java.util.stream.Collectors.joining;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;
import org.eclipse.lsp4j.Position;

import io.sapl.api.documentation.EntryDocumentation;
import io.sapl.api.documentation.EntryType;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.grammar.antlr.SAPLParser.ArgumentsContext;
import io.sapl.grammar.antlr.SAPLParser.AttributeFinderStepContext;
import io.sapl.grammar.antlr.SAPLParser.BasicEnvironmentAttributeContext;
import io.sapl.grammar.antlr.SAPLParser.BasicEnvironmentHeadAttributeContext;
import io.sapl.grammar.antlr.SAPLParser.BasicFunctionContext;
import io.sapl.grammar.antlr.SAPLParser.FunctionIdentifierContext;
import io.sapl.grammar.antlr.SAPLParser.HeadAttributeFinderStepContext;
import io.sapl.lsp.configuration.ConfigurationManager;
import io.sapl.lsp.core.ParsedDocument;
import lombok.val;

/**
 * Provides hover information for SAPL documents.
 * Shows documentation for functions and attributes when hovering.
 */
class SAPLHoverProvider {

    Hover provideHover(ParsedDocument document, Position position, ConfigurationManager configurationManager) {
        if (!(document instanceof SAPLParsedDocument saplDocument)) {
            return null;
        }
        val tree           = saplDocument.getSaplParseTree();
        val enclosingNodes = new ArrayList<ParserRuleContext>();
        collectEnclosingNodes(tree, position, enclosingNodes);

        val config = configurationManager.getConfigurationForUri(document.getUri());
        val bundle = config.documentationBundle();

        for (var i = enclosingNodes.size() - 1; i >= 0; i--) {
            val node = enclosingNodes.get(i);
            if (node instanceof FunctionIdentifierContext funcId) {
                val qualifiedName = extractQualifiedName(funcId);
                val parent        = funcId.getParent();
                val arguments     = argumentCount(parent);
                if (parent instanceof BasicFunctionContext) {
                    return findHover(qualifiedName, EntryType.FUNCTION, arguments, bundle.functionLibraries());
                }
                if (parent instanceof BasicEnvironmentAttributeContext
                        || parent instanceof BasicEnvironmentHeadAttributeContext) {
                    return findHover(qualifiedName, EntryType.ENVIRONMENT_ATTRIBUTE, arguments,
                            bundle.policyInformationPoints());
                }
                if (parent instanceof AttributeFinderStepContext || parent instanceof HeadAttributeFinderStepContext) {
                    return findHover(qualifiedName, EntryType.ATTRIBUTE, arguments, bundle.policyInformationPoints());
                }
                // A filter hands the filtered value to its function as the first argument.
                return findHover(qualifiedName, EntryType.FUNCTION, arguments + 1, bundle.functionLibraries());
            }
        }
        return null;
    }

    private Hover findHover(String qualifiedName, EntryType type, int argumentCount,
            List<LibraryDocumentation> libraries) {
        val name = splitQualifiedName(qualifiedName);
        if (name == null) {
            return null;
        }
        for (val library : libraries) {
            if (library.name().equals(name.libraryName())) {
                val named = library.entries().stream()
                        .filter(entry -> entry.type() == type && entry.name().equals(name.entryName())).toList();
                if (!named.isEmpty()) {
                    return createHover(library, name.entryName(), entriesToShow(named, argumentCount));
                }
            }
        }
        return null;
    }

    /**
     * A library can hold several entries of one name and type that differ in
     * their parameters. The hover shows the ones that take the given number of
     * arguments. If none does, as in an expression that is not complete, it
     * shows all of them. The entries of a library have no defined order, so the
     * shown ones are sorted.
     */
    private static List<EntryDocumentation> entriesToShow(List<EntryDocumentation> named, int argumentCount) {
        val taking = named.stream().filter(entry -> takes(entry, argumentCount)).toList();
        val shown  = taking.isEmpty() ? named : taking;
        return shown.stream().sorted(comparingInt(entry -> entry.parameters().size())).toList();
    }

    private static boolean takes(EntryDocumentation entry, int argumentCount) {
        val parameters = entry.parameters();
        if (!parameters.isEmpty() && parameters.getLast().varArgs()) {
            return argumentCount >= parameters.size() - 1;
        }
        return argumentCount == parameters.size();
    }

    private static int argumentCount(ParserRuleContext identifierParent) {
        val given = identifierParent.getRuleContext(ArgumentsContext.class, 0);
        if (given == null) {
            return 0;
        }
        return given.args.size();
    }

    private Hover createHover(LibraryDocumentation library, String entryName, List<EntryDocumentation> entries) {
        val sb = new StringBuilder();
        sb.append("**").append(library.name()).append('.').append(entryName).append("**\n\n");
        sb.append(entries.stream().map(EntryDocumentation::documentation)
                .filter(documentation -> documentation != null && !documentation.isEmpty()).collect(joining("\n\n")));
        val content = new MarkupContent(MarkupKind.MARKDOWN, sb.toString());
        return new Hover(content);
    }

    private String extractQualifiedName(FunctionIdentifierContext ctx) {
        val sb = new StringBuilder();
        for (var i = 0; i < ctx.idFragment.size(); i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(ctx.idFragment.get(i).getText());
        }
        return sb.toString();
    }

    private record QualifiedName(String libraryName, String entryName) {}

    private QualifiedName splitQualifiedName(String qualifiedName) {
        val lastDot = qualifiedName.lastIndexOf('.');
        if (lastDot < 0) {
            return null;
        }
        return new QualifiedName(qualifiedName.substring(0, lastDot), qualifiedName.substring(lastDot + 1));
    }

    private void collectEnclosingNodes(ParseTree node, Position position, List<ParserRuleContext> chain) {
        if (!(node instanceof ParserRuleContext ctx)) {
            return;
        }
        if (!contains(ctx, position)) {
            return;
        }
        chain.add(ctx);
        for (var i = 0; i < ctx.getChildCount(); i++) {
            collectEnclosingNodes(ctx.getChild(i), position, chain);
        }
    }

    private boolean contains(ParserRuleContext ctx, Position position) {
        if (ctx.getStart() == null || ctx.getStop() == null) {
            return false;
        }
        val startLine = ctx.getStart().getLine() - 1;
        val startChar = ctx.getStart().getCharPositionInLine();
        val stopLine  = ctx.getStop().getLine() - 1;
        val stopChar  = ctx.getStop().getCharPositionInLine() + ctx.getStop().getText().length();
        val line      = position.getLine();
        val character = position.getCharacter();
        if (line < startLine || line > stopLine) {
            return false;
        }
        if (line == startLine && character < startChar) {
            return false;
        }
        return line != stopLine || character <= stopChar;
    }

}
