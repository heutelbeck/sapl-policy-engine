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

import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.Document.path;
import static io.sapl.graphql.Output.number;
import static io.sapl.graphql.Schema.base;
import static io.sapl.graphql.Schema.builtin;
import static java.lang.Double.isFinite;
import static java.math.BigDecimal.valueOf;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.*;

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.graphql.Document.*;
import io.sapl.graphql.Schema.DirectiveType;
import io.sapl.graphql.Schema.Type;
import lombok.val;

final class Validation {
    static final int           MAX_INPUT_LEVELS = 64;
    private final Schema       schema;
    private final Check        check;
    private final Set<String>  used             = new HashSet<>();
    private final Set<String>  roots            = new HashSet<>();
    private final Set<String>  activeDefaults   = new HashSet<>();
    private final Set<String>  checkedDefaults  = new HashSet<>();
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

    void validate(Document document, Cost cost) {
        this.cost = cost;
        schema.addIntrospection();
        for (val operation : document.operations()) {
            val root = schema.root(operation.kind());
            if (!check.require(root != null, ERROR_OPERATION))
                return;
            checkedDefaults.clear();
            variables = operation.variables();
            used.clear();
            merging = new Merging(check);
            roots.clear();
            subscription = "subscription".equals(operation.kind());
            for (val variable : variables.values()) {
                input(variable);
                directives(variable.directives(), "VARIABLE_DEFINITION");
            }
            directives(operation.directives(), operation.kind().toUpperCase(Locale.ROOT));
            selections(document, operation.selections(), root, "", 1);
            check.require(!subscription || roots.size() == 1, ERROR_OPERATION);
            check.require(used.size() == variables.size(), ERROR_VARIABLE);
        }
    }

    static boolean numeric(Numeric literal, String name, Check check) {
        val decimal = number(literal.text(), check);
        return switch (name) {
        case "Int"   -> literal.integer() && decimal.compareTo(valueOf(Integer.MIN_VALUE)) >= 0
                && decimal.compareTo(valueOf(Integer.MAX_VALUE)) <= 0;
        case "ID"    -> literal.integer();
        case "Float" -> isFinite(decimal.doubleValue());
        default      -> false;
        };
    }

    static String nullable(String type) {
        return type.endsWith("!") ? type.substring(0, type.length() - 1) : type;
    }

    static boolean possible(String name, Type type, String target, Type condition) {
        return name.equals(target) || type.members().contains(target)
                || condition.isUnion() && condition.members().contains(name);
    }

    private void schema(Map<String, String> operations, Map<String, DirectiveType> directives,
            List<Directive> applications) {
        for (val name : operations.values()) {
            val root = schema.type(name);
            if (!check.require(roots.add(name) && root != null && root.isObject(), ERROR_SCHEMA))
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
            if (type.isInputObject())
                check.require(finite(entry.getKey(), new HashSet<>(), checked), ERROR_SCHEMA);
        }
    }

