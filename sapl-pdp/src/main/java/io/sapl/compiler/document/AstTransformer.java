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

import io.sapl.api.model.BooleanValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.SourceLocation;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.ast.*;
import io.sapl.grammar.antlr.SAPLParser;
import io.sapl.grammar.antlr.SAPLParser.*;
import io.sapl.grammar.antlr.SAPLParserBaseVisitor;
import lombok.val;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RuleContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.sapl.api.model.ReservedIdentifiers.RESERVED_IDENTIFIERS;
import static io.sapl.api.model.ReservedIdentifiers.SUBSCRIPTION_IDENTIFIERS;
import static io.sapl.compiler.util.SourceLocationUtil.fromContext;
import static io.sapl.compiler.util.StringsUtil.unquoteString;
import static io.sapl.grammar.antlr.validation.SAPLValidator.attributeInFilterTarget;
import static io.sapl.grammar.antlr.validation.SAPLValidator.invalidImport;
import static io.sapl.grammar.antlr.validation.SAPLValidator.describeNumberThatIsNoIndex;

/**
 * Transforms ANTLR parse tree contexts into AST nodes.
 * <p>
 * This transformer is intentionally "dumb". It performs only structural
 * mapping without optimization or semantic analysis. All interesting logic
 * (constant folding, validation, etc.) happens on the resulting AST.
 */
public class AstTransformer extends SAPLParserBaseVisitor<AstNode> {

    static final String ERROR_DUPLICATE_IMPORT             = "Duplicate import. '%s' is already imported. Remove this import.";
    static final String ERROR_IMPORT_CONFLICT              = "Import conflict. The name '%1$s' already stands for '%2$s'. "
            + "Import '%3$s' under another name, for example: import %3$s as %4$s";
    static final String ERROR_INVALID_QUALIFIED_NAME       = "Name too long. A function or attribute finder is named 'library.name'. '%s' has %s parts.";
    static final String ERROR_NUMBER_LITERAL_TOO_LONG      = "Number too long. The number has %s characters. At most %s characters are allowed.";
    static final String ERROR_NUMBER_NOT_REPRESENTABLE     = "Number out of range. '%s' is outside the range of numbers. A number is less than 1e%s in magnitude and has at most %s digits after its decimal point.";
    static final String ERROR_RESERVED_RELATIVE_NAME       = "Reserved name '%s'. The name is bound while a filter, a condition step or a subtemplate is evaluated. Choose another name for the variable.";
    static final String ERROR_RESERVED_SUBSCRIPTION_NAME   = "Reserved name '%s'. The name is bound by the authorization subscription. Choose another name for the variable.";
    static final String ERROR_UNHANDLED_CONTEXT            = "Unhandled parse context %s. The visitor method is not implemented.";
    static final String ERROR_UNKNOWN_DEFAULT_VOTE         = "Unknown default vote.";
    static final String ERROR_UNKNOWN_EFFECT               = "Unknown effect.";
    static final String ERROR_UNKNOWN_ERROR_HANDLING       = "Unknown error handling.";
    static final String ERROR_UNKNOWN_FILTER_TYPE          = "Unknown filter type: %s.";
    static final String ERROR_UNKNOWN_PAIR_KEY_TYPE        = "Unknown pair key type.";
    static final String ERROR_UNKNOWN_PATH_ELEMENT         = "Unknown step type in filter path: %s.";
    static final String ERROR_UNKNOWN_PATH_SUBSCRIPT       = "Unknown subscript type in filter path: %s.";
    static final String ERROR_UNKNOWN_RECURSIVE_KEY_STEP   = "Unknown recursive key step type.";
    static final String ERROR_UNKNOWN_STEP_TYPE            = "Unknown step type: %s.";
    static final String ERROR_UNKNOWN_SUBSCRIPTION_ELEMENT = """
            Unknown subscription element. A schema statement starts with 'subject', 'action', 'resource' or 'environment', \
            for example: subject schema { "type": "object" }""";
    static final String ERROR_UNKNOWN_SUBSCRIPT_TYPE       = "Unknown subscript type: %s.";
    static final String ERROR_UNKNOWN_VOTING_MODE          = "Unknown voting mode.";
    static final String ERROR_UNRESOLVED_REFERENCE         = "Name '%1$s' not imported. Write it together with its library as 'library.%1$s', or import it at the top of the document.";

    /** Caps numeric literal length to bound BigDecimal construction cost. */
    static final int MAX_NUMBER_LITERAL_LENGTH = 1000;

    /** The counts from zero to ten in words. */
    private static final List<String> COUNT_WORDS = List.of("zero", "one", "two", "three", "four", "five", "six",
            "seven", "eight", "nine", "ten");

    private static final Map<BinaryOperatorType, BinaryOperatorType> NEGATION_MAP = Map.of(BinaryOperatorType.EQ,
            BinaryOperatorType.NE, BinaryOperatorType.NE, BinaryOperatorType.EQ, BinaryOperatorType.LT,
            BinaryOperatorType.GE, BinaryOperatorType.GE, BinaryOperatorType.LT, BinaryOperatorType.GT,
            BinaryOperatorType.LE, BinaryOperatorType.LE, BinaryOperatorType.GT);

    private Map<String, List<String>> importMap;

    // Document-level state for current transformation
    private List<Import>          currentImports;
    private List<SchemaStatement> currentSchemas;
    private SourceLocation        schemaBlockLocation;
    private boolean               inPolicySet;

    /**
     * Override to fail fast when a visitor method is missing.
     * The default ANTLR behavior silently returns null, which causes
     * hard-to-debug NullPointerExceptions later.
     */
    @Override
    public AstNode visit(org.antlr.v4.runtime.tree.ParseTree tree) {
        if (tree == null) {
            return null;
        }
        val result = tree.accept(this);
        if (result == null && tree instanceof ParserRuleContext ctx) {
            throw new DocumentValidationException(DocumentValidationException.INVALID_PARSE_TREE,
                    ERROR_UNHANDLED_CONTEXT.formatted(ctx.getClass().getSimpleName()), fromContext(ctx));
        }
        return result;
    }

