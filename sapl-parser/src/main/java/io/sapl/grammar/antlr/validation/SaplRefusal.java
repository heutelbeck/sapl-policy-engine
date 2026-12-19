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
package io.sapl.grammar.antlr.validation;

import static io.sapl.grammar.antlr.SAPLLexer.*;
import static io.sapl.grammar.antlr.validation.DocumentTokens.adjacent;
import static io.sapl.grammar.antlr.validation.DocumentTokens.textOf;
import static io.sapl.grammar.antlr.validation.SaplTokens.*;
import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.antlr.v4.runtime.tree.ParseTree;

import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.SAPLParser.ComparisonContext;
import io.sapl.grammar.antlr.SAPLParser.EqualityContext;
import io.sapl.grammar.antlr.SAPLParser.FilterStatementContext;
import io.sapl.grammar.antlr.SAPLParser.FunctionIdentifierContext;
import io.sapl.grammar.antlr.validation.Refusal.Diagnosis;
import lombok.val;

/**
 * What is wrong where the parser refused a token in a SAPL document. The places
 * of a document are asked in a fixed order: where two of them know the refused
 * token, the earlier one tells what it is.
 */
final class SaplRefusal {

    private static final List<String> DECISIONS = List.of("permit", "deny", "suspend");

    private static final Pattern NAME = Pattern.compile("[a-zA-Z_$][a-zA-Z_$0-9]*");

    private final Refusal           refusal;
    private final DocumentTokens    tokens;
    private final Token             refused;
    private final Token             previous;
    private final IntervalSet       expected;
    private final ParserRuleContext context;

    SaplRefusal(Refusal refusal) {
        this.refusal  = refusal;
        this.tokens   = refusal.tokens();
        this.refused  = refusal.refused();
        this.previous = refusal.previous();
        this.expected = refusal.expected();
        this.context  = refusal.context();
    }

    /**
     * Tells what is wrong.
     *
     * @return what is wrong
     */
    Diagnosis diagnose() {
        return wrongToken().or(this::missing).or(this::incomplete).orElseGet(refusal::unexpected);
    }

    private Optional<Diagnosis> wrongToken() {
        if (refused.getType() == Token.EOF) {
            return Optional.empty();
        }
        if (beforeThePolicy()) {
            return atRefused(ERROR_MISSING_POLICY_HEADER);
        }
        return unquotedPolicyName().or(this::wrongInHeader).or(this::wrongInVariableDefinition).or(this::wrongInObject)
                .or(this::wrongInStep).or(this::wrongAfterConditions).or(this::wrongAtStartOfStatement)
                .or(this::operatorReadAsTwoTokens).or(this::wrongInPlaceOfValue).or(this::wrongAfterValue);
    }

    /** An unquoted name of a policy or a policy set. */
    private Optional<Diagnosis> unquotedPolicyName() {
        val type = refused.getType();
        if (type == ID && expectsOnly(STRING) && previousIs(POLICY)) {
            return atRefused(ERROR_UNQUOTED_POLICY_NAME.formatted(refused.getText()));
        }
        if (type == ID && expectsOnly(STRING) && previousIs(SET)) {
            return atRefused(ERROR_UNQUOTED_POLICY_SET_NAME.formatted(refused.getText()));
        }
        return Optional.empty();
    }

    /** A wrong token in the effect, the combining algorithm or an import. */
    private Optional<Diagnosis> wrongInHeader() {
        val type = refused.getType();
        if (type == ID && expectsOnly(PERMIT, DENY, SUSPEND)) {
            return closestDecision(refused.getText())
                    .map(decision -> diagnosis(refused, ERROR_UNKNOWN_EFFECT.formatted(refused.getText(), decision)));
        }
        if (inRule(SAPLParser.RULE_votingMode) && previousIs(PRIORITY)) {
            if (type != ID) {
                return Optional.empty();
            }
            return closestDecision(refused.getText())
                    .map(decision -> diagnosis(refused, ERROR_UNKNOWN_PRIORITY.formatted(refused.getText(), decision)));
        }
        if (inRule(SAPLParser.RULE_votingMode) && expectsOnly(FIRST, PRIORITY, UNANIMOUS, UNIQUE)) {
            return legacyAlgorithm(refused);
        }
        if (inRule(SAPLParser.RULE_combiningAlgorithm) && expectsOnly(KW_OR)) {
            return legacyAlgorithm(context.getStart());
        }
        if (type == ID && inRule(SAPLParser.RULE_errorHandling)) {
            return atRefused(ERROR_UNKNOWN_ERROR_HANDLING.formatted(refused.getText()));
        }
        if (type == STAR && previousIs(DOT) && within(SAPLParser.RULE_importStatement)) {
            return atRefused(ERROR_LIBRARY_IMPORT);
        }
        return Optional.empty();
    }

