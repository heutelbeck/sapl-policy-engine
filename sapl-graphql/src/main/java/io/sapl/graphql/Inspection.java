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

import io.sapl.api.model.*;
import io.sapl.graphql.Document.*;
import lombok.val;

import java.math.BigDecimal;
import java.util.*;

import static io.sapl.api.model.Value.*;
import static io.sapl.graphql.Check.*;
import static io.sapl.graphql.Document.path;
import static io.sapl.graphql.Parser.MAX_SELECTION_LEVELS;
import static io.sapl.graphql.Validation.checkedSchema;

final class Inspection {
    private static final int         MAX_EXPANDED_SELECTIONS = 4096;
    private static final Set<String> PAGINATION              = Set.of("first", "last", "limit", "offset", "skip",
            "take");
    private static final Set<String> INTROSPECTION           = Set.of("__typename", "__schema", "__type");
    private final Check              check                   = new Check();
    private final Output             output                  = new Output(check);
    private final Document           document;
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
    private boolean                  introspection;
    private boolean                  dynamic;
    private BigDecimal               pagination              = BigDecimal.ZERO;

    Inspection(String source) {
        document = new Parser(source, check).document(false);
        if (!check.require(!document.operations().isEmpty(), ERROR_OPERATION))
            return;
        val names = new HashSet<String>();
        for (val op : document.operations()) {
            if (!check.require(names.add(op.name()) && (!op.name().isEmpty() || document.operations().size() == 1),
                    ERROR_OPERATION))
                return;
            operation(op);
        }
        check.require(used.size() == document.fragments().size(), ERROR_FRAGMENT);
    }

    Value result(String schema) {
        if (!check.ok())
            return check.failure();
        val result = new TreeMap<String, Value>();
        if (schema != null) {
            val definitions = checkedSchema(schema, check);
            if (check.ok())
                new Validation(definitions, check).validate(document);
            if (!check.ok())
                return check.failure();
            result.put("valid", TRUE);
        }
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
        result.put("introspection", of(introspection));
        result.put("maxPaginationLimit", dynamic ? NULL : of(pagination));
        return output.finish(ofObject(result));
    }

    Value cost(ObjectValue weights) {
        if (!check.ok())
            return check.failure();
        long sum = 2L * depth;
        for (val field : fields) {
            if (field instanceof TextValue(String name) && weights.get(name) instanceof NumberValue(BigDecimal weight))
                sum += weight.longValue();
            else
                sum++;
        }
        return of(sum);
    }

    private void operation(Operation op) {
        val name = op.name();
        operations.add(
                ofObject(Map.of("kind", of(op.kind()), "name", of(name), "variables", output.inputs(op.variables()))));
        directives(name, op.kind().toUpperCase(Locale.ROOT), "", "", op.directives());
        op.variables().forEach((key, input) -> directives(name, "VARIABLE_DEFINITION", "", key, input.directives()));
        visit(name, "", 1, op.selections());
    }

    private void directives(String operation, String location, String parent, String target,
            List<Directive> applications) {
        for (val dir : applications) {
            if (!check.ok())
                return;
            val entry = ofObject(Map.of("operation", of(operation), "location", of(location), "path", of(parent),
                    "target", of(target), "name", of(dir.name()), "arguments", output.arguments(dir.arguments())));
            output.measure(entry);
            directives.add(entry);
        }
    }

    private void visit(String operation, String parent, int level, List<Selection> children) {
        if (!check.require(level <= MAX_SELECTION_LEVELS, ERROR_LIMIT))
            return;
        for (val selection : children) {
            if (!check.require(++visits <= MAX_EXPANDED_SELECTIONS, ERROR_LIMIT))
                return;
            switch (selection) {
            case Field field   -> field(operation, parent, level, field);
            case Inline inline -> {
                directives(operation, "INLINE_FRAGMENT", parent, inline.condition(), inline.directives());
                if (!inline.condition().isEmpty())
                    conditions.add(of(inline.condition()));
                visit(operation, parent, level + 1, inline.children());
                if (!inline.condition().isEmpty())
                    conditions.removeLast();
            }
            case Spread spread -> {
                val name = spread.name();
                directives(operation, "FRAGMENT_SPREAD", parent, name, spread.directives());
                val fragment = document.fragments().get(name);
                if (!check.require(fragment != null && active.add(name), ERROR_FRAGMENT))
                    return;
                used.add(name);
                directives(operation, "FRAGMENT_DEFINITION", parent, name, fragment.directives());
                conditions.add(of(fragment.condition()));
                visit(operation, parent, level + 1, fragment.selections());
                conditions.removeLast();
                active.remove(name);
            }
            }
        }
    }

    private void field(String operation, String parent, int level, Field field) {
        val name    = field.name();
        val current = path(parent, name);
        val entry   = ofObject(Map.of("operation", of(operation), "path", of(current), "alias", of(field.alias()),
                "arguments", output.arguments(field.arguments()), "conditions", ofArray(conditions)));
        output.measure(entry);
        selections.add(entry);
        fields.add(of(name));
        paths.add(of(current));
        if (parent.isEmpty())
            roots.add(of(name));
        if (!field.alias().isEmpty())
            aliases++;
        introspection |= INTROSPECTION.contains(name);
        depth          = Math.max(depth, 1 + (int) current.chars().filter(c -> c == '.').count());
        field.arguments().forEach(this::limit);
        directives(operation, "FIELD", current, field.key(), field.directives());
        if (!field.children().isEmpty())
            visit(operation, current, level + 1, field.children());
    }

    private void limit(String key, Literal value) {
        if (!PAGINATION.contains(key.toLowerCase(Locale.ROOT)))
            return;
        if (value instanceof Numeric n && n.integer() && !n.text().startsWith("-"))
            pagination = pagination.max(new BigDecimal(n.text()));
        else
            dynamic = true;
    }
}