    private static String toDocumentId(String name) {
        return name.replace(' ', '_');
    }

    /**
     * Initializes the import map for resolving single-part function/attribute
     * names.
     * <p>
     * Called by subclasses for standalone expression parsing where no imports
     * exist.
     *
     * @param imports the import map (short name to fully qualified path)
     */
    protected void initializeImportMap(Map<String, List<String>> imports) {
        this.importMap = imports;
    }

    @Override
    public SaplDocument visitSapl(SaplContext ctx) {
        // Parse imports and build import map
        val imports = ctx.importStatement().stream().map(this::visitImportStatement).toList();
        this.importMap      = buildImportMap(ctx.importStatement(), imports);
        this.currentImports = imports;

        // Parse schemas
        val schemas = ctx.schemaStatement().stream().map(this::visitSchemaStatement).toList();
        this.currentSchemas = schemas;

        // Compute schema block location (spanning all schema statements, or null if
        // none)
        if (!schemas.isEmpty()) {
            val firstSchema = ctx.schemaStatement().getFirst();
            val lastSchema  = ctx.schemaStatement().getLast();
            this.schemaBlockLocation = SourceLocation.spanning(fromContext(firstSchema), fromContext(lastSchema));
        } else {
            this.schemaBlockLocation = null;
        }

        this.inPolicySet = false;

        // Visit the policy element (returns Policy or PolicySet, both implement
        // SaplDocument)
        val document = (SaplDocument) visit(ctx.policyElement());

        // Clear state for safety if transformer is reused
        this.currentImports      = null;
        this.currentSchemas      = null;
        this.schemaBlockLocation = null;

        return document;
    }

    /**
     * The short names of the imports. A second import under a taken name is
     * marked at what takes the name: its alias, or its imported name where it has
     * no alias.
     */
    private Map<String, List<String>> buildImportMap(List<ImportStatementContext> statements, List<Import> imports) {
        val map        = new HashMap<String, List<String>>();
        val importedBy = new HashMap<String, Import>();
        for (var index = 0; index < imports.size(); index++) {
            val imp       = imports.get(index);
            val statement = statements.get(index);
            val shortName = imp.effectiveName();
            val existing  = importedBy.get(shortName);
            if (existing != null && existing.fullName().equals(imp.fullName())) {
                throw new DocumentValidationException("duplicate-import",
                        ERROR_DUPLICATE_IMPORT.formatted(imp.fullName()), importedName(statement));
            }
            if (existing != null) {
                val takesTheName = statement.functionAlias != null ? fromContext(statement.functionAlias)
                        : importedName(statement);
                throw new DocumentValidationException("import-conflict",
                        ERROR_IMPORT_CONFLICT.formatted(shortName, existing.fullName(), imp.fullName(), aliasFor(imp)),
                        takesTheName);
            }
            map.put(shortName, List.of(imp.libraryName(), imp.functionName()));
            importedBy.put(shortName, imp);
        }
        return map;
    }

    private static SourceLocation importedName(ImportStatementContext statement) {
        return SourceLocation.spanning(fromContext(statement.libSteps.getFirst()), fromContext(statement.functionName));
    }

    /**
     * An alias that a conflicting import could take: its library followed by its
     * name with a capital first letter, as {@code clockNow} for
     * {@code clock.now}.
     */
    private static String aliasFor(Import imp) {
        val name = imp.functionName();
        if (name.isEmpty()) {
            return imp.libraryName();
        }
        return imp.libraryName() + name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
    }

    @Override
    public Import visitImportStatement(ImportStatementContext ctx) {
        // SAPLValidator refuses these imports when a document is parsed. This guard
        // keeps a transformer run without the validator from dropping segments.
        if (ctx.libSteps.size() != 1) {
            val importedName = Stream.concat(ctx.libSteps.stream(), Stream.of(ctx.functionName))
                    .map(RuleContext::getText).collect(Collectors.joining("."));
            throw new DocumentValidationException(invalidImport(importedName), fromContext(ctx));
        }
        val libraryName  = idText(ctx.libSteps.getFirst());
        val functionName = idText(ctx.functionName);
        val alias        = ctx.functionAlias != null ? idText(ctx.functionAlias) : null;
        return new Import(libraryName, functionName, alias, fromContext(ctx));
    }

    @Override
    public SchemaStatement visitSchemaStatement(SchemaStatementContext ctx) {
        val element  = toSubscriptionElement(ctx.subscriptionElement);
        val enforced = ctx.enforced != null;
        val schema   = expr(ctx.schemaExpression);
        return new SchemaStatement(element, enforced, schema, fromContext(ctx));
    }

    @Override
    public AstNode visitPolicySetElement(PolicySetElementContext ctx) {
        return visit(ctx.policySet());
    }

    @Override
    public AstNode visitPolicyOnlyElement(PolicyOnlyElementContext ctx) {
        return visit(ctx.policy());
    }

    @Override
    public PolicySet visitPolicySet(PolicySetContext ctx) {
        val name                  = unquoteString(ctx.saplName.getText());
        val documentId            = toDocumentId(name);
        val algorithm             = toCombiningAlgorithm(ctx.combiningAlgorithm());
        val forExpression         = ctx.forExpression != null ? expr(ctx.forExpression) : null;
        val forExpressionLocation = ctx.forExpression != null ? fromContext(ctx.forExpression) : null;
        val variables             = ctx.valueDefinition().stream().map(this::visitValueDefinition).toList();

        // Save document-level imports for the PolicySet
        val policySetImports = currentImports;

        // Inner policies don't carry imports (they're at PolicySet level)
        this.currentImports = List.of();
        this.inPolicySet    = true;

        val policies = ctx.policy().stream().map(this::visitPolicy).toList();

        this.inPolicySet = false;

        // Compute outcome and hasConstraints from contained policies
        val outcome        = Outcome.union(algorithm.defaultDecision(),
                policies.stream().map(Policy::outcome).toList());
        val hasConstraints = policies.stream().anyMatch(Policy::hasConstraints);

        val schemaCondition = (currentSchemas != null && !currentSchemas.isEmpty())
                ? new SchemaCondition(currentSchemas, schemaBlockLocation)
                : null;

        return new PolicySet(policySetImports, name, documentId, algorithm, outcome, hasConstraints, forExpression,
                forExpressionLocation, schemaCondition, variables, policies, fromContext(ctx));
    }

