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
package io.sapl.api.model;

import java.util.List;

/**
 * The Boolean structure of a compiled expression over index predicates. A
 * policy index builds on the formula of the applicability of each document.
 * <p>
 * The formula preserves the Boolean structure (AND/OR/NOT) and treats every
 * other sub-expression as an atomic predicate that the index does not take
 * apart.
 */
public sealed interface BooleanFormula {

    /**
     * Conjunction: all operands must be true.
     *
     * @param operands the conjuncts
     */
    record And(List<BooleanFormula> operands) implements BooleanFormula {
        public And(List<BooleanFormula> operands) {
            this.operands = List.copyOf(operands);
        }

        public And(BooleanFormula... operands) {
            this(List.of(operands));
        }
    }

    /**
     * Disjunction: at least one operand must be true.
     *
     * @param operands the disjuncts
     */
    record Or(List<BooleanFormula> operands) implements BooleanFormula {
        public Or(List<BooleanFormula> operands) {
            this.operands = List.copyOf(operands);
        }

        public Or(BooleanFormula... operands) {
            this(List.of(operands));
        }
    }

    /**
     * Negation: the operand must be false.
     *
     * @param operand the formula to negate
     */
    record Not(BooleanFormula operand) implements BooleanFormula {}

    /**
     * A predicate, which the formula does not take apart.
     *
     * @param predicate the index predicate
     */
    record Atom(IndexPredicate predicate) implements BooleanFormula {}

    /**
     * A Boolean constant.
     *
     * @param value true or false
     */
    record Constant(boolean value) implements BooleanFormula {}

}
