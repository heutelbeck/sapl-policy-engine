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
package io.sapl.schema;

import static java.lang.System.identityHashCode;
import static java.util.Collections.newSetFromMap;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

/**
 * Checks one value against a compiled schema. A validator serves one call.
 * <p>
 * It walks the value without recursion. Every array and object it enters gets
 * a frame that knows which element or field comes next. For each value it
 * applies the rules that hold there, and it hands the rules of the schemas for
 * the fields or elements on to them.
 * <p>
 * A report collects validation errors up to the error limit. A validity check
 * has an error limit of zero, so the first error ends the walk.
 */
final class Validator {
    private final List<Node>            nodes;
    private final SchemaLiterals.Lookup literals;
    private final int                   maxValueDepthLevels;
    private final int                   maxErrors;
    private final boolean               reporting;
    private final List<ValidationError> errors = new ArrayList<>();
    private final ArrayDeque<Frame>     frames = new ArrayDeque<>();
    // Set when a validation error found no room in the errors. The walk ends then.
    private boolean errorLimitExceeded;
    // Created when the first open array or object keeps its rules for the values below it.
    private @Nullable RulesOfOpenValues rulesOfOpenValues;
    // Created when the rules of several nodes are first joined for a field or an element.
    private @Nullable Map<RulesInOrder, Chain> joinedChains;

    private Validator(List<Node> nodes, SchemaLiterals literals, SchemaLimits limits, boolean reporting) {
        this.nodes               = nodes;
        this.literals            = literals.lookup();
        this.maxValueDepthLevels = limits.maxValueDepthLevels();
        this.maxErrors           = reporting ? limits.maxErrors() : 0;
        this.reporting           = reporting;
    }

    /** @return whether the value is valid. The walk ends at the first validation error. */
    static boolean isValid(List<Node> nodes, SchemaLiterals literals, SchemaLimits limits, @Nullable Value value) {
        val validator = new Validator(nodes, literals, limits, false);
        validator.walk(value);
        return !validator.errorLimitExceeded;
    }

    /** @return the validation errors of the value up to the error limit */
    static ValidationReport validate(List<Node> nodes, SchemaLiterals literals, SchemaLimits limits,
            @Nullable Value value) {
        val validator = new Validator(nodes, literals, limits, true);
        validator.walk(value);
        return new ValidationReport(validator.errors, validator.errorLimitExceeded);
    }

    private void walk(@Nullable Value value) {
        visit(value, nodes.getFirst().chain(), Pointer.root(), Pointer.root());
        while (!errorLimitExceeded && !frames.isEmpty()) {
            val frame = frames.peek();
            if (frame.hasNext()) {
                frame.visitNext();
            } else {
                frames.pop();
                frame.leave();
                if (rulesOfOpenValues != null) {
                    rulesOfOpenValues.forgetRulesKeptBelowFrames(frames.size());
                }
            }
        }
    }

    /**
     * Checks a value on its own and opens a frame for its fields or elements.
     *
     * @param rulesOfSchemas the rules of the schemas that name the value, each
     * rule once, or null if no schema constrains it
     * @param enclosingSchemaPointer the pointer of the schema of the enclosing
     * value. An error at a value that no schema constrains is reported there.
     */
    private void visit(@Nullable Value value, @Nullable Chain rulesOfSchemas, Pointer valuePointer,
            Pointer enclosingSchemaPointer) {
        val schemaPointer = rulesOfSchemas == null ? enclosingSchemaPointer : rulesOfSchemas.rule().schemaPointer();
        val kind          = Kind.of(value);
        if (kind == null) {
            fail(valuePointer, schemaPointer, ValidationReason.NON_JSON);
            return;
        }
        val remainingLevels = maxValueDepthLevels - frames.size();
        if (remainingLevels < 0) {
            fail(valuePointer, schemaPointer, ValidationReason.DEPTH);
            return;
        }
        val rules = applyRules(rulesOfSchemas, value, kind, valuePointer, remainingLevels);
        if (errorLimitExceeded) {
            return;
        }
        if (value instanceof ObjectValue object) {
            frames.push(new ObjectFrame(rules, object, valuePointer, schemaPointer));
        } else if (value instanceof ArrayValue array) {
            frames.push(new ArrayFrame(rules, array, valuePointer, schemaPointer));
        }
    }

