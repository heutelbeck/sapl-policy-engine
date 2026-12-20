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

import io.sapl.api.model.Value;
import io.sapl.api.model.TextValue;
import io.sapl.graphql.Document.*;
import io.sapl.graphql.Schema.DirectiveType;
import io.sapl.graphql.Schema.Type;
import lombok.val;

import java.math.BigDecimal;
import java.util.*;

import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.Document.path;
import static io.sapl.graphql.Output.number;
import static io.sapl.graphql.Schema.base;
import static io.sapl.graphql.Schema.builtin;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Validation {
    private static final int   MAX_INPUT_LEVELS = 64;
    private final Schema       schema;
    private final Check        check;
    private final Set<String>  used             = new HashSet<>();
    private final Set<String>  roots            = new HashSet<>();
    private Merging            merging;
    private Cost               cost;
    private Map<String, Input> variables        = Map.of();
    private boolean            subscription;

    Validation(Schema schema, Check check) {
        this.schema = schema;
        this.check  = check;
    }

    static Schema checkedSchema(String source, Check check) {
        val schema = new Schema(source, check);
        if (check.valid()) {
            new Validation(schema, check).schema(schema.roots(), schema.directives(), schema.applications());
            check.collectValidationError();
        }
        return schema;
    }

    private void schema(Map<String, String> operations, Map<String, DirectiveType> directives,
            List<Directive> applications) {
        for (val name : operations.values()) {
            val root = schema.type(name);
            if (!check.require(roots.add(name) && root != null && "type".equals(root.kind()), ERROR_SCHEMA))
                return;
        }
        directives(applications, "SCHEMA");
        for (val directive : directives.values()) {
            if (!check.ok())
                return;
            directives(directive.directives(), "DIRECTIVE_DEFINITION");
            definitions(directive.arguments(), "ARGUMENT_DEFINITION");
        }
        if (check.ok())
            checkDirectiveCycles();
        val checked = new HashSet<String>();
        for (val entry : schema.types().entrySet()) {
            if (!check.ok())
                return;
            val type = entry.getValue();
            definition(entry.getKey(), type);
            if ("input".equals(type.kind()))
                cycles(entry.getKey(), new HashSet<>(), checked);
        }
    }

    // A directive can refer back to itself through input types or their annotations.
    private void checkDirectiveCycles() {
        val references = new TreeMap<String, List<String>>();
        schema.directives().forEach((name, directive) -> references.put("@" + name,
                references(directive.directives(), directive.arguments())));
        schema.types().forEach((name, type) -> {
            val edges = references(type.directives(), type.inputs());
            type.values().values().forEach(dirs -> addDirectives(edges, dirs));
            references.put(name, edges);
        });
        for (val name : schema.directives().keySet()) {
            val start   = "@" + name;
            val pending = new ArrayDeque<String>();
            val seen    = new HashSet<String>();
            pending.add(start);
            while (!pending.isEmpty()) {
                val current = pending.remove();
                if (seen.add(current)) {
                    val edges = references.getOrDefault(current, List.of());
                    if (!check.charge(1 + edges.size()) || !check.require(!edges.contains(start), ERROR_DIRECTIVE))
                        return;
                    pending.addAll(edges);
                }
            }
        }
    }

    private static List<String> references(List<Directive> directives, Map<String, Input> inputs) {
        val edges = new ArrayList<String>();
        addDirectives(edges, directives);
        for (val input : inputs.values()) {
            edges.add(base(input.type()));
            addDirectives(edges, input.directives());
        }
        return edges;
    }

    private static void addDirectives(List<String> edges, List<Directive> directives) {
        for (val directive : directives)
            edges.add("@" + directive.name());
    }

    private void cycles(String name, Set<String> active, Set<String> checked) {
        if (!check.ok() || checked.contains(name))
            return;
        if (!check.require(active.size() < MAX_INPUT_LEVELS, ERROR_LIMIT)
                || !check.require(active.add(name), ERROR_SCHEMA))
            return;
        for (val input : schema.type(name).inputs().values()) {
            val type = schema.type(base(input.type()));
            if (type != null && "input".equals(type.kind())) {
                // Object-valued input field defaults can create an implicit default cycle.
                if (!check.require(input.defaultValue() == null, ERROR_UNSUPPORTED))
                    return;
                if (input.type().endsWith("!") && !input.type().startsWith("["))
                    cycles(base(input.type()), active, checked);
            }
        }
        active.remove(name);
        checked.add(name);
    }

    private void definition(String typeName, Type type) {
        if (!check.require("scalar".equals(type.kind()) || type.hasBody(), ERROR_SCHEMA))
            return;
        if (builtin(typeName))
            check.require(type.directives().stream().noneMatch(d -> "specifiedBy".equals(d.name())), ERROR_SCHEMA);
        val location = switch (type.kind()) {
        case "type"  -> "OBJECT";
        case "input" -> "INPUT_OBJECT";
        default      -> type.kind().toUpperCase(Locale.ROOT);
        };
        directives(type.directives(), location);
        for (val member : type.members()) {
            val other = schema.type(member);
            if (!check.require(other != null, ERROR_SCHEMA))
                return;
            if ("union".equals(type.kind()))
                check.require("type".equals(other.kind()), ERROR_SCHEMA);
            else {
                if (!check.require("interface".equals(other.kind()) && !typeName.equals(member), ERROR_SCHEMA)
                        || !check.charge(other.members().size())
                        || !check.require(type.members().containsAll(other.members()), ERROR_SCHEMA))
                    return;
                implementation(type, other);
            }
        }
        for (val field : type.fields().values()) {
            val name   = base(field.type());
            val output = schema.type(name);
            if (!check.require(builtin(name) || output != null && !"input".equals(output.kind()), ERROR_SCHEMA))
                return;
            directives(field.directives(), "FIELD_DEFINITION");
            definitions(field.arguments(), "ARGUMENT_DEFINITION");
        }
        definitions(type.inputs(), "INPUT_FIELD_DEFINITION");
        if (type.oneOf())
            for (val input : type.inputs().values())
                check.require(!input.type().endsWith("!") && input.defaultValue() == null, ERROR_SCHEMA);
        for (val dirs : type.values().values())
            directives(dirs, "ENUM_VALUE");
    }

    private void implementation(Type object, Type contract) {
        for (val entry : contract.fields().entrySet()) {
            val field    = object.fields().get(entry.getKey());
            val expected = entry.getValue();
            if (!check.require(field != null, ERROR_SCHEMA) || !check.charge(1 + field.arguments().size()
                    + expected.arguments().size() + field.directives().size() + expected.directives().size()))
                return;
            check.require(!deprecated(field.directives()) || deprecated(expected.directives()), ERROR_SCHEMA);
            check.require(subtype(field.type(), expected.type()), ERROR_SCHEMA);
            for (val arg : expected.arguments().entrySet()) {
                val actual = field.arguments().get(arg.getKey());
                if (!check.require(actual != null && actual.type().equals(arg.getValue().type()), ERROR_SCHEMA))
                    return;
            }
            field.arguments().forEach((key, arg) -> check
                    .require(expected.arguments().containsKey(key) || !arg.required(), ERROR_SCHEMA));
        }
    }

    private boolean subtype(String actual, String expected) {
        if (actual.equals(expected))
            return true;
        if (actual.endsWith("!"))
            return subtype(nullable(actual), nullable(expected));
        if (expected.endsWith("!"))
            return false;
        if (actual.startsWith("[") && expected.startsWith("["))
            return subtype(actual.substring(1, actual.length() - 1), expected.substring(1, expected.length() - 1));
        val sub    = schema.type(actual);
        val parent = schema.type(expected);
        if (sub == null || parent == null)
            return false;
        return switch (parent.kind()) {
        case "union"     -> "type".equals(sub.kind()) && parent.members().contains(actual);
        case "interface" ->
            ("type".equals(sub.kind()) || "interface".equals(sub.kind())) && sub.members().contains(expected);
        default          -> false;
        };
    }

    private static boolean deprecated(List<Directive> directives) {
        return directives.stream().anyMatch(d -> "deprecated".equals(d.name()));
    }

    private void definitions(Map<String, Input> inputs, String location) {
        for (val entry : inputs.entrySet()) {
            if (!check.ok())
                return;
            val input = entry.getValue();
            check.require(!entry.getKey().startsWith("__"), ERROR_SCHEMA);
            check.require(!input.required() || !deprecated(input.directives()), ERROR_SCHEMA);
            directives(input.directives(), location);
            input(input);
        }
    }

    private void input(Input input) {
        val name = base(input.type());
        if (!builtin(name)) {
            val type = schema.type(name);
            if (!check.require(type != null, ERROR_SCHEMA))
                return;
            check.require(!type.composite(), ERROR_INPUT);
        }
        if (input.defaultValue() != null)
            value(input.defaultValue(), input.type(), false, 0);
    }

    private void directives(List<Directive> directives, String location) {
        val names = new HashSet<String>();
        for (val dir : directives) {
            val type = schema.directive(dir.name());
            if (!check.require(type != null, ERROR_DIRECTIVE))
                return;
            if (!check.require(type.locations().contains(location) && (type.repeatable() || names.add(dir.name())),
                    ERROR_DIRECTIVE))
                return;
            arguments(dir.arguments(), type.arguments(), 0, false);
        }
    }

    private void arguments(Map<String, Literal> args, Map<String, Input> inputs, int level, boolean oneOf) {
        if (!check.charge(inputs.size() + 1) || !check.require(!oneOf || args.size() == 1, ERROR_INPUT))
            return;
        for (val entry : args.entrySet()) {
            val input = inputs.get(entry.getKey());
            if (!check.require(input != null, ERROR_INPUT))
                return;
            val value = entry.getValue();
            if (oneOf) {
                check.require(!isNull(value), ERROR_INPUT);
                if (value instanceof Variable(String name)) {
                    val variable = variables.get(name);
                    check.require(variable != null && variable.type().endsWith("!"), ERROR_VARIABLE);
                }
            }
            value(value, input.type(), input.defaultValue() != null, level);
        }
        for (val entry : inputs.entrySet()) {
            if (!check.require(!entry.getValue().required() || args.containsKey(entry.getKey()), ERROR_INPUT))
                return;
        }
    }

    private static boolean isNull(Literal value) {
        return value instanceof Scalar(Value scalar) && Value.NULL.equals(scalar);
    }

    private void value(Literal value, String type, boolean hasDefault, int level) {
        if (!check.require(level <= MAX_INPUT_LEVELS, ERROR_LIMIT) || !check.charge(1))
            return;
        if (value instanceof Scalar(TextValue(String text)) && !check.charge(text.getBytes(UTF_8).length / 64))
            return;
        if (value instanceof Variable(String name)) {
            val variable = variables.get(name);
            if (!check.require(variable != null, ERROR_VARIABLE))
                return;
            val relaxed = hasDefault || variable.defaultValue() != null && !isNull(variable.defaultValue());
            check.require(compatible(variable.type(), type, relaxed), ERROR_VARIABLE);
            used.add(name);
            return;
        }
        if (isNull(value)) {
            check.require(!type.endsWith("!"), ERROR_INPUT);
            return;
        }
        val name = nullable(type);
        if (name.startsWith("[")) {
            val item = name.substring(1, name.length() - 1);
            if (value instanceof Items(var items))
                for (val v : items)
                    value(v, item, false, level + 1);
            else
                value(value, item, false, level + 1);
            return;
        }
        val definition = schema.type(name);
        if (!builtin(name) && definition != null && "scalar".equals(definition.kind())) {
            // Coercion belongs to the service. Variables still need a valid declaration.
            if (value instanceof Items(var items))
                for (val item : items)
                    value(item, name, false, level + 1);
            if (value instanceof Fields(var fields))
                for (val item : fields.values())
                    value(item, name, false, level + 1);
            return;
        }
        switch (value) {
        case Numeric n             -> check.require(numeric(n, name), ERROR_INPUT);
        case Scalar(Value scalar)  -> {
            if (scalar instanceof TextValue)
                check.require("String".equals(name) || "ID".equals(name), ERROR_INPUT);
            else
                check.require("Boolean".equals(name), ERROR_INPUT);
        }
        case Symbol(String symbol) ->
            check.require(definition != null && definition.values().containsKey(symbol), ERROR_INPUT);
        case Fields(var fields)    -> {
            if (check.require(definition != null && "input".equals(definition.kind()), ERROR_INPUT)
                    && check.charge(definition.directives().size()))
                arguments(fields, definition.inputs(), level + 1, definition.oneOf());
        }
        case Items ignored         -> check.require(false, ERROR_INPUT);
        case Repeated ignored      -> check.require(false, ERROR_DUPLICATE);
        case Variable ignored      -> check.require(false, ERROR_VARIABLE);
        }
    }

    private boolean numeric(Numeric literal, String name) {
        val decimal = number(literal.text(), check);
        return switch (name) {
        case "Int"   -> literal.integer() && decimal.compareTo(BigDecimal.valueOf(Integer.MIN_VALUE)) >= 0
                && decimal.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0;
        case "ID"    -> literal.integer();
        case "Float" -> Double.isFinite(decimal.doubleValue());
        default      -> false;
        };
    }

    private static String nullable(String type) {
        return type.endsWith("!") ? type.substring(0, type.length() - 1) : type;
    }

    private static boolean compatible(String variable, String location, boolean relaxed) {
        if (location.endsWith("!") && !variable.endsWith("!") && !relaxed)
            return false;
        val actual   = nullable(variable);
        val expected = nullable(location);
        if (actual.startsWith("[") && expected.startsWith("["))
            return compatible(actual.substring(1, actual.length() - 1), expected.substring(1, expected.length() - 1),
                    false);
        return actual.equals(expected);
    }

    void validate(Document document, Cost cost) {
        this.cost = cost;
        schema.addIntrospection();
        for (val op : document.operations()) {
            val root = schema.root(op.kind());
            if (!check.require(root != null, ERROR_OPERATION))
                return;
            variables = op.variables();
            used.clear();
            merging = new Merging(check);
            roots.clear();
            subscription = "subscription".equals(op.kind());
            for (val variable : variables.values()) {
                input(variable);
                directives(variable.directives(), "VARIABLE_DEFINITION");
            }
            directives(op.directives(), op.kind().toUpperCase(Locale.ROOT));
            selections(document, op.selections(), root, "", 1);
            check.require(!subscription || roots.size() == 1, ERROR_OPERATION);
            check.require(used.size() == variables.size(), ERROR_VARIABLE);
        }
    }

    // Inspection has bounded the expanded tree and checked every spread.
    private void selections(Document doc, List<Selection> selections, String parent, String prefix, long multiplier) {
        for (val selection : selections) {
            if (!check.charge(1))
                return;
            switch (selection) {
            case Field field   -> field(doc, field, parent, prefix, multiplier);
            case Inline inline -> {
                selectionDirectives(inline.directives(), "INLINE_FRAGMENT", prefix);
                val target = inline.condition().isEmpty() ? parent : inline.condition();
                if (!inline.condition().isEmpty())
                    overlap(parent, target);
                selections(doc, inline.children(), target, prefix, multiplier);
            }
            case Spread spread -> {
                selectionDirectives(spread.directives(), "FRAGMENT_SPREAD", prefix);
                val fragment = doc.fragments().get(spread.name()).getFirst();
                directives(fragment.directives(), "FRAGMENT_DEFINITION");
                overlap(parent, fragment.condition());
                selections(doc, fragment.selections(), fragment.condition(), prefix, multiplier);
            }
            }
        }
    }

    private void selectionDirectives(List<Directive> dirs, String location, String prefix) {
        if (subscription && prefix.isEmpty()) {
            for (val d : dirs)
                check.require(!"include".equals(d.name()) && !"skip".equals(d.name()), ERROR_OPERATION);
        }
        directives(dirs, location);
    }

    private void field(Document doc, Field field, String parent, String prefix, long multiplier) {
        selectionDirectives(field.directives(), "FIELD", prefix);
        val response = path(prefix, field.key());
        if (subscription && prefix.isEmpty()) {
            check.require(!field.name().startsWith("__"), ERROR_OPERATION);
            roots.add(field.key());
        }
        val    before = check.work();
        String type;
        if ("__typename".equals(field.name()) && field.arguments().isEmpty())
            type = "String!";
        else {
            val declaration = schema.type(parent).fields().get(field.name());
            if (!check.require(declaration != null, ERROR_FIELD))
                return;
            arguments(field.arguments(), declaration.arguments(), 0, false);
            type = declaration.type();
        }
        val child     = schema.type(base(type));
        val composite = child != null && child.composite();
        if (!check.require(composite != field.children().isEmpty(), ERROR_FIELD))
            return;
        val object = "type".equals(schema.type(parent).kind()) ? parent : "";
        merging.enter(response, object, field, type, composite, check.work() - before);
        val copies = cost == null ? multiplier : cost.field(field, type, multiplier);
        if (check.ok() && composite)
            selections(doc, field.children(), base(type), response, copies);
        merging.leave();
    }

    private void overlap(String parent, String target) {
        val left  = schema.type(parent);
        val right = schema.type(target);
        if (!check.require(right != null && right.composite(), ERROR_FRAGMENT)
                || parent.equals(target) && !"interface".equals(left.kind()))
            return;
        if (!check.charge(schema.types().size()))
            return;
        for (val entry : schema.types().entrySet()) {
            val object = entry.getValue();
            val name   = entry.getKey();
            if ("type".equals(object.kind()) && possible(name, object, parent, left)
                    && possible(name, object, target, right))
                return;
        }
        check.require(false, ERROR_FRAGMENT);
    }

    private static boolean possible(String name, Type type, String target, Type condition) {
        return name.equals(target) || type.members().contains(target)
                || "union".equals(condition.kind()) && condition.members().contains(name);
    }
}
