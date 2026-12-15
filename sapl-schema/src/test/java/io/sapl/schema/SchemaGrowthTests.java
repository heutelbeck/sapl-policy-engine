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

import static io.sapl.schema.SchemaTestSupport.NO_VARIABLES;
import static io.sapl.schema.SchemaTestSupport.arrayOf;
import static io.sapl.schema.SchemaTestSupport.assertValidity;
import static io.sapl.schema.SchemaTestSupport.compile;
import static io.sapl.schema.SchemaTestSupport.json;
import static io.sapl.schema.SchemaTestSupport.nestedArrays;
import static java.lang.Math.min;
import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.lang.management.ManagementFactory;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.sun.management.ThreadMXBean;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Work and storage grow in step with the schema and the value")
class SchemaGrowthTests {
    private static final int CHAINED_DEFINITIONS     = 4_000;
    private static final int ALLOCATION_MEASUREMENTS = 5;
    private static final int REQUIRED_NAMES          = 32_768;
    private static final int FIELDS_OF_WIDE_SCHEMA   = 5_000;
    private static final int FIRST_PROPOSALS         = 100;
    private static final int SHALLOW_PATH_LEVELS     = 20;
    private static final int DEEP_PATH_LEVELS        = 100;
    private static final int UNIONS_OF_WIDE_MEMBER   = 300;
    private static final int MEMBERS_SHARING_SCHEMAS = 400;
    private static final int SCHEMAS_OF_ALL_OF       = 200;
    private static final int ELEMENTS_OF_TAG_VALUE   = 50_000;
    private static final int LITERALS_OF_ALL_OF      = 400;
    private static final int PREFIX_ELEMENTS_SHARING = 200;
    private static final int UNIONS_OF_SAME_MEMBERS  = 400;
    private static final int CHAIN_BEHIND_UNION      = 7;

    private static final IntUnaryOperator ONE_PATH            = schemas -> 1;
    private static final IntUnaryOperator ONE_PATH_PER_SCHEMA = schemas -> schemas;

    @Test
    @DisplayName("Every schema of a long chain of references checks the value")
    void checksValueWithEverySchemaOfChain() {
        val schema = Schema.compile(chainOfStringSchemas(CHAINED_DEFINITIONS), NO_VARIABLES,
                limitsForChain(CHAINED_DEFINITIONS));
        val value  = Value.ofObject(Map.of("p0", Value.of("")));
        assertThat(schema.validate(value).errors()).hasSize(CHAINED_DEFINITIONS);
    }