    /**
     * Applies the rules that hold for the value: the rules of the schemas that
     * name it, of every schema of allOf among them and of every union member
     * that it selects. A member can select further members.
     *
     * @return all these rules as one chain that holds each rule once, or null
     * if no schema constrains the value. They also name the schemas of its
     * fields or elements.
     */
    private @Nullable Chain applyRules(@Nullable Chain rulesOfSchemas, Value value, Kind kind, Pointer valuePointer,
            int remainingLevels) {
        val keptRules = rulesOfOpenValues == null ? null : rulesOfOpenValues.rulesOf(rulesOfSchemas);
        if (keptRules == null) {
            return findAndApplyRules(rulesOfSchemas, value, kind, valuePointer, remainingLevels);
        }
        for (var chain = keptRules; chain != null && !errorLimitExceeded; chain = chain.inherited()) {
            runAssertions(chain.rule(), value, kind, valuePointer, remainingLevels);
        }
        return keptRules;
    }

    private @Nullable Chain findAndApplyRules(@Nullable Chain rulesOfSchemas, Value value, Kind kind,
            Pointer valuePointer, int remainingLevels) {
        // Most values meet no allOf and select no member. Their rules are the given chain, which needs no record of
        // its rules.
        ApplicableRules applicableRules = null;
        var             selectsMembers  = false;
        var             chain           = rulesOfSchemas;
        while (chain != null) {
            val rule = chain.rule();
            if (applicableRules != null && !applicableRules.add(rule)) {
                // A rule met again was applied together with all it inherits.
                chain = applicableRules.nextUnappliedChain();
                continue;
            }
            runAssertions(rule, value, kind, valuePointer, remainingLevels);
            if (errorLimitExceeded) {
                return null;
            }
            for (val union : rule.unions()) {
                selectsMembers = true;
                val member = union.selectMemberNode(kind, value, literals, remainingLevels);
                if (member == Union.NO_MEMBER) {
                    fail(valuePointer, union.schemaPointer(), ValidationReason.UNION);
                    if (errorLimitExceeded) {
                        return null;
                    }
                } else if (member != Union.TAG_UNAVAILABLE) {
                    if (applicableRules == null) {
                        applicableRules = ApplicableRules.appliedSoFar(rulesOfSchemas, chain);
                    }
                    applicableRules.addUnappliedChain(nodes.get(member).chain());
                }
            }
            for (val allOfChain : rule.allOfChains()) {
                if (applicableRules == null) {
                    applicableRules = ApplicableRules.appliedSoFar(rulesOfSchemas, chain);
                }
                applicableRules.addUnappliedChain(allOfChain);
            }
            chain = chain.inherited();
            if (chain == null && applicableRules != null) {
                chain = applicableRules.nextUnappliedChain();
            }
        }
        if (applicableRules == null) {
            return rulesOfSchemas;
        }
        val rules = applicableRules.asChain();
        if (!selectsMembers) {
            keepRulesForValuesBelow(rulesOfSchemas, rules, kind);
        }
        return rules;
    }

    // Without a union the rules do not depend on the value. A schema that names itself for its fields or elements
    // meets the same chain at every level of a value. Only an array or object has values below it.
    private void keepRulesForValuesBelow(Chain rulesOfSchemas, Chain rules, Kind kind) {
        if (kind != Kind.ARRAY && kind != Kind.OBJECT) {
            return;
        }
        if (rulesOfOpenValues == null) {
            rulesOfOpenValues = new RulesOfOpenValues();
        }
        rulesOfOpenValues.keep(rulesOfSchemas, rules, frames.size());
    }

    private void runAssertions(Rule rule, Value value, Kind kind, Pointer valuePointer, int remainingLevels) {
        // A validity check counts the required names at the fields of the object instead.
        val assertions = reporting ? rule.reportAssertions() : rule.validityAssertions();
        for (val located : assertions) {
            val reason = located.assertion().violation(value, kind, literals, remainingLevels);
            if (reason != null) {
                fail(valuePointer, located.schemaPointer(), reason);
                if (errorLimitExceeded) {
                    return;
                }
            }
        }
    }

    private void fail(Pointer valuePointer, Pointer schemaPointer, ValidationReason reason) {
        if (errors.size() == maxErrors) {
            errorLimitExceeded = true;
        } else {
            errors.add(new ValidationError(valuePointer.text(), schemaPointer.text(), reason, schemaPointer.variable(),
                    schemaPointer.referencePointer()));
        }
    }

    // The same rules joined for the values at every level of a value get one chain, so that the rules kept for it are
    // found again.
    private Chain joinedChainOf(ApplicableRules joined) {
        if (joinedChains == null) {
            joinedChains = new HashMap<>();
        }
        return joinedChains.computeIfAbsent(new RulesInOrder(joined.inOrder), ignored -> joined.asChain());
    }

