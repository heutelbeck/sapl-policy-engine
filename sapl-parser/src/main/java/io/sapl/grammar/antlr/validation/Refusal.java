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

import static io.sapl.grammar.antlr.validation.SyntaxErrorMessages.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import lombok.val;

/**
 * The place where a parser refused a token: the token, the rule the parser was
 * in, and the tokens it would have accepted instead.
 * <p>
 * From there a mistake is one of two kinds. The refused token is wrong: an
 * operator of another language, a keyword used as a name, a part in the wrong
 * place. Then the token is marked. Or something is missing before the refused
 * token: a name, a value, a ';'. Then the last token before the gap is marked,
 * because that is where the author continues writing. Where no known mistake
 * fits, {@link #unexpected()} names the refused token and what can stand in its
 * place.
 */
public final class Refusal {

    /** The names of combining algorithms in SAPL 3 and how each is written since SAPL 4. */
    private static final Map<String, String> LEGACY_ALGORITHMS = Map.of("deny-overrides",
            "priority deny or abstain errors propagate", "permit-overrides",
            "priority permit or abstain errors propagate", "permit-unless-deny", "priority deny or permit",
            "deny-unless-permit", "priority permit or deny", "first-applicable", "first or abstain errors propagate",
            "only-one-applicable", "unique or abstain errors propagate");

    /**
     * A word is taken for a misspelled keyword if at most this many of its
     * characters have to be changed, added or removed to get the keyword.
     */
    private static final int MAX_MISSPELLING_DISTANCE   = 2;
    /** A shorter word is not taken for a misspelled keyword. */
    private static final int MIN_MISSPELLED_WORD_LENGTH = 3;

    private static final Pattern PART_OF_A_WORD = Pattern.compile("[a-z]+|-");

    private final String            expectation;
    private final DocumentTokens    tokens;
    private final Token             refused;
    private final Token             previous;
    private final IntervalSet       expected;
    private final ParserRuleContext context;

    Refusal(String expectation, DocumentTokens tokens, Token refused, IntervalSet expected, ParserRuleContext context) {
        this.expectation = expectation;
        this.tokens      = tokens;
        this.refused     = refused;
        this.previous    = tokens.before(refused);
        this.expected    = expected;
        this.context     = context;
    }

    /**
     * What is marked and what the message says.
     *
     * @param marked the token where the error is reported
     * @param offendingText the text the error marks
     * @param message the message of the error
     * @param leavesTheRestUnread whether the parser no longer reads the rest of
     * the document as written, so that what it finds there only follows from
     * this error
     */
    public record Diagnosis(Token marked, String offendingText, String message, boolean leavesTheRestUnread) {

        /**
         * An error after which the parser reads on as written.
         *
         * @param marked the token where the error is reported
         * @param offendingText the text the error marks
         * @param message the message of the error
         */
        public Diagnosis(Token marked, String offendingText, String message) {
            this(marked, offendingText, message, false);
        }

        /**
         * @return the same error, after which the rest of the document is not read
         * as written
         */
        public Diagnosis leavingTheRestUnread() {
            return new Diagnosis(marked, offendingText, message, true);
        }

    }

    /**
     * @return the tokens of the document
     */
    public DocumentTokens tokens() {
        return tokens;
    }

    /**
     * @return the token the parser refused, the end of the document included
     */
    public Token refused() {
        return refused;
    }

    /**
     * @return the visible token before the refused one, or null at the start of
     * the document
     */
    public Token previous() {
        return previous;
    }

    /**
     * @return the tokens the parser would have accepted
     */
    public IntervalSet expected() {
        return expected;
    }

    /**
     * @return the rule the parser was in, or null
     */
    public ParserRuleContext context() {
        return context;
    }