    @Override
    public Policy visitPolicy(PolicyContext ctx) {
        val name           = unquoteString(ctx.saplName.getText());
        val documentId     = toDocumentId(name);
        val effect         = toEffect(ctx.effect());
        val outcome        = switch (effect) {
                           case PERMIT  -> Outcome.PERMIT;
                           case DENY    -> Outcome.DENY;
                           case SUSPEND -> Outcome.SUSPEND;
                           };
        val hasConstraints = !ctx.obligations.isEmpty() || !ctx.adviceExpressions.isEmpty()
                || ctx.transformation != null;

        // Build body statements, prepending SchemaCondition if there are schemas
        // (only for standalone policies, not when inside a policy set)
        val bodyStatements = new ArrayList<Statement>();

        if (!inPolicySet && currentSchemas != null && !currentSchemas.isEmpty()) {
            bodyStatements.add(new SchemaCondition(currentSchemas, schemaBlockLocation));
        }

        if (ctx.policyBody() != null) {
            ctx.policyBody().statements.stream().map(s -> (Statement) visit(s)).forEach(bodyStatements::add);
        }

        val bodyLocation = fromContext(ctx.policyBody() != null ? ctx.policyBody() : ctx);
        val body         = new PolicyBody(bodyStatements, bodyLocation);

        val obligations    = ctx.obligations.stream().map(this::expr).toList();
        val advice         = ctx.adviceExpressions.stream().map(this::expr).toList();
        val transformation = ctx.transformation != null ? expr(ctx.transformation) : null;

        // Use currentImports (empty if inside PolicySet, actual imports if standalone)
        val policyImports = currentImports != null ? currentImports : List.<Import>of();

        return new Policy(policyImports, name, documentId, outcome, hasConstraints, effect, body, obligations, advice,
                transformation, fromContext(ctx));
    }

    @Override
    public AstNode visitValueDefinitionStatement(ValueDefinitionStatementContext ctx) {
        return visit(ctx.valueDefinition());
    }

    @Override
    public AstNode visitConditionStatement(ConditionStatementContext ctx) {
        return new Condition(expr(ctx.expression()), fromContext(ctx));
    }

    @Override
    public VariableDefinition visitValueDefinition(ValueDefinitionContext ctx) {
        val name = unquoteString(ctx.name.getText());
        if (SUBSCRIPTION_IDENTIFIERS.contains(name)) {
            throw new DocumentValidationException("reserved-variable-name",
                    ERROR_RESERVED_SUBSCRIPTION_NAME.formatted(name), fromContext(ctx.name));
        }
        if (RESERVED_IDENTIFIERS.contains(name)) {
            throw new DocumentValidationException("reserved-variable-name",
                    ERROR_RESERVED_RELATIVE_NAME.formatted(name), fromContext(ctx.name));
        }
        val value   = expr(ctx.eval);
        val schemas = ctx.schemaVarExpression.stream().map(this::expr).toList();
        return new VariableDefinition(name, value, schemas, fromContext(ctx));
    }

    @Override
    public AstNode visitLazyOr(LazyOrContext ctx) {
        val operands = ctx.lazyAnd();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val exprs = operands.stream().map(this::expr).toList();
        if (exprs.size() == 2) {
            return new BinaryOperator(BinaryOperatorType.LAZY_OR, exprs.get(0), exprs.get(1), fromContext(ctx));
        }
        return new Disjunction(exprs, false, fromContext(ctx));
    }

    @Override
    public AstNode visitLazyAnd(LazyAndContext ctx) {
        val operands = ctx.eagerOr();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val exprs = operands.stream().map(this::expr).toList();
        if (exprs.size() == 2) {
            return new BinaryOperator(BinaryOperatorType.LAZY_AND, exprs.get(0), exprs.get(1), fromContext(ctx));
        }
        return new Conjunction(exprs, false, fromContext(ctx));
    }

    @Override
    public AstNode visitEagerOr(EagerOrContext ctx) {
        val operands = ctx.exclusiveOr();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val exprs = operands.stream().map(this::expr).toList();
        if (exprs.size() == 2) {
            return new BinaryOperator(BinaryOperatorType.EAGER_OR, exprs.get(0), exprs.get(1), fromContext(ctx));
        }
        return new Disjunction(exprs, true, fromContext(ctx));
    }

    @Override
    public AstNode visitExclusiveOr(ExclusiveOrContext ctx) {
        val operands = ctx.eagerAnd();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val exprs = operands.stream().map(this::expr).toList();
        if (exprs.size() == 2) {
            return new BinaryOperator(BinaryOperatorType.XOR, exprs.get(0), exprs.get(1), fromContext(ctx));
        }
        return new ExclusiveDisjunction(exprs, fromContext(ctx));
    }

    @Override
    public AstNode visitEagerAnd(EagerAndContext ctx) {
        val operands = ctx.equality();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val exprs = operands.stream().map(this::expr).toList();
        if (exprs.size() == 2) {
            return new BinaryOperator(BinaryOperatorType.EAGER_AND, exprs.get(0), exprs.get(1), fromContext(ctx));
        }
        return new Conjunction(exprs, true, fromContext(ctx));
    }

    @Override
    public AstNode visitEquality(EqualityContext ctx) {
        val operands = ctx.hasExpression();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val left  = expr(operands.getFirst());
        val right = expr(operands.get(1));
        val op    = toEqualityOp(ctx);
        return new BinaryOperator(op, left, right, fromContext(ctx));
    }

    private BinaryOperatorType toEqualityOp(EqualityContext ctx) {
        if (ctx.EQ() != null)
            return BinaryOperatorType.EQ;
        if (ctx.NEQ() != null)
            return BinaryOperatorType.NE;
        return BinaryOperatorType.REGEX;
    }

