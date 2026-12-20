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

import static io.sapl.api.model.Value.of;
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.Lexer.*;
import static io.sapl.graphql.Output.MAX_EXPONENT_MAGNITUDE;
import static io.sapl.graphql.Parser.MAX_VALUE_LEVELS;
import static io.sapl.graphql.Schema.builtin;
import static io.sapl.graphql.Validation.MAX_INPUT_LEVELS;
import static io.sapl.graphql.Validation.nullable;
import static io.sapl.graphql.Validation.numeric;
import static java.lang.Math.abs;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.math.BigDecimal;
import java.util.*;

import io.sapl.api.model.*;
import io.sapl.graphql.Document.*;
import lombok.val;

final class Variables {
    private final Map<String, Literal> values = new TreeMap<>();
    private final Schema               schema;
    private final Check                check;
    private int                        bytes;
    private int                        tokens;

    Variables(Operation operation, ObjectValue supplied, Schema schema, Check check) {
        this.schema = schema;
        this.check  = check;
        val raw = readObject(supplied, 0);
        for (val entry : operation.variables().entrySet()) {
            if (!check.ok())
                return;
            val input    = entry.getValue();
            val name     = entry.getKey();
            val provided = raw.getOrDefault(name, input.defaultValue());
            if (provided == null)
                check.require(!input.required(), ERROR_VARIABLE);
            else
                values.put(name, coerce(provided, input.type(), 0));
        }
    }

    boolean included(List<Directive> directives) {
        if (!check.charge(directives.size()))
            return false;
        for (val directive : directives) {
            val skip = "skip".equals(directive.name());
            if (skip || "include".equals(directive.name())) {
                var condition = directive.arguments().get("if");
                if (condition instanceof Variable(String name))
                    condition = values.get(name);
                if (skip == new Scalar(Value.TRUE).equals(condition))
                    return false;
            }
        }
        return true;
    }

    Map<String, Literal> arguments(Map<String, Literal> arguments) {
        return resolveFields(arguments, 0);
    }

    // Count the entire transport map, including entries not declared by this operation.
    private Map<String, Literal> readObject(ObjectValue object, int level) {
        val fields = new TreeMap<String, Literal>();
        for (val entry : object.entrySet()) {
            val key = entry.getKey();
            if (!token(key, MAX_NAME_BYTES))
                break;
            fields.put(key, read(entry.getValue(), level));
        }
        return fields;
    }

    private boolean token(String text, int max) {
        if (!check.require(++tokens <= MAX_TOKENS && text.length() <= max, ERROR_LIMIT))
            return false;
        val length = text.getBytes(UTF_8).length;
        bytes += length;
        return check.require(length <= max && bytes <= MAX_INPUT_BYTES, ERROR_LIMIT) && check.charge(1 + length / 64)
                && check.require(UTF_8.newEncoder().canEncode(text), ERROR_VARIABLE);
    }

    private Literal read(Value value, int level) {
        if (value instanceof TextValue(String text)) {
            token(text, MAX_INPUT_BYTES);
            return new Scalar(value);
        }
        if (value instanceof NumberValue(BigDecimal number))
            return readNumber(number);
        if (!token("", 0))
            return null;
        if (value instanceof BooleanValue || Value.NULL.equals(value))
            return new Scalar(value);
        if (!check.require(level < MAX_VALUE_LEVELS, ERROR_LIMIT))
            return null;
        if (value instanceof ObjectValue object)
            return new Fields(readObject(object, level + 1));
        if (value instanceof ArrayValue array) {
            val items = new ArrayList<Literal>();
            for (val item : array) {
                if (!check.ok())
                    break;
                items.add(read(item, level + 1));
            }
            return new Items(items);
        }
        check.require(false, ERROR_VARIABLE);
        return null;
    }

    private Numeric readNumber(BigDecimal number) {
        if (!check.require(number.precision() <= MAX_NUMBER_BYTES
                && abs((long) number.scale()) <= MAX_EXPONENT_MAGNITUDE + MAX_NUMBER_BYTES, ERROR_LIMIT))
            return null;
        val text = number.stripTrailingZeros().toPlainString();
        token(text, MAX_NUMBER_BYTES);
        return new Numeric(text);
    }

