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
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.Document.path;
import static io.sapl.graphql.Lexer.MAX_NAME_BYTES;
import static io.sapl.graphql.Parser.MAX_SELECTION_LEVELS;
import static io.sapl.graphql.Validation.checkedSchema;
import static java.lang.Math.max;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.math.BigDecimal;
import java.util.*;

import io.sapl.api.model.*;
import io.sapl.graphql.Document.*;
import lombok.val;

final class Inspection implements FieldCollection.Sink {
    static final int                 MAX_EXPANDED_SELECTIONS = 4096;
    private static final Set<String> PAGINATION              = Set.of("first", "last", "limit", "offset", "skip",
            "take");
    private static final Set<String> INTROSPECTION           = Set.of("__typename", "__schema", "__type");
    private final Check              check;
    private final Output             output;
    private final Variables          variables;
    private final Document           document;
    private final String             schema;
    private final Set<String>        responseKeys            = new HashSet<>();
    private final Set<String>        active                  = new HashSet<>();
    private final Set<String>        used                    = new HashSet<>();
    private final List<Value>        operations              = new ArrayList<>();
    private final List<Value>        fields                  = new ArrayList<>();
    private final List<Value>        roots                   = new ArrayList<>();
    private final List<Value>        paths                   = new ArrayList<>();
    private final List<Value>        selections              = new ArrayList<>();
    private final List<Value>        directives              = new ArrayList<>();
    private final List<Value>        conditions              = new ArrayList<>();
    private int                      visits;
    private int                      aliases;
    private int                      depth;
    private boolean                  usesIntrospection;
    private boolean                  dynamic;
    private boolean                  subscription;
    private BigDecimal               maxPaginationLimit      = BigDecimal.ZERO;

    Inspection(String source, String schema) {
        this.schema = schema;
        check       = new Check();
        output      = new Output(check);
        variables   = null;
        document    = new Parser(source, check).document();
        if (!check.ok())
            return;
        if (document.operations().isEmpty()) {
            check.report(ERROR_OPERATION);
            return;
        }
        val names = new HashSet<String>();
        for (val operation : document.operations()) {
            if (!names.add(operation.name()) || operation.name().isEmpty() && document.operations().size() > 1)
                check.report(ERROR_OPERATION);
            operation(operation);
            if (!check.ok())
                return;
        }
        if (used.size() != document.fragments().size())
            check.report(ERROR_FRAGMENT);
    }

    private Inspection(Document document, Check check, Variables variables) {
        this.document  = document;
        this.check     = check;
        this.variables = variables;
        schema         = null;
        output         = new Output(check);
    }

    Value selected(String name, ObjectValue supplied) {
        val definitions = validate(null);
        if (!check.valid())
            return check.failure();
        finish(null);
        if (name != null && !check
                .require(name.length() <= MAX_NAME_BYTES && name.getBytes(UTF_8).length <= MAX_NAME_BYTES, ERROR_LIMIT))
            return check.failure();
        val operation = getOperation(name);
        if (!check.require(operation != null, ERROR_OPERATION))
            return check.failure();
        val coerced = new Variables(operation, supplied, definitions, check);
        if (!check.ok())
            return check.failure();
        val selected = new Inspection(document, check, coerced);
        val cost     = new Cost(EMPTY_OBJECT, check);
        selected.begin(operation);
        new FieldCollection(document, definitions, check, coerced, selected, cost, operation.name()).collect(operation);
        return selected.finish(cost);
    }

    Value result(ObjectValue weights) {
        if (!check.ok())
            return check.failure();
        val cost = weights == null ? null : new Cost(weights, check);
        validate(cost);
        if (!check.ok() || cost != null && !check.valid())
            return check.failure();
        val report = finish(null);
        return cost != null && check.ok() ? cost.result() : report;
    }

    @Override
    public void directives(String operation, String location, String parent, String target,
            List<Directive> applications) {
        for (val directive : applications) {
            if (!check.charge(1))
                return;
            val values = new TreeMap<String, Value>();
            values.put("operation", of(operation));
            values.put("location", of(location));
            values.put("path", of(parent));
            values.put("target", of(target));
            values.put("name", of(directive.name()));
            output.selectionArguments(values,
                    variables == null ? directive.arguments() : variables.arguments(directive.arguments()));
            val entry = ofObject(values);
            output.measure(entry);
            directives.add(entry);
        }
    }

    @Override
    public void recordField(String operation, String parent, Field field, List<Value> scope) {
        val name    = field.name();
        val current = path(parent, name);
        val values  = new TreeMap<String, Value>();
        values.put("operation", of(operation));
        values.put("path", of(current));
        values.put("alias", of(field.alias()));
        values.put("conditions", ofArray(scope));
        output.selectionArguments(values, field.arguments());
        val entry = ofObject(values);
        output.measure(entry);
        selections.add(entry);
        fields.add(of(name));
        paths.add(of(current));
        if (parent.isEmpty()) {
            roots.add(of(name));
            if (subscription) {
                responseKeys.add(field.key());
                if (name.startsWith("__"))
                    check.report(ERROR_OPERATION);
            }
        }
        if (!field.alias().isEmpty())
            aliases++;
        usesIntrospection |= INTROSPECTION.contains(name);
        depth              = max(depth, 1 + (int) current.chars().filter(c -> c == '.').count());
        field.arguments().forEach(this::limit);
    }