    /** A wrong token where the name or the '=' of a variable definition stands. */
    private Optional<Diagnosis> wrongInVariableDefinition() {
        val type = refused.getType();
        if (inRule(SAPLParser.RULE_varName) && previousIs(VAR)) {
            if (type == STRING) {
                val corrected = variableDefinitionWith(previous, asVariableName(refused.getText()));
                return atRefused(ERROR_QUOTED_VARIABLE_NAME.formatted(corrected));
            }
            if (isSubscriptionElement(type)) {
                return atRefused(ERROR_RESERVED_VARIABLE_NAME.formatted(refused.getText()));
            }
            if (isKeyword(type)) {
                return atRefused(ERROR_KEYWORD_AS_NAME.formatted(refused.getText()));
            }
        }
        if (type == EQ && expectsOnly(ASSIGN)) {
            val corrected = variableDefinitionWith(context.getStart(), "=");
            return atRefused(ERROR_VARIABLE_WITH_COMPARISON.formatted(corrected));
        }
        return Optional.empty();
    }

    /** A wrong token in an entry of an object. */
    private Optional<Diagnosis> wrongInObject() {
        val type = refused.getType();
        if (type == ASSIGN && expectsOnly(COLON) && inRule(SAPLParser.RULE_pair)) {
            return atRefused(ERROR_WRONG_KEY_SEPARATOR);
        }
        if (!atObjectKey()) {
            return Optional.empty();
        }
        if (type == RBRACE && previousIs(COMMA)) {
            return Optional.of(diagnosis(previous, ERROR_TRAILING_COMMA));
        }
        if (isKeyword(type)) {
            return atRefused(ERROR_KEYWORD_AS_OBJECT_KEY.formatted(refused.getText()));
        }
        return atRefused(ERROR_INVALID_OBJECT_KEY);
    }

    /** A wrong token where a key, a subscript or a filter block stands. */
    private Optional<Diagnosis> wrongInStep() {
        val type = refused.getType();
        if (atKey()) {
            if (isKeyword(type) && !isReservedIdentifier(type)) {
                return atRefused(ERROR_KEYWORD_AS_KEY.formatted(refused.getText(), pathBeforePrevious()));
            }
            if (type == STRING) {
                return Optional.of(stringAfterDot());
            }
        }
        if (inRule(SAPLParser.RULE_subscript)) {
            return Optional.of(wrongInSubscript());
        }
        if ((type == STRING && expectsOnly(MINUS, NUMBER))
                || (type == NUMBER && previousIs(COMMA) && expectsOnly(STRING))) {
            return atRefused(ERROR_MIXED_UNION);
        }
        if (type == COLON && expectsOnly(RBRACKET)) {
            return atRefused(ERROR_TOO_MANY_SLICE_PARTS);
        }
        if (type == RBRACE && previousIs(LBRACE) && expectsOnly(EACH, AT)) {
            return Optional.of(new Diagnosis(previous, tokens.text(previous, refused), ERROR_EMPTY_FILTER_BLOCK));
        }
        return Optional.empty();
    }

    private Diagnosis stringAfterDot() {
        val recursive = previousIs(DOTDOT);
        val path      = pathBeforePrevious();
        if (recursive) {
            return new Diagnosis(previous, tokens.text(previous, refused),
                    ERROR_STRING_AFTER_RECURSIVE_DESCENT.formatted("%s..[%s]".formatted(path, refused.getText())));
        }
        return new Diagnosis(previous, tokens.text(previous, refused),
                ERROR_STRING_AFTER_DOT.formatted("%s[%s]".formatted(path, refused.getText())));
    }

