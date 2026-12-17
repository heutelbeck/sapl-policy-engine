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
package io.sapl.compiler.operators;

import io.sapl.api.model.*;
import io.sapl.api.shared.ValueKindNames;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;

/**
 * Arithmetic and comparison operations for SAPL expression evaluation.
 * <p>
 * All operations return {@link ErrorValue} for type mismatches rather than
 * throwing exceptions.
 */
@UtilityClass
public class ArithmeticOperators {

    static final String ERROR_DIVISION_BY_ZERO = "Division by zero.";
    static final String ERROR_NUMERIC_OVERFLOW = "Numeric operation exceeded the supported range.";
    static final String ERROR_TYPE_MISMATCH    = "Numeric operation requires number values, but found: %s.";

    /**
     * Adds two values.
     * <p>
     * Special case: if the left operand is a {@link TextValue}, performs string
     * concatenation instead of numeric addition.
     */
    public static Value add(Value a, Value b, SourceLocation location) {
        if (a instanceof TextValue(var va)) {
            return new TextValue(va + (b instanceof TextValue(var vb) ? vb : b.toString()));
        }
        return onNumbers(a, b, location, (va, vb, at) -> admitted(va.add(vb, MathContext.DECIMAL128), at));
    }

    /**
     * Checks an operand of an operation on numbers.
     *
     * @param operand the known operand
     * @param location the location of the operator
     * @return the error the operation gives for an operand that is no number,
     * whatever the other operand is, or null for a number
     */
    public static @Nullable Value numberOperand(Value operand, SourceLocation location) {
        if (operand instanceof NumberValue) {
            return null;
        }
        return Value.errorAt(location, ERROR_TYPE_MISMATCH, ValueKindNames.inMessage(operand));
    }

    /**
     * Checks the left operand of an addition. A text on the left concatenates
     * any right operand.
     *
     * @param operand the known left operand
     * @param location the location of the operator
     * @return the error the addition gives for a left operand that is neither a
     * text nor a number, whatever the right operand is, or null otherwise
     */
    public static @Nullable Value leftOperandOfAdd(Value operand, SourceLocation location) {
        if (operand instanceof TextValue) {
            return null;
        }
        return numberOperand(operand, location);
    }

    /**
     * Subtracts the second number from the first.
     */
    public static Value subtract(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> admitted(va.subtract(vb, MathContext.DECIMAL128), at));
    }

    /**
     * Multiplies two numbers.
     */
    public static Value multiply(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> admitted(va.multiply(vb, MathContext.DECIMAL128), at));
    }

    /**
     * Divides the first number by the second.
     * <p>
     * Uses {@link MathContext#DECIMAL128} for 34 digits of precision, allowing
     * non-terminating decimals like {@code 1/3} to produce a result rather than
     * an error. This precision exceeds IEEE 754 double (~15-17 digits) and is
     * sufficient for all practical policy evaluation scenarios.
     */
    public static Value divide(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> {
            if (vb.signum() == 0) {
                return Value.errorAt(at, ERROR_DIVISION_BY_ZERO);
            }
            return admitted(va.divide(vb, MathContext.DECIMAL128), at);
        });
    }

    /**
     * Computes mathematical (Euclidean) modulo.
     * <p>
     * Unlike Java's remainder operator which can return negative values,
     * Euclidean modulo always returns a non-negative result when the divisor
     * is positive. For example: {@code -7 % 3 = 2} (not -1).
     */
    public static Value modulo(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> {
            if (vb.signum() == 0) {
                return Value.errorAt(at, ERROR_DIVISION_BY_ZERO);
            }
            var result = va.remainder(vb, MathContext.DECIMAL128);
            if (result.signum() < 0 && vb.signum() > 0) {
                result = result.add(vb, MathContext.DECIMAL128);
            }
            return admitted(result, at);
        });
    }

    // Applies an operation to two numbers. An operand that is no number and a
    // result that BigDecimal cannot compute are errors at the operator.
    private static Value onNumbers(Value a, Value b, SourceLocation location, NumberOperation operation) {
        if (a instanceof NumberValue(var va) && b instanceof NumberValue(var vb)) {
            try {
                return operation.apply(va, vb, location);
            } catch (ArithmeticException ignored) {
                return Value.errorAt(location, ERROR_NUMERIC_OVERFLOW);
            }
        }
        return Value.errorAt(location, ERROR_TYPE_MISMATCH, ValueKindNames.inMessage(a instanceof NumberValue ? b : a));
    }

    // The operator location is an argument, so that no operation captures it.
    @FunctionalInterface
    private interface NumberOperation {
        Value apply(BigDecimal a, BigDecimal b, SourceLocation location);
    }

    // A result outside the value model is an error where it arises.
    private static Value admitted(BigDecimal result, SourceLocation location) {
        val fitted = NumberValueLimits.fitted(result);
        if (fitted == null) {
            return Value.errorAt(location, ERROR_NUMERIC_OVERFLOW);
        }
        return new NumberValue(fitted);
    }

    /**
     * Unary plus. Validates operand is numeric and returns it unchanged.
     */
    public static Value unaryPlus(Value v, SourceLocation location) {
        if (v instanceof NumberValue)
            return v;
        return Value.errorAt(location, ERROR_TYPE_MISMATCH, ValueKindNames.inMessage(v));
    }

    /**
     * Unary minus. Negates a numeric value.
     */
    public static Value unaryMinus(Value v, SourceLocation location) {
        if (!(v instanceof NumberValue number))
            return Value.errorAt(location, ERROR_TYPE_MISMATCH, ValueKindNames.inMessage(v));
        return number.negated();
    }

    /**
     * Tests if first number is less than second.
     */
    public static Value lessThan(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> va.compareTo(vb) < 0 ? Value.TRUE : Value.FALSE);
    }

    /**
     * Tests if first number is less than or equal to second.
     */
    public static Value lessThanOrEqual(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> va.compareTo(vb) <= 0 ? Value.TRUE : Value.FALSE);
    }

    /**
     * Tests if first number is greater than second.
     */
    public static Value greaterThan(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> va.compareTo(vb) > 0 ? Value.TRUE : Value.FALSE);
    }

    /**
     * Tests if first number is greater than or equal to second.
     */
    public static Value greaterThanOrEqual(Value a, Value b, SourceLocation location) {
        return onNumbers(a, b, location, (va, vb, at) -> va.compareTo(vb) >= 0 ? Value.TRUE : Value.FALSE);
    }

}