    private Operation getOperation(String name) {
        if (name == null)
            return document.operations().size() == 1 ? document.operations().getFirst() : null;
        if (name.isEmpty())
            return null;
        for (val operation : document.operations())
            if (name.equals(operation.name()))
                return operation;
        return null;
    }

    private Schema validate(Cost cost) {
        if (schema == null || !check.valid())
            return null;
        val definitions = checkedSchema(schema, check);
        if (check.valid())
            new Validation(definitions, check).validate(document, cost);
        check.collectValidationError();
        return definitions;
    }

    private Value finish(Cost cost) {
        if (!check.ok())
            return check.failure();
        val result = check.status();
        result.put("operations", ofArray(operations));
        result.put("fields", ofArray(fields));
        result.put("fieldCount", of(fields.size()));
        result.put("rootFields", ofArray(roots));
        result.put("rootFieldCount", of(roots.size()));
        result.put("paths", ofArray(paths));
        result.put("selections", ofArray(selections));
        result.put("directives", ofArray(directives));
        result.put("depth", of(depth));
        result.put("aliasCount", of(aliases));
        result.put("introspection", of(usesIntrospection));
        result.put("maxPaginationLimit", dynamic ? NULL : of(maxPaginationLimit));
        if (cost != null)
            cost.addTo(result);
        return output.finish(ofObject(result));
    }

    private void operation(Operation operation) {
        val name = operation.name();
        output.beginOperation();
        responseKeys.clear();
        subscription = schema == null && "subscription".equals(operation.kind());
        begin(operation);
        visit(name, "", 1, operation.selections());
        if (subscription && responseKeys.size() != 1)
            check.report(ERROR_OPERATION);
        if (schema == null && !operation.ambiguousVariables() && !output.usesExactly(operation.variables().keySet()))
            check.report(ERROR_VARIABLE);
    }

    private void begin(Operation operation) {
        val name  = operation.name();
        val entry = new TreeMap<String, Value>();
        entry.put("kind", of(operation.kind()));
        entry.put("name", of(name));
        if (!operation.ambiguousVariables())
            entry.put("variables", output.inputs(operation.variables()));
        operations.add(ofObject(entry));
        directives(name, operation.kind().toUpperCase(Locale.ROOT), "", "", operation.directives());
        operation.variables()
                .forEach((key, input) -> directives(name, "VARIABLE_DEFINITION", "", key, input.directives()));
    }

    private void visit(String operation, String parent, int level, List<Selection> children) {
        if (!check.require(level <= MAX_SELECTION_LEVELS, ERROR_LIMIT))
            return;
        for (val selection : children) {
            if (!check.charge(1) || !check.require(++visits <= MAX_EXPANDED_SELECTIONS, ERROR_LIMIT))
                return;
            if (subscription && parent.isEmpty() && selection.directives().stream()
                    .anyMatch(directive -> "skip".equals(directive.name()) || "include".equals(directive.name())))
                check.report(ERROR_OPERATION);
            switch (selection) {
            case Field field                                         -> field(operation, parent, level, field);
            case Inline(var condition, var applications, var nested) -> {
                directives(operation, "INLINE_FRAGMENT", parent, condition, applications);
                visitFragment(operation, parent, level, condition, nested);
            }
            case Spread spread                                       -> spread(operation, parent, level, spread);
            }
        }
    }

    private void spread(String operation, String parent, int level, Spread spread) {
        val name = spread.name();
        directives(operation, "FRAGMENT_SPREAD", parent, name, spread.directives());
        val definitions = document.fragments().get(name);
        if (definitions == null || !active.add(name)) {
            check.report(ERROR_FRAGMENT);
            return;
        }
        used.add(name);
        // Each matching definition contributes once on this path, even if its name is ambiguous.
        for (val fragment : definitions) {
            if (!check.ok())
                return;
            directives(operation, "FRAGMENT_DEFINITION", parent, name, fragment.directives());
            visitFragment(operation, parent, level, fragment.condition(), fragment.selections());
        }
        active.remove(name);
    }

    private void visitFragment(String operation, String parent, int level, String condition, List<Selection> children) {
        if (!condition.isEmpty())
            conditions.add(of(condition));
        visit(operation, parent, level + 1, children);
        if (!condition.isEmpty())
            conditions.removeLast();
    }

    private void field(String operation, String parent, int level, Field field) {
        recordField(operation, parent, field, conditions);
        val current = path(parent, field.name());
        directives(operation, "FIELD", current, field.key(), field.directives());
        if (!field.children().isEmpty())
            visit(operation, current, level + 1, field.children());
    }

    private void limit(String key, Literal value) {
        if (!PAGINATION.contains(key.toLowerCase(Locale.ROOT)))
            return;
        switch (value) {
        case Repeated(var values)                                                     ->
            values.forEach(item -> limit(key, item));
        case Numeric(var text, boolean integer) when integer && !text.startsWith("-") ->
            maxPaginationLimit = maxPaginationLimit.max(new BigDecimal(text));
        default                                                                       -> dynamic = true;
        }
    }
}
