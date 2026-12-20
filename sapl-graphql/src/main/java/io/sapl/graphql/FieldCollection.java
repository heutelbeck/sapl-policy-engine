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
import static io.sapl.graphql.Document.path;
import static io.sapl.graphql.Schema.base;
import static io.sapl.graphql.Validation.possible;
import static java.util.List.copyOf;

import java.util.*;

import io.sapl.api.model.Value;
import io.sapl.graphql.Document.*;
import lombok.val;

// Each scope represents the concrete objects still possible on this fragment path.
record FieldCollection(
        Document document,
        Schema schema,
        Check check,
        Variables variables,
        Sink report,
        Cost cost,
        String operation) {
    sealed interface Sink permits Inspection {
        void recordField(String operation, String parent, Field field, List<Value> scope);

        void directives(String operation, String location, String parent, String target, List<Directive> applications);
    }

    private record Scope(List<String> objects, List<Value> conditions) {}

    private record Source(List<Selection> selections, Scope scope) {}

    private record Key(String name, List<String> objects) {}

    private record Occurrence(Field field, Scope scope) {}

    void collect(Operation selected) {
        val root = schema.root(selected.kind());
        collect(List.of(new Source(selected.selections(), new Scope(List.of(root), List.of()))), "", 1);
    }

    private void collect(List<Source> sources, String parent, long multiplier) {
        val groups = new LinkedHashMap<Key, List<Occurrence>>();
        for (val source : sources)
            new SelectionSet(parent, groups, new HashSet<>()).visit(source.selections(), source.scope());
        for (val group : groups.values()) {
            if (!check.ok())
                return;
            field(group, parent, multiplier);
        }
    }

    private void field(List<Occurrence> group, String parent, long multiplier) {
        val first    = group.getFirst();
        val field    = first.field();
        val objects  = first.scope().objects();
        val type     = returnType(objects.getFirst(), field.name());
        val resolved = new Field(field.name(), field.alias(), variables.arguments(field.arguments()), List.of(),
                List.of());
        if (!check.ok())
            return;
        report.recordField(operation, parent, resolved, first.scope().conditions());
        val copies   = cost.field(resolved, type, multiplier);
        val current  = path(parent, field.name());
        val children = new ArrayList<Source>();
        val targets  = field.children().isEmpty() ? List.<String>of() : targets(objects, field.name());
        for (val occurrence : group) {
            if (!check.ok())
                return;
            report.directives(operation, "FIELD", current, field.key(), occurrence.field().directives());
            if (!targets.isEmpty() && check.charge(targets.size()))
                children.add(
                        new Source(occurrence.field().children(), new Scope(targets, occurrence.scope().conditions())));
        }
        if (!children.isEmpty())
            collect(children, current, copies);
    }

    private String returnType(String object, String name) {
        return "__typename".equals(name) ? "String!" : schema.type(object).fields().get(name).type();
    }

    // Implementations may narrow an interface field's return type.
    private List<String> targets(List<String> objects, String field) {
        val targets = new TreeSet<String>();
        val seen    = new HashSet<String>();
        for (val object : objects) {
            if (!check.charge(1))
                break;
            val name = base(returnType(object, field));
            if (seen.add(name))
                addTargets(name, targets);
        }
        return copyOf(targets);
    }

    private void addTargets(String name, Set<String> targets) {
        val type = schema.type(name);
        if (type.isObject())
            targets.add(name);
        else if (check.charge(schema.types().size()))
            schema.types().forEach((key, candidate) -> {
                if (candidate.isObject() && possible(key, candidate, name, type))
                    targets.add(key);
            });
    }

    private final class SelectionSet {
        private final String                     parent;
        private final Map<Key, List<Occurrence>> groups;
        private final Set<Key>                   visited;

        private SelectionSet(String parent, Map<Key, List<Occurrence>> groups, Set<Key> visited) {
            this.parent  = parent;
            this.groups  = groups;
            this.visited = visited;
        }

        private void visit(List<Selection> selections, Scope scope) {
            for (val selection : selections) {
                if (!check.charge(1 + scope.objects().size()))
                    return;
                if (!variables.included(selection.directives()))
                    continue;
                switch (selection) {
                case Field field                                           ->
                    groups.computeIfAbsent(new Key(field.key(), scope.objects()), ignored -> new ArrayList<>())
                            .add(new Occurrence(field, scope));
                case Inline(var condition, var applications, var children) -> {
                    val narrowed = narrow(scope, condition);
                    if (!narrowed.objects().isEmpty()) {
                        report.directives(operation, "INLINE_FRAGMENT", parent, condition, applications);
                        visit(children, narrowed);
                    }
                }
                case Spread spread                                         -> spread(spread, scope);
                }
            }
        }

        private void spread(Spread spread, Scope scope) {
            val fragment = document.fragments().get(spread.name()).getFirst();
            val narrowed = narrow(scope, fragment.condition());
            if (narrowed.objects().isEmpty() || !visited.add(new Key(spread.name(), narrowed.objects())))
                return;
            report.directives(operation, "FRAGMENT_SPREAD", parent, spread.name(), spread.directives());
            report.directives(operation, "FRAGMENT_DEFINITION", parent, spread.name(), fragment.directives());
            visit(fragment.selections(), narrowed);
        }

        private Scope narrow(Scope scope, String target) {
            if (target.isEmpty())
                return scope;
            val type       = schema.type(target);
            val objects    = scope.objects().stream().filter(name -> possible(name, schema.type(name), target, type))
                    .toList();
            val conditions = new ArrayList<>(scope.conditions());
            conditions.add(of(target));
            return new Scope(objects, conditions);
        }
    }
}
