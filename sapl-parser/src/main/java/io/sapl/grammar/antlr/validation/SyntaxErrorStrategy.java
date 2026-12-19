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

import java.util.function.Consumer;

import org.antlr.v4.runtime.BufferedTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.misc.IntervalSet;

import io.sapl.grammar.antlr.validation.LocatedError.Finder;
import io.sapl.grammar.antlr.validation.LocatedError.Reach;
import io.sapl.grammar.antlr.validation.Refusal.Diagnosis;
import lombok.val;

/**
 * Recovers from syntax errors as ANTLR does, but reports each in the words of
 * the language instead of the words of the parser generator.
 */
final class SyntaxErrorStrategy extends DefaultErrorStrategy {

    private final Syntax                 syntax;
    private final BufferedTokenStream    stream;
    private final Consumer<LocatedError> report;
    private DocumentTokens               tokens;

    SyntaxErrorStrategy(Syntax syntax, BufferedTokenStream stream, Consumer<LocatedError> report) {
        this.syntax = syntax;
        this.stream = stream;
        this.report = report;
    }

    @Override
    public void reportError(Parser recognizer, RecognitionException e) {
        if (inErrorRecoveryMode(recognizer)) {
            return;
        }
        beginErrorCondition(recognizer);
        val offending = e.getOffendingToken() != null ? e.getOffendingToken() : recognizer.getCurrentToken();
        val context   = e.getCtx() instanceof ParserRuleContext rule ? rule : recognizer.getContext();
        val expected  = e.getOffendingState() >= 0 ? e.getExpectedTokens() : recognizer.getExpectedTokens();
        report(recognizer, offending, expected, context, e);
    }

    @Override
    protected void reportUnwantedToken(Parser recognizer) {
        reportAtCurrentToken(recognizer);
    }

    @Override
    protected void reportMissingToken(Parser recognizer) {
        reportAtCurrentToken(recognizer);
    }

    private void reportAtCurrentToken(Parser recognizer) {
        if (inErrorRecoveryMode(recognizer)) {
            return;
        }
        beginErrorCondition(recognizer);
        report(recognizer, recognizer.getCurrentToken(), getExpectedTokens(recognizer), recognizer.getContext(), null);
    }

    private void report(Parser recognizer, Token refused, IntervalSet expected, ParserRuleContext context,
            RecognitionException e) {
        if (tokens == null) {
            tokens = DocumentTokens.of(stream);
        }
        val accepted  = syntax.acceptedAt(context, expected);
        val diagnosis = diagnose(new Refusal(syntax.expectation(accepted), tokens, refused, accepted, context));
        val reach     = diagnosis.leavesTheRestUnread() ? Reach.ALL_ERRORS_TO_THE_END : Reach.PART;
        report.accept(LocatedError.at(diagnosis.marked(), diagnosis.offendingText(), diagnosis.message(), Finder.PARSER,
                reach));
        // Keeps the count of syntax errors of the parser right. It has no listeners.
        recognizer.notifyErrorListeners(diagnosis.marked(), diagnosis.message(), e);
    }

    private Diagnosis diagnose(Refusal refusal) {
        try {
            return syntax.diagnose(refusal);
        } catch (RuntimeException unknownShape) {
            // A rule that meets a parse tree of a shape it does not know must not end
            // the parse. The plain message still names the refused token and the place.
            return refusal.unexpected();
        }
    }

}
