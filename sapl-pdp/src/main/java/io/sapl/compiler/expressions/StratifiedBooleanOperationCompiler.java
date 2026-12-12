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
package io.sapl.compiler.expressions;

import io.sapl.api.model.*;
import io.sapl.ast.BinaryOperator;
import io.sapl.ast.BinaryOperatorType;
import io.sapl.compiler.index.SemanticHashing;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static io.sapl.api.model.StreamOperator.evalChild;
import static io.sapl.compiler.expressions.Connective.CONJUNCTION;
import static io.sapl.compiler.expressions.Connective.DISJUNCTION;
import static io.sapl.compiler.operators.BooleanOperators.typeMismatch;

/**
 * Compiler for Boolean operators AND ({@code &&}, {@code &}) and OR
 * ({@code ||}, {@code |}).
 * <p>
 * Kleene strong three-valued logic: only the dominator (FALSE for AND, TRUE
 * for OR) decides, wherever it stands. An error or a non-Boolean operand does
 * not decide, because the other operand may still be the dominator.
 * <p>
 * Operands of different strata are looked at in the order of their strata, not
 * in the order they are written: a constant value, then a pure operator, then
 * a stream operator. A dominating value or pure operand decides before any
 * attribute is read, for the lazy and for the eager variants alike.
 * <p>
 * Lazy and eager variants differ only where both operands are stream
 * operators:
 * <ul>
 * <li>Lazy ({@code &&}, {@code ||}): short-circuits on the snapshot value of
 * the left operand and skips the right subtree entirely, opening no
 * subscriptions to skipped operands.</li>
 * <li>Eager ({@code &}, {@code |}): walks both operands against the snapshot
 * to accumulate all attribute dependencies, even past a short-circuit value.</li>
 * </ul>
 */
@UtilityClass
public class StratifiedBooleanOperationCompiler {

    public static final String ERROR_NOT_A_BOOLEAN_OPERATOR = "Not a Boolean operator: %s.";

    public static CompiledExpression compile(BinaryOperator expr, CompilationContext ctx) {
        val op       = expr.op();
        val location = expr.location();

        val left  = ExpressionCompiler.compile(expr.left(), ctx);
        val right = ExpressionCompiler.compile(expr.right(), ctx);
        return compile(left, right, op, location);
    }

    public static CompiledExpression compile(CompiledExpression left, CompiledExpression right, BinaryOperatorType op,
            SourceLocation location) {
        val connective = connectiveOf(op, location);
        val isEager    = op == BinaryOperatorType.EAGER_AND || op == BinaryOperatorType.EAGER_OR;

        return switch (left) {
        case Value lv          -> switch (right) {
                           case Value rv              -> compileValueValue(lv, rv, connective, location);
                           case PureOperator rp       -> compileValuePure(lv, rp, connective, location);
                           case StreamOperator rs     -> compileValueStream(lv, rs, connective, location);
                           };
        case PureOperator lp   -> switch (right) {
                           case Value rv              -> compileValuePure(rv, lp, connective, location);
                           case PureOperator rp       -> compilePurePure(lp, rp, connective, location);
                           case StreamOperator rs     -> compilePureStream(lp, rs, connective, location);
                           };
        case StreamOperator ls -> switch (right) {
                           case Value rv              -> compileValueStream(rv, ls, connective, location);
                           case PureOperator rp       -> compilePureStream(rp, ls, connective, location);
                           case StreamOperator rs     -> compileStreamStream(ls, rs, connective, isEager, location);
                           };
        };
    }

    private static Connective connectiveOf(BinaryOperatorType op, SourceLocation location) {
        return switch (op) {
        case LAZY_AND, EAGER_AND -> CONJUNCTION;
        case LAZY_OR, EAGER_OR   -> DISJUNCTION;
        default                  ->
            throw new SaplCompilerException(ERROR_NOT_A_BOOLEAN_OPERATOR.formatted(op), location);
        };
    }

    private CompiledExpression compileValueValue(Value v1, Value v2, Connective connective, SourceLocation location) {
        return combine(v1, v2, connective, location);
    }

    private CompiledExpression compileValuePure(Value v, PureOperator p, Connective connective,
            SourceLocation location) {
        val dominator = connective.dominator();
        if (v instanceof BooleanValue) {
            if (dominator.equals(v)) {
                return dominator;
            }
            // v is the identity Boolean: the result is the right operand as a Boolean.
            return new LazyValuePure(p, location, p.isDependingOnSubscription(), p.isRelativeExpression());
        }
        // v is a constant error or non-Boolean: it cannot fold, so combine it with the
        // pure operand at runtime. A dominating pure value still wins.
        val constant = new ConstantErrorPredicate(asError(v, location), location);
        return connective == CONJUNCTION
                ? new LazyAndPurePure(constant, p, location, p.isDependingOnSubscription(), p.isRelativeExpression())
                : new LazyOrPurePure(constant, p, location, p.isDependingOnSubscription(), p.isRelativeExpression());
    }