    private Diagnosis wrongInSubscript() {
        if (refused.getType() == RBRACKET && previous != null) {
            return new Diagnosis(previous, tokens.text(previous, refused), ERROR_EMPTY_SUBSCRIPT);
        }
        val closing = closingAfter(tokens, tokens.indexOf(refused), RBRACKET);
        if (closing > 0 && startsAValue(refused.getType())) {
            val expression = tokens.text(refused, tokens.at(closing - 1));
            return diagnosis(refused, expression, ERROR_EXPRESSION_IN_SUBSCRIPT.formatted(expression));
        }
        return diagnosis(refused, ERROR_INVALID_SUBSCRIPT);
    }

    /**
     * A wrong token after the conditions of a policy, where obligations, then
     * advice, then one transformation follow.
     */
    private Optional<Diagnosis> wrongAfterConditions() {
        if (!expected.contains(Token.EOF)) {
            return Optional.empty();
        }
        val type = refused.getType();
        return switch (type) {
        case SEMI               ->
            atRefused(policyHasParts() ? ERROR_SEMICOLON_AFTER_PART : ERROR_SUPERFLUOUS_SEMICOLON);
        case OBLIGATION, ADVICE -> atRefused(misplacedPart());
        case TRANSFORM          -> atRefused(ERROR_SECOND_TRANSFORMATION);
        case POLICY             -> atRefused(ERROR_SECOND_POLICY);
        case IMPORT             -> atRefused(ERROR_MISPLACED_IMPORT);
        default                 -> {
            // A name and an effect start a policy of their own, written without 'policy'.
            // Only a policy set accepts a further policy.
            if (type == STRING && isEffect(tokens.after(refused))) {
                yield atRefused(expected.contains(POLICY) ? ERROR_MISSING_POLICY_KEYWORD.formatted(refused.getText())
                        : ERROR_SECOND_POLICY);
            }
            if ((type == VAR || startsAValue(type)) && policyHasParts()) {
                yield atRefused(ERROR_MISPLACED_STATEMENT);
            }
            yield Optional.empty();
        }
        };
    }

    private String misplacedPart() {
        if (expected.contains(ADVICE) || expected.contains(TRANSFORM)) {
            return ERROR_MISPLACED_PART_AFTER_ADVICE.formatted(refused.getText());
        }
        return ERROR_MISPLACED_PART_AFTER_TRANSFORMATION.formatted(refused.getText());
    }

    /** Whether the policy of the refused token has an obligation, an advice or a transformation. */
    private boolean policyHasParts() {
        for (var index = tokens.indexOf(refused) - 1; index >= 0; index--) {
            val type = tokens.at(index).getType();
            if (type == POLICY) {
                return false;
            }
            if (startsAPolicyPart(type)) {
                return true;
            }
        }
        return false;
    }

    /** A wrong token where a statement starts. */
    private Optional<Diagnosis> wrongAtStartOfStatement() {
        if (!expected.contains(VAR)) {
            return Optional.empty();
        }
        val type = refused.getType();
        if (type == SEMI) {
            return atRefused(ERROR_SUPERFLUOUS_SEMICOLON);
        }
        if (type == SET && expected.contains(POLICY)) {
            return atRefused(ERROR_NESTED_POLICY_SET);
        }
        if (type == IMPORT) {
            return atRefused(ERROR_MISPLACED_IMPORT);
        }
        if (type == STRING && expected.contains(POLICY)) {
            return atRefused(ERROR_MISSING_POLICY_KEYWORD.formatted(refused.getText()));
        }
        return Optional.empty();
    }

    /**
     * An operator of another language that was read as two tokens: an operator of
     * SAPL directly followed by a character that does not belong to it, as in
     * '==='. The parser refuses the second token where a value must stand.
     */
    private Optional<Diagnosis> operatorReadAsTwoTokens() {
        if (!expectsAValueButNoStatement() || previous == null) {
            return Optional.empty();
        }
        return operatorOfAnotherLanguage(previous, refused);
    }