    @Override
    public AstNode visitHasExpression(HasExpressionContext ctx) {
        val operands = ctx.comparison();
        if (ctx.HAS() == null) {
            return visit(operands.getFirst());
        }
        val left  = expr(operands.getFirst());
        val right = expr(operands.get(1));
        val op    = toHasOp(ctx);
        return new BinaryOperator(op, left, right, fromContext(ctx));
    }

    private static BinaryOperatorType toHasOp(HasExpressionContext ctx) {
        if (ctx.ANY() != null) {
            return BinaryOperatorType.HAS_ANY;
        }
        if (ctx.ALL() != null) {
            return BinaryOperatorType.HAS_ALL;
        }
        return BinaryOperatorType.HAS_ONE;
    }

    @Override
    public AstNode visitComparison(ComparisonContext ctx) {
        val operands = ctx.addition();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val left  = expr(operands.getFirst());
        val right = expr(operands.get(1));
        val op    = toComparisonOp(ctx);
        return new BinaryOperator(op, left, right, fromContext(ctx));
    }

    private BinaryOperatorType toComparisonOp(ComparisonContext ctx) {
        if (ctx.LT() != null)
            return BinaryOperatorType.LT;
        if (ctx.LE() != null)
            return BinaryOperatorType.LE;
        if (ctx.GT() != null)
            return BinaryOperatorType.GT;
        if (ctx.GE() != null)
            return BinaryOperatorType.GE;
        if (ctx.ANY() != null)
            return BinaryOperatorType.ANY_IN;
        if (ctx.ALL() != null)
            return BinaryOperatorType.ALL_IN;
        return BinaryOperatorType.IN;
    }

    @Override
    public AstNode visitAddition(AdditionContext ctx) {
        val operands = ctx.multiplication();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val operators = new ArrayList<BinaryOperatorType>();
        for (int i = 0; i < ctx.getChildCount(); i++) {
            val child = ctx.getChild(i);
            if (child instanceof org.antlr.v4.runtime.tree.TerminalNode terminal) {
                operators.add(terminal.getSymbol().getType() == SAPLParser.PLUS ? BinaryOperatorType.ADD
                        : BinaryOperatorType.SUB);
            }
        }
        // The operator + is overloaded for string concatenation, which is not
        // commutative. Always use left-associative binary operators to preserve
        // evaluation order.
        return buildLeftAssociativeBinaryWithOps(operands, operators, ctx);
    }

    @Override
    public AstNode visitMultiplication(MultiplicationContext ctx) {
        val operands = ctx.unaryExpression();
        if (operands.size() == 1) {
            return visit(operands.getFirst());
        }
        val operators = new ArrayList<BinaryOperatorType>();
        for (int i = 0; i < ctx.getChildCount(); i++) {
            val child = ctx.getChild(i);
            if (child instanceof org.antlr.v4.runtime.tree.TerminalNode terminal) {
                operators.add(toMultiplicationOp(terminal.getSymbol().getType()));
            }
        }
        // Only use Product for homogeneous multiplication chains (all *)
        if (operands.size() >= 3 && operators.stream().allMatch(op -> op == BinaryOperatorType.MUL)) {
            val exprs = operands.stream().map(this::expr).toList();
            return new Product(exprs, fromContext(ctx));
        }
        return buildLeftAssociativeBinaryWithOps(operands, operators, ctx);
    }

    private BinaryOperatorType toMultiplicationOp(int tokenType) {
        if (tokenType == SAPLParser.STAR)
            return BinaryOperatorType.MUL;
        if (tokenType == SAPLParser.SLASH)
            return BinaryOperatorType.DIV;
        return BinaryOperatorType.MOD;
    }

    // What remains of a chain of negations keeps the location of the operand it
    // replaces, so that an error is reported where it arises, however many
    // negations stand before it.
    @Override
    public AstNode visitNotExpression(NotExpressionContext ctx) {
        val operand  = expr(ctx.unaryExpression());
        val location = fromContext(ctx);
        return switch (operand) {
        case

                BinaryOperator(var op, var l, var r, var ignored) when NEGATION_MAP.containsKey(
                        op)                                                                                            ->
            new BinaryOperator(NEGATION_MAP.get(op), l, r, operand.location());
        case

                UnaryOperator(var op, var inner, var ignored) when op == UnaryOperatorType.NOT && hasBooleanResult(
                        inner)                                                                                         ->
            inner;
        case

                UnaryOperator(var op, var inner, var ignored) when op == UnaryOperatorType.NOT                         ->
            new UnaryOperator(UnaryOperatorType.CHECK_BOOLEAN, inner, operand.location());
        case

                UnaryOperator(var op, var inner, var ignored) when op == UnaryOperatorType.CHECK_BOOLEAN               ->
            new UnaryOperator(UnaryOperatorType.NOT, inner, operand.location());
        default                                                                                                        ->
            new UnaryOperator(UnaryOperatorType.NOT, operand, location);
        };

    }

    // These expressions produce a Boolean or their own error, so a pair of
    // negations around them needs no check.
    private static boolean hasBooleanResult(Expression expression) {
        return switch (expression) {
        case Literal literal              -> literal.value() instanceof BooleanValue;
        case BinaryOperator binary        ->
            !binary.op().isArithmetic() && binary.op() != BinaryOperatorType.SUBTEMPLATE;
        case UnaryOperator unary          ->
            unary.op() == UnaryOperatorType.NOT || unary.op() == UnaryOperatorType.CHECK_BOOLEAN;
        case Conjunction ignored          -> true;
        case Disjunction ignored          -> true;
        case ExclusiveDisjunction ignored -> true;
        default                           -> false;
        };
    }

    @Override
    public AstNode visitUnaryMinusExpression(UnaryMinusExpressionContext ctx) {
        val operand = expr(ctx.unaryExpression());
        return new UnaryOperator(UnaryOperatorType.NEGATE, operand, fromContext(ctx));
    }

