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

import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static graphql.parser.Parser.parse;
import static io.sapl.api.model.Value.of;
import static io.sapl.api.model.Value.ofArray;
import static io.sapl.graphql.GraphQLLibrary.analyzeQuery;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Reads through aliases and nested fragments")
class ReadSetTests {
    static Stream<String> requests() {
        return Stream.of("ssn", "also:ssn", "__typename", "__schema { queryType { name } }", "x @skip(if:true)")
                .flatMap(field -> Stream.of(field, "... on Query { " + field + " }",
                        "... @include(if:true){ " + field + " }", "child { " + field + " }"))
                .flatMap(body -> Stream.of("{ " + body + " }", "{ ...F } fragment F on Query { " + body + " }",
                        "{ ...F ...F } fragment F on Query { child { ...G } } fragment G on Child { " + body + " }",
                        "query A { a:child { ...F } } mutation B { ...F } fragment F on Query { " + body + " }"));
    }

    @MethodSource("requests")
    @DisplayName("Every field in the parsed selection tree contributes to the read set")
    @ParameterizedTest(name = "{0}")
    void whenFieldsAreHiddenBySpreadsThenEveryOccurrenceIsVisible(String source) {
        val document  = parse(source);
        val fragments = new HashMap<String, SelectionSet>();
        for (val f : document.getDefinitionsOfType(FragmentDefinition.class))
            fragments.put(f.getName(), f.getSelectionSet());
        val reads = new Reads(fragments);
        for (val operation : document.getDefinitionsOfType(OperationDefinition.class))
            reads.collect(operation.getSelectionSet(), new ArrayList<>());
        assertThat((ObjectValue) analyzeQuery(of(source))).containsEntry("fields", ofArray(reads.fields))
                .containsEntry("rootFields", ofArray(reads.roots)).containsEntry("paths", ofArray(reads.paths))
                .containsEntry("fieldCount", of(reads.fields.size()))
                .containsEntry("rootFieldCount", of(reads.roots.size())).containsEntry("aliasCount", of(reads.aliases))
                .containsEntry("depth", of(reads.depth)).containsEntry("introspection", of(reads.introspection));
    }

    private static final class Reads {
        private final Map<String, SelectionSet> fragments;
        private final List<Value>               fields = new ArrayList<>();
        private final List<Value>               roots  = new ArrayList<>();
        private final List<Value>               paths  = new ArrayList<>();
        private int                             aliases;
        private int                             depth;
        private boolean                         introspection;

        Reads(Map<String, SelectionSet> fragments) {
            this.fragments = fragments;
        }

        private void collect(SelectionSet set, List<String> path) {
            for (val selection : set.getSelections()) {
                if (selection instanceof FragmentSpread spread)
                    collect(fragments.get(spread.getName()), path);
                else if (selection instanceof InlineFragment inline)
                    collect(inline.getSelectionSet(), path);
                else if (selection instanceof Field field) {
                    val name = requireNonNull(field.getName());
                    if (path.isEmpty())
                        roots.add(of(name));
                    path.add(name);
                    fields.add(of(name));
                    paths.add(of(String.join(".", path)));
                    if (field.getAlias() != null)
                        aliases++;
                    depth          = Math.max(depth, path.size());
                    introspection |= name.startsWith("__");
                    if (field.getSelectionSet() != null)
                        collect(field.getSelectionSet(), path);
                    path.removeLast();
                }
            }
        }
    }
}