    /**
     * The rules that hold for one value, each once, in the order they are
     * applied. Without it a schema that names the same schema in two ways
     * would hand twice as many rules on to every further level of the value.
     */
    private static final class ApplicableRules {
        private final Set<Rule>         rules           = newSetFromMap(new IdentityHashMap<>());
        private final List<Rule>        inOrder         = new ArrayList<>();
        private final ArrayDeque<Chain> unappliedChains = new ArrayDeque<>();

        /** @return the rules of a chain from its first rule up to the rule at the given place in it */
        static ApplicableRules appliedSoFar(Chain first, Chain last) {
            val applicable = new ApplicableRules();
            for (var chain = first; chain != last.inherited(); chain = chain.inherited()) {
                applicable.add(chain.rule());
            }
            return applicable;
        }

        /** @return false if the rule was added before */
        boolean add(Rule rule) {
            if (!rules.add(rule)) {
                return false;
            }
            inOrder.add(rule);
            return true;
        }

        /** Adds the rules of a chain up to the first one that is there already. That one brought all it inherits. */
        void addChain(Chain first) {
            var chain = first;
            while (chain != null && add(chain.rule())) {
                chain = chain.inherited();
            }
        }

        /** Notes the chain of a schema of allOf or of a selected union member, whose rules are still to be applied. */
        void addUnappliedChain(Chain chain) {
            unappliedChains.add(chain);
        }

        @Nullable
        Chain nextUnappliedChain() {
            return unappliedChains.poll();
        }

        Chain asChain() {
            Chain chain = null;
            for (val rule : inOrder.reversed()) {
                chain = new Chain(rule, chain);
            }
            return chain;
        }
    }