    @Override
    public AstNode visitUnaryPlusExpression(UnaryPlusExpressionContext ctx) {
        val operand = expr(ctx.unaryExpression());
        return new UnaryOperator(UnaryOperatorType.PLUS, operand, fromContext(ctx));
    }

    @Override
    public AstNode visitBasicExpr(BasicExprContext ctx) {
        return visit(ctx.basicExpression());
    }

    @Override
    public AstNode visitBasicExpression(BasicExpressionContext ctx) {
        val base = (Expression) visit(ctx.basic());
        if (ctx.filterComponent() != null) {
            return buildFilterExpression(base, ctx.filterComponent(), ctx);
        }
        if (ctx.unaryExpression() != null) {
            val template = expr(ctx.unaryExpression());
            return new BinaryOperator(BinaryOperatorType.SUBTEMPLATE, base, template, fromContext(ctx));
        }
        return base;
    }

    private Expression buildFilterExpression(Expression base, FilterComponentContext filterCtx, ParserRuleContext ctx) {
        return switch (filterCtx) {
        case FilterSimpleContext simple   -> buildSimpleFilter(base, simple, ctx);
        case FilterExtendedContext extend -> buildExtendedFilter(base, extend);
        default                           ->
            throw new DocumentValidationException(DocumentValidationException.INVALID_PARSE_TREE,
                    ERROR_UNKNOWN_FILTER_TYPE.formatted(filterCtx.getClass().getSimpleName()), fromContext(ctx));
        };
    }

    private Expression buildSimpleFilter(Expression base, FilterSimpleContext ctx, ParserRuleContext fullCtx) {
        val each      = ctx.each != null;
        val name      = toQualifiedName(ctx.functionIdentifier());
        val arguments = ctx.arguments() != null ? ctx.arguments().args.stream().map(this::expr).toList()
                : List.<Expression>of();
        val location  = fromContext(fullCtx);
        return new SimpleFilter(base, name, arguments, each, location);
    }

    private Expression buildExtendedFilter(Expression base, FilterExtendedContext ctx) {
        Expression result = base;
        for (FilterStatementContext stmtCtx : ctx.filterStatement()) {
            val each      = stmtCtx.each != null;
            val target    = stmtCtx.target != null ? buildFilterPath(stmtCtx.target) : null;
            val name      = toQualifiedName(stmtCtx.functionIdentifier());
            val arguments = stmtCtx.arguments() != null ? stmtCtx.arguments().args.stream().map(this::expr).toList()
                    : List.<Expression>of();
            val location  = fromContext(stmtCtx);

            if (target == null || target.isWholeValue()) {
                result = new SimpleFilter(result, name, arguments, each, location);
            } else {
                result = new ExtendedFilter(result, target, name, arguments, each, location);
            }
        }
        return result;
    }

    @Override
    public AstNode visitGroupBasic(GroupBasicContext ctx) {
        val group      = ctx.basicGroup();
        val expression = expr(group.expression());
        return wrapWithSteps(expression, group.step());
    }

    @Override
    public AstNode visitValueBasic(ValueBasicContext ctx) {
        val valueCtx = ctx.basicValue();
        val base     = (Expression) visit(valueCtx.value());
        return wrapWithSteps(base, valueCtx.step());
    }

    @Override
    public AstNode visitFunctionBasic(FunctionBasicContext ctx) {
        val funcCtx   = ctx.basicFunction();
        val name      = toQualifiedName(funcCtx.functionIdentifier());
        val arguments = funcCtx.arguments().args.stream().map(this::expr).toList();
        val base      = new FunctionCall(name, arguments, fromContext(ctx));
        return wrapWithSteps(base, funcCtx.step());
    }

    @Override
    public AstNode visitIdentifierBasic(IdentifierBasicContext ctx) {
        val idCtx = ctx.basicIdentifier();
        val name  = idText(idCtx.saplId());
        val base  = new Identifier(name, fromContext(ctx));
        return wrapWithSteps(base, idCtx.step());
    }

    @Override
    public AstNode visitRelativeBasic(RelativeBasicContext ctx) {
        val relCtx = ctx.basicRelative();
        val base   = new RelativeReference(RelativeType.VALUE, fromContext(ctx));
        return wrapWithSteps(base, relCtx.step());
    }

    @Override
    public AstNode visitRelativeLocationBasic(RelativeLocationBasicContext ctx) {
        val relCtx = ctx.basicRelativeLocation();
        val base   = new RelativeReference(RelativeType.LOCATION, fromContext(ctx));
        return wrapWithSteps(base, relCtx.step());
    }

    @Override
    public AstNode visitEnvAttributeBasic(EnvAttributeBasicContext ctx) {
        val attrCtx = ctx.basicEnvironmentAttribute();
        return buildAttributeAccess(attrCtx.functionIdentifier(), attrCtx.arguments(), attrCtx.attributeFinderOptions,
                false, attrCtx.step(), ctx);
    }

    @Override
    public AstNode visitEnvHeadAttributeBasic(EnvHeadAttributeBasicContext ctx) {
        val attrCtx = ctx.basicEnvironmentHeadAttribute();
        return buildAttributeAccess(attrCtx.functionIdentifier(), attrCtx.arguments(), attrCtx.attributeFinderOptions,
                true, attrCtx.step(), ctx);
    }

    @Override
    public AstNode visitObjectValue(ObjectValueContext ctx) {
        return visit(ctx.object());
    }

    @Override
    public AstNode visitArrayValue(ArrayValueContext ctx) {
        return visit(ctx.array());
    }

    @Override
    public AstNode visitNumberValue(NumberValueContext ctx) {
        return visit(ctx.numberLiteral());
    }

    @Override
    public AstNode visitStringValue(StringValueContext ctx) {
        return visit(ctx.stringLiteral());
    }

    @Override
    public AstNode visitBooleanValue(BooleanValueContext ctx) {
        return visit(ctx.booleanLiteral());
    }

    @Override
    public AstNode visitNullValue(NullValueContext ctx) {
        return visit(ctx.nullLiteral());
    }