    private Literal coerce(Literal value, String type, int level) {
        if (!check.require(level <= MAX_INPUT_LEVELS, ERROR_LIMIT) || !check.charge(1))
            return null;
        if (value instanceof Scalar(Value scalar) && Value.NULL.equals(scalar)) {
            check.require(!type.endsWith("!"), ERROR_VARIABLE);
            return value;
        }
        val name = nullable(type);
        if (name.startsWith("["))
            return coerceList(value, name.substring(1, name.length() - 1), level + 1);
        if (builtin(name))
            return scalar(value, name);
        val definition = schema.type(name);
        if (definition.isScalar())
            return resolve(value, level);
        if ("enum".equals(definition.kind())) {
            if (value instanceof Symbol)
                return value;
            if (value instanceof Scalar(TextValue(String text)) && definition.values().containsKey(text))
                return new Symbol(text);
        } else if (value instanceof Fields(var fields))
            return input(fields, definition, level);
        check.require(false, ERROR_VARIABLE);
        return null;
    }

    private Items coerceList(Literal value, String itemType, int level) {
        val list   = value instanceof Items(var items) ? items : List.of(value);
        val result = new ArrayList<Literal>();
        for (val element : list) {
            if (!check.ok())
                break;
            result.add(coerce(element, itemType, level));
        }
        return new Items(result);
    }

    private Literal scalar(Literal value, String name) {
        return switch (value) {
        case Numeric literal                -> {
            check.require(numeric(literal, name, check), ERROR_VARIABLE);
            val number = "-0".equals(literal.text()) ? new Numeric("0") : literal;
            yield "ID".equals(name) ? new Scalar(of(number.text())) : number;
        }
        case Scalar(TextValue(String text)) -> {
            check.charge(text.getBytes(UTF_8).length / 64);
            check.require("String".equals(name) || "ID".equals(name), ERROR_VARIABLE);
            yield value;
        }
        default                             -> {
            check.require(value instanceof Scalar(BooleanValue ignored) && "Boolean".equals(name), ERROR_VARIABLE);
            yield value;
        }
        };
    }

    private Literal input(Map<String, Literal> fields, Schema.Type type, int level) {
        val inputs = type.inputs();
        if (!check.charge(inputs.size() + fields.size() + type.directives().size())
                || !check.require(inputs.keySet().containsAll(fields.keySet()), ERROR_VARIABLE))
            return null;
        if (type.oneOf()
                && !check.require(fields.size() == 1 && !fields.containsValue(new Scalar(Value.NULL)), ERROR_VARIABLE))
            return null;
        val result = new TreeMap<String, Literal>();
        for (val entry : inputs.entrySet()) {
            if (!check.ok())
                break;
            val field = entry.getValue();
            val value = fields.getOrDefault(entry.getKey(), field.defaultValue());
            if (value == null)
                check.require(!field.required(), ERROR_VARIABLE);
            else
                result.put(entry.getKey(), coerce(value, field.type(), level + 1));
        }
        return new Fields(result);
    }

    private Map<String, Literal> resolveFields(Map<String, Literal> fields, int level) {
        val result = new TreeMap<String, Literal>();
        for (val entry : fields.entrySet()) {
            if (!check.charge(entry.getKey().getBytes(UTF_8).length / 64))
                break;
            val value = resolve(entry.getValue(), level);
            if (value != null)
                result.put(entry.getKey(), value);
        }
        return result;
    }

    // Missing variables omit a map entry. List positions cannot disappear.
    private Literal resolve(Literal value, int level) {
        if (!check.require(level <= MAX_INPUT_LEVELS, ERROR_LIMIT) || !check.charge(1))
            return null;
        if (value instanceof Variable(String name)) {
            val variable = values.get(name);
            return variable == null ? null : resolve(variable, level);
        }
        if (value instanceof Fields(var fields))
            return new Fields(resolveFields(fields, level + 1));
        if (value instanceof Items(var items))
            return resolveItems(items, level + 1);
        if (value instanceof Scalar(TextValue(String text)))
            check.charge(text.getBytes(UTF_8).length / 64);
        return value;
    }

    private Items resolveItems(List<Literal> items, int level) {
        val result = new ArrayList<Literal>();
        for (val item : items) {
            if (!check.ok())
                break;
            val resolved = resolve(item, level);
            result.add(resolved == null ? new Scalar(Value.NULL) : resolved);
        }
        return new Items(result);
    }
}