    /**
     * The operator of another language that two adjacent tokens form, marked at
     * the first of them.
     */
    private Optional<Diagnosis> operatorOfAnotherLanguage(Token first, Token second) {
        if (second == null || !adjacent(first, second)) {
            return Optional.empty();
        }
        val firstType  = first.getType();
        val secondType = second.getType();
        if (firstType == EQ && secondType == ASSIGN) {
            return Optional.of(unknownOperator(first, "===", "=="));
        }
        if (firstType == NEQ && secondType == ASSIGN) {
            return Optional.of(unknownOperator(first, "!==", "!="));
        }
        if (firstType == LT && secondType == GT) {
            return Optional.of(unknownOperator(first, "<>", "!="));
        }
        return Optional.empty();
    }

    private static Diagnosis unknownOperator(Token marked, String found, String replacement) {
        return new Diagnosis(marked, found, ERROR_UNKNOWN_OPERATOR.formatted(found, replacement));
    }

    /** A wrong token where a value must stand. */
    private Optional<Diagnosis> wrongInPlaceOfValue() {
        if (!expectsAValueButNoStatement()) {
            return Optional.empty();
        }
        val type = refused.getType();
        if (closesBracket(type) && previousIs(COMMA)) {
            return Optional.of(diagnosis(previous, ERROR_TRAILING_COMMA));
        }
        if (type == RPAREN && previousIs(LPAREN)) {
            return Optional.of(new Diagnosis(previous, tokens.text(previous, refused), ERROR_EMPTY_PARENTHESES));
        }
        return Optional.empty();
    }

    /** A wrong token after a complete value. */
    private Optional<Diagnosis> wrongAfterValue() {
        if (!followsAValue()) {
            return Optional.empty();
        }
        val type = refused.getType();
        if (type == ASSIGN) {
            return atRefused(ERROR_ASSIGNMENT_AS_COMPARISON);
        }
        if (type == KW_OR) {
            return atRefused(ERROR_UNKNOWN_OPERATOR.formatted("or", "||"));
        }
        if (type == ID && "and".equals(refused.getText())) {
            return atRefused(ERROR_UNKNOWN_OPERATOR.formatted("and", "&&"));
        }
        if (type == ID && "where".equals(refused.getText())) {
            return atRefused(ERROR_WHERE_AFTER_CONDITION);
        }
        if ((type == SCHEMA || type == ENFORCED) && isSubscriptionElement(previous.getType())) {
            return atRefused(ERROR_MISPLACED_SCHEMA);
        }
        if (previousIsWord("where") && isEffect(tokens.before(previous))) {
            return Optional.of(diagnosis(previous, ERROR_WHERE_AFTER_EFFECT));
        }
        if (previousIsWord("not") && startsAValue(type)) {
            return Optional.of(diagnosis(previous, ERROR_UNKNOWN_OPERATOR.formatted("not", "!")));
        }
        return chainedComparison();
    }

    /**
     * A comparison applied to the result of a comparison, as in '1 < x < 3'. The
     * grammar does not chain comparisons, so the parser refuses the second
     * operator after a complete comparison.
     */
    private Optional<Diagnosis> chainedComparison() {
        // After a comparison the first token of '===', '!==' or '<>' is refused.
        val operator = operatorOfAnotherLanguage(refused, tokens.after(refused));
        if (operator.isPresent()) {
            return operator;
        }
        val type = refused.getType();
        if (type == LT || type == LE || type == GT || type == GE) {
            return comparisonEndingAtPrevious(ComparisonContext.class)
                    .filter(comparison -> comparison.addition().size() == 2)
                    .flatMap(comparison -> chained(comparison.addition(0), comparison.addition(1), false));
        }
        if (type == EQ || type == NEQ || type == REGEX) {
            return comparisonEndingAtPrevious(EqualityContext.class)
                    .filter(equality -> equality.hasExpression().size() == 2)
                    .flatMap(equality -> chained(equality.hasExpression(0), equality.hasExpression(1), true));
        }
        return Optional.empty();
    }