    private CompiledExpression compileValueStream(Value v, StreamOperator s, Connective connective,
            SourceLocation location) {
        val dominator = connective.dominator();
        if (v instanceof BooleanValue) {
            if (dominator.equals(v)) {
                return dominator;
            }
            return new LazyValueStream(s, location);
        }
        val constant = new ConstantErrorPredicate(asError(v, location), location);
        return connective == CONJUNCTION ? new LazyAndPureStream(constant, s, location)
                : new LazyOrPureStream(constant, s, location);
    }

    private CompiledExpression compilePurePure(PureOperator p1, PureOperator p2, Connective connective,
            SourceLocation location) {
        val depending  = p1.isDependingOnSubscription() || p2.isDependingOnSubscription();
        val isRelative = p1.isRelativeExpression() || p2.isRelativeExpression();
        return connective == CONJUNCTION ? new LazyAndPurePure(p1, p2, location, depending, isRelative)
                : new LazyOrPurePure(p1, p2, location, depending, isRelative);
    }

    private CompiledExpression compilePureStream(PureOperator p, StreamOperator s, Connective connective,
            SourceLocation location) {
        return connective == CONJUNCTION ? new LazyAndPureStream(p, s, location) : new LazyOrPureStream(p, s, location);
    }

    private CompiledExpression compileStreamStream(StreamOperator s1, StreamOperator s2, Connective connective,
            boolean isEager, SourceLocation location) {
        if (isEager) {
            return connective == CONJUNCTION ? new EagerAndStreamStream(s1, s2, location)
                    : new EagerOrStreamStream(s1, s2, location);
        }
        return connective == CONJUNCTION ? new LazyAndStreamStream(s1, s2, location)
                : new LazyOrStreamStream(s1, s2, location);
    }

    /**
     * Coerces a value used in a Boolean position to Boolean-or-error: a Boolean
     * or an existing error passes through, any other (non-Boolean) value becomes
     * a type-mismatch error. Shared by the operators, the policy index, and the
     * coverage evaluator so they all agree on the same rule and message.
     */
    public static Value asBoolean(Value v, SourceLocation location) {
        if (v instanceof BooleanValue) {
            return v;
        }
        if (v instanceof ErrorValue) {
            return v;
        }
        return typeMismatch(v, location);
    }

    /**
     * Kleene strong combination of two resolved values. The dominator (FALSE
     * for AND, TRUE for OR) wins regardless of position. Otherwise the first
     * error (an {@link ErrorValue}, or a non-Boolean as a type mismatch) is
     * returned, and only when neither operand errors is the identity returned.
     */
    private static Value combine(Value a, Value b, Connective connective, SourceLocation location) {
        val dominator = connective.dominator();
        if (dominator.equals(a) || dominator.equals(b)) {
            return dominator;
        }
        val errorA = errorOf(a, location);
        if (errorA != null) {
            return errorA;
        }
        val errorB = errorOf(b, location);
        if (errorB != null) {
            return errorB;
        }
        return connective.identity();
    }

    /**
     * Classifies a resolved operand of AND or OR: an {@link ErrorValue} is
     * returned as it is, a non-Boolean as a type-mismatch error, and
     * {@code null} is returned for a Boolean.
     */
    static @Nullable Value errorOf(Value v, SourceLocation location) {
        if (v instanceof ErrorValue) {
            return v;
        }
        if (!(v instanceof BooleanValue)) {
            return typeMismatch(v, location);
        }
        return null;
    }

    private static Value asError(Value v, SourceLocation location) {
        if (v instanceof ErrorValue) {
            return v;
        }
        return typeMismatch(v, location);
    }

    record LazyValuePure(
            PureOperator p,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {

        private static final long KIND = SemanticHashing.kindHash(LazyValuePure.class);

        @Override
        public Value evaluate(EvaluationContext ctx) {
            return asBoolean(p.evaluate(ctx), location);
        }

        @Override
        public long semanticHash() {
            return SemanticHashing.ordered(KIND, p.semanticHash());
        }
    }

    public record LazyAndPurePure(
            PureOperator p1,
            PureOperator p2,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val v1 = p1.evaluate(ctx);
            if (Value.FALSE.equals(v1)) {
                return Value.FALSE;
            }
            return combine(v1, p2.evaluate(ctx), CONJUNCTION, location);
        }

        @Override
        public long semanticHash() {
            return SemanticOperands.connectiveHash(List.of(p1, p2), CONJUNCTION);
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return SemanticOperands.areEqualConnectives(List.of(p1, p2), CONJUNCTION, other);
        }

        @Override
        public BooleanExpression booleanExpression() {
            return new BooleanExpression.And(p1.booleanExpression(), p2.booleanExpression());
        }
    }

