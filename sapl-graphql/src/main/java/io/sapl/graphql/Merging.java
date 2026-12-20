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

import static io.sapl.graphql.Check.ERROR_FIELD;
import static io.sapl.graphql.Schema.base;
import static java.util.List.copyOf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.sapl.graphql.Document.Field;
import lombok.val;

// Each pair at a response path is compared once. Descendants check their own paths.
final class Merging {
    private final Map<String, List<Occurrence>> groups  = new TreeMap<>();
    private final List<String>                  parents = new ArrayList<>();
    private final Check                         check;

    private record Occurrence(Field field, String shape, List<String> parents) {}

    Merging(Check check) {
        this.check = check;
    }

    void enter(String response, String object, Field field, String type, boolean composite, int argumentWork) {
        parents.add(object);
        if (!check.charge(response.length() / 64))
            return;
        val shape = composite ? type.replace(base(type), "") : type;
        val group = groups.computeIfAbsent(response, ignored -> new ArrayList<>());
        for (val prior : group) {
            if (!check.charge(1 + parents.size()) || !check.require(shape.equals(prior.shape()), ERROR_FIELD))
                return;
            if (!exclusive(prior.parents()) && (!check.charge(argumentWork) || !check.require(
                    field.name().equals(prior.field().name()) && field.arguments().equals(prior.field().arguments()),
                    ERROR_FIELD)))
                return;
        }
        group.add(new Occurrence(field, shape, copyOf(parents)));
    }

    void leave() {
        parents.removeLast();
    }

    // Only distinct concrete parents relax name and argument equality, including below them.
    private boolean exclusive(List<String> previous) {
        for (int i = 0; i < parents.size(); i++) {
            val left  = previous.get(i);
            val right = parents.get(i);
            if (!left.isEmpty() && !right.isEmpty() && !left.equals(right))
                return true;
        }
        return false;
    }
}
