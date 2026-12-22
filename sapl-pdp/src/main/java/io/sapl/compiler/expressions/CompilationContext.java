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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import com.heutelbeck.rustregex4j.RegexLimits;

import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.model.*;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.compiler.expressions.CompilerOptions.IndexingStrategy;
import io.sapl.compiler.util.DummyEvaluationContextFactory;

import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * Mutable context for SAPL compilation. Tracks variable scopes and constant
 * deduplication during document compilation.
 * <p>
 * Variable scopes: Document-level variables persist across policies in a policy
 * set. Local policy variables are cleared between policies via
 * {@link #resetForNextPolicy()}. The context is reused across documents via
 * {@link #resetForNextDocument()}.
 */
@Slf4j
@Getter
@Setter
@ToString
public class CompilationContext {
    private String                              pdpId                    = "defaultPdp";
    private String                              configurationId          = "defaultConfiguration";
    /**
     * The name of the attribute repository instance of the configuration, or
     * null for a PDP that has one attribute repository and no instances.
     */
    private @Nullable String                    attributeRepository;
    final FunctionBroker                        functionBroker;
    final PdpData                               data;
    private Map<String, CompiledExpression>     documentVariablesInScope = new HashMap<>();
    private Set<String>                         localVariableNames       = new HashSet<>();
    private final Map<ValueIdentity.Key, Value> valueDedup               = new HashMap<>();
    private CompilerOptions                     compilerOptions          = CompilerOptions.DEFAULTS;
    private Map<IndexPredicate, Value>          foldingCache             = new HashMap<>();

    public CompilationContext(String pdpId, String configurationId, PdpData data, FunctionBroker functionBroker) {
        this.pdpId           = pdpId;
        this.configurationId = configurationId;
        this.functionBroker  = functionBroker;
        this.data            = data;
    }

    public CompilationContext(PdpData data, FunctionBroker functionBroker) {
        this.functionBroker = functionBroker;
        this.data           = data;
    }

    /**
     * @param functionBroker the function broker for resolving functions
     */
    public CompilationContext(FunctionBroker functionBroker) {
        this.functionBroker = functionBroker;
        this.data           = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
    }

    /**
     * Adds a document-level variable (from policy set var declarations). These
     * persist across all policies in the document.
     *
     * @param variableName the variable name
     * @param value the compiled expression for the variable value
     * @return true if added, false if variable already exists
     */
    public boolean addGlobalPolicySetVariable(String variableName, CompiledExpression value) {
        if (documentVariablesInScope.containsKey(variableName)) {
            return false;
        }
        documentVariablesInScope.put(variableName, value);
        return true;
    }

    /**
     * Adds a policy-local variable (from where clause). These are cleared between
     * policies.
     *
     * @param variableName the variable name
     * @param value the compiled expression for the variable value
     * @return true if added, false if variable already exists
     */
    public boolean addLocalPolicyVariable(String variableName, CompiledExpression value) {
        if (documentVariablesInScope.containsKey(variableName)) {
            return false;
        }
        documentVariablesInScope.put(variableName, value);
        localVariableNames.add(variableName);
        return true;
    }

    /**
     * Clears all state for compiling a new SAPL document. Call before compiling
     * each document.
     */
    public void resetForNextDocument() {
        documentVariablesInScope.clear();
        localVariableNames.clear();
    }

    /**
     * Clears policy-local variables while preserving document-level variables. Call
     * between policies in a policy set.
     */
    public void resetForNextPolicy() {
        for (String localVariable : localVariableNames) {
            documentVariablesInScope.remove(localVariable);
        }
        localVariableNames.clear();
    }

    /**
     * Central compile-time optimization: folds, caches, and deduplicates.
     * <ul>
     * <li>Value: deduplicates by {@link ValueIdentity}. An error is returned as-is,
     * because equal errors differ in their source location.</li>
     * <li>StreamOperator: returns as-is</li>
     * <li>PureOperator depending on subscription or relative context:
     * returns as-is (cannot fold outside its context)</li>
     * <li>PureOperator that is foldable: checks semantic hash cache,
     * evaluates on miss, caches and deduplicates result. A result that is an
     * error is not cached, so each operator reports its own source location.</li>
     * </ul>
     *
     * @param expression the compiled expression
     * @return the folded/cached/deduped expression
     */
    public CompiledExpression foldCacheDedupe(CompiledExpression expression) {
        return switch (expression) {
        case Value value       -> dedupeValue(value);
        case StreamOperator so -> so;
        case PureOperator po   -> canFold(po) ? cacheOrFold(po) : po;
        };
    }

    private static boolean canFold(PureOperator po) {
        return !po.isDependingOnSubscription() && !po.isRelativeExpression();
    }

    private Value dedupeValue(Value value) {
        if (value instanceof ErrorValue) {
            // Equal errors differ in their source location.
            return value;
        }
        val existing = valueDedup.putIfAbsent(new ValueIdentity.Key(value), value);
        return existing != null ? existing : value;
    }

    /**
     * Evaluates a foldable PureOperator at compile time, caching the result
     * keyed by an {@link IndexPredicate}. The key uses the semantic hash as a
     * fast pre-filter and {@link PureOperator#semanticEquals(PureOperator)} as
     * the exact identity check, so a hash collision between two semantically
     * distinct operators can never substitute one operator's folded constant
     * for the other's. Subsequent calls with a semantically equal operator
     * return the cached result without re-evaluation.
     *
     * @param po the pure operator to fold (must not depend on subscription
     * or relative context)
     * @return the folded Value
     */
    private Value cacheOrFold(PureOperator po) {
        val key      = new IndexPredicate(po.semanticHash(), po);
        val cacheHit = foldingCache.get(key);
        if (cacheHit != null) {
            return cacheHit;
        }
        val foldingContext = DummyEvaluationContextFactory.dummyContext(this);
        val result         = dedupeValue(po.evaluate(foldingContext));
        if (!(result instanceof ErrorValue)) {
            foldingCache.put(key, result);
        }
        return result;
    }

    /**
     * Whether the compiler should emit eager operator variants that subscribe
     * all children in parallel for the lowest end-to-end decision latency, at
     * the cost of subscribing to children whose values may turn out to be
     * unneeded (after errors or short-circuit values resolve later children).
     * <p>
     * When {@code true} (default): operators emit eager variants. Per
     * evaluation pass they walk every child to accumulate the maximum
     * subscription set, so the trigger loop can subscribe everything in
     * parallel and converge in a single round.
     * <p>
     * When {@code false}: operators emit lazy variants. Per evaluation pass
     * they short-circuit on the first unbound or
     * {@link io.sapl.api.model.ErrorValue} child without subscribing later
     * children. Smaller subscription set per round. Convergence may take
     * multiple rounds for independent missing attribute dependencies but never
     * subscribes to children whose values turn out to be unneeded.
     * <p>
     * Observable result is identical across both modes. The difference is
     * the per-pass subscription set size and the number of trigger-loop
     * rounds to reach a stable answer.
     *
     * @return {@code true} for eager subscription (low end-to-end latency),
     * {@code false} for lazy subscription (minimal subscription cost)
     */
    public boolean lowLatencyMode() {
        return compilerOptions.lowLatencyMode();
    }

    /**
     * Whether the {@code in} operator should attempt array-unrolling at compile
     * time when its right-hand operand is an array literal.
     *
     * @return {@code true} to enable in-array unrolling, {@code false} otherwise
     */
    public boolean unrollInOperator() {
        return compilerOptions.unrollInOperator();
    }

    /**
     * The selected policy-indexing strategy name (e.g. {@code "AUTO"},
     * {@code "NAIVE"}, {@code "CANONICAL"}, {@code "SMTDD"}).
     *
     * @return the indexing strategy name
     */
    public IndexingStrategy indexing() {
        return compilerOptions.indexing();
    }

    /**
     * Minimum policy count below which the AUTO indexing strategy stays on the
     * naive index instead of building the full structured index.
     *
     * @return the minimum-policy threshold
     */
    public int minPoliciesForIndexing() {
        return compilerOptions.minPoliciesForIndexing();
    }

    /**
     * Maximum number of DNF conjunctive clauses permitted while normalizing a
     * policy applicability for the canonical index. Exceeding this triggers
     * fallback to the naive index (AUTO) or a logged degrade (explicit CANONICAL).
     * Bounds the exponential AND-of-ORs blow-up.
     *
     * @return the DNF clause budget
     */
    public int maxDnfClauses() {
        return compilerOptions.maxDnfClauses();
    }

    /**
     * Largest number of nodes of all kinds the SMTDD index may create while it
     * is built. Exceeding this triggers fallback to the canonical index.
     *
     * @return the node limit of the SMTDD index
     */
    public int maxIndexNodes() {
        return compilerOptions.maxIndexNodes();
    }

    /**
     * Longest evaluation path the SMTDD index may have before the build is
     * refused.
     *
     * @return the depth limit of the SMTDD index
     */
    public int maxIndexDepth() {
        return compilerOptions.maxIndexDepth();
    }

    /**
     * The limits for the operator {@code =~} and the patterns of enforced
     * schemas.
     *
     * @return the limits of the compiler options
     */
    public RegexLimits regexLimits() {
        return compilerOptions.regexLimits();
    }

    /**
     * Retrieves a variable by name from the current scope.
     *
     * @param variableName the variable name
     * @return the compiled expression, or null if not found
     */
    public CompiledExpression getVariable(String variableName) {
        val inScopeVariable = documentVariablesInScope.get(variableName);
        if (inScopeVariable != null) {
            return inScopeVariable;
        }
        val variable = data.variables().get(variableName);
        if (variable != null) {
            return variable;
        }
        log.debug(
                "While compiling, a policy was detected trying to access the undefined environment variable {} this will always evaluate to 'undefined'",
                variableName);
        return Value.UNDEFINED;
    }

}