    @Override
    public AstNode visitUndefinedValue(UndefinedValueContext ctx) {
        return visit(ctx.undefinedLiteral());
    }

    @Override
    public AstNode visitObject(ObjectContext ctx) {
        val entries = ctx.pair().stream()
                .map(p -> new ObjectEntry(pairKeyText(p.pairKey()), expr(p.pairValue), fromContext(p))).toList();
        return new ObjectExpression(entries, fromContext(ctx));
    }

    @Override
    public AstNode visitArray(ArrayContext ctx) {
        val elements = ctx.items.stream().map(this::expr).toList();
        return new ArrayExpression(elements, fromContext(ctx));
    }

    @Override
    public AstNode visitNumberLiteral(NumberLiteralContext ctx) {
        val text = ctx.NUMBER().getText();
        if (text.length() > MAX_NUMBER_LITERAL_LENGTH) {
            throw new DocumentValidationException("number-too-long",
                    ERROR_NUMBER_LITERAL_TOO_LONG.formatted(text.length(), MAX_NUMBER_LITERAL_LENGTH),
                    fromContext(ctx));
        }
        try {
            val value = Value.of(new BigDecimal(text));
            if (value instanceof ErrorValue) {
                throw new DocumentValidationException("number-out-of-range", outOfRange(text), fromContext(ctx));
            }
            return new Literal(value, fromContext(ctx));
        } catch (NumberFormatException e) {
            throw new DocumentValidationException("number-out-of-range", outOfRange(text), e, fromContext(ctx));
        }
    }

    private static String outOfRange(String literal) {
        return ERROR_NUMBER_NOT_REPRESENTABLE.formatted(literal,
                NumberValueLimits.MAX_DIGITS + NumberValueLimits.MAX_SCALE, NumberValueLimits.MAX_SCALE);
    }

    @Override
    public AstNode visitStringLiteral(StringLiteralContext ctx) {
        val value = unquoteString(ctx.STRING().getText());
        return new Literal(Value.of(value), fromContext(ctx));
    }

    @Override
    public AstNode visitTrueLiteral(TrueLiteralContext ctx) {
        return new Literal(Value.TRUE, fromContext(ctx));
    }

    @Override
    public AstNode visitFalseLiteral(FalseLiteralContext ctx) {
        return new Literal(Value.FALSE, fromContext(ctx));
    }

    @Override
    public AstNode visitNullLiteral(NullLiteralContext ctx) {
        return new Literal(Value.NULL, fromContext(ctx));
    }

    @Override
    public AstNode visitUndefinedLiteral(UndefinedLiteralContext ctx) {
        return new Literal(Value.UNDEFINED, fromContext(ctx));
    }

    private FilterPath buildFilterPath(BasicRelativeContext ctx) {
        val elements = ctx.step().stream().map(this::buildPathElement).toList();
        return new FilterPath(elements, fromContext(ctx));
    }

    private PathElement buildPathElement(StepContext ctx) {
        val loc = fromContext(ctx);
        return switch (ctx) {
        case KeyDotStepContext c                  -> new KeyPath(idText(c.keyStep().saplId()), loc);
        case WildcardDotStepContext c             -> new WildcardPath(loc);
        case RecursiveKeyDotDotStepContext c      -> buildRecursiveKeyPath(c.recursiveKeyStep(), loc);
        case RecursiveWildcardDotDotStepContext c -> new RecursiveWildcardPath(loc);
        case RecursiveIndexDotDotStepContext c    ->
            new RecursiveIndexPath(parseSignedNumber(c.recursiveIndexStep().signedNumber()), loc);
        case BracketStepContext c                 -> buildSubscriptPath(c.subscript());
        // SAPLValidator refuses an attribute finder step in a filter target when a
        // document is parsed. This guard keeps a transformer run without the validator
        // from building a path with it.
        case AttributeFinderDotStepContext c     ->
            throw new DocumentValidationException(attributeInFilterTarget(), loc);
        case HeadAttributeFinderDotStepContext c ->
            throw new DocumentValidationException(attributeInFilterTarget(), loc);
        default                                  ->
            throw new DocumentValidationException(DocumentValidationException.INVALID_PARSE_TREE,
                    ERROR_UNKNOWN_PATH_ELEMENT.formatted(ctx.getClass().getSimpleName()), loc);
        };
    }

    private PathElement buildSubscriptPath(SubscriptContext ctx) {
        val loc = fromContext(ctx);
        return switch (ctx) {
        case StringKeySubscriptContext c      -> new KeyPath(unquoteString(c.STRING().getText()), loc);
        case WildcardSubscriptContext c       -> new WildcardPath(loc);
        case IndexSubscriptContext c          -> new IndexPath(parseSignedNumber(c.indexStep().signedNumber()), loc);
        case SlicingSubscriptContext c        -> {
            val slice = c.arraySlicingStep();
            val from  = slice.index != null ? parseSignedNumber(slice.index) : null;
            val to    = slice.to != null ? parseSignedNumber(slice.to) : null;
            val step  = slice.stepValue != null ? parseSignedNumber(slice.stepValue) : null;
            yield new SlicePath(from, to, step, loc);
        }
        case ExpressionSubscriptContext c     -> new ExpressionPath(expr(c.expressionStep().expression()), loc);
        case ConditionSubscriptContext c      -> new ConditionPath(expr(c.conditionStep().expression()), loc);
        case IndexUnionSubscriptContext c     ->
            new IndexUnionPath(c.indexUnionStep().indices.stream().map(this::parseSignedNumber).toList(), loc);
        case AttributeUnionSubscriptContext c -> new AttributeUnionPath(
                c.attributeUnionStep().attributes.stream().map(t -> unquoteString(t.getText())).toList(), loc);
        default                               ->
            throw new DocumentValidationException(DocumentValidationException.INVALID_PARSE_TREE,
                    ERROR_UNKNOWN_PATH_SUBSCRIPT.formatted(ctx.getClass().getSimpleName()), loc);
        };
    }

