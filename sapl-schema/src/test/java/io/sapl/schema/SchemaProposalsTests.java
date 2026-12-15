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
package io.sapl.schema;

import static io.sapl.schema.Kind.BOOLEAN;
import static io.sapl.schema.Kind.NULL;
import static io.sapl.schema.Kind.NUMBER;
import static io.sapl.schema.Kind.OBJECT;
import static io.sapl.schema.Kind.STRING;
import static io.sapl.schema.SchemaTestSupport.assertProposalPaths;
import static io.sapl.schema.SchemaTestSupport.compile;
import static java.util.function.Function.identity;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("Proposals of paths")
class SchemaProposalsTests {
    private static final String TAGGED_UNION_WITH_FIELD_OF_ONE_MEMBER = "{'type':'object','oneOf':["
            + "{'type':'object','required':['k'],'properties':{'k':{'const':0},'c':{'type':'number'}}},"
            + "{'type':'object','required':['k'],'properties':{'k':{'const':1}}%s}]}";

    private static final String TAGGED_UNION_WITH_PAYLOAD = "{'oneOf':["
            + "{'type':'object','required':['k'],'properties':{'k':{'const':0},"
            + "'payload':{'type':'object','properties':{'x':{'type':'object','properties':{'y':{'type':'number'}}}}}}},"
            + "{'type':'object','required':['k'],'properties':{'k':{'const':1}%s}}]}";

    // The README promises the first 100 proposals without a number of proposals.
    private static final int    DOCUMENTED_MAX_PROPOSALS = 100;
    private static final String TUPLE_OF_TWO_OBJECTS     = "{'type':'array','prefixItems':[{'type':'object','properties':{'first':true}},{'type':'object','properties':{'second':true}}]%s}";