    private Optional<Diagnosis> chained(ParserRuleContext left, ParserRuleContext middle, boolean testsEquality) {
        val right = operandAfterRefused();
        if (right.isEmpty() || left.getStop() == null) {
            return Optional.empty();
        }
        val leftText      = tokens.text(left.getStart(), left.getStop());
        val firstOperator = tokens.text(left.getStop().getStopIndex() + 1, middle.getStart().getStartIndex() - 1)
                .strip();
        val middleText    = tokens.text(middle.getStart(), previous);
        if (testsEquality) {
            val rewritten = "(%s %s %s) %s %s".formatted(leftText, firstOperator, middleText, refused.getText(),
                    right.get());
            return atRefused(ERROR_CHAINED_EQUALITY.formatted(rewritten));
        }
        val rewritten = "%s %s %s && %s %s %s".formatted(leftText, firstOperator, middleText, middleText,
                refused.getText(), right.get());
        return atRefused(ERROR_CHAINED_COMPARISON.formatted(rewritten));
    }

    /** The operand after the refused operator, up to where the comparison would end. */
    private Optional<String> operandAfterRefused() {
        val first = tokens.indexOf(refused) + 1;
        var depth = 0;
        var last  = -1;
        for (var index = first; index < tokens.visible().size(); index++) {
            val type = tokens.at(index).getType();
            if (opensBracket(type)) {
                depth++;
            } else if (closesBracket(type)) {
                depth--;
            }
            if (depth < 0 || (depth == 0 && endsAnOperand(type))) {
                break;
            }
            last = index;
        }
        if (last < first) {
            return Optional.empty();
        }
        return Optional.of(tokens.text(tokens.at(first), tokens.at(last)));
    }

    private static boolean endsAnOperand(int type) {
        return switch (type) {
        case SEMI, COMMA, Token.EOF, AND, OR, BITOR, BITXOR, BITAND, EQ, NEQ, REGEX -> true;
        default                                                                     -> startsAPart(type);
        };
    }

    /**
     * The comparison that ends with the token before the refused one. Where the
     * parser refused the operator after it returned from the comparison, the
     * comparison is a complete rule below the context. Where it refused the
     * operator inside the last operand, the comparison is the innermost one
     * around the context.
     */
    private <T extends ParserRuleContext> Optional<T> comparisonEndingAtPrevious(Class<T> kind) {
        if (previous == null || context == null) {
            return Optional.empty();
        }
        val below = findEndingAt(context, previous.getTokenIndex(), kind);
        if (below.isPresent()) {
            return below;
        }
        for (RuleContext rule = context; rule != null; rule = rule.parent) {
            if (kind.isInstance(rule)) {
                return Optional.of(kind.cast(rule));
            }
        }
        return Optional.empty();
    }

    private static <T extends ParserRuleContext> Optional<T> findEndingAt(ParseTree tree, int tokenIndex,
            Class<T> kind) {
        for (var child = tree.getChildCount() - 1; child >= 0; child--) {
            if (tree.getChild(child) instanceof ParserRuleContext rule && rule.getStop() != null
                    && rule.getStop().getTokenIndex() == tokenIndex) {
                if (kind.isInstance(rule)) {
                    return Optional.of(kind.cast(rule));
                }
                return findEndingAt(rule, tokenIndex, kind);
            }
        }
        return Optional.empty();
    }

    /** What is missing before the refused token. The last token before the gap is marked. */
    private Optional<Diagnosis> missing() {
        if (beforeThePolicy()) {
            return Optional.of(diagnosis(refused, ERROR_EMPTY_DOCUMENT));
        }
        if (previous == null) {
            return Optional.empty();
        }
        return missingInHeader().or(this::missingInImportOrSchema).or(this::missingInDefinitionOrEntry)
                .or(this::missingInStep).or(this::missingValue);
    }