    /**
     * @param types token types
     * @return whether the parser accepts exactly these tokens
     */
    public boolean expectsOnly(int... types) {
        if (expected.size() != types.length) {
            return false;
        }
        for (val type : types) {
            if (!expected.contains(type)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param ruleIndex the index of a rule of the parser
     * @return whether the parser was directly in this rule
     */
    public boolean inRule(int ruleIndex) {
        return context != null && context.getRuleIndex() == ruleIndex;
    }

    /**
     * @param ruleIndex the index of a rule of the parser
     * @return whether the parser was in this rule or in a rule inside it
     */
    public boolean within(int ruleIndex) {
        for (RuleContext rule = context; rule != null; rule = rule.parent) {
            if (rule.getRuleIndex() == ruleIndex) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param type a token type
     * @return whether the token before the refused one has this type
     */
    public boolean previousIs(int type) {
        return previous != null && previous.getType() == type;
    }

    /**
     * @param message the message
     * @return the error marked at the refused token
     */
    public Optional<Diagnosis> atRefused(String message) {
        return Optional.of(at(refused, message));
    }

    /**
     * @param message the message
     * @return the error marked at the token before the refused one
     */
    public Optional<Diagnosis> atPrevious(String message) {
        return Optional.of(at(previous, message));
    }

    /**
     * @param marked the token to mark
     * @param message the message
     * @return the error marked at the token
     */
    public static Diagnosis at(Token marked, String message) {
        return new Diagnosis(marked, DocumentTokens.textOf(marked), message);
    }

    /**
     * What is reported when no known mistake fits: the refused token and what is
     * expected in its place.
     *
     * @return the error marked at the refused token
     */
    public Diagnosis unexpected() {
        if (refused.getType() == Token.EOF) {
            return at(refused, ERROR_UNEXPECTED_END.formatted(expectation));
        }
        return at(refused, ERROR_UNEXPECTED.formatted(refused.getText(), expectation));
    }

    /**
     * The combining algorithm of SAPL 3 that is written from a token on, as in
     * 'deny-overrides', and how it is written since SAPL 4.
     *
     * @param start the first token of the name
     * @param template the message, with a placeholder for the name since SAPL 4
     * @return the error marked at the start, or empty where no name of SAPL 3
     * starts there
     */
    public Optional<Diagnosis> legacyAlgorithm(Token start, String template) {
        var last = start;
        val name = new StringBuilder(start.getText());
        var next = tokens.after(start);
        while (next != null && next.getType() != Token.EOF && DocumentTokens.adjacent(last, next)
                && PART_OF_A_WORD.matcher(next.getText()).matches()) {
            name.append(next.getText());
            last = next;
            next = tokens.after(next);
        }
        val replacement = LEGACY_ALGORITHMS.get(name.toString());
        if (replacement == null) {
            return Optional.empty();
        }
        return Optional.of(new Diagnosis(start, name.toString(), template.formatted(replacement)));
    }

    /**
     * The keyword that a word was most likely meant to be: the only one it is a
     * misspelling of.
     *
     * @param word the word written
     * @param keywords the keywords that can stand there
     * @return the keyword, or empty where none or several are near
     */
    public static Optional<String> closest(String word, List<String> keywords) {
        if (word.length() < MIN_MISSPELLED_WORD_LENGTH) {
            return Optional.empty();
        }
        val near = keywords.stream().filter(keyword -> editDistance(word, keyword) <= MAX_MISSPELLING_DISTANCE)
                .toList();
        return near.size() == 1 ? Optional.of(near.getFirst()) : Optional.empty();
    }

    /** The number of characters to change, add or remove to turn one word into the other. */
    private static int editDistance(String from, String to) {
        val distances = new int[to.length() + 1];
        for (var index = 0; index <= to.length(); index++) {
            distances[index] = index;
        }
        // The array holds the distances of the part of the first word read so far to
        // each beginning of the second word. Each character read updates it in place.
        for (var read = 1; read <= from.length(); read++) {
            var withoutBoth = read - 1;
            var withoutLast = read;
            for (var index = 1; index <= to.length(); index++) {
                val withoutLastOfFrom = distances[index];
                val byChanging        = withoutBoth + (from.charAt(read - 1) == to.charAt(index - 1) ? 0 : 1);
                withoutLast      = Math.min(byChanging, Math.min(withoutLast + 1, withoutLastOfFrom + 1));
                distances[index] = withoutLast;
                withoutBoth      = withoutLastOfFrom;
            }
        }
        return distances[to.length()];
    }

}