    // A directive can refer back to itself through input types or their annotations.
    private void checkDirectiveCycles() {
        val references = new TreeMap<String, List<String>>();
        schema.directives().forEach((name, directive) -> references.put("@" + name,
                references(directive.directives(), directive.arguments())));
        schema.types().forEach((name, type) -> {
            val edges = references(type.directives(), type.inputs());
            type.values().values().forEach(applications -> addDirectives(edges, applications));
            references.put(name, edges);
        });
        val pending = new ArrayDeque<String>();
        val seen    = new HashSet<String>();
        for (val name : schema.directives().keySet()) {
            val start = "@" + name;
            seen.clear();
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

    // A OneOf needs one finite alternative. Ordinary inputs need every mandatory edge to terminate.
    private boolean finite(String name, Set<String> active, Set<String> checked) {
        if (checked.contains(name))
            return true;
        if (!check.require(active.size() < MAX_INPUT_LEVELS, ERROR_LIMIT) || !active.add(name))
            return false;
        val type = schema.type(name);
        if (!check.charge(1 + type.directives().size() + type.inputs().size()))
            return false;
        val choice = type.oneOf();
        var result = !choice;
        for (val input : type.inputs().values()) {
            if ((choice || input.type().endsWith("!")) && terminates(input, active, checked) == choice) {
                result = choice;
                break;
            }
        }
        active.remove(name);
        if (result)
            checked.add(name);
        return result;
    }

    private boolean terminates(Input input, Set<String> active, Set<String> checked) {
        val child  = base(input.type());
        val target = schema.type(child);
        return input.type().startsWith("[") || target == null || !target.isInputObject()
                || finite(child, active, checked);
    }

    // Only omission activates a default. Explicit null and empty lists stop that path.
    private void defaults(String name, Map<String, Literal> supplied, Type type, int level) {
        for (val entry : type.inputs().entrySet()) {
            if (!check.ok())
                return;
            val input = entry.getValue();
            if (input.defaultValue() == null || supplied.containsKey(entry.getKey()))
                continue;
            val target = schema.type(base(input.type()));
            if (target != null && target.isInputObject())
                validateDefault(path(name, entry.getKey()), input, level);
        }
    }

    private void validateDefault(String field, Input input, int level) {
        if (checkedDefaults.contains(field) || !check.require(activeDefaults.add(field), ERROR_SCHEMA))
            return;
        value(input.defaultValue(), input.type(), false, level);
        activeDefaults.remove(field);
        checkedDefaults.add(field);
    }

    private void definition(String typeName, Type type) {
        if (!check.require(type.isScalar() || type.hasBody(), ERROR_SCHEMA))
            return;
        if (builtin(typeName))
            check.require(type.directives().stream().noneMatch(directive -> "specifiedBy".equals(directive.name())),
                    ERROR_SCHEMA);
        directives(type.directives(), type.location());
        validateMembers(typeName, type);
        if (!check.ok())
            return;
        for (val field : type.fields().values()) {
            val name   = base(field.type());
            val output = schema.type(name);
            if (!check.require(builtin(name) || output != null && !output.isInputObject(), ERROR_SCHEMA))
                return;
            directives(field.directives(), "FIELD_DEFINITION");
            definitions(field.arguments(), "ARGUMENT_DEFINITION");
        }
        definitions(type.inputs(), "INPUT_FIELD_DEFINITION");
        if (type.oneOf())
            for (val input : type.inputs().values())
                check.require(!input.type().endsWith("!") && input.defaultValue() == null, ERROR_SCHEMA);
        for (val applications : type.values().values())
            directives(applications, "ENUM_VALUE");
    }

    private void validateMembers(String typeName, Type type) {
        for (val member : type.members()) {
            val other = schema.type(member);
            if (!check.require(other != null, ERROR_SCHEMA))
                return;
            if (type.isUnion())
                check.require(other.isObject(), ERROR_SCHEMA);
            else {
                if (!check.require(other.isInterface() && !typeName.equals(member), ERROR_SCHEMA)
                        || !check.charge(other.members().size())
                        || !check.require(type.members().containsAll(other.members()), ERROR_SCHEMA))
                    return;
                implementation(type, other);
            }
        }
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
            for (val argument : expected.arguments().entrySet()) {
                val actual = field.arguments().get(argument.getKey());
                if (!check.require(actual != null && actual.type().equals(argument.getValue().type()), ERROR_SCHEMA))
                    return;
            }
            field.arguments().forEach((key, argument) -> check
                    .require(expected.arguments().containsKey(key) || !argument.required(), ERROR_SCHEMA));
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
        val candidate = schema.type(actual);
        val parent    = schema.type(expected);
        if (candidate == null || parent == null)
            return false;
        if (parent.isUnion())
            return candidate.isObject() && parent.members().contains(actual);
        return parent.isInterface() && (candidate.isObject() || candidate.isInterface())
                && candidate.members().contains(expected);
    }

    private static boolean deprecated(List<Directive> directives) {
        return directives.stream().anyMatch(directive -> "deprecated".equals(directive.name()));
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
        for (val directive : directives) {
            val type = schema.directive(directive.name());
            if (!check.require(type != null, ERROR_DIRECTIVE))
                return;
            if (!check.require(
                    type.locations().contains(location) && (type.repeatable() || names.add(directive.name())),
                    ERROR_DIRECTIVE))
                return;
            arguments(directive.arguments(), type.arguments(), 0, false);
        }
    }

    private void arguments(Map<String, Literal> arguments, Map<String, Input> inputs, int level, boolean oneOf) {
        if (!check.charge(inputs.size() + 1) || !check.require(!oneOf || arguments.size() == 1, ERROR_INPUT))
            return;
        for (val entry : arguments.entrySet()) {
            val input = inputs.get(entry.getKey());
            if (!check.require(input != null, ERROR_INPUT))
                return;
            val value = entry.getValue();
            if (oneOf)
                validateOneOfValue(value);
            value(value, input.type(), input.defaultValue() != null, level);
        }
        for (val entry : inputs.entrySet()) {
            if (!check.require(!entry.getValue().required() || arguments.containsKey(entry.getKey()), ERROR_INPUT))
                return;
        }
    }

    private void validateOneOfValue(Literal value) {
        check.require(!isNull(value), ERROR_INPUT);
        if (value instanceof Variable(String name)) {
            val variable = variables.get(name);
            check.require(variable != null && (variable.type().endsWith("!") || hasNonNullDefault(variable)),
                    ERROR_VARIABLE);
        }
    }

    private static boolean hasNonNullDefault(Input input) {
        return input.defaultValue() != null && !isNull(input.defaultValue());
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
            val relaxed = hasDefault || hasNonNullDefault(variable);
            check.require(compatible(variable.type(), type, relaxed), ERROR_VARIABLE);
            used.add(name);
            return;
        }
        if (isNull(value)) {
            check.require(!type.endsWith("!"), ERROR_INPUT);
            return;
        }
        val name = nullable(type);
        if (name.startsWith("["))
            listValue(value, name.substring(1, name.length() - 1), level + 1);
        else
            namedValue(value, name, level);
    }

    private void listValue(Literal value, String itemType, int level) {
        if (value instanceof Items(var items)) {
            for (val item : items)
                value(item, itemType, false, level);
        } else {
            value(value, itemType, false, level);
        }
    }

    private void namedValue(Literal value, String name, int level) {
        val definition = schema.type(name);
        if (!builtin(name) && definition != null && definition.isScalar()) {
            customScalar(value, name, level);
            return;
        }
        switch (value) {
        case Numeric literal                                                          ->
            check.require(numeric(literal, name, check), ERROR_INPUT);
        case Scalar(TextValue ignored)                                                ->
            check.require("String".equals(name) || "ID".equals(name), ERROR_INPUT);
        case Scalar ignored                                                           ->
            check.require("Boolean".equals(name), ERROR_INPUT);
        case Symbol(String symbol)                                                    ->
            check.require(definition != null && definition.values().containsKey(symbol), ERROR_INPUT);
        case Fields(var fields) when definition != null && definition.isInputObject() -> {
            if (!check.charge(definition.directives().size()))
                return;
            arguments(fields, definition.inputs(), level + 1, definition.oneOf());
            defaults(name, fields, definition, level + 1);
        }
        case Repeated ignored                                                         ->
            check.require(false, ERROR_DUPLICATE);
        case Variable ignored                                                         ->
            check.require(false, ERROR_VARIABLE);
        default                                                                       ->
            check.require(false, ERROR_INPUT);
        }
    }

    // Coercion belongs to the service. Variables still need a valid declaration.
    private void customScalar(Literal value, String name, int level) {
        if (value instanceof Items(var items))
            for (val item : items)
                value(item, name, false, level + 1);
        if (value instanceof Fields(var fields))
            for (val item : fields.values())
                value(item, name, false, level + 1);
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

    // Inspection has bounded the expanded tree and checked every spread.
    private void selections(Document document, List<Selection> selections, String parent, String prefix,
            long multiplier) {
        for (val selection : selections) {
            if (!check.charge(1))
                return;
            switch (selection) {
            case Field field                                           ->
                field(document, field, parent, prefix, multiplier);
            case Inline(var condition, var applications, var children) -> {
                selectionDirectives(applications, "INLINE_FRAGMENT", prefix);
                val target = condition.isEmpty() ? parent : condition;
                if (!condition.isEmpty())
                    overlap(parent, target);
                fragment(document, children, target, prefix, multiplier);
            }
            case Spread(var name, var applications)                    -> {
                selectionDirectives(applications, "FRAGMENT_SPREAD", prefix);
                val fragment = document.fragments().get(name).getFirst();
                directives(fragment.directives(), "FRAGMENT_DEFINITION");
                overlap(parent, fragment.condition());
                fragment(document, fragment.selections(), fragment.condition(), prefix, multiplier);
            }
            }
        }
    }

    private void fragment(Document document, List<Selection> selections, String target, String prefix,
            long multiplier) {
        if (!check.ok())
            return;
        val previous = subscription;
        if (subscription && prefix.isEmpty()) {
            val root = schema.root("subscription");
            subscription = possible(root, schema.type(root), target, schema.type(target));
        }
        selections(document, selections, target, prefix, multiplier);
        subscription = previous;
    }

    private void selectionDirectives(List<Directive> applications, String location, String prefix) {
        if (subscription && prefix.isEmpty()) {
            for (val directive : applications)
                check.require(!"include".equals(directive.name()) && !"skip".equals(directive.name()), ERROR_OPERATION);
        }
        directives(applications, location);
    }

    private void field(Document document, Field field, String parent, String prefix, long multiplier) {
        selectionDirectives(field.directives(), "FIELD", prefix);
        val response = path(prefix, field.key());
        if (subscription && prefix.isEmpty()) {
            check.require(!field.name().startsWith("__"), ERROR_OPERATION);
            roots.add(field.key());
        }
        val          before = check.work();
        final String type;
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
        val object = schema.type(parent).isObject() ? parent : "";
        merging.enter(response, object, field, type, composite, check.work() - before);
        val copies = cost == null ? multiplier : cost.field(field, type, multiplier);
        if (check.ok() && composite)
            selections(document, field.children(), base(type), response, copies);
        merging.leave();
    }

    private void overlap(String parent, String target) {
        val left  = schema.type(parent);
        val right = schema.type(target);
        if (!check.require(right != null && right.composite(), ERROR_FRAGMENT)
                || parent.equals(target) && !left.isInterface())
            return;
        if (!check.charge(schema.types().size()))
            return;
        for (val entry : schema.types().entrySet()) {
            val object = entry.getValue();
            val name   = entry.getKey();
            if (object.isObject() && possible(name, object, parent, left) && possible(name, object, target, right))
                return;
        }
        check.require(false, ERROR_FRAGMENT);
    }

}