    private Optional<Diagnosis> missingInHeader() {
        if (expectsOnly(STRING) && previousIs(POLICY)) {
            return atPrevious(ERROR_MISSING_POLICY_NAME);
        }
        if (expectsOnly(STRING) && previousIs(SET)) {
            return atPrevious(ERROR_MISSING_POLICY_SET_NAME);
        }
        if (inRule(SAPLParser.RULE_votingMode) && previousIs(PRIORITY)) {
            return atPrevious(ERROR_INCOMPLETE_VOTING_MODE);
        }
        if (expectsOnly(PERMIT, DENY, SUSPEND)) {
            return atPrevious(ERROR_MISSING_EFFECT);
        }
        if (expectsOnly(FIRST, PRIORITY, UNANIMOUS, UNIQUE)) {
            return atPrevious(ERROR_MISSING_ALGORITHM.formatted(previous.getText()));
        }
        if (inRule(SAPLParser.RULE_combiningAlgorithm) && expectsOnly(KW_OR)) {
            return atPrevious(ERROR_MISSING_OR.formatted(tokens.text(context.getStart(), previous)));
        }
        if (expectsOnly(PERMIT, DENY, SUSPEND, ABSTAIN)) {
            return atPrevious(ERROR_MISSING_DEFAULT_DECISION);
        }
        if (refused.getType() == Token.EOF && inRule(SAPLParser.RULE_policySet) && expected.contains(POLICY)) {
            return atPrevious(ERROR_EMPTY_POLICY_SET);
        }
        return Optional.empty();
    }

    private Optional<Diagnosis> missingInImportOrSchema() {
        if (previousIs(AS) && expectsAName() && within(SAPLParser.RULE_importStatement)) {
            return atPrevious(ERROR_MISSING_ALIAS);
        }
        if (within(SAPLParser.RULE_importStatement) && (expectsAName() || expectsOnly(DOT))) {
            return atPrevious(ERROR_INCOMPLETE_IMPORT);
        }
        if (expectsOnly(SCHEMA, ENFORCED)) {
            return atPrevious(ERROR_MISSING_SCHEMA_KEYWORD.formatted(previous.getText()));
        }
        if (previousIs(ENFORCED) && expectsOnly(SCHEMA)) {
            val element = tokens.before(previous);
            return atPrevious(ERROR_MISSING_SCHEMA_KEYWORD_AFTER_ENFORCED.formatted(textOf(element)));
        }
        return Optional.empty();
    }

    private Optional<Diagnosis> missingInDefinitionOrEntry() {
        if (previousIs(VAR) && expectsAName()) {
            return atPrevious(ERROR_MISSING_VARIABLE_NAME);
        }
        if (expectsOnly(ASSIGN)) {
            return atPrevious(ERROR_VARIABLE_WITHOUT_VALUE.formatted(previous.getText()));
        }
        if (expectsOnly(COLON) && inRule(SAPLParser.RULE_pair)) {
            return atPrevious(ERROR_MISSING_COLON.formatted(previous.getText()));
        }
        return Optional.empty();
    }

    private Optional<Diagnosis> missingInStep() {
        if ((previousIs(DOT) || previousIs(DOTDOT)) && atKey()) {
            return Optional.of(missingKey());
        }
        if (previousIs(QUESTION) && expectsOnly(LPAREN)) {
            val closing = closingAfter(tokens, tokens.indexOf(refused), RBRACKET);
            if (closing > 0) {
                return atPrevious(ERROR_CONDITION_WITHOUT_PARENTHESES
                        .formatted(tokens.text(refused, tokens.at(closing - 1)).strip()));
            }
        }
        if ((previousIs(LT) || previousIs(PIPE_LT)) && expectsAName()) {
            return atPrevious(ERROR_MISSING_ATTRIBUTE_FINDER_NAME);
        }
        return missingInFilter().or(() -> {
            if (previousIs(DOT) && expectsAName()) {
                return atPrevious(ERROR_INCOMPLETE_NAME);
            }
            return Optional.empty();
        });
    }

    /**
     * A dot without a key. The example continues the path written before the dot.
     * A path over several lines would not read as an example, so then the message
     * names only the missing key.
     */
    private Diagnosis missingKey() {
        val path      = pathBeforePrevious();
        val recursive = previousIs(DOTDOT);
        if (path.contains("\n") || path.contains("\r")) {
            return diagnosis(previous, recursive ? ERROR_MISSING_KEY_AFTER_DOUBLE_DOT : ERROR_MISSING_KEY_AFTER_DOT);
        }
        return diagnosis(previous,
                recursive ? ERROR_MISSING_RECURSIVE_KEY.formatted(path) : ERROR_MISSING_KEY.formatted(path));
    }

