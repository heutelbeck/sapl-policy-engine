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

import io.sapl.ast.ArrayExpression;
import io.sapl.ast.AttributeStep;
import io.sapl.ast.AttributeUnionStep;
import io.sapl.ast.BinaryOperator;
import io.sapl.ast.Condition;
import io.sapl.ast.ConditionPath;
import io.sapl.ast.ConditionStep;
import io.sapl.ast.Conjunction;
import io.sapl.ast.Disjunction;
import io.sapl.ast.EnvironmentAttribute;
import io.sapl.ast.ExclusiveDisjunction;
import io.sapl.ast.Expression;
import io.sapl.ast.ExpressionPath;
import io.sapl.ast.ExpressionStep;
import io.sapl.ast.ExtendedFilter;
import io.sapl.ast.FunctionCall;
import io.sapl.ast.Identifier;
import io.sapl.ast.IndexStep;
import io.sapl.ast.IndexUnionStep;
import io.sapl.ast.KeyStep;
import io.sapl.ast.Literal;
import io.sapl.ast.ObjectEntry;
import io.sapl.ast.ObjectExpression;
import io.sapl.ast.PathElement;
import io.sapl.ast.Policy;
import io.sapl.ast.PolicySet;
import io.sapl.ast.Product;
import io.sapl.ast.RecursiveIndexStep;
import io.sapl.ast.RecursiveKeyStep;
import io.sapl.ast.RecursiveWildcardStep;
import io.sapl.ast.RelativeReference;
import io.sapl.ast.SaplDocument;
import io.sapl.ast.SchemaCondition;
import io.sapl.ast.SimpleFilter;
import io.sapl.ast.SliceStep;
import io.sapl.ast.Step;
import io.sapl.ast.UnaryOperator;
import io.sapl.ast.VariableDefinition;
import io.sapl.ast.WildcardStep;
import io.sapl.compiler.expressions.SaplCompilerException;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.val;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Limits the depth of the expressions of a document. Variables have the depth
 * of the expression that defines them. Conjunctions, disjunctions and products
 * of any length add one.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ExpressionDepth {

    static final String ERROR_EXPRESSION_TOO_DEEP = "The expression exceeds the maximum depth of %s.";

    static final int MAX_EXPRESSION_DEPTH = 256;

    private final Map<String, Integer> variables = new HashMap<>();

    /**
     * @param document a document
     * @throws SaplCompilerException if an expression is too deep
     */
    static void check(SaplDocument document) {
        val depth = new ExpressionDepth();
        switch (document) {
        case Policy policy -> depth.checkPolicy(policy);
        case PolicySet set -> depth.checkPolicySet(set);
        }
    }

    private void checkPolicySet(PolicySet set) {
        if (set.schemaCondition() != null) {
            checkSchemas(set.schemaCondition());
        }
        if (set.forExpression() != null) {
            checked(set.forExpression());
        }
        set.variables().forEach(this::checkVariable);
        val shared = Map.copyOf(variables);
        for (val policy : set.policies()) {
            checkPolicy(policy);
            variables.clear();
            variables.putAll(shared);
        }
    }

    private void checkPolicy(Policy policy) {
        for (val statement : policy.body().statements()) {
            switch (statement) {
            case Condition condition         -> checked(condition.expression());
            case VariableDefinition variable -> checkVariable(variable);
            case SchemaCondition schema      -> checkSchemas(schema);
            }
        }
        Stream.of(policy.obligations(), policy.advice()).flatMap(Collection::stream).forEach(this::checked);
        if (policy.transformation() != null) {
            checked(policy.transformation());
        }
    }

    private void checkSchemas(SchemaCondition condition) {
        condition.schemas().forEach(statement -> checked(statement.schema()));
    }

    private void checkVariable(VariableDefinition variable) {
        variable.schemas().forEach(this::checked);
        variables.put(variable.name(), checked(variable.value()));
    }

    private int checked(Expression expression) {
        val depth = of(expression);
        if (depth > MAX_EXPRESSION_DEPTH) {
            throw new DocumentValidationException("expression-too-deep",
                    ERROR_EXPRESSION_TOO_DEEP.formatted(MAX_EXPRESSION_DEPTH), expression.location());
        }
        return depth;
    }

    private int of(Expression expression) {
        return switch (expression) {
        case Literal ignored             -> 1;
        case RelativeReference ignored   -> 1;
        case Identifier identifier       -> variables.getOrDefault(identifier.name(), 1);
        case ArrayExpression array       -> 1 + deepest(array.elements());
        case ObjectExpression object     -> 1 + deepest(object.entries().stream().map(ObjectEntry::value));
        case FunctionCall call           -> 1 + deepest(call.arguments());
        case EnvironmentAttribute finder -> 1 + ofAttribute(finder.arguments(), finder.options());
        case UnaryOperator unary         -> 1 + of(unary.operand());
        case BinaryOperator binary       -> 1 + Math.max(of(binary.left()), of(binary.right()));
        case Conjunction conjunction     -> 1 + deepest(conjunction.operands());
        case Disjunction disjunction     -> 1 + deepest(disjunction.operands());
        case ExclusiveDisjunction xor    -> 1 + deepest(xor.operands());
        case Product product             -> 1 + deepest(product.operands());
        case Step step                   -> 1 + Math.max(of(step.base()), ofStep(step));
        case SimpleFilter filter         ->
            1 + (filter.each() ? 1 : 0) + Math.max(of(filter.base()), deepest(filter.arguments()));
        case ExtendedFilter filter       -> ofFilter(filter);
        };
    }

    private int ofStep(Step step) {
        return switch (step) {
        case ExpressionStep inner          -> of(inner.expression());
        case ConditionStep inner           -> of(inner.condition());
        case AttributeStep finder          -> 1 + ofAttribute(finder.arguments(), finder.options());
        case KeyStep ignored               -> 0;
        case IndexStep ignored             -> 0;
        case WildcardStep ignored          -> 0;
        case SliceStep ignored             -> 0;
        case RecursiveKeyStep ignored      -> 0;
        case RecursiveIndexStep ignored    -> 0;
        case RecursiveWildcardStep ignored -> 0;
        case IndexUnionStep ignored        -> 0;
        case AttributeUnionStep ignored    -> 0;
        };
    }

    private int ofAttribute(List<Expression> arguments, Expression options) {
        return deepest(Stream.concat(arguments.stream(), Stream.ofNullable(options)));
    }

    private int ofFilter(ExtendedFilter filter) {
        val path     = filter.target().elements();
        val children = Math.max(deepest(filter.arguments()),
                deepest(path.stream().map(ExpressionDepth::expressionOf).filter(Objects::nonNull)));
        val added    = 1 + (filter.each() ? 1 : 0) + path.size() + (path.isEmpty() ? 0 : 1);
        return added + Math.max(of(filter.base()), children);
    }

    private static Expression expressionOf(PathElement element) {
        return switch (element) {
        case ExpressionPath path -> path.expression();
        case ConditionPath path  -> path.condition();
        default                  -> null;
        };
    }

    private int deepest(List<Expression> expressions) {
        return deepest(expressions.stream());
    }

    private int deepest(Stream<Expression> expressions) {
        return expressions.mapToInt(this::of).max().orElse(0);
    }
}