    static Stream<Arguments> schemasWithPaths() {
        return Stream.of(arguments("No path is listed at zero levels", "{'type':'array'}", 0, List.of()),
                arguments("An array without items has the path of its elements", "{'type':'array'}", 1, List.of("v[]")),
                arguments(
                        "The fields below a field come in schema order where a reference is written before properties",
                        """
                                {'$ref':'#/$defs/d','type':'object','properties':{'x':{'type':'object','properties':{'b':true}}},
                                 '$defs':{'d':{'type':'object','properties':{'x':{'type':'object','properties':{'a':true}}}}}}
                                """,
                        2, List.of("v.x", "v.x.a", "v.x.b")),
                arguments("The fields below a field come in schema order where allOf is written before properties", """
                        {'allOf':[{'type':'object','properties':{'x':{'type':'object','properties':{'a':true}}}}],
                         'type':'object','properties':{'x':{'type':'object','properties':{'b':true}}}}
                        """, 2, List.of("v.x", "v.x.a", "v.x.b")),
                arguments(
                        "The fields below a field come in schema order where properties is written before a reference",
                        """
                                {'type':'object','properties':{'x':{'type':'object','properties':{'b':true}}},'$ref':'#/$defs/d',
                                 '$defs':{'d':{'type':'object','properties':{'x':{'type':'object','properties':{'a':true}}}}}}
                                """,
                        2, List.of("v.x", "v.x.b", "v.x.a")),
                arguments("additionalProperties names no field",
                        "{'type':'object','additionalProperties':{'type':'object','properties':{'x':true}}}", 4,
                        List.of()),
                arguments("A required name has the paths that additionalProperties of another schema of allOf lists",
                        """
                                {'allOf':[{'type':'object','required':['address']},
                                {'type':'object','additionalProperties':{'type':'object','properties':{'zip':{'type':'string'}}}}]}
                                """,
                        2, List.of("v.address", "v.address.zip")),
                arguments("Fields are listed in schema order", "{'type':'object','properties':{'z':true,'a':false}}", 1,
                        List.of("v.z", "v.a")),
                arguments("A reference adds no level", "{'$defs':{'x':{'type':'array'}},'$ref':'#/$defs/x'}", 1,
                        List.of("v[]")),
                arguments("The paths of the schemas of allOf stand in the place of the keyword", """
                        {'type':'object','properties':{'a':true},
                        'allOf':[{'type':'object','properties':{'b':true}},{'$ref':'#/$defs/c'}],
                        '$defs':{'c':{'type':'object','properties':{'c':true}}}}
                        """, 1, List.of("v.a", "v.b", "v.c")),
                arguments("The paths of the schemas of allOf come first if the keyword is written first",
                        "{'allOf':[{'type':'object','properties':{'b':true}}],'type':'object','properties':{'a':true}}",
                        1, List.of("v.b", "v.a")),
                arguments("A path that two schemas of allOf lead to is listed once", """
                        {'allOf':[{'type':'object','properties':{'x':true}},
                        {'type':'object','properties':{'x':true,'y':true}}]}
                        """, 1, List.of("v.x", "v.y")),
                arguments("A schema that allOf names twice lists its paths once", """
                        {'allOf':[{'$ref':'#/$defs/a'},{'allOf':[{'$ref':'#/$defs/a'}]}],
                        '$defs':{'a':{'type':'object','properties':{'x':true}}}}
                        """, 1, List.of("v.x")),
                arguments("A required name that properties does not list has a path",
                        "{'type':'object','required':['id']}", 1, List.of("v.id")),
                arguments("The path of a required name stands in the place of required",
                        "{'type':'object','required':['b','a'],'properties':{'a':true,'c':true}}", 1,
                        List.of("v.b", "v.a", "v.c")),
                arguments("The path of a required name leads on into additionalProperties", """
                        {'type':'object','required':['address'],
                        'additionalProperties':{'type':'object','properties':{'street':true}}}
                        """, 2, List.of("v.address", "v.address.street")),
                arguments("A required name of a referenced schema has its path in the place of the reference", """
                        {'type':'object','properties':{'id':true},'$ref':'#/$defs/base',
                        '$defs':{'base':{'type':'object','required':['id','name']}}}
                        """, 1, List.of("v.id", "v.name")),
                arguments("A required name before a reference has its path before those of the referenced schema", """
                        {'type':'object','required':['a','b'],'$ref':'#/$defs/base','properties':{'a':true,'z':true},
                        '$defs':{'base':{'type':'object','properties':{'m':true}}}}
                        """, 1, List.of("v.a", "v.b", "v.m", "v.z")),
                arguments("A required name that properties lists later has its path in the place of required",
                        "{'type':'object','required':['b','a'],'properties':{'a':true,'c':true,'b':true}}", 1,
                        List.of("v.b", "v.a", "v.c")),
                arguments("A path that is reached again with more levels left is taken further", """
                        {'type':'object','properties':{'a':{'type':'object','properties':{'b':{'$ref':'#/$defs/d'}}},
                         'a.b':{'$ref':'#/$defs/d'}},
                         '$defs':{'d':{'type':'object','properties':{'c':{'type':'object','properties':{'e':true}}}}}}
                        """, 3, List.of("v.a", "v.a.b", "v.a.b.c", "v.a.b.c.e")),
                arguments("A schema that two members name for the same field is listed once",
                        """
                                {'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'const':0},'x':{'$ref':'#/$defs/d'}}},
                                {'type':'object','required':['k'],'properties':{'k':{'const':1},'x':{'$ref':'#/$defs/d'}}}],
                                 '$defs':{'d':{'type':'object','properties':{'y':true}}}}
                                """,
                        2, List.of("v.k", "v.x", "v.x.y")),
                arguments("A member that several unions of a schema name is listed once", """
                        {'allOf':[{'anyOf':[{'$ref':'#/$defs/m'}]},{'anyOf':[{'$ref':'#/$defs/m'}]}],
                         '$defs':{'m':{'type':'object','properties':{'x':true}}}}
                        """, 1, List.of("v.x")),
                arguments("A field that refers to its own schema ends at the requested levels",
                        "{'type':'object','properties':{'x':{'$ref':'#'}}}", 3, List.of("v.x", "v.x.x", "v.x.x.x")),
                arguments("An element that refers to its own schema ends at the requested levels",
                        "{'type':'array','items':{'$ref':'#'}}", 2, List.of("v[]", "v[][]")),
                arguments("A type that names object and array has fields and elements",
                        "{'type':['null','object','array'],'properties':{'a':true}}", 1, List.of("v.a", "v[]")),
                arguments("Prefix elements and remaining elements share one path",
                        """
                                {'type':'array','prefixItems':[{'type':'object','properties':{'z':true}},{'type':'object','properties':{'z':true,'x':true}}],
                                'items':{'type':'object','properties':{'a':true}}}
                                """,
                        2, List.of("v[]", "v[].z", "v[].x", "v[].a")),
                arguments("A path that several members of a union have is listed where it first occurs", """
                        {'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'const':0},'x':true}},
                        {'type':'object','required':['k'],'properties':{'k':{'const':1},'y':true}},{'type':'array'}]}
                        """, 2, List.of("v.k", "v.x", "v.y", "v[]")),
                arguments("The paths of a referenced schema stand in the place of the reference", """
                        {'$ref':'#/$defs/base','type':'object','properties':{'own':true},
                         '$defs':{'base':{'type':'object','properties':{'inherited':true}}}}
                        """, 1, List.of("v.inherited", "v.own")),
                arguments("A field name with a dot and a nested field with the same text are one path", """
                        {'type':'object','properties':{'a.b':true,'a':{'type':'object','properties':{'b':true}}}}
                        """, 2, List.of("v.a.b", "v.a")),
                arguments("A definition that two fields reference is listed below both",
                        """
                                {'type':'object','properties':{'a':{'$ref':'#/$defs/list'},'b':{'$ref':'#/$defs/list'}},'$defs':{'list':{'type':'array'}}}
                                """,
                        2, List.of("v.a", "v.a[]", "v.b", "v.b[]")),
                arguments("An array that maxItems keeps empty has no element", "{'type':'array','maxItems':0}", 1,
                        List.of()),
                arguments("A tuple that maxItems keeps empty has no element",
                        TUPLE_OF_TWO_OBJECTS.formatted(",'maxItems':0"), 2, List.of()),
                arguments("A prefix element at or beyond maxItems is not listed",
                        TUPLE_OF_TWO_OBJECTS.formatted(",'maxItems':1"), 2, List.of("v[]", "v[].first")),
                arguments("Without maxItems every prefix element is listed", TUPLE_OF_TWO_OBJECTS.formatted(""), 2,
                        List.of("v[]", "v[].first", "v[].second")),
                arguments(
                        "A prefix element at or beyond maxItems is not listed where another schema of allOf allows every element",
                        TUPLE_OF_TWO_OBJECTS.formatted(",'maxItems':1,'allOf':[{'type':'array'}]"), 2,
                        List.of("v[]", "v[].first")),
                arguments("An array that maxItems of another schema of allOf keeps empty has no element",
                        "{'allOf':[{'type':'array','maxItems':0},{'type':'array','items':{'type':'number'}}]}", 1,
                        List.of()),
                arguments("An array that maxItems keeps empty has no element that a member of its union names",
                        "{'type':'array','maxItems':0,'anyOf':[{'type':'array','items':{'type':'number'}}]}", 1,
                        List.of()),
                arguments("A prefix element at or beyond maxItems of a member is not listed",
                        "{'anyOf':[%s]}"
                                .formatted(TUPLE_OF_TWO_OBJECTS.formatted(",'maxItems':1,'allOf':[{'type':'array'}]")),
                        2, List.of("v[]", "v[].first")),
                arguments("The elements come in the order of their positions where items is written before prefixItems",
                        """
                                {'type':'array','items':{'type':'object','properties':{'rest':true}},
                                 'prefixItems':[{'type':'object','properties':{'first':true}},{'type':'object','properties':{'second':true}}]}
                                """,
                        2, List.of("v[]", "v[].first", "v[].second", "v[].rest")),
                arguments(
                        "A required name that only additionalProperties of a member allows has the paths the member lists below it",
                        """
                                {'type':'object','required':['a'],
                                 'anyOf':[{'type':'object','additionalProperties':{'type':'object','properties':{'b':{'type':'number'}}}}]}
                                """,
                        2, List.of("v.a", "v.a.b")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemasWithPaths")
    @DisplayName("The paths of a schema are listed in schema order down to the requested levels")
    void listsPaths(String requirement, String schema, int maxPathDepthLevels, List<String> expectedPaths) {
        assertProposalPaths(compile(schema), "v", maxPathDepthLevels, expectedPaths.toArray(String[]::new));
    }

    static Stream<Arguments> schemasWithOnePath() {
        return Stream.of(
                arguments("A tuple without items allows every kind behind its prefix elements",
                        "{'type':'array','prefixItems':[{'type':'integer'}]}", "[]", Set.of(Kind.values()), null),
                arguments("An array member of a union that names no element allows every kind of element",
                        "{'oneOf':[{'type':'array'},{'type':'null'}]}", "[]", Set.of(Kind.values()), null),
                arguments("A schema and the schema it refers to constrain the same field together", """
                        {'type':'object','properties':{'id':{'type':['number','null']}},
                        '$ref':'#/$defs/base','$defs':{'base':{'type':'object','properties':{'id':{'type':'integer'}}}}}
                        """, ".id", Set.of(NUMBER), null),
                arguments("A schema and the schema it refers to constrain the same elements together", """
                        {'type':'array','items':true,
                        '$ref':'#/$defs/base','$defs':{'base':{'type':'array','items':{'type':'number'}}}}
                        """, "[]", Set.of(NUMBER), null),
                arguments("A schema without items takes the kinds of its elements from the schema it refers to",
                        """
                                {'type':'array','$ref':'#/$defs/base','$defs':{'base':{'type':'array','items':{'type':'number'}}}}
                                """,
                        "[]", Set.of(NUMBER), null),
                arguments(
                        "The own description of a field goes before that of the schema it refers to, also for a required name",
                        """
                                {'type':'object','required':['a'],'properties':{'a':{'$ref':'#/$defs/x','description':'Here'}},
                                 '$defs':{'x':{'type':'number','description':'There'}}}
                                """,
                        ".a", Set.of(NUMBER), "Here"),
                arguments("Elements that the only member of a union does not allow have no kind",
                        "{'type':'array','items':{'type':'number'},'anyOf':[{'type':'array','maxItems':0}]}", "[]",
                        Set.of(), null),
                arguments("maxItems of one schema of allOf ends the elements that another schema leaves open",
                        "{'allOf':[{'type':'array'},{'type':'array','maxItems':1,'prefixItems':[{'type':'number'},{'type':'string'}]}]}",
                        "[]", Set.of(NUMBER), null),
                arguments(
                        "maxItems beside prefixItems ends the elements where another schema of allOf allows every element",
                        TUPLE_OF_TWO_OBJECTS.formatted(",'maxItems':1,'allOf':[{'type':'array'}]"), "[]",
                        Set.of(OBJECT), null),
                arguments("A tuple that maxItems ends behind its prefix elements allows only their kinds",
                        "{'type':'array','prefixItems':[{'type':'null'},{'type':'boolean'}],'maxItems':2}", "[]",
                        Set.of(NULL, BOOLEAN), null),
                arguments("A prefix element at or beyond maxItems adds no kind",
                        "{'type':'array','prefixItems':[{'type':'null'},{'type':'boolean'}],'maxItems':1}", "[]",
                        Set.of(NULL), null),
                arguments("A prefix element is constrained by its position and by the items of the schema referred to",
                        """
                                {'type':'array','prefixItems':[{'type':['null','string']}],
                                '$ref':'#/$defs/base','$defs':{'base':{'type':'array','items':{'type':['string','number']}}}}
                                """,
                        "[]", Set.of(STRING, NUMBER), null),
                arguments("The schemas of allOf constrain the same field together", """
                        {'allOf':[{'type':'object','properties':{'x':{'type':['number','string']}}},
                        {'type':'object','properties':{'x':{'type':['number','null']}}}]}
                        """, ".x", Set.of(NUMBER), null),
                arguments("additionalProperties of one schema of allOf constrains a field that another one lists", """
                        {'allOf':[{'type':'object','properties':{'x':true}},
                        {'type':'object','additionalProperties':{'type':'string'}}]}
                        """, ".x", Set.of(STRING), null),
                arguments("The schemas of allOf constrain the same elements together", """
                        {'allOf':[{'type':'array','items':{'type':['number','string']}},
                        {'type':'array','items':{'type':'number'}}]}
                        """, "[]", Set.of(NUMBER), null),
                arguments("A required name that properties does not list takes what additionalProperties says",
                        "{'type':'object','required':['id'],'additionalProperties':{'type':'string','description':'Any'}}",
                        ".id", Set.of(STRING), "Any"),
                arguments("A required name takes the description of additionalProperties of another schema of allOf",
                        """
                                {'allOf':[{'type':'object','required':['address']},
                                {'type':'object','additionalProperties':{'type':'object','description':'Postal'}}]}
                                """, ".address", Set.of(OBJECT), "Postal"),
                arguments("A union inside the only member of a union constrains a field", """
                        {'anyOf':[{'oneOf':[{'type':'object','properties':{'x':{'type':'string'}}}]}]}
                        """, ".x", Set.of(STRING), null),
                arguments("A union inside the only member of a union constrains the elements",
                        "{'anyOf':[{'anyOf':[{'type':'array','items':{'type':'boolean'}}]}]}", "[]", Set.of(BOOLEAN),
                        null),
                arguments("Two schemas of allOf inside a member constrain the same field together", """
                        {'anyOf':[{'allOf':[{'type':'object','properties':{'x':{'type':['number','string']}}},
                        {'type':'object','properties':{'x':{'type':'number'}}}]}]}
                        """, ".x", Set.of(NUMBER), null),
                arguments("Two schemas of allOf that refer to the same schema for a field name it once", """
                        {'allOf':[{'type':'object','properties':{'x':{'$ref':'#/$defs/d'}}},
                        {'type':'object','properties':{'x':{'$ref':'#/$defs/d'}}}],
                         '$defs':{'d':{'type':'number','description':'Details'}}}
                        """, ".x", Set.of(NUMBER), "Details"),
                arguments("Two tuples of allOf constrain the same prefix element together", """
                        {'allOf':[{'type':'array','prefixItems':[{'type':['number','string']}],'maxItems':1},
                        {'type':'array','prefixItems':[{'type':'number'}],'maxItems':1}]}
                        """, "[]", Set.of(NUMBER), null),
                arguments("A union without a member for objects says nothing about a field",
                        "{'type':'object','properties':{'x':{'type':'number'}},'anyOf':[{'type':'string'},{'type':'null'}]}",
                        ".x", Set.of(NUMBER), null),
                arguments("A member of a union gives its description to a path that has none",
                        "{'type':'object','properties':{'x':{'anyOf':[{'type':'string','description':'Details'}]}}}",
                        ".x", Set.of(STRING), "Details"),
                arguments("A schema of allOf gives its description to a path that has none",
                        "{'type':'object','properties':{'x':{'allOf':[{'type':'string','description':'Details'}]}}}",
                        ".x", Set.of(STRING), "Details"),
                arguments("The members of a union constrain a field that only the schema holding the union lists", """
                        {'type':'object','properties':{'x':true},
                        'anyOf':[{'type':'object','properties':{'x':{'type':'number'}}}]}
                        """, ".x", Set.of(NUMBER), null),
                arguments("additionalProperties of a member constrains a field of the schema that holds the union", """
                        {'type':'object','properties':{'x':true},
                        'anyOf':[{'type':'object','additionalProperties':{'type':'string'}}]}
                        """, ".x", Set.of(STRING), null),
                arguments("A member that allows no object says nothing about a field", """
                        {'type':['object','null'],'properties':{'x':true},
                        'oneOf':[{'type':'null'},{'type':'object','properties':{'x':{'type':'number'}}}]}
                        """, ".x", Set.of(NUMBER), null),
                arguments("The members of a union constrain the elements of the schema that holds the union",
                        "{'type':'array','items':true,'anyOf':[{'type':'array','items':{'type':'number'}}]}", "[]",
                        Set.of(NUMBER), null),
                arguments("The schema that holds a union constrains the fields of its members too", """
                        {'type':'object','properties':{'x':{'type':'number'}},
                        'anyOf':[{'type':'object','properties':{'x':{'type':['number','string']}}}]}
                        """, ".x", Set.of(NUMBER), null),
                arguments("additionalProperties of a schema that does not list the field constrains the field",
                        """
                                {'type':'object','properties':{'x':true},
                                '$ref':'#/$defs/base','$defs':{'base':{'type':'object','additionalProperties':{'type':'string'}}}}
                                """,
                        ".x", Set.of(STRING), null),
                arguments("additionalProperties of a schema that lists the field does not constrain the field",
                        "{'type':'object','properties':{'x':{'type':'number'}},'additionalProperties':{'type':'string'}}",
                        ".x", Set.of(NUMBER), null),
                arguments("A reference takes the description and the kinds of the schema it names", """
                        {'type':'object','properties':{'x':{'$ref':'#/$defs/u'}},
                         '$defs':{'u':{'anyOf':[{'type':'integer'},{'enum':['a',null]}],'description':'Details'}}}
                        """, ".x", Set.of(NUMBER, STRING, NULL), "Details"),
                arguments("A path that two schemas lead to merges their kinds and keeps the first description",
                        """
                                {'type':'array','prefixItems':[{'description':'First','type':'integer'}],'items':{'description':'Other','type':'string'}}
                                """,
                        "[]", Set.of(NUMBER, STRING), "First"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemasWithOnePath")
    @DisplayName("A proposal lists the kinds that the schemas for its path allow and their first description")
    void describesPath(String requirement, String schema, String expectedPath, Set<Kind> expectedKinds,
            String expectedDescription) {
        assertThat(compile(schema).proposals("", 1).entries()).singleElement()
                .extracting(Proposal::path, Proposal::kinds, Proposal::description)
                .containsExactly(expectedPath, expectedKinds, expectedDescription);
    }

    static Stream<Arguments> schemasWithPathBelowOtherPaths() {
        return Stream.of(arguments(
                "A member that two schemas with different additionalProperties name allows what either of them allows",
                """
                        {'type':'array','prefixItems':[
                          {'$ref':'#/$defs/u','type':'object','additionalProperties':{'type':'string'}},
                          {'$ref':'#/$defs/u','type':'object','additionalProperties':{'type':'number'}}],
                         'items':false,'$defs':{'u':{'anyOf':[{'type':'object','properties':{'x':true}},{'type':'null'}]}}}
                        """,
                "[].x", Set.of(STRING, NUMBER)),
                arguments("A field that one member lists has every kind if another member allows it without listing it",
                        TAGGED_UNION_WITH_FIELD_OF_ONE_MEMBER.formatted(""), ".c", EnumSet.allOf(Kind.class)),
                arguments("A field that one member lists keeps its kinds if the other member allows no further field",
                        TAGGED_UNION_WITH_FIELD_OF_ONE_MEMBER.formatted(",'additionalProperties':false"), ".c",
                        Set.of(NUMBER)),
                arguments(
                        "A field that one member lists also has the kinds of additionalProperties of the other member",
                        TAGGED_UNION_WITH_FIELD_OF_ONE_MEMBER.formatted(",'additionalProperties':{'type':'string'}"),
                        ".c", Set.of(NUMBER, STRING)),
                arguments("A field of the schema that holds a union allows what any member allows for it", """
                        {'type':'object','properties':{'x':true},'oneOf':[
                          {'type':'object','required':['k'],'properties':{'k':{'const':0},'x':{'type':'number'}}},
                          {'type':'object','required':['k'],'properties':{'k':{'const':1},'x':{'type':'string'}}}]}
                        """, ".x", Set.of(NUMBER, STRING)),
                arguments("A field below a field that another member lists without its fields has every kind",
                        TAGGED_UNION_WITH_PAYLOAD.formatted(",'payload':{'type':'object'}"), ".payload.x",
                        EnumSet.allOf(Kind.class)),
                arguments("A field below a field that another member does not list has every kind",
                        TAGGED_UNION_WITH_PAYLOAD.formatted(""), ".payload.x", EnumSet.allOf(Kind.class)),
                arguments("Every path below a field that another member does not list has every kind",
                        TAGGED_UNION_WITH_PAYLOAD.formatted(""), ".payload.x.y", EnumSet.allOf(Kind.class)),
                arguments("A field below a field keeps its kinds if the other member allows no further field",
                        TAGGED_UNION_WITH_PAYLOAD
                                .formatted(",'payload':{'type':'object','additionalProperties':false}"),
                        ".payload.x", Set.of(OBJECT)),
                arguments("A field below a field also has the kinds of additionalProperties of the other member",
                        TAGGED_UNION_WITH_PAYLOAD
                                .formatted(",'payload':{'type':'object','additionalProperties':{'type':'string'}}"),
                        ".payload.x", Set.of(OBJECT, STRING)),
                arguments("A field of an object without further fields keeps its kinds", """
                        {'type':'object','properties':{'a':{'type':'object','additionalProperties':false,
                         'properties':{'x':{'type':'number'}}}}}
                        """, ".a.x", Set.of(NUMBER)),
                arguments("A field of a prefix element without further fields has every kind if items is open", """
                        {'type':'array','prefixItems':[{'type':'object','additionalProperties':false,
                         'properties':{'x':{'type':'number'}}}],'items':{'type':'object'}}
                        """, "[].x", EnumSet.allOf(Kind.class)),
                arguments("A field of a prefix element also has the kinds that items allows for it", """
                        {'type':'array','prefixItems':[{'type':'object','properties':{'x':{'type':'number'}}}],
                         'items':{'type':'object','additionalProperties':{'type':'string'}}}
                        """, "[].x", Set.of(NUMBER, STRING)),
                arguments("An element of a prefix element has every kind if items allows every element",
                        "{'type':'array','prefixItems':[{'type':'array','items':{'type':'number'}}],'items':true}",
                        "[][]", EnumSet.allOf(Kind.class)),
                arguments("The schemas of allOf constrain a field below the same field together", """
                        {'allOf':[{'type':'object','properties':{'a':{'type':'object','properties':{'x':true}}}},
                        {'type':'object','properties':{'a':{'type':'object','properties':{'x':{'type':'number'}}}}}]}
                        """, ".a.x", Set.of(NUMBER)),
                arguments("A field below a field has the kinds of the members if every member lists the field",
                        """
                                {'type':'object','properties':{'data':{'type':'object'}},'oneOf':[
                                  {'type':'object','required':['k'],
                                   'properties':{'k':{'const':0},'data':{'type':'object','properties':{'x':{'type':'number'}}}}},
                                  {'type':'object','required':['k'],
                                   'properties':{'k':{'const':1},'data':{'type':'object','properties':{'x':{'type':'string'}}}}}]}
                                """,
                        ".data.x", Set.of(NUMBER, STRING)),
                arguments("A field that a member allows through additionalProperties is constrained below by it",
                        """
                                {'type':'object','properties':{'a':{'type':'object','properties':{'x':true}}},
                                 'anyOf':[{'type':'object','additionalProperties':{'type':'object','properties':{'x':{'type':'number'}}}}]}
                                """,
                        ".a.x", Set.of(NUMBER)),
                arguments("An element that maxItems keeps empty leaves nothing open below the elements", """
                        {'type':'array','prefixItems':[{'type':'array','maxItems':0}],
                         'items':{'type':'array','items':{'type':'number'}}}
                        """, "[][]", Set.of(NUMBER)),
                arguments(
                        "A field that the members of a union inside the only member list is constrained below by them",
                        """
                                {'type':'object','properties':{'box':{'type':'object','properties':{'x':true}}},
                                 'anyOf':[{'type':'object','anyOf':[
                                   {'type':'object','properties':{'box':{'type':'object','properties':{'x':{'type':'number'}}}}}]}]}
                                """,
                        ".box.x", Set.of(NUMBER)),
                arguments(
                        "An element that the members of a union inside the only member name is constrained below by them",
                        """
                                {'type':'array','items':{'type':'object','properties':{'x':true}},
                                 'anyOf':[{'type':'array','anyOf':[
                                   {'type':'array','items':{'type':'object','properties':{'x':{'type':'number'}}}}]}]}
                                """, "[].x", Set.of(NUMBER)),
                arguments(
                        "A field below a field has the kinds of the members of a union inside a member if all of them list it",
                        """
                                {'type':'object','properties':{'box':{'type':'object'}},'anyOf':[{'type':'object','oneOf':[
                                  {'type':'object','required':['k'],
                                   'properties':{'k':{'const':0},'box':{'type':'object','properties':{'x':{'type':'number'}}}}},
                                  {'type':'object','required':['k'],
                                   'properties':{'k':{'const':1},'box':{'type':'object','properties':{'x':{'type':'string'}}}}}]}]}
                                """,
                        ".box.x", Set.of(NUMBER, STRING)),
                arguments("A field that a member and the members of its union list is constrained below by all of them",
                        """
                                {'type':'object','properties':{'box':{'type':'object','properties':{'x':true}}},
                                 'anyOf':[{'type':'object','properties':{'box':{'type':'object'}},'anyOf':[
                                   {'type':'object','properties':{'box':{'type':'object','properties':{'x':{'type':'number'}}}}}]}]}
                                """,
                        ".box.x", Set.of(NUMBER)),
                arguments("A member and the members of its union constrain a field below together",
                        """
                                {'type':'object','anyOf':[{'type':'object',
                                  'properties':{'box':{'type':'object','properties':{'x':{'type':['number','string']}}}},'anyOf':[
                                   {'type':'object','properties':{'box':{'type':'object','properties':{'x':{'type':['number','boolean']}}}}}]}]}
                                """,
                        ".box.x", Set.of(NUMBER)),
                arguments("A member and the members of its union constrain an element below together",
                        """
                                {'type':'array','anyOf':[{'type':'array','items':{'type':'object','properties':{'x':true}},'anyOf':[
                                  {'type':'array','items':{'type':'object','properties':{'x':{'type':'number'}}}}]}]}
                                """,
                        "[].x", Set.of(NUMBER)),
                arguments(
                        "A member of a union inside a member constrains the fields of that member with additionalProperties",
                        """
                                {'type':'object','anyOf':[{'type':'object','properties':{'box':{'type':'object','properties':{'x':true}}},
                                  'anyOf':[{'type':'object','additionalProperties':{'type':'object','properties':{'x':{'type':'number'}}}}]}]}
                                """,
                        ".box.x", Set.of(NUMBER)),
                arguments("A member whose union has a member that does not list a field constrains that field itself",
                        """
                                {'type':'object','oneOf':[{'type':'object','properties':{'x':{'type':['number','string']}},
                                 'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':0},'x':{'type':'number'}}},
                                          {'type':'object','required':['k'],'properties':{'k':{'const':1}}}]}]}
                                """,
                        ".x", Set.of(NUMBER, STRING)),
                arguments(
                        "A member whose union has an array member that names no element constrains the element itself",
                        """
                                {'type':'array','oneOf':[{'type':'array','items':{'type':['number','string']},
                                 'anyOf':[{'type':'array','minItems':0}]}]}
                                """, "[]", Set.of(NUMBER, STRING)),
                arguments("A member that its union leaves without objects does not constrain a field", """
                        {'type':'object','oneOf':[{'type':['object','string'],'properties':{'x':{'type':'number'}},
                         'anyOf':[{'type':'string'}]}]}
                        """, ".x", Set.of(Kind.values())),
                arguments("A member that its union leaves without arrays does not constrain an element", """
                        {'type':'array','oneOf':[{'type':['array','string'],'items':{'type':'number'},
                         'anyOf':[{'type':'string'}]}]}
                        """, "[]", Set.of(Kind.values())),
                arguments("A member that two members hold keeps below a field what either of them allows with it",
                        """
                                {'type':'object','oneOf':[
                                  {'type':'object','required':['k'],'anyOf':[{'$ref':'#/$defs/s'}],
                                   'properties':{'k':{'const':0},'box':{'type':'object','properties':{'x':{'type':['number','string']}}}}},
                                  {'type':'object','required':['k'],'anyOf':[{'$ref':'#/$defs/s'}],
                                   'properties':{'k':{'const':1},'box':{'type':'object','properties':{'x':{'type':['boolean','string']}}}}}],
                                 '$defs':{'s':{'type':'object',
                                   'properties':{'box':{'type':'object','properties':{'x':{'type':['number','boolean','string','null']}}}}}}}
                                """,
                        ".box.x", Set.of(NUMBER, STRING, BOOLEAN)),
                arguments(
                        "A member that names only the first element leaves the next one to the schemas that hold its union",
                        """
                                {'type':'array','items':false,'prefixItems':[true,{'type':'object','properties':{'x':{'type':'number'}}}],
                                 'anyOf':[{'type':'array','prefixItems':[{'type':'string'}]}]}
                                """,
                        "[].x", Set.of(NUMBER)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemasWithPathBelowOtherPaths")
    @DisplayName("A path that lies among others lists the kinds that the schemas for it allow")
    void describesPathAmongOthers(String requirement, String schema, String path, Set<Kind> expectedKinds) {
        assertThat(compile(schema).allProposals("", 3).entries()).filteredOn(proposal -> path.equals(proposal.path()))
                .singleElement().extracting(Proposal::kinds).isEqualTo(expectedKinds);
    }

    @Test
    @DisplayName("Without a number of proposals the first ones are listed, and all of them on request")
    void listsFirstProposalsUnlessAllAreRequested() {
        val fieldCount = DOCUMENTED_MAX_PROPOSALS + 50;
        val fields     = IntStream.range(0, fieldCount).mapToObj("'f%d':true"::formatted).collect(joining(","));
        val schema     = compile("{'type':'object','properties':{%s}}".formatted(fields));
        assertThat(schema).satisfies(
                compiled -> assertThat(compiled.proposals("", 1)).satisfies(
                        first -> assertThat(first.entries()).hasSize(DOCUMENTED_MAX_PROPOSALS).last()
                                .extracting(Proposal::path).isEqualTo(".f" + (DOCUMENTED_MAX_PROPOSALS - 1)),
                        first -> assertThat(first.isTruncated()).isTrue()),
                compiled -> assertThat(compiled.allProposals("", 1)).satisfies(
                        all -> assertThat(all.entries()).hasSize(fieldCount),
                        all -> assertThat(all.isTruncated()).isFalse()));
    }

    static Stream<Arguments> schemasCutAtEveryProposal() {
        return Stream.of(cutAtEveryProposal("fields that share a schema", """
                {'type':'object','properties':{'a':{'$ref':'#/$defs/list'},'b':{'$ref':'#/$defs/list'},'c':true},
                 '$defs':{'list':{'type':'array','items':{'type':'object','properties':{'x':true}}}}}
                """, List.of(".a", ".a[]", ".a[].x", ".b", ".b[]", ".b[].x", ".c")),
                cutAtEveryProposal("a tuple",
                        TUPLE_OF_TWO_OBJECTS.formatted(",'items':{'type':'object','properties':{'rest':true}}"),
                        List.of("[]", "[].first", "[].second", "[].rest")),
                cutAtEveryProposal("a tuple with items written before prefixItems",
                        """
                                {'type':'array','items':{'type':'object','properties':{'rest':true}},
                                 'prefixItems':[{'type':'object','properties':{'first':true}},{'type':'object','properties':{'second':true}}]}
                                """,
                        List.of("[]", "[].first", "[].second", "[].rest")),
                cutAtEveryProposal("fields below a field that a reference names before properties",
                        """
                                {'$ref':'#/$defs/d','type':'object','properties':{'x':{'type':'object','properties':{'b':true}}},
                                 '$defs':{'d':{'type':'object','properties':{'x':{'type':'object','properties':{'a':true}}}}}}
                                """,
                        List.of(".x", ".x.a", ".x.b")))
                .flatMap(identity());
    }

    private static Stream<Arguments> cutAtEveryProposal(String description, String schema, List<String> allPaths) {
        return IntStream.rangeClosed(0, allPaths.size())
                .mapToObj(maxProposals -> arguments(description, schema, allPaths, maxProposals));
    }

    @MethodSource("schemasCutAtEveryProposal")
    @ParameterizedTest(name = "The first {3} proposals of {0}")
    @DisplayName("A limited result lists the first paths of all proposals in schema order")
    void listsFirstPathsOfAllProposals(String description, String schema, List<String> allPaths, int maxProposals) {
        val compiled = compile(schema);
        assertThat(compiled).satisfies(
                all -> assertThat(all.allProposals("", 3).entries()).extracting(Proposal::path)
                        .containsExactlyElementsOf(allPaths),
                limited -> assertThat(limited.proposals("", 3, maxProposals)).satisfies(
                        first -> assertThat(first.entries()).extracting(Proposal::path)
                                .containsExactlyElementsOf(allPaths.subList(0, maxProposals)),
                        first -> assertThat(first.isTruncated()).isEqualTo(maxProposals < allPaths.size())));
    }

    @ValueSource(ints = { 1, 2, 3 })
    @ParameterizedTest(name = "The first {0} proposals")
    @DisplayName("A limited result lists no kind that the full result lacks")
    void listsNoFurtherKindsThanAllProposals(int maxProposals) {
        val schema       = compile("""
                {'type':'array','prefixItems':[{'type':'object','properties':{'x':{'type':'number'}}}],
                 'items':{'type':'object','properties':{'skip':true,'x':{'type':'number'}}}}
                """);
        val kindsOfPaths = schema.allProposals("", 2).entries().stream()
                .collect(toMap(Proposal::path, Proposal::kinds));
        assertThat(schema.proposals("", 2, maxProposals).entries())
                .allSatisfy(proposal -> assertThat(kindsOfPaths.get(proposal.path())).containsAll(proposal.kinds()));
    }

    @Test
    @DisplayName("A limited result lacks no kind that a schema before the end of the search gives a path")
    void listsKindsOfSchemasBeforeEndOfSearch() {
        // The prefix element is visited to its end and leaves the field a open. The search ends in the remaining
        // elements, which list a before b.
        val schema = compile("""
                {'type':'array','prefixItems':[{'type':'object'}],
                 'items':{'type':'object','properties':{'a':{'type':'object'},'b':true}}}
                """);
        assertThat(schema.proposals("", 2, 2)).satisfies(truncated -> assertThat(truncated.isTruncated()).isTrue(),
                truncated -> assertThat(truncated.entries()).filteredOn(proposal -> "[].a".equals(proposal.path()))
                        .singleElement().extracting(Proposal::kinds).isEqualTo(EnumSet.allOf(Kind.class)));
    }

    @ParameterizedTest(name = "A limit of {0} proposals")
    @CsvSource({ "0,0,true", "1,1,true", "2,2,false", "3,2,false" })
    @DisplayName("The proposals are marked as truncated only if the limit left a path out")
    void truncatesAtLimitOfProposals(int maxProposals, int expectedCount, boolean expectedTruncation) {
        val schema = compile("{'type':'array','prefixItems':[{'type':'array'}],'items':{'type':'array'}}");
        assertThat(schema.proposals("", 3, maxProposals))
                .extracting(proposals -> proposals.entries().size(), Proposals::isTruncated)
                .containsExactly(expectedCount, expectedTruncation);
    }
}