    private Optional<Diagnosis> missingInFilter() {
        if (expectsOnly(EACH, AT)) {
            return atPrevious(ERROR_MISSING_FILTER_TARGET);
        }
        if (previousIs(FILTER) && expected.contains(EACH)) {
            return atPrevious(ERROR_MISSING_FILTER_FUNCTION);
        }
        if (previousIs(EACH) && expectsAName()) {
            return atPrevious(ERROR_MISSING_FILTER_FUNCTION_AFTER_EACH);
        }
        if (previousIs(EACH) && expectsOnly(AT)) {
            return atPrevious(ERROR_MISSING_FILTER_TARGET_AFTER_EACH);
        }
        if (previousIs(COLON) && expectsAName() && within(SAPLParser.RULE_filterStatement)) {
            return atPrevious(ERROR_FILTER_STATEMENT_WITHOUT_FUNCTION);
        }
        if (expectsOnly(COLON) && context instanceof FilterStatementContext statement && statement.target != null) {
            val target = tokens.text(statement.target.getStart(), statement.target.getStop());
            return atPrevious(ERROR_MISSING_FILTER_COLON.formatted(target, functionNameFromRefused()));
        }
        return Optional.empty();
    }

    /** The name of a function written from the refused token on, as in 'filter.remove'. */
    private String functionNameFromRefused() {
        var last  = tokens.indexOf(refused);
        var index = last + 1;
        while (tokens.at(index) != null && tokens.at(index).getType() == DOT && tokens.at(index + 1) != null
                && isName(tokens.at(index + 1).getType())) {
            last   = index + 1;
            index += 2;
        }
        return tokens.text(refused, tokens.at(last));
    }

    private Optional<Diagnosis> missingValue() {
        if (expectsAValueButNoStatement()) {
            return atPrevious(ERROR_MISSING_VALUE.formatted(previous.getText()));
        }
        return Optional.empty();
    }

    /**
     * What is missing where one token fills the gap. Between two values the
     * missing token is not certain: an operator is missing there, or a ';'.
     */
    private Optional<Diagnosis> incomplete() {
        if (previous == null) {
            return Optional.empty();
        }
        if (expectsOnly(IN)) {
            return atPrevious(ERROR_MISSING_IN.formatted(previous.getText()));
        }
        if (atEndOfAttributeFinder()) {
            val name = context.getRuleContext(FunctionIdentifierContext.class, 0);
            return atPrevious(ERROR_UNCLOSED_ATTRIBUTE_FINDER.formatted(tokens.text(name.getStart(), previous)));
        }
        val type               = refused.getType();
        val somethingNewStarts = type == Token.EOF || startsAValue(type) || startsAPolicyPart(type);
        if (!endsAValue(previous.getType()) || !somethingNewStarts) {
            return Optional.empty();
        }
        if (expected.contains(COMMA)) {
            return missingComma();
        }
        if (!expected.contains(SEMI)) {
            return Optional.empty();
        }
        if (type == Token.EOF || refused.getLine() > previous.getLine() || startsAPolicyPart(type)) {
            return atPrevious(ERROR_MISSING_SEMICOLON);
        }
        return atPrevious(ERROR_MISSING_OPERATOR);
    }

    private Optional<Diagnosis> missingComma() {
        if (inRule(SAPLParser.RULE_array)) {
            return atPrevious(ERROR_MISSING_COMMA_IN_ARRAY);
        }
        if (inRule(SAPLParser.RULE_arguments)) {
            return atPrevious(ERROR_MISSING_COMMA_IN_ARGUMENTS);
        }
        if (inRule(SAPLParser.RULE_object)) {
            return atPrevious(ERROR_MISSING_COMMA_IN_OBJECT);
        }
        return Optional.empty();
    }

    private boolean beforeThePolicy() {
        return inRule(SAPLParser.RULE_sapl) && expected.contains(POLICY);
    }

    /** Where a key after a dot stands, not a name of a function or an import. */
    private boolean atKey() {
        return (previousIs(DOT) || previousIs(DOTDOT)) && !within(SAPLParser.RULE_importStatement)
                && !within(SAPLParser.RULE_functionIdentifier);
    }

