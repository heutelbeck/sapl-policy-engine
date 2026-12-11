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
package io.sapl.functions.libraries;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("GraphFunctionLibrary")
class GraphFunctionLibraryTests {

    @Test
    void whenClosureIncludesReferencedNodesThenRowsFollowGraphKeysAndFirstReferences() {
        val graph = (ObjectValue) Value.ofJson("""
                {"reader":["guest","archive","auditor"], "auditor":["reader"],
                 "archive":["external","guest"], "unused":[]}
                """);
        val rows  = (ObjectValue) GraphFunctionLibrary.transitiveClosure(graph);
        val sets  = (ObjectValue) GraphFunctionLibrary.transitiveClosureSet(graph);

        assertThat((ArrayValue) rows.get("reader")).containsExactly(Value.of("reader"), Value.of("auditor"),
                Value.of("archive"), Value.of("guest"), Value.of("external"));
        assertThat(rows.get("auditor")).isEqualTo(rows.get("reader"));
        assertThat(((ObjectValue) sets.get("reader")).keySet()).containsExactly("reader", "auditor", "archive", "guest",
                "external");
    }

    @Test
    void whenProjectionFlattensAttributesThenItPreservesGraphAndAttributeOrder() {
        val graph = (ObjectValue) Value.ofJson("""
                {"reader":{"links":["guest","archive","auditor"],"attributes":{"role":["read","read"]}},
                 "auditor":{"links":["reader"],"attributes":{"role":"audit"}},
                 "archive":{"links":["external"],"attributes":{"role":"archive"}}}
                """);
        val rows  = (ObjectValue) GraphFunctionLibrary.transitiveClosureProjection(graph, Value.of("links"),
                Value.of("role"));

        assertThat(rows.keySet()).containsExactly("reader", "auditor", "archive", "guest", "external");
        assertThat((ArrayValue) rows.get("reader")).containsExactly(Value.of("read"), Value.of("read"),
                Value.of("audit"), Value.of("archive"));
    }

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new GraphFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void reachableWhenMultipleRootsIncludingUnknownThenReturnsAllReachableNodes() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "necronomicon":          ["pnakotic-manuscripts"],
                  "pnakotic-manuscripts":  ["rlyeh-text"]
                }
                """);
        val initial = Value.ofArray(Value.of("necronomicon"), Value.of("miskatonic-journal"));

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("necronomicon"), Value.of("pnakotic-manuscripts"),
                Value.of("rlyeh-text"), Value.of("miskatonic-journal"));
    }

    @Test
    void reachablePathsWhenSingleRootThenBuildsShortestPaths() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "azathoth":            ["nyarlathotep", "shub-niggurath"],
                  "nyarlathotep":        ["haunter-of-the-dark"],
                  "haunter-of-the-dark": [],
                  "shub-niggurath":      ["dark-young"]
                }
                """);
        val initial = Value.of("azathoth");

        val result = GraphFunctionLibrary.reachablePaths(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val paths = (ArrayValue) result;
        assertThat(paths).contains(Value.ofArray(Value.of("azathoth")),
                Value.ofArray(Value.of("azathoth"), Value.of("shub-niggurath"), Value.of("dark-young")),
                Value.ofArray(Value.of("azathoth"), Value.of("nyarlathotep"), Value.of("haunter-of-the-dark")));
    }

    @Test
    void reachableWhenGraphHasCyclesThenHandlesWithoutInfiniteLoop() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "necronomicon":             ["book-of-eibon"],
                  "book-of-eibon":            ["necronomicon", "unaussprechlichen-kulten"],
                  "unaussprechlichen-kulten":  []
                }
                """);
        val initial = Value.of("necronomicon");

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("necronomicon"), Value.of("book-of-eibon"),
                Value.of("unaussprechlichen-kulten"));
    }

    @Test
    void reachableWhenNullNeighborThenDoesNotCollideWithNodeNamedNull() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "necronomicon":         ["pnakotic-manuscripts", null],
                  "pnakotic-manuscripts": [],
                  "null":                 ["rlyeh-text"],
                  "rlyeh-text":           []
                }
                """);
        val initial = Value.of("necronomicon");

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOfSatisfying(ArrayValue.class, resultArray -> assertThat(resultArray)
                .containsExactlyInAnyOrder(Value.of("necronomicon"), Value.of("pnakotic-manuscripts")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("emptyInputCases")
    void reachableWhenEmptyInputsThenReturnsExpectedSize(String description, ObjectValue graph, Value initial,
            int expectedSize) {
        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).hasSize(expectedSize));
    }

    private static Stream<Arguments> emptyInputCases() {
        return Stream.of(arguments("empty graph with empty initial", Value.ofJson("""
                { "celaeno-fragments": [] }
                """), Value.EMPTY_ARRAY, 0),
                arguments("empty graph with unknown root", Value.EMPTY_OBJECT,
                        Value.ofArray(Value.of("king-in-yellow")), 1),
                arguments("graph with nodes but empty initial", Value.ofJson("""
                        { "pnakotic-manuscripts": ["rlyeh-text"] }
                        """), Value.EMPTY_ARRAY, 0));
    }

    @Test
    void reachableWhenNumericNodeIdsThenHandlesCorrectly() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "1": ["2", "3"],
                  "2": ["4"],
                  "3": [],
                  "4": []
                }
                """);
        val initial = Value.of("1");

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("1"), Value.of("2"), Value.of("3"), Value.of("4"));
    }

    @Test
    void reachableWhenNumericStartNodeThenSeedsItAndReachesTargets() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "1": ["2", "3"],
                  "2": ["4"],
                  "3": [],
                  "4": []
                }
                """);
        val initial = Value.of(1);

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("1"), Value.of("2"), Value.of("3"), Value.of("4"));
    }

    @Test
    void isReachableWhenNumericStartNodeThenFindsReachableTarget() {
        val graph = (ObjectValue) Value.ofJson("""
                {
                  "1": ["2", "3"],
                  "2": ["4"],
                  "3": [],
                  "4": []
                }
                """);

        val result = GraphFunctionLibrary.isReachable(graph, Value.of(1), Value.of("4"));

        assertThat(result).isEqualTo(Value.TRUE);
    }

    @Test
    void reachableWhenNonArrayAdjacencyValuesThenIgnoresThem() {
        val graph   = ObjectValue.builder().put("de-vermis-mysteriis", Value.ofArray(Value.of("cultes-des-goules")))
                .put("cultes-des-goules", Value.of("corrupted-catalog-entry")).put("book-of-eibon", Value.of(666))
                .put("unaussprechlichen-kulten", Value.TRUE).put("celaeno-fragments", Value.NULL).build();
        val initial = Value.ofArray(Value.of("de-vermis-mysteriis"), Value.of("book-of-eibon"),
                Value.of("unaussprechlichen-kulten"), Value.of("celaeno-fragments"));

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("de-vermis-mysteriis"),
                Value.of("cultes-des-goules"), Value.of("book-of-eibon"), Value.of("unaussprechlichen-kulten"),
                Value.of("celaeno-fragments"));
    }

    @Test
    void reachableWhenDisconnectedComponentsThenOnlyReachesConnectedNodes() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "innsmouth-cult-texts":  ["dagon-liturgy"],
                  "dagon-liturgy":         [],
                  "arkham-lodge-records":   ["yog-sothoth-rituals"],
                  "yog-sothoth-rituals":   []
                }
                """);
        val initial = Value.of("innsmouth-cult-texts");

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("innsmouth-cult-texts"), Value.of("dagon-liturgy"))
                .doesNotContain(Value.of("arkham-lodge-records"), Value.of("yog-sothoth-rituals"));
    }

    @Test
    void reachableWhenSelfLoopsThenHandlesCorrectly() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "de-vermis-mysteriis": ["de-vermis-mysteriis", "cultes-des-goules"],
                  "cultes-des-goules":   []
                }
                """);
        val initial = Value.of("de-vermis-mysteriis");

        val result = GraphFunctionLibrary.reachable(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val resultArray = (ArrayValue) result;
        assertThat(resultArray).containsExactlyInAnyOrder(Value.of("de-vermis-mysteriis"),
                Value.of("cultes-des-goules"));
    }

    @Test
    void reachablePathsWhenMultipleRootsThenBuildsPathsForAll() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "pnakotic-manuscripts":      ["rlyeh-text"],
                  "rlyeh-text":                [],
                  "book-of-eibon":             ["testaments-of-carnamagos"],
                  "testaments-of-carnamagos":  []
                }
                """);
        val initial = Value.ofArray(Value.of("pnakotic-manuscripts"), Value.of("book-of-eibon"));

        val result = GraphFunctionLibrary.reachablePaths(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val paths = (ArrayValue) result;
        assertThat(paths).contains(Value.ofArray(Value.of("pnakotic-manuscripts")),
                Value.ofArray(Value.of("pnakotic-manuscripts"), Value.of("rlyeh-text")),
                Value.ofArray(Value.of("book-of-eibon")),
                Value.ofArray(Value.of("book-of-eibon"), Value.of("testaments-of-carnamagos")));
    }

    @Test
    void reachablePathsWhenCyclesThenReturnsShortestPath() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "miskatonic-library-catalog": ["restricted-section"],
                  "restricted-section":         ["miskatonic-library-catalog", "necronomicon-translation"],
                  "necronomicon-translation":   []
                }
                """);
        val initial = Value.of("miskatonic-library-catalog");

        val result = GraphFunctionLibrary.reachablePaths(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val paths = (ArrayValue) result;
        assertThat(paths).contains(Value.ofArray(Value.of("miskatonic-library-catalog")),
                Value.ofArray(Value.of("miskatonic-library-catalog"), Value.of("restricted-section")),
                Value.ofArray(Value.of("miskatonic-library-catalog"), Value.of("restricted-section"),
                        Value.of("necronomicon-translation")));
    }

    @Test
    void reachablePathsWhenNonArrayAdjacenciesThenIgnoresThem() {
        val graph   = (ObjectValue) Value.ofJson("""
                {
                  "r-lyeh-text":       ["sussex-manuscript"],
                  "sussex-manuscript": "damaged-catalog-entry"
                }
                """);
        val initial = Value.of("r-lyeh-text");

        val result = GraphFunctionLibrary.reachablePaths(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class);
        val paths = (ArrayValue) result;
        assertThat(paths).containsExactlyInAnyOrder(Value.ofArray(Value.of("r-lyeh-text")),
                Value.ofArray(Value.of("r-lyeh-text"), Value.of("sussex-manuscript")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("emptyPathInputCases")
    void reachablePathsWhenEmptyInputsThenReturnsExpectedPaths(String description, ObjectValue graph, Value initial,
            int expectedPaths) {
        val result = GraphFunctionLibrary.reachablePaths(graph, initial);

        assertThat(result).isInstanceOf(ArrayValue.class)
                .satisfies(actual -> assertThat((ArrayValue) actual).hasSize(expectedPaths));
    }

    private static Stream<Arguments> emptyPathInputCases() {
        return Stream.of(arguments("empty initial array", Value.ofJson("""
                { "sign-of-koth": [] }
                """), Value.EMPTY_ARRAY, 0), arguments("unknown root in empty graph", Value.EMPTY_OBJECT,
                Value.ofArray(Value.of("nyarlathotep-testament")), 1));
    }

    @Test
    @DisplayName("transitiveClosure precomputes reachable sets for all nodes")
    void transitiveClosureWhenLinearChainThenEachNodeMapsToAllDescendants() {
        val graph = (ObjectValue) Value.ofJson("""
                {
                  "elder-god":     ["great-old-one"],
                  "great-old-one": ["outer-god"],
                  "outer-god":     []
                }
                """);

        val closure = (ObjectValue) GraphFunctionLibrary.transitiveClosure(graph);

        assertThat(closure).satisfies(
                actual -> assertThat((ArrayValue) actual.get("elder-god")).containsExactlyInAnyOrder(
                        Value.of("elder-god"), Value.of("great-old-one"), Value.of("outer-god")),
                actual -> assertThat((ArrayValue) actual.get("great-old-one"))
                        .containsExactlyInAnyOrder(Value.of("great-old-one"), Value.of("outer-god")),
                actual -> assertThat((ArrayValue) actual.get("outer-god"))
                        .containsExactlyInAnyOrder(Value.of("outer-god")));
    }

    @Test
    @DisplayName("transitiveClosure handles cycles without infinite loop")
    void transitiveClosureWhenCycleThenAllNodesReachEachOther() {
        val graph = (ObjectValue) Value.ofJson("""
                {
                  "yog-sothoth": ["azathoth"],
                  "azathoth":    ["yog-sothoth"]
                }
                """);

        val closure = (ObjectValue) GraphFunctionLibrary.transitiveClosure(graph);

        assertThat(closure).satisfies(
                actual -> assertThat((ArrayValue) actual.get("yog-sothoth"))
                        .containsExactlyInAnyOrder(Value.of("yog-sothoth"), Value.of("azathoth")),
                actual -> assertThat((ArrayValue) actual.get("azathoth"))
                        .containsExactlyInAnyOrder(Value.of("azathoth"), Value.of("yog-sothoth")));
    }

    @Test
    @DisplayName("transitiveClosure on empty graph returns empty object")
    void transitiveClosureWhenEmptyGraphThenEmptyResult() {
        assertThat(GraphFunctionLibrary.transitiveClosure(Value.EMPTY_OBJECT)).isEqualTo(Value.EMPTY_OBJECT);
    }

    @Test
    @DisplayName("transitiveClosure enables O(1) role hierarchy lookup")
    void transitiveClosureWhenUsedForRoleLookupThenCorrect() {
        val hierarchy = (ObjectValue) Value.ofJson("""
                {
                  "admin":   ["manager"],
                  "manager": ["viewer"],
                  "viewer":  []
                }
                """);

        val closure    = (ObjectValue) GraphFunctionLibrary.transitiveClosure(hierarchy);
        val adminRoles = (ArrayValue) closure.get("admin");

        assertThat(adminRoles).contains(Value.of("admin"), Value.of("manager"), Value.of("viewer"))
                .satisfies(actual -> assertThat(actual.contains(Value.of("viewer"))).isTrue());
    }

    @Test
    @DisplayName("transitiveClosureSet returns object-valued reachable sets for O(1) lookup")
    void transitiveClosureSetWhenLinearChainThenKeysAreReachableNodes() {
        val graph = (ObjectValue) Value.ofJson("""
                {
                  "admin":   ["manager"],
                  "manager": ["viewer"],
                  "viewer":  []
                }
                """);

        val closure  = (ObjectValue) GraphFunctionLibrary.transitiveClosureSet(graph);
        val adminSet = (ObjectValue) closure.get("admin");

        assertThat(adminSet).satisfies(actual -> assertThat(actual.get("admin")).isEqualTo(Value.TRUE),
                actual -> assertThat(actual.get("manager")).isEqualTo(Value.TRUE),
                actual -> assertThat(actual.get("viewer")).isEqualTo(Value.TRUE),
                actual -> assertThat(actual.get("nonexistent")).isNull());
    }

    @Test
    @DisplayName("transitiveClosureSet on empty graph returns empty object")
    void transitiveClosureSetWhenEmptyThenEmpty() {
        assertThat(GraphFunctionLibrary.transitiveClosureSet(Value.EMPTY_OBJECT)).isEqualTo(Value.EMPTY_OBJECT);
    }

    private static ObjectValue entityGraph() {
        return (ObjectValue) Value.ofJson("""
                {
                  "elder-thing": {
                    "servants": ["shoggoth"],
                    "attributes": { "type": "Ancient", "powers": ["telepathy", "architecture"] }
                  },
                  "shoggoth": {
                    "servants": [],
                    "attributes": { "type": "Servitor", "powers": ["shapeshifting"] }
                  }
                }
                """);
    }

    @Test
    @DisplayName("transitiveClosure with edge key follows named edge field")
    void transitiveClosureWithEdgeKeyWhenEntityGraphThenFollowsNamedEdges() {
        val closure = (ObjectValue) GraphFunctionLibrary.transitiveClosure(entityGraph(), Value.of("servants"));

        assertThat(closure).satisfies(
                actual -> assertThat((ArrayValue) actual.get("elder-thing"))
                        .containsExactlyInAnyOrder(Value.of("elder-thing"), Value.of("shoggoth")),
                actual -> assertThat((ArrayValue) actual.get("shoggoth"))
                        .containsExactlyInAnyOrder(Value.of("shoggoth")));
    }

    @Test
    @DisplayName("transitiveClosureSet with edge key returns object-keyed sets")
    void transitiveClosureSetWithEdgeKeyWhenEntityGraphThenObjectKeys() {
        val closure  = (ObjectValue) GraphFunctionLibrary.transitiveClosureSet(entityGraph(), Value.of("servants"));
        val elderSet = (ObjectValue) closure.get("elder-thing");

        assertThat(elderSet).satisfies(actual -> assertThat(actual.get("elder-thing")).isEqualTo(Value.TRUE),
                actual -> assertThat(actual.get("shoggoth")).isEqualTo(Value.TRUE));
    }

    @Test
    @DisplayName("transitiveClosureProjection collects attributes from reached nodes")
    void transitiveClosureProjectionWhenEntityGraphThenCollectsAttributes() {
        val projection = (ObjectValue) GraphFunctionLibrary.transitiveClosureProjection(entityGraph(),
                Value.of("servants"), Value.of("powers"));

        assertThat(projection).satisfies(
                actual -> assertThat((ArrayValue) actual.get("elder-thing")).containsExactlyInAnyOrder(
                        Value.of("telepathy"), Value.of("architecture"), Value.of("shapeshifting")),
                actual -> assertThat((ArrayValue) actual.get("shoggoth"))
                        .containsExactlyInAnyOrder(Value.of("shapeshifting")));
    }

    @Test
    @DisplayName("transitiveClosureProjection with Cedar-style RBAC hierarchy")
    void transitiveClosureProjectionWhenRbacHierarchyThenCollectsPermissions() {
        val roles = (ObjectValue) Value.ofJson("""
                {
                  "admin":   { "children": ["manager"], "attributes": { "permissions": ["approve", "delete"] } },
                  "manager": { "children": ["viewer"],  "attributes": { "permissions": ["write"] } },
                  "viewer":  { "children": [],          "attributes": { "permissions": ["read"] } }
                }
                """);

        val perms = (ObjectValue) GraphFunctionLibrary.transitiveClosureProjection(roles, Value.of("children"),
                Value.of("permissions"));

        assertThat(perms).satisfies(
                actual -> assertThat((ArrayValue) actual.get("admin")).containsExactlyInAnyOrder(Value.of("approve"),
                        Value.of("delete"), Value.of("write"), Value.of("read")),
                actual -> assertThat((ArrayValue) actual.get("manager")).containsExactlyInAnyOrder(Value.of("write"),
                        Value.of("read")),
                actual -> assertThat((ArrayValue) actual.get("viewer")).containsExactlyInAnyOrder(Value.of("read")));
    }

    @Test
    @DisplayName("transitiveClosureProjection caps flattened projected values")
    void transitiveClosureProjectionWhenProjectedValuesExceedMaximumThenError() {
        val permissions = ArrayValue.builder();
        val permission  = Value.of("read");
        for (var i = 0; i <= 1_000_000; i++) {
            permissions.add(permission);
        }
        val graph = ObjectValue.builder()
                .put("role",
                        ObjectValue.builder().put("children", Value.EMPTY_ARRAY)
                                .put("attributes",
                                        ObjectValue.builder().put("permissions", permissions.build()).build())
                                .build())
                .build();

        val result = GraphFunctionLibrary.transitiveClosureProjection(graph, Value.of("children"),
                Value.of("permissions"));

        assertThat(result).isEqualTo(Value.error(GraphFunctionLibrary.ERROR_PROJECTION_TOO_LARGE, 1_000_000));
    }

    @Test
    @DisplayName("playground hierarchical RBAC example: closure + multi-root reachable")
    void playgroundHierarchicalRbacExampleWithTransitiveClosure() {
        val rolesHierarchy = (ObjectValue) Value.ofJson("""
                {
                  "cso":                       ["security-manager", "it-operations-manager", "compliance-manager"],
                  "security-manager":          ["secops-analyst", "threat-hunter"],
                  "it-operations-manager":     ["site-reliability-engineer", "platform-admin"],
                  "compliance-manager":        ["internal-auditor", "risk-analyst"]
                }
                """);

        val closure        = (ObjectValue) GraphFunctionLibrary.transitiveClosure(rolesHierarchy);
        val subjectRoles   = Value.ofArray(Value.of("cso"), Value.of("market-analyst"));
        val effectiveRoles = (ArrayValue) GraphFunctionLibrary.reachable(closure, subjectRoles);

        assertThat(effectiveRoles).containsExactlyInAnyOrder(Value.of("cso"), Value.of("market-analyst"),
                Value.of("security-manager"), Value.of("it-operations-manager"), Value.of("compliance-manager"),
                Value.of("secops-analyst"), Value.of("threat-hunter"), Value.of("site-reliability-engineer"),
                Value.of("platform-admin"), Value.of("internal-auditor"), Value.of("risk-analyst"));
    }

    @Test
    @DisplayName("reachable on transitiveClosure with multiple roots returns union")
    void reachableOnClosureWhenMultipleRootsThenUnion() {
        val graph = (ObjectValue) Value.ofJson("""
                {
                  "cso":              ["security-manager"],
                  "security-manager": ["analyst"],
                  "analyst":          [],
                  "market-analyst":   []
                }
                """);

        val closure = (ObjectValue) GraphFunctionLibrary.transitiveClosure(graph);
        val roots   = Value.ofArray(Value.of("cso"), Value.of("market-analyst"));
        val result  = (ArrayValue) GraphFunctionLibrary.reachable(closure, roots);

        assertThat(result).containsExactlyInAnyOrder(Value.of("cso"), Value.of("security-manager"), Value.of("analyst"),
                Value.of("market-analyst"));
    }

    @Test
    @DisplayName("transitiveClosure handles a deep graph without stack overflow")
    void transitiveClosureWhenDeepChainThenNoStackOverflow() throws InterruptedException {
        val depth = 1000;
        val json  = new StringBuilder("{");
        for (var i = 0; i < depth; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("\"n").append(i).append("\":[");
            if (i < depth - 1) {
                json.append("\"n").append(i + 1).append('"');
            }
            json.append(']');
        }
        json.append('}');
        val graph = (ObjectValue) Value.ofJson(json.toString());

        val error  = new AtomicReference<Throwable>();
        val result = new AtomicReference<Value>();
        val worker = new Thread(null, () -> {
                       try {
                           result.set(GraphFunctionLibrary.transitiveClosure(graph));
                       } catch (Throwable t) {
                           error.set(t);
                       }
                   }, "graph-deep-closure", 128 * 1024);
        worker.start();
        worker.join();

        val closure = (ObjectValue) result.get();
        assertThat(error.get()).isNull();
        assertThat((ArrayValue) closure.get("n0")).hasSize(depth);
    }

    @Test
    void isReachableWhenPathExistsThenTrue() {
        val graph = (ObjectValue) Value.ofJson("""
                { "a": ["b"], "b": ["c"], "c": [] }
                """);

        assertThat(GraphFunctionLibrary.isReachable(graph, Value.of("a"), Value.of("c"))).isEqualTo(Value.TRUE);
    }

    @Test
    void isReachableWhenNoPathThenFalse() {
        val graph = (ObjectValue) Value.ofJson("""
                { "a": ["b"], "b": ["c"], "c": [] }
                """);

        assertThat(GraphFunctionLibrary.isReachable(graph, Value.of("c"), Value.of("a"))).isEqualTo(Value.FALSE);
    }

    @Test
    void isReachableWhenSourceEqualsTargetThenTrue() {
        val graph = (ObjectValue) Value.ofJson("""
                { "a": ["b"], "b": [] }
                """);

        assertThat(GraphFunctionLibrary.isReachable(graph, Value.of("a"), Value.of("a"))).isEqualTo(Value.TRUE);
    }

    @Test
    void transitiveClosureWhenOutputExceedsMaximumThenError() {
        val nodes   = 1500;
        val builder = ObjectValue.builder();
        for (var i = 0; i < nodes; i++) {
            builder.put("n" + i, i < nodes - 1 ? Value.ofArray(Value.of("n" + (i + 1))) : Value.EMPTY_ARRAY);
        }
        val result = GraphFunctionLibrary.transitiveClosure(builder.build());

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    @DisplayName("reachablePaths caps total emitted path steps to bound memory on untrusted graphs")
    void reachablePathsWhenEmittedStepsExceedMaximumThenError() {
        val nodes   = 1500;
        val builder = ObjectValue.builder();
        for (var i = 0; i < nodes; i++) {
            builder.put("n" + i, i < nodes - 1 ? Value.ofArray(Value.of("n" + (i + 1))) : Value.EMPTY_ARRAY);
        }
        val result = GraphFunctionLibrary.reachablePaths(builder.build(), Value.of("n0"));

        assertThat(result).isEqualTo(
                Value.error(GraphFunctionLibrary.ERROR_PATHS_TOO_LARGE, GraphFunctionLibrary.MAX_CLOSURE_ENTRIES));
    }
}