    private RecursiveKeyPath buildRecursiveKeyPath(RecursiveKeyStepContext ctx, SourceLocation loc) {
        return switch (ctx) {
        case RecursiveIdKeyStepContext c     -> new RecursiveKeyPath(idText(c.saplId()), loc);
        case RecursiveStringKeyStepContext c -> new RecursiveKeyPath(unquoteString(c.STRING().getText()), loc);
        default                              -> throw new DocumentValidationException(
                DocumentValidationException.INVALID_PARSE_TREE, ERROR_UNKNOWN_RECURSIVE_KEY_STEP, loc);
        };
    }

    private Expression expr(ParserRuleContext ctx) {
        return (Expression) visit(ctx);
    }

    // A name in backticks is its characters without the backticks, with the
    // escapes resolved.
    private String idText(SaplIdContext ctx) {
        return unquoteString(ctx.getText());
    }

    private String pairKeyText(PairKeyContext ctx) {
        return switch (ctx) {
        case StringPairKeyContext s -> unquoteString(s.STRING().getText());
        case IdPairKeyContext i     -> idText(i.saplId());
        default                     -> throw new DocumentValidationException(
                DocumentValidationException.INVALID_PARSE_TREE, ERROR_UNKNOWN_PAIR_KEY_TYPE, fromContext(ctx));
        };
    }