    /** Where the key of an object entry stands. */
    private boolean atObjectKey() {
        val inObject = inRule(SAPLParser.RULE_object) || inRule(SAPLParser.RULE_pair)
                || inRule(SAPLParser.RULE_pairKey);
        return inObject && expected.contains(STRING) && !expected.contains(NUMBER);
    }

    private boolean atEndOfAttributeFinder() {
        val inAttributeFinder = inRule(SAPLParser.RULE_attributeFinderStep)
                || inRule(SAPLParser.RULE_headAttributeFinderStep) || inRule(SAPLParser.RULE_basicEnvironmentAttribute)
                || inRule(SAPLParser.RULE_basicEnvironmentHeadAttribute);
        return inAttributeFinder && expected.contains(GT)
                && context.getRuleContext(FunctionIdentifierContext.class, 0) != null;
    }

    private boolean followsAValue() {
        return previous != null && endsAValue(previous.getType()) && !expectsAValue()
                && !within(SAPLParser.RULE_combiningAlgorithm);
    }

    private boolean expectsAValue() {
        return SaplTokens.expectsAValue(expected);
    }

    private boolean expectsAValueButNoStatement() {
        return expectsAValue() && !expected.contains(VAR);
    }

    private boolean expectsAName() {
        return expected.contains(ID) && !expected.contains(NUMBER);
    }

    private boolean expectsOnly(int... types) {
        return refusal.expectsOnly(types);
    }

    private boolean inRule(int ruleIndex) {
        return refusal.inRule(ruleIndex);
    }

    private boolean within(int ruleIndex) {
        return refusal.within(ruleIndex);
    }

    private boolean previousIs(int type) {
        return refusal.previousIs(type);
    }

    private boolean previousIsWord(String word) {
        return previousIs(ID) && word.equals(previous.getText());
    }

    private static boolean isEffect(Token token) {
        return token != null && (token.getType() == PERMIT || token.getType() == DENY || token.getType() == SUSPEND);
    }

    private String pathBeforePrevious() {
        return pathEndingAt(tokens, tokens.indexOf(previous) - 1);
    }

    private Optional<Diagnosis> legacyAlgorithm(Token start) {
        return refusal.legacyAlgorithm(start, ERROR_LEGACY_ALGORITHM);
    }

    /**
     * The variable definition around the refused token as it should be written:
     * from 'var' to its ';', with the refused token replaced.
     */
    private String variableDefinitionWith(Token definitionStart, String replacement) {
        var end = tokens.indexOf(refused);
        while (tokens.at(end + 1) != null && tokens.at(end + 1).getType() != Token.EOF
                && !startsAPart(tokens.at(end + 1).getType()) && tokens.at(end).getType() != SEMI) {
            end++;
        }
        val before = tokens.text(definitionStart.getStartIndex(), refused.getStartIndex() - 1);
        val after  = tokens.text(refused.getStopIndex() + 1, tokens.at(end).getStopIndex());
        return before + replacement + after;
    }

    /** The text of a string as the name of a variable, in backticks where it is no plain name. */
    private static String asVariableName(String literal) {
        val text = literal.substring(1, literal.length() - 1);
        if (NAME.matcher(text).matches() && !isKeywordText(text)) {
            return text;
        }
        return "`%s`".formatted(text.replace("`", "\\`"));
    }

    private static boolean isKeywordText(String text) {
        for (var type = IMPORT; type <= UNIQUE; type++) {
            if ("'%s'".formatted(text).equals(SAPLParser.VOCABULARY.getLiteralName(type))) {
                return true;
            }
        }
        return false;
    }

    private static Optional<String> closestDecision(String word) {
        return Refusal.closest(word, DECISIONS);
    }

    private Optional<Diagnosis> atRefused(String message) {
        return refusal.atRefused(message);
    }

    private Optional<Diagnosis> atPrevious(String message) {
        return refusal.atPrevious(message);
    }

    private static Diagnosis diagnosis(Token marked, String message) {
        return Refusal.at(marked, message);
    }

    private static Diagnosis diagnosis(Token marked, String offendingText, String message) {
        return new Diagnosis(marked, offendingText, message);
    }

}
