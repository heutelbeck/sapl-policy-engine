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
package io.sapl.ast;

import org.jspecify.annotations.Nullable;

/**
 * Binary operator ordered by precedence (lowest to highest).
 * <p>
 * Lazy ({@code &&}, {@code ||}) and eager ({@code &}, {@code |}) Boolean
 * operators behave identically on the value and pure strata. On the streaming
 * stratum, lazy operators short-circuit on the snapshot value of the left
 * operand and skip the right subtree. Eager operators walk every operand to
 * accumulate all dependencies.
 */
public enum BinaryOperatorType {
    // Logical (all use cost-stratified short-circuit evaluation)
    EAGER_OR,
    LAZY_OR,
    EAGER_AND,
    LAZY_AND,
    XOR,
    // Equality
    EQ,
    NE,
    REGEX,
    // Comparison
    LT,
    LE,
    GT,
    GE,
    IN,
    ANY_IN,
    ALL_IN,
    // Key membership
    HAS_ONE,
    HAS_ANY,
    HAS_ALL,
    // Arithmetic
    ADD,
    SUB,
    MUL,
    DIV,
    MOD,
    // Subtemplate
    SUBTEMPLATE;

    /** @return true for any AND/OR operator (lazy or eager) */
    public boolean isBooleanAndOr() {
        return this == LAZY_AND || this == LAZY_OR || this == EAGER_AND || this == EAGER_OR;
    }

    /** @return true for XOR (the only non-short-circuit logical operator) */
    public boolean isXor() {
        return this == XOR;
    }

    /** @return true for any logical operator */
    public boolean isLogical() {
        return this == LAZY_OR || this == LAZY_AND || this == EAGER_OR || this == EAGER_AND || this == XOR;
    }

    /** @return true for arithmetic operator */
    public boolean isArithmetic() {
        return this == ADD || this == SUB || this == MUL || this == DIV || this == MOD;
    }

    /** @return true for comparison operator */
    public boolean isComparison() {
        return this == LT || this == LE || this == GT || this == GE || this == IN;
    }

    /** @return true for equality operator */
    public boolean isEquality() {
        return this == EQ || this == NE || this == REGEX;
    }

    /**
     * @return true if the operator is commutative (operand order does not affect
     * the result)
     */
    public boolean isCommutative() {
        // ADD concatenates texts, so the order of its operands counts.
        return this == EQ || this == NE || this == MUL || this == EAGER_AND || this == LAZY_AND || this == EAGER_OR
                || this == LAZY_OR || this == XOR;
    }

    /**
     * @return the operator that computes the same with swapped operands, or null if
     * there is none
     */
    public @Nullable BinaryOperatorType swapped() {
        return switch (this) {
        case LT -> GT;
        case LE -> GE;
        case GT -> LT;
        case GE -> LE;
        default -> isCommutative() ? this : null;
        };
    }
}