    // SAPLValidator refuses a number that is no index when a document is parsed.
    // This guard keeps a transformer run without the validator from failing with
    // a number format exception.
    private int parseSignedNumber(SignedNumberContext ctx) {
        val text = ctx.getText();
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            val problem = describeNumberThatIsNoIndex(text);
            throw new DocumentValidationException(problem.code(), problem.message(), e, fromContext(ctx));
        }
    }

    private QualifiedName toQualifiedName(FunctionIdentifierContext ctx) {
        val parts = ctx.idFragment.stream().map(this::idText).toList();
        val loc   = fromContext(ctx);
        if (parts.size() > 2) {
            throw new DocumentValidationException("name-too-long",
                    ERROR_INVALID_QUALIFIED_NAME.formatted(String.join(".", parts), countInWords(parts.size())), loc);
        }
        if (parts.size() == 2) {
            return new QualifiedName(parts);
        }
        // Single-part name resolved via imports. importMap is null on the
        // bare-expression path.
        val resolved = importMap == null ? null : importMap.get(parts.getFirst());
        if (resolved != null) {
            return new QualifiedName(resolved);
        }
        throw new DocumentValidationException("name-not-imported",
                ERROR_UNRESOLVED_REFERENCE.formatted(parts.getFirst()), loc);
    }

    /** A small count as a word, as in "three parts", a larger one in digits. */
    private static String countInWords(int count) {
        if (count < COUNT_WORDS.size()) {
            return COUNT_WORDS.get(count);
        }
        return Integer.toString(count);
    }

    private SubscriptionElement toSubscriptionElement(ReservedIdContext ctx) {
        return switch (ctx) {
        case SubjectIdContext ignored     -> SubscriptionElement.SUBJECT;
        case ActionIdContext ignored      -> SubscriptionElement.ACTION;
        case ResourceIdContext ignored    -> SubscriptionElement.RESOURCE;
        case EnvironmentIdContext ignored -> SubscriptionElement.ENVIRONMENT;
        default                           -> throw new DocumentValidationException("schema-statement-malformed",
                ERROR_UNKNOWN_SUBSCRIPTION_ELEMENT, fromContext(ctx));
        };
    }

    private Effect toEffect(EffectContext ctx) {
        return switch (ctx) {
        case PermitEffectContext ignored  -> Effect.PERMIT;
        case DenyEffectContext ignored    -> Effect.DENY;
        case SuspendEffectContext ignored -> Effect.SUSPEND;
        default                           ->
            throw new DocumentValidationException("effect-missing", ERROR_UNKNOWN_EFFECT, fromContext(ctx));
        };
    }

    private CombiningAlgorithm toCombiningAlgorithm(CombiningAlgorithmContext ctx) {
        val votingMode      = toVotingMode(ctx.votingMode());
        val defaultDecision = toDefaultDecision(ctx.defaultDecision());
        val errorHandling   = ctx.errorHandling() != null ? toErrorHandling(ctx.errorHandling())
                : ErrorHandling.PROPAGATE;
        return new CombiningAlgorithm(votingMode, defaultDecision, errorHandling);
    }

    private VotingMode toVotingMode(VotingModeContext ctx) {
        return switch (ctx) {
        case FirstContext ignored           -> VotingMode.FIRST;
        case PriorityDenyContext ignored    -> VotingMode.PRIORITY_DENY;
        case PriorityPermitContext ignored  -> VotingMode.PRIORITY_PERMIT;
        case PrioritySuspendContext ignored -> VotingMode.PRIORITY_SUSPEND;
        case UnanimousContext ignored       -> VotingMode.UNANIMOUS;
        case UnanimousStrictContext ignored -> VotingMode.UNANIMOUS_STRICT;
        case UniqueContext ignored          -> VotingMode.UNIQUE;
        default                             -> throw new DocumentValidationException("combining-algorithm-malformed",
                ERROR_UNKNOWN_VOTING_MODE, fromContext(ctx));
        };
    }

    private DefaultDecision toDefaultDecision(DefaultDecisionContext ctx) {
        return switch (ctx) {
        case DenyDefaultContext ignored    -> DefaultDecision.DENY;
        case AbstainDefaultContext ignored -> DefaultDecision.ABSTAIN;
        case PermitDefaultContext ignored  -> DefaultDecision.PERMIT;
        case SuspendDefaultContext ignored -> DefaultDecision.SUSPEND;
        default                            -> throw new DocumentValidationException("combining-algorithm-malformed",
                ERROR_UNKNOWN_DEFAULT_VOTE, fromContext(ctx));
        };
    }

    private ErrorHandling toErrorHandling(ErrorHandlingContext ctx) {
        return switch (ctx) {
        case AbstainErrorsContext ignored   -> ErrorHandling.ABSTAIN;
        case PropagateErrorsContext ignored -> ErrorHandling.PROPAGATE;
        default                             -> throw new DocumentValidationException("combining-algorithm-malformed",
                ERROR_UNKNOWN_ERROR_HANDLING, fromContext(ctx));
        };
    }

    private <T extends ParserRuleContext> Expression buildLeftAssociativeBinaryWithOps(List<T> operands,
            List<BinaryOperatorType> operators, ParserRuleContext ctx) {
        var result = expr(operands.getFirst());
        for (int i = 1; i < operands.size(); i++) {
            val right = expr(operands.get(i));
            result = new BinaryOperator(operators.get(i - 1), result, right, fromContext(ctx));
        }
        return result;
    }

    private Expression buildAttributeAccess(FunctionIdentifierContext nameCtx, ArgumentsContext argsCtx,
            ExpressionContext optionsCtx, boolean head, List<StepContext> stepCtxs, ParserRuleContext ctx) {
        val name      = toQualifiedName(nameCtx);
        val arguments = argsCtx != null ? argsCtx.args.stream().map(this::expr).toList() : List.<Expression>of();
        val options   = optionsCtx != null ? expr(optionsCtx) : null;
        val base      = new EnvironmentAttribute(name, arguments, options, head, fromContext(ctx));
        return wrapWithSteps(base, stepCtxs);
    }

    private Expression wrapWithSteps(Expression base, List<StepContext> stepCtxs) {
        Expression result = base;
        for (StepContext stepCtx : stepCtxs) {
            result = buildStep(result, stepCtx);
        }
        return result;
    }

    private Step buildStep(Expression base, StepContext ctx) {
        val loc = fromContext(ctx);
        return switch (ctx) {
        case KeyDotStepContext c                 -> new KeyStep(base, idText(c.keyStep().saplId()), loc);
        case WildcardDotStepContext c            -> new WildcardStep(base, loc);
        case AttributeFinderDotStepContext c     -> {
            val stepCtx = c.attributeFinderStep();

            yield buildAttributeFinderStep(base, stepCtx.functionIdentifier(), stepCtx.arguments(),
                    stepCtx.attributeFinderOptions, false, ctx);
        }
        case

                HeadAttributeFinderDotStepContext c -> {
            val stepCtx = c.headAttributeFinderStep();

            yield buildAttributeFinderStep(base, stepCtx.functionIdentifier(), stepCtx.arguments(),
                    stepCtx.attributeFinderOptions, true, ctx);
        }
        case

                RecursiveKeyDotDotStepContext c  ->

            buildRecursiveKeyStep(base, c.recursiveKeyStep(), loc);
        case RecursiveWildcardDotDotStepContext c -> new RecursiveWildcardStep(base, loc);
        case RecursiveIndexDotDotStepContext c    ->
            new RecursiveIndexStep(base, parseSignedNumber(c.recursiveIndexStep().signedNumber()), loc);
        case BracketStepContext c                 -> buildSubscriptStep(base, c.subscript());
        default                                   ->
            throw new DocumentValidationException(DocumentValidationException.INVALID_PARSE_TREE,
                    ERROR_UNKNOWN_STEP_TYPE.formatted(ctx.getClass().getSimpleName()), loc);
        };

    }

    private Step buildSubscriptStep(Expression base, SubscriptContext ctx) {
        val loc = fromContext(ctx);
        return switch (ctx) {
        case StringKeySubscriptContext c      -> new KeyStep(base, unquoteString(c.STRING().getText()), loc);
        case WildcardSubscriptContext c       -> new WildcardStep(base, loc);
        case IndexSubscriptContext c          ->
            new IndexStep(base, parseSignedNumber(c.indexStep().signedNumber()), loc);
        case SlicingSubscriptContext c        -> {
            val slice = c.arraySlicingStep();
            val from  = slice.index != null ? parseSignedNumber(slice.index) : null;
            val to    = slice.to != null ? parseSignedNumber(slice.to) : null;
            val step  = slice.stepValue != null ? parseSignedNumber(slice.stepValue) : null;
            yield new SliceStep(base, from, to, step, loc);
        }
        case ExpressionSubscriptContext c     -> new ExpressionStep(base, expr(c.expressionStep().expression()), loc);
        case ConditionSubscriptContext c      -> new ConditionStep(base, expr(c.conditionStep().expression()), loc);
        case IndexUnionSubscriptContext c     ->
            new IndexUnionStep(base, c.indexUnionStep().indices.stream().map(this::parseSignedNumber).toList(), loc);
        case AttributeUnionSubscriptContext c -> new AttributeUnionStep(base,
                c.attributeUnionStep().attributes.stream().map(t -> unquoteString(t.getText())).toList(), loc);
        default                               ->
            throw new DocumentValidationException(DocumentValidationException.INVALID_PARSE_TREE,
                    ERROR_UNKNOWN_SUBSCRIPT_TYPE.formatted(ctx.getClass().getSimpleName()), loc);
        };
    }

    private RecursiveKeyStep buildRecursiveKeyStep(Expression base, RecursiveKeyStepContext ctx, SourceLocation loc) {
        return switch (ctx) {
        case RecursiveIdKeyStepContext c     -> new RecursiveKeyStep(base, idText(c.saplId()), loc);
        case RecursiveStringKeyStepContext c -> new RecursiveKeyStep(base, unquoteString(c.STRING().getText()), loc);
        default                              -> throw new DocumentValidationException(
                DocumentValidationException.INVALID_PARSE_TREE, ERROR_UNKNOWN_RECURSIVE_KEY_STEP, loc);
        };
    }

    private AttributeStep buildAttributeFinderStep(Expression base, FunctionIdentifierContext nameCtx,
            ArgumentsContext argsCtx, ExpressionContext optionsCtx, boolean head, ParserRuleContext ctx) {
        val name      = toQualifiedName(nameCtx);
        val arguments = argsCtx != null ? argsCtx.args.stream().map(this::expr).toList() : List.<Expression>of();
        val options   = optionsCtx != null ? expr(optionsCtx) : null;
        return new AttributeStep(base, name, arguments, options, head, fromContext(ctx));
    }

}