    record LazyOrPurePure(
            PureOperator p1,
            PureOperator p2,
            SourceLocation location,
            boolean isDependingOnSubscription,
            boolean isRelativeExpression) implements PureOperator {

        @Override
        public Value evaluate(EvaluationContext ctx) {
            val v1 = p1.evaluate(ctx);
            if (Value.TRUE.equals(v1)) {
                return Value.TRUE;
            }
            return combine(v1, p2.evaluate(ctx), DISJUNCTION, location);
        }

        @Override
        public long semanticHash() {
            return SemanticOperands.connectiveHash(List.of(p1, p2), DISJUNCTION);
        }

        @Override
        public boolean semanticEquals(@Nullable PureOperator other) {
            return SemanticOperands.areEqualConnectives(List.of(p1, p2), DISJUNCTION, other);
        }

        @Override
        public BooleanExpression booleanExpression() {
            return new BooleanExpression.Or(p1.booleanExpression(), p2.booleanExpression());
        }
    }

    /**
     * Combines the value of the first operand with the result of the second.
     * The first operand did not decide the value alone, so the result is
     * unbound as long as the second is.
     */
    private static StreamEvaluation combined(Value left, StreamResult right, Connective connective,
            SourceLocation location, AttributeDependencies attributeDependencies) {
        return switch (right) {
        case Unbound unbound  -> new StreamEvaluation(unbound, attributeDependencies);
        case Value rightValue ->
            new StreamEvaluation(combine(left, rightValue, connective, location), attributeDependencies);
        };
    }

    record LazyValueStream(StreamOperator s, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(s, ctx, attributeDependencies)) {
            case Unbound unbound -> new StreamEvaluation(unbound, attributeDependencies);
            case Value value     -> new StreamEvaluation(asBoolean(value, location), attributeDependencies);
            };
        }
    }

    record LazyAndPureStream(PureOperator p, StreamOperator s, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val pv                    = p.evaluate(ctx);
            if (Value.FALSE.equals(pv)) {
                return new StreamEvaluation(Value.FALSE, attributeDependencies);
            }
            return combined(pv, evalChild(s, ctx, attributeDependencies), CONJUNCTION, location, attributeDependencies);
        }
    }

    record LazyOrPureStream(PureOperator p, StreamOperator s, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val pv                    = p.evaluate(ctx);
            if (Value.TRUE.equals(pv)) {
                return new StreamEvaluation(Value.TRUE, attributeDependencies);
            }
            return combined(pv, evalChild(s, ctx, attributeDependencies), DISJUNCTION, location, attributeDependencies);
        }
    }

    record LazyAndStreamStream(StreamOperator s1, StreamOperator s2, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(s1, ctx, attributeDependencies)) {
            case Unbound unbound                          -> new StreamEvaluation(unbound, attributeDependencies);
            case Value left when Value.FALSE.equals(left) -> new StreamEvaluation(Value.FALSE, attributeDependencies);
            case Value left                               ->
                combined(left, evalChild(s2, ctx, attributeDependencies), CONJUNCTION, location, attributeDependencies);
            };
        }
    }

    record LazyOrStreamStream(StreamOperator s1, StreamOperator s2, SourceLocation location) implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            return switch (evalChild(s1, ctx, attributeDependencies)) {
            case Unbound unbound                         -> new StreamEvaluation(unbound, attributeDependencies);
            case Value left when Value.TRUE.equals(left) -> new StreamEvaluation(Value.TRUE, attributeDependencies);
            case Value left                              ->
                combined(left, evalChild(s2, ctx, attributeDependencies), DISJUNCTION, location, attributeDependencies);
            };
        }
    }

    record EagerAndStreamStream(StreamOperator s1, StreamOperator s2, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val left                  = evalChild(s1, ctx, attributeDependencies);
            val right                 = evalChild(s2, ctx, attributeDependencies);
            if (Value.FALSE.equals(left) || Value.FALSE.equals(right)) {
                return new StreamEvaluation(Value.FALSE, attributeDependencies);
            }
            if (left instanceof Value leftValue && right instanceof Value rightValue) {
                return new StreamEvaluation(combine(leftValue, rightValue, CONJUNCTION, location),
                        attributeDependencies);
            }
            return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
        }
    }

    record EagerOrStreamStream(StreamOperator s1, StreamOperator s2, SourceLocation location)
            implements StreamOperator {
        @Override
        public StreamEvaluation evaluate(EvaluationContext ctx) {
            val attributeDependencies = new AttributeDependencies();
            val left                  = evalChild(s1, ctx, attributeDependencies);
            val right                 = evalChild(s2, ctx, attributeDependencies);
            if (Value.TRUE.equals(left) || Value.TRUE.equals(right)) {
                return new StreamEvaluation(Value.TRUE, attributeDependencies);
            }
            if (left instanceof Value leftValue && right instanceof Value rightValue) {
                return new StreamEvaluation(combine(leftValue, rightValue, DISJUNCTION, location),
                        attributeDependencies);
            }
            return new StreamEvaluation(Unbound.INSTANCE, attributeDependencies);
        }
    }

}