    /** Rules in an order, equal to other rules only if these are the same rules in the same order. */
    private record RulesInOrder(List<Rule> rules) {
        @Override
        public boolean equals(Object other) {
            if (!(other instanceof RulesInOrder(var otherRules)) || otherRules.size() != rules.size()) {
                return false;
            }
            for (var index = 0; index < rules.size(); index++) {
                if (rules.get(index) != otherRules.get(index)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            var hash = 1;
            for (val rule : rules) {
                hash = 31 * hash + identityHashCode(rule);
            }
            return hash;
        }
    }

    /**
     * The rules of chains whose schemas of allOf hold for every value alike.
     * An array or object keeps them for the values below it as long as it is
     * open. The values below that meet the same chain need no rules of their
     * own then, so the rules of a schema are found once and not once per level
     * of the value.
     * <p>
     * A chain is found by its identity. A node hands on its own chain object
     * at every level, and the same joined rules get one chain per validation,
     * so the same rules meet the same chain.
     */
    private static final class RulesOfOpenValues {
        private final Map<Chain, Chain>     rulesOfChain = new IdentityHashMap<>();
        private final ArrayDeque<KeptRules> keptRules    = new ArrayDeque<>();

        /**
         * @param chain the chain whose rules are kept
         * @param enclosingFrames the number of arrays and objects around the one that keeps them
         */
        private record KeptRules(Chain chain, int enclosingFrames) {}

        @Nullable
        Chain rulesOf(@Nullable Chain chain) {
            return rulesOfChain.get(chain);
        }

        void keep(Chain chain, Chain rules, int enclosingFrames) {
            rulesOfChain.put(chain, rules);
            keptRules.push(new KeptRules(chain, enclosingFrames));
        }

        /**
         * Forgets the rules that the array or object kept that was just left.
         *
         * @param enclosingFrames the number of arrays and objects around it
         */
        void forgetRulesKeptBelowFrames(int enclosingFrames) {
            val last = keptRules.peek();
            if (last != null && last.enclosingFrames() == enclosingFrames) {
                rulesOfChain.remove(keptRules.pop().chain());
            }
        }
    }

    /** An array or object whose elements or fields are being visited. */
    private abstract sealed class Frame {
        // The rules that hold for the array or object, each once, or null if no schema constrains it.
        private final @Nullable Chain rules;
        private final Pointer         valuePointer;
        private final Pointer         schemaPointer;
        // The rules for the field or element that is visited next. Mostly one node names it, whose chain is handed on
        // as it is. Only several nodes need their rules joined.
        private @Nullable Chain           rulesOfNext;
        private @Nullable ApplicableRules joinedRulesOfNext;

        Frame(Chain rules, Pointer valuePointer, Pointer schemaPointer) {
            this.rules         = rules;
            this.valuePointer  = valuePointer;
            this.schemaPointer = schemaPointer;
        }

        abstract boolean hasNext();

        abstract void visitNext();

        /** Called once after the last field or element was visited. */
        abstract void leave();

        final @Nullable Chain rules() {
            return rules;
        }

        final Pointer valuePointer() {
            return valuePointer;
        }

        final Pointer schemaPointer() {
            return schemaPointer;
        }

        /** Adds the rules of a node that a rule of this array or object names for the next field or element. */
        final void addRulesOfNodeForNext(int node) {
            if (node == Node.NO_NODE) {
                return;
            }
            val chain = nodes.get(node).chain();
            if (joinedRulesOfNext != null) {
                joinedRulesOfNext.addChain(chain);
            } else if (rulesOfNext == null) {
                rulesOfNext = chain;
            } else if (chain != rulesOfNext) {
                // Two nodes with the same chain hand it on as it is, so that the rules kept for it are found again.
                joinedRulesOfNext = new ApplicableRules();
                joinedRulesOfNext.addChain(rulesOfNext);
                joinedRulesOfNext.addChain(chain);
            }
        }

        /** Visits the next field or element with the rules that were added for it. */
        final void visitNextWithAddedRules(@Nullable Value next, Pointer pointerOfNext) {
            val rulesOfSchemas = joinedRulesOfNext == null ? rulesOfNext : joinedChainOf(joinedRulesOfNext);
            rulesOfNext       = null;
            joinedRulesOfNext = null;
            visit(next, rulesOfSchemas, pointerOfNext, schemaPointer);
        }
    }

    private final class ObjectFrame extends Frame {
        private final Iterator<Map.Entry<String, Value>> fields;
        // A validity check counts the required names down as it meets them among the fields.
        private int missingRequiredNames;

        ObjectFrame(Chain rules, ObjectValue object, Pointer valuePointer, Pointer schemaPointer) {
            super(rules, valuePointer, schemaPointer);
            fields = object.entrySet().iterator();
            if (!reporting) {
                missingRequiredNames = countRequiredNames();
            }
        }

        private int countRequiredNames() {
            var count = 0;
            for (var chain = rules(); chain != null; chain = chain.inherited()) {
                count += chain.rule().fields().requiredNames().size();
            }
            return count;
        }

        @Override
        boolean hasNext() {
            return fields.hasNext();
        }

        @Override
        void visitNext() {
            val field = fields.next();
            val name  = field.getKey();
            if (name == null) {
                fail(valuePointer(), schemaPointer(), ValidationReason.NON_JSON);
                return;
            }
            for (var chain = rules(); chain != null; chain = chain.inherited()) {
                val fieldsOfRule = chain.rule().fields();
                val constraint   = fieldsOfRule.fieldConstraints().get(name);
                if (constraint == null) {
                    addRulesOfNodeForNext(fieldsOfRule.additionalPropertiesNode());
                } else {
                    // The names of an object are distinct, so a required name is met once.
                    if (!reporting && constraint.required()) {
                        missingRequiredNames--;
                    }
                    addRulesOfNodeForNext(constraint.node());
                }
            }
            visitNextWithAddedRules(field.getValue(), reporting ? valuePointer().at(name) : valuePointer());
        }

        /** A validity check fails here if a required name was not among the fields. */
        @Override
        void leave() {
            if (missingRequiredNames > 0) {
                fail(valuePointer(), schemaPointer(), ValidationReason.REQUIRED);
            }
        }
    }

    private final class ArrayFrame extends Frame {
        private final ArrayValue array;
        private int              nextIndex;

        ArrayFrame(Chain rules, ArrayValue array, Pointer valuePointer, Pointer schemaPointer) {
            super(rules, valuePointer, schemaPointer);
            this.array = array;
        }

        @Override
        boolean hasNext() {
            return nextIndex < array.size();
        }

        @Override
        void visitNext() {
            for (var chain = rules(); chain != null; chain = chain.inherited()) {
                addRulesOfNodeForNext(chain.rule().elements().nodeOfElement(nextIndex));
            }
            val element        = array.get(nextIndex);
            val elementPointer = reporting ? valuePointer().at(nextIndex) : valuePointer();
            nextIndex++;
            visitNextWithAddedRules(element, elementPointer);
        }

        @Override
        void leave() {
            // An array has nothing to conclude.
        }
    }
}
