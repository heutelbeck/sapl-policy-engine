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
package io.sapl.graphql;

import static io.sapl.api.model.Value.*;
import static io.sapl.graphql.Check.ERROR_LIMIT;
import static io.sapl.graphql.Check.ERROR_NUMBER;
import static java.lang.Math.max;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.sapl.api.model.*;
import io.sapl.graphql.Document.*;
import lombok.val;

final class Output {
    private static final int  UNITS_PER_VALUE        = 16;
    private static final int  MAX_OUTPUT_UNITS       = 1048576;
    static final int          MAX_EXPONENT_MAGNITUDE = 900;
    private final Check       check;
    private int               units;
    private final Set<String> variables              = new HashSet<>();
    private boolean           ambiguous;

    Output(Check check) {
        this.check = check;
    }

    void beginOperation() {
        variables.clear();
    }

    boolean usesExactly(Set<String> declared) {
        return variables.equals(declared);
    }

    void measure(Value value) {
        units += UNITS_PER_VALUE;
        if (!check.require(units <= MAX_OUTPUT_UNITS, ERROR_LIMIT))
            return;
        switch (value) {
        case ArrayValue array   -> array.forEach(this::measure);
        case ObjectValue object -> object.forEach((key, item) -> {
                                charge(key.getBytes(UTF_8).length);
                                measure(item);
                            });
        default                 -> charge(scalarBytes(value));
        }
    }

    private static int scalarBytes(Value value) {
        return switch (value) {
        case TextValue(String text)         -> text.getBytes(UTF_8).length;
        case NumberValue(BigDecimal number) -> number.stripTrailingZeros().toPlainString().length();
        default                             -> 0;
        };
    }

    Value finish(Value result) {
        units = 0;
        measure(result);
        return check.ok() ? result : check.failure();
    }

    void applications(Map<String, Value> target, String coordinate, List<Directive> directives) {
        if (directives.isEmpty())
            return;
        val list = new ArrayList<Value>();
        for (val directive : directives)
            list.add(ofObject(Map.of("name", of(directive.name()), "arguments", arguments(directive.arguments()))));
        target.put(coordinate, ofArray(list));
    }

    void argumentDirectives(Map<String, Value> target, String parent, Map<String, Input> arguments) {
        arguments.forEach((name, input) -> applications(target, parent + "(" + name + ":)", input.directives()));
    }

    Value inputs(Map<String, Input> definitions) {
        val result = new TreeMap<String, Value>();
        definitions.forEach((name, input) -> {
            val entry = new TreeMap<String, Value>();
            entry.put("type", of(input.type()));
            if (input.defaultValue() != null)
                entry.put("default", literal(input.defaultValue()));
            result.put(name, ofObject(entry));
        });
        return ofObject(result);
    }

    void selectionArguments(Map<String, Value> entry, Map<String, Literal> arguments) {
        ambiguous = false;
        val values = arguments(arguments);
        // An ambiguous map still consumes the expansion budget.
        if (ambiguous)
            measure(values);
        else
            entry.put("arguments", values);
    }

    static BigDecimal number(String text, Check check) {
        // The lexer guarantees decimal syntax. Bound the exponent before conversion.
        val exponent = max(text.indexOf('E'), text.indexOf('e'));
        if (exponent >= 0) {
            var magnitude = 0;
            for (int i = exponent + 1; i < text.length(); i++) {
                val c = text.charAt(i);
                if (c == '-' || c == '+')
                    continue;
                magnitude = magnitude * 10 + c - '0';
                if (!check.require(magnitude <= MAX_EXPONENT_MAGNITUDE, ERROR_NUMBER))
                    return BigDecimal.ZERO;
            }
        }
        return new BigDecimal(text);
    }

    private void charge(int bytes) {
        units += bytes;
        check.require(units <= MAX_OUTPUT_UNITS, ERROR_LIMIT);
    }

    private Value arguments(Map<String, Literal> arguments) {
        val result = new TreeMap<String, Value>();
        arguments.forEach((key, value) -> result.put(key, literal(value)));
        return ofObject(result);
    }

    private Value literal(Literal literal) {
        return switch (literal) {
        case Scalar(Value scalar)                  -> scalar;
        case Numeric(String text, boolean ignored) -> of(number(text, check));
        case Symbol(String name)                   -> ofObject(Map.of("$enum", of(name)));
        case Variable(String name)                 -> {
            variables.add(name);
            yield ofObject(Map.of("$variable", of(name)));
        }
        case Repeated(var items)                   -> {
            ambiguous = true;
            yield literals(items);
        }
        case Fields(var fields)                    -> arguments(fields);
        case Items(var items)                      -> literals(items);
        };
    }

    private Value literals(List<Literal> items) {
        val values = new ArrayList<Value>();
        for (val item : items)
            values.add(literal(item));
        return ofArray(values);
    }

}