    static Stream<Arguments> workOnInputOfTwiceTheSize() {
        return Stream.of(
                arguments("Compiling a chain of references of twice the length",
                        (IntToLongFunction) SchemaGrowthTests::leastBytesAllocatedCompiling, CHAINED_DEFINITIONS),
                arguments("Checking a value of twice the width that twice as many literals cannot be compared with",
                        (IntToLongFunction) SchemaGrowthTests::leastBytesAllocatedComparingWithLiterals,
                        LITERALS_OF_ALL_OF),
                arguments(
                        "Listing the proposals of a union whose member starts a chain of twice the length at every level",
                        (IntToLongFunction) SchemaGrowthTests::leastBytesAllocatedListingUnionStartingChain,
                        CHAIN_BEHIND_UNION));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("workOnInputOfTwiceTheSize")
    @DisplayName("Work on an input of twice the size allocates less than three times the storage")
    void allocatesStorageInStepWithInputSize(String description, IntToLongFunction leastBytesAllocatedForSize,
            int size) {
        val forSmaller = leastBytesAllocatedForSize.applyAsLong(size);
        val forLarger  = leastBytesAllocatedForSize.applyAsLong(2 * size);
        assertThat(forLarger).isLessThan(3 * forSmaller);
    }

    @Test
    @DisplayName("The first proposals of a wide schema that refers to itself need no more storage for five times the depth")
    void listsFirstProposalsInStorageIndependentOfDepth() {
        val schema     = compile(wideSchemaReferringToItselfFirst(FIELDS_OF_WIDE_SCHEMA));
        val forShallow = leastBytesAllocated(() -> schema.proposals("", SHALLOW_PATH_LEVELS, FIRST_PROPOSALS),
                proposals -> assertTruncatedTo(proposals, FIRST_PROPOSALS));
        val forDeep    = leastBytesAllocated(() -> schema.proposals("", DEEP_PATH_LEVELS, FIRST_PROPOSALS),
                proposals -> assertTruncatedTo(proposals, FIRST_PROPOSALS));
        assertThat(forDeep).isLessThan(2 * forShallow);
    }

    static Stream<Arguments> schemasAskedForFewProposals() {
        return Stream.of(
                arguments("no proposal of unions of one member with as many fields",
                        (IntFunction<String>) SchemaGrowthTests::unionsOfSameWideMember, UNIONS_OF_WIDE_MEMBER, 0),
                arguments("no proposal of a union whose members share as many schemas",
                        (IntFunction<String>) SchemaGrowthTests::membersSharingSchemas, MEMBERS_SHARING_SCHEMAS, 0),
                arguments("one proposal of prefix elements that share a schema with as many fields",
                        (IntFunction<String>) SchemaGrowthTests::prefixElementsSharingWideSchema,
                        PREFIX_ELEMENTS_SHARING, 1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemasAskedForFewProposals")
    @DisplayName("Asking for few proposals of a schema of twice the size allocates less than three times the storage")
    void listsFewProposalsInStorageInStepWithSchema(String description, IntFunction<String> schemaOfSize, int size,
            int maxProposals) {
        val smaller    = compile(schemaOfSize.apply(size));
        val larger     = compile(schemaOfSize.apply(2 * size));
        val forSmaller = leastBytesAllocated(() -> smaller.proposals("", 2, maxProposals),
                proposals -> assertTruncatedTo(proposals, maxProposals));
        val forLarger  = leastBytesAllocated(() -> larger.proposals("", 2, maxProposals),
                proposals -> assertTruncatedTo(proposals, maxProposals));
        assertThat(forLarger).isLessThan(3 * forSmaller);
    }

    static Stream<Arguments> unionsSelectingByTagField() {
        return Stream.of(
                arguments("A union of twice as many members that share twice as many schemas",
                        (IntFunction<String>) SchemaGrowthTests::membersSharingSchemas, MEMBERS_SHARING_SCHEMAS),
                arguments(
                        "Twice as many unions of the same members, whose first member requires twice as many names before the tag field",
                        (IntFunction<String>) SchemaGrowthTests::unionsOfSameMembers, UNIONS_OF_SAME_MEMBERS));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unionsSelectingByTagField")
    @DisplayName("Unions of twice the size that select their member by a tag field compile in less than three times the storage")
    void findsTagFieldInStorageInStepWithSchema(String description, IntFunction<String> schemaOfSize, int size) {
        val smaller    = json(schemaOfSize.apply(size));
        val larger     = json(schemaOfSize.apply(2 * size));
        val limits     = SchemaLimits.defaults();
        val tagged     = json("{'k':1}");
        val forSmaller = leastBytesAllocated(() -> Schema.compile(smaller, NO_VARIABLES, limits),
                compiled -> assertValidity(compiled, tagged, true));
        val forLarger  = leastBytesAllocated(() -> Schema.compile(larger, NO_VARIABLES, limits),
                compiled -> assertValidity(compiled, tagged, true));
        assertThat(forLarger).isLessThan(3 * forSmaller);
    }

    static Stream<Arguments> schemasNamingThemselvesUnderAllOf() {
        return Stream.of(arguments("named once", ""),
                arguments("named a second time by a schema of allOf", "{'type':'array','items':{'$ref':'#'}},"),
                arguments("named a second time by a schema of allOf with a constraint of its own",
                        "{'type':'array','items':{'$ref':'#','type':'array','minItems':0}},"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("schemasNamingThemselvesUnderAllOf")
    @DisplayName("A value of twice the depth below a schema that names itself for its elements and holds twice as many schemas in allOf is checked in less than three times the storage")
    void checksDeepValueUnderAllOfInStorageInStepWithSchemaAndDepth(String description, String firstSchemaOfAllOf) {
        val forSmaller = leastBytesAllocatedCheckingUnderAllOf(firstSchemaOfAllOf, SCHEMAS_OF_ALL_OF);
        val forLarger  = leastBytesAllocatedCheckingUnderAllOf(firstSchemaOfAllOf, 2 * SCHEMAS_OF_ALL_OF);
        assertThat(forLarger).isLessThan(3 * forSmaller);
    }

    @Test
    @DisplayName("A validity check that fails at a union needs no storage for the tag value of the next union")
    void endsValidityCheckAtFirstUnionWithoutMember() {
        val schema        = compile("""
                {'anyOf':[false],
                 'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'const':0}}},
                          {'type':'object','required':['k'],'properties':{'k':{'const':1}}}]}
                """);
        val smallTagValue = Value.ofObject(Map.of("k", Value.ofArray(Value.ONE)));
        val largeTagValue = Value
                .ofObject(Map.of("k", Value.ofArray(Collections.nCopies(ELEMENTS_OF_TAG_VALUE, Value.ONE))));
        val forSmall      = leastBytesAllocated(() -> schema.isValid(smallTagValue),
                valid -> assertThat(valid).isFalse());
        val forLarge      = leastBytesAllocated(() -> schema.isValid(largeTagValue),
                valid -> assertThat(valid).isFalse());
        assertThat(forLarge).isLessThan(2 * forSmall);
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    @DisplayName("A value below a schema that names the schema of its elements in two ways is checked in step with its depth")
    void validatesDeepValueUnderSchemaNamedTwice() {
        val schema = compile("""
                {'type':'array','items':{'$ref':'#'},'$ref':'#/$defs/a',
                '$defs':{'a':{'type':'array','items':{'$ref':'#'}}}}
                """);
        assertValidity(schema, nestedArrays(200, Value.ofArray()), true);
    }

    static Stream<Arguments> objectsMissingRequiredNames() {
        return Stream.of(arguments("an object with every name", 0), arguments("an object without one name", 1),
                arguments("an object without any name", REQUIRED_NAMES));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("objectsMissingRequiredNames")
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    @DisplayName("The required names of a schema that is named in two ways are counted once")
    void countsRequiredNamesOncePerSchema(String description, int missingNames) {
        val names    = IntStream.range(0, REQUIRED_NAMES).mapToObj(index -> (Value) Value.of("n" + index)).toList();
        val keywords = new HashMap<String, Value>((ObjectValue) json("""
                {'type':['array','object'],'items':{'$ref':'#'},'$ref':'#/$defs/a',
                '$defs':{'a':{'type':['array','object'],'items':{'$ref':'#'}}}}
                """));
        keywords.put("required", Value.ofArray(names));
        val limits = SchemaLimits.defaults();
        val schema = Schema.compile(Value.ofObject(keywords), NO_VARIABLES, limits);
        val fields = new HashMap<String, Value>();
        for (var index = missingNames; index < REQUIRED_NAMES; index++) {
            fields.put("n" + index, Value.NULL);
        }
        val value = nestedArrays(16, Value.ofObject(fields));
        assertThat(schema.validate(value)).satisfies(
                report -> assertThat(report.isValid()).isEqualTo(missingNames == 0),
                report -> assertThat(report.errors()).hasSize(min(missingNames, limits.maxErrors())));
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    @DisplayName("A value below schemas that each name the next one twice through allOf is checked once by every schema")
    void checksValueOnceWithSchemaNamedTwiceThroughAllOf() {
        val schema = Schema.compile(schemasNamingNextTwiceThroughAllOf(CHAINED_DEFINITIONS), NO_VARIABLES,
                limitsForChain(CHAINED_DEFINITIONS));
        val value  = Value.ofObject(Map.of("p0", Value.ONE));
        assertThat(schema.validate(Value.ONE)).satisfies(
                report -> assertThat(report.errors()).hasSize(CHAINED_DEFINITIONS),
                report -> assertThat(report.isTruncated()).isFalse());
        assertValidity(schema, value, true);
    }

    static Stream<Arguments> largeSchemasWithManySchemasForOnePath() {
        return Stream.of(
                arguments("20000 and 40000 schemas in a chain of references, each with a field of its own", 20_000,
                        (IntFunction<Value>) SchemaGrowthTests::chainOfObjectSchemas, ONE_PATH_PER_SCHEMA),
                arguments("10000 and 20000 schemas in a chain of references, each with prefixItems and items", 10_000,
                        (IntFunction<Value>) SchemaGrowthTests::chainOfArraySchemas, ONE_PATH),
                arguments(
                        "10000 and 20000 schemas, each naming the next one twice through allOf, with a field of its own",
                        10_000, (IntFunction<Value>) SchemaGrowthTests::schemasNamingNextTwiceThroughAllOf,
                        ONE_PATH_PER_SCHEMA),
                arguments("32000 and 64000 unions, each the only member of the one before", 32_000,
                        (IntFunction<Value>) SchemaGrowthTests::unionsNestedAsOnlyMember, ONE_PATH));
    }

    @ParameterizedTest(name = "{0}")
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    @MethodSource("largeSchemasWithManySchemasForOnePath")
    @DisplayName("Listing the proposals of a schema of twice the size in which many schemas describe the same value allocates less than three times the storage")
    void listsProposalsInStepWithSchemaSize(String description, int schemas, IntFunction<Value> schemaOfSize,
            IntUnaryOperator pathsOfSize) {
        val forSmaller = leastBytesAllocatedListing(schemaOfSize, schemas, pathsOfSize);
        val forLarger  = leastBytesAllocatedListing(schemaOfSize, 2 * schemas, pathsOfSize);
        assertThat(forLarger).isLessThan(3 * forSmaller);
    }

    // The paths reach as deep as the chain. Each level has the fields x and k, and the field end follows them.
    private static long leastBytesAllocatedListingUnionStartingChain(int chainLength) {
        val schema = compile(unionStartingChainAtEveryLevel(chainLength));
        return leastBytesAllocated(() -> schema.allProposals("", chainLength + 1),
                proposals -> assertThat(proposals.entries()).hasSize(2 * chainLength + 2));
    }

    private static long leastBytesAllocatedListing(IntFunction<Value> schemaOfSize, int schemas,
            IntUnaryOperator pathsOfSize) {
        val defaults = SchemaLimits.defaults();
        val limits   = new SchemaLimits(defaults.maxValueDepthLevels(), 4 * schemas, 16 * schemas, defaults.maxErrors(),
                defaults.regexLimits());
        val schema   = Schema.compile(schemaOfSize.apply(schemas), NO_VARIABLES, limits);
        return leastBytesAllocated(() -> schema.allProposals("", 1),
                proposals -> assertThat(proposals.entries()).hasSize(pathsOfSize.applyAsInt(schemas)));
    }

    private static SchemaLimits limitsForChain(int definitions) {
        val defaults = SchemaLimits.defaults();
        return new SchemaLimits(1, 4 * definitions + 1, defaults.maxSchemaValues(), definitions,
                defaults.regexLimits());
    }

    // Every schema of the chain rejects the empty string of the first field.
    private static long leastBytesAllocatedCompiling(int definitions) {
        val schema = chainOfStringSchemas(definitions);
        val limits = limitsForChain(definitions);
        val value  = Value.ofObject(Map.of("p0", Value.of("")));
        return leastBytesAllocated(() -> Schema.compile(schema, NO_VARIABLES, limits),
                compiled -> assertThat(compiled.validate(value).errors()).hasSize(definitions));
    }

    /** Arrays nested as deep as the schema holds schemas in allOf. The schema names itself for its elements. */
    private static long leastBytesAllocatedCheckingUnderAllOf(String firstSchemaOfAllOf, int schemasOfAllOf) {
        val allOf    = IntStream.range(0, schemasOfAllOf).mapToObj(index -> "true").collect(joining(","));
        val defaults = SchemaLimits.defaults();
        val limits   = new SchemaLimits(schemasOfAllOf + 2, defaults.maxSchemaNodes(), defaults.maxSchemaValues(),
                defaults.maxErrors(), defaults.regexLimits());
        val schema   = Schema.compile(
                json("{'type':'array','items':{'$ref':'#'},'allOf':[%s%s]}".formatted(firstSchemaOfAllOf, allOf)),
                NO_VARIABLES, limits);
        val value    = nestedArrays(schemasOfAllOf, Value.ofArray());
        return leastBytesAllocated(() -> schema.isValid(value), valid -> assertThat(valid).isTrue());
    }

    // The last element is too deep for the depth limit, so no literal can be compared with the value.
    private static long leastBytesAllocatedComparingWithLiterals(int literals) {
        val allOf    = IntStream.range(0, literals).mapToObj(index -> "{'const':0}").collect(joining(","));
        val defaults = SchemaLimits.defaults();
        val limits   = new SchemaLimits(1, defaults.maxSchemaNodes(), defaults.maxSchemaValues(), defaults.maxErrors(),
                defaults.regexLimits());
        val schema   = Schema.compile(json("{'allOf':[%s]}".formatted(allOf)), NO_VARIABLES, limits);
        val elements = Stream
                .concat(Collections.nCopies(literals, Value.ONE).stream(), Stream.<Value>of(Value.ofArray(Value.ONE)))
                .toList();
        val value    = Value.ofArray(elements);
        return leastBytesAllocated(() -> schema.isValid(value), valid -> assertThat(valid).isFalse());
    }

    /**
     * The work is checked for its result first, so that work that gives a wrong result does not pass as cheaper.
     */
    private static <T> long leastBytesAllocated(Supplier<T> work, Consumer<T> expectedResult) {
        val threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        assumeTrue(threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled());
        expectedResult.accept(work.get());
        val thread = Thread.currentThread().threadId();
        var least  = Long.MAX_VALUE;
        for (var measurement = 0; measurement < ALLOCATION_MEASUREMENTS; measurement++) {
            val before = threads.getThreadAllocatedBytes(thread);
            work.get();
            least = min(least, threads.getThreadAllocatedBytes(thread) - before);
        }
        return least;
    }

    private static void assertTruncatedTo(Proposals proposals, int maxProposals) {
        assertThat(proposals).satisfies(truncated -> assertThat(truncated.entries()).hasSize(maxProposals),
                truncated -> assertThat(truncated.isTruncated()).isTrue());
    }

    /**
     * A union of object members that each give the field k another value. Every member refers to the same
     * definition, which holds as many schemas in allOf as the union has members.
     */
    private static String membersSharingSchemas(int members) {
        val sharedSchemas  = IntStream.range(0, members).mapToObj(index -> "true").collect(joining(","));
        val membersOfUnion = IntStream.range(0, members).mapToObj(
                "{'type':'object','required':['k'],'properties':{'k':{'const':%d}},'$ref':'#/$defs/shared'}"::formatted)
                .collect(joining(","));
        return "{'$defs':{'shared':{'allOf':[%s]}},'oneOf':[%s]}".formatted(sharedSchemas, membersOfUnion);
    }

    /**
     * As many unions of the same two members as the first member requires names before the field k and holds
     * schemas in allOf. The members give the field k different values.
     */
    private static String unionsOfSameMembers(int unions) {
        val namesBeforeTag = IntStream.range(0, unions).mapToObj("'f%d',"::formatted).collect(joining());
        val sharedSchemas  = IntStream.range(0, unions).mapToObj(index -> "true").collect(joining(","));
        val unionsOfRoot   = IntStream.range(0, unions)
                .mapToObj(index -> "{'oneOf':[{'$ref':'#/$defs/first'},{'$ref':'#/$defs/second'}]}")
                .collect(joining(","));
        return ("{'$defs':{'first':{'type':'object','required':[%s'k'],'properties':{'k':{'const':0}},'allOf':[%s]},"
                + "'second':{'type':'object','required':['k'],'properties':{'k':{'const':1}}}},'allOf':[%s]}")
                .formatted(namesBeforeTag, sharedSchemas, unionsOfRoot);
    }

    /** A tuple of as many prefix elements as the definition that all of them refer to has fields. */
    private static String prefixElementsSharingWideSchema(int prefixElements) {
        val fields = IntStream.range(0, prefixElements).mapToObj("'p%d':true"::formatted).collect(joining(","));
        val prefix = IntStream.range(0, prefixElements).mapToObj(index -> "{'allOf':[{'$ref':'#/$defs/shared'}]}")
                .collect(joining(","));
        return ("{'type':'array','items':{'type':'object','properties':{'first':true}},'prefixItems':[%s],"
                + "'$defs':{'shared':{'type':'object','properties':{%s}}}}").formatted(prefix, fields);
    }

    /** As many unions as the only member of each of them has fields. All unions name the same member. */
    private static String unionsOfSameWideMember(int unions) {
        val fields         = IntStream.range(0, unions).mapToObj("'p%d':true"::formatted).collect(joining(","));
        val unionsOfMember = IntStream.range(0, unions).mapToObj(index -> "{'anyOf':[{'$ref':'#/$defs/member'}]}")
                .collect(joining(","));
        return "{'$defs':{'member':{'type':'object','properties':{%s}}},'allOf':[%s]}".formatted(fields,
                unionsOfMember);
    }

    /**
     * A definition whose field x is the definition again and whose union selects a member by the field k. One member
     * gives x the first definition of a chain, the other one allows every value for x. So every level below the
     * definition can start another chain, and the chains of the levels above go on at the same time.
     */
    private static String unionStartingChainAtEveryLevel(int chainLength) {
        val chain = IntStream.range(0, chainLength)
                .mapToObj(index -> "'q%d':{'type':'object','properties':{'x':{'$ref':'#/$defs/q%d'}}},".formatted(index,
                        index + 1))
                .collect(joining());
        return ("{'type':'object','properties':{'p':{'$ref':'#/$defs/r'},'end':true},'$defs':{%s'q%d':true,"
                + "'r':{'type':'object','properties':{'x':{'$ref':'#/$defs/r'}},'oneOf':["
                + "{'type':'object','required':['k'],'properties':{'k':{'const':0},'x':{'$ref':'#/$defs/q0'}}},"
                + "{'type':'object','required':['k'],'properties':{'k':{'const':1},'x':true}}]}}}")
                .formatted(chain, chainLength);
    }

    /** An object schema whose first field refers to the schema itself and whose other fields allow every value. */
    private static String wideSchemaReferringToItselfFirst(int fields) {
        val otherFields = IntStream.range(0, fields).mapToObj(",'f%d':true"::formatted).collect(joining());
        return "{'type':'object','properties':{'self':{'$ref':'#'}%s}}".formatted(otherFields);
    }

    /** Definitions that each constrain a string and refer to the next one, and a field for every definition. */
    private static Value chainOfStringSchemas(int definitions) {
        val properties = new HashMap<String, Value>();
        for (var index = 0; index < definitions; index++) {
            properties.put("p" + index, Value.ofObject(Map.of("$ref", Value.of("#/$defs/d" + index))));
        }
        return Value.ofObject(Map.of("type", Value.of("object"), "properties", Value.ofObject(properties), "$defs",
                chainOfDefinitions(definitions, index -> json("{'type':'string','minLength':1}"))));
    }

    private static Value chainOfObjectSchemas(int definitions) {
        return referenceToChain(definitions, index -> Value.ofObject(
                Map.of("type", Value.of("object"), "properties", Value.ofObject(Map.of("p" + index, Value.TRUE)))));
    }

    /** Definitions that each allow an object with a field of their own and name the next definition twice. */
    private static Value schemasNamingNextTwiceThroughAllOf(int definitions) {
        val chain = new HashMap<String, Value>();
        for (var index = 0; index < definitions; index++) {
            val definition = new HashMap<String, Value>();
            definition.put("type", Value.of("object"));
            definition.put("properties", Value.ofObject(Map.of("p" + index, Value.TRUE)));
            if (index + 1 < definitions) {
                val next = Value.ofObject(Map.of("$ref", Value.of("#/$defs/d" + (index + 1))));
                definition.put("allOf", arrayOf(next, next));
            }
            chain.put("d" + index, Value.ofObject(definition));
        }
        return Value.ofObject(Map.of("$ref", Value.of("#/$defs/d0"), "$defs", Value.ofObject(chain)));
    }

    private static Value chainOfArraySchemas(int definitions) {
        return referenceToChain(definitions,
                index -> json("{'type':'array','prefixItems':[true],'items':{'type':'number'}}"));
    }

    private static Value referenceToChain(int definitions, IntFunction<Value> keywordsOfDefinition) {
        return Value.ofObject(
                Map.of("$ref", Value.of("#/$defs/d0"), "$defs", chainOfDefinitions(definitions, keywordsOfDefinition)));
    }

    private static Value chainOfDefinitions(int definitions, IntFunction<Value> keywordsOfDefinition) {
        val chain = new HashMap<String, Value>();
        for (var index = 0; index < definitions; index++) {
            val definition = new HashMap<String, Value>((ObjectValue) keywordsOfDefinition.apply(index));
            if (index + 1 < definitions) {
                definition.put("$ref", Value.of("#/$defs/d" + (index + 1)));
            }
            chain.put("d" + index, Value.ofObject(definition));
        }
        return Value.ofObject(chain);
    }

    private static Value unionsNestedAsOnlyMember(int unions) {
        var schema = json("{'type':'object','properties':{'x':true}}");
        for (var level = 0; level < unions; level++) {
            schema = Value.ofObject(Map.of("type", Value.of("object"), "properties", json("{'x':{'type':'number'}}"),
                    "anyOf", arrayOf(schema)));
        }
        return schema;
    }
}
