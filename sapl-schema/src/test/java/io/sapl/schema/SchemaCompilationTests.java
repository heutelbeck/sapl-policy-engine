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

import static io.sapl.schema.SchemaProblem.AMBIGUOUS_TAG;
import static io.sapl.schema.SchemaProblem.ANCHOR;
import static io.sapl.schema.SchemaProblem.CONTAINS;
import static io.sapl.schema.SchemaProblem.DEPENDENT_REQUIRED;
import static io.sapl.schema.SchemaProblem.DEPENDENT_SCHEMAS;
import static io.sapl.schema.SchemaProblem.DIALECT;
import static io.sapl.schema.SchemaProblem.DUPLICATE_REQUIRED;
import static io.sapl.schema.SchemaProblem.DYNAMIC_ANCHOR;
import static io.sapl.schema.SchemaProblem.DYNAMIC_REF;
import static io.sapl.schema.SchemaProblem.ELSE;
import static io.sapl.schema.SchemaProblem.EMPTY_SCHEMA_ARRAY;
import static io.sapl.schema.SchemaProblem.EXPECTED_ARRAY;
import static io.sapl.schema.SchemaProblem.EXPECTED_BOOLEAN;
import static io.sapl.schema.SchemaProblem.EXPECTED_NUMBER;
import static io.sapl.schema.SchemaProblem.EXPECTED_OBJECT;
import static io.sapl.schema.SchemaProblem.EXPECTED_STRING;
import static io.sapl.schema.SchemaProblem.ID_MISMATCH;
import static io.sapl.schema.SchemaProblem.IF;
import static io.sapl.schema.SchemaProblem.INVALID_DIVISOR;
import static io.sapl.schema.SchemaProblem.INVALID_ID;
import static io.sapl.schema.SchemaProblem.INVALID_PATTERN;
import static io.sapl.schema.SchemaProblem.INVALID_REFERENCE;
import static io.sapl.schema.SchemaProblem.INVALID_SIZE;
import static io.sapl.schema.SchemaProblem.INVALID_TYPE;
import static io.sapl.schema.SchemaProblem.MAX_CONTAINS;
import static io.sapl.schema.SchemaProblem.MIN_CONTAINS;
import static io.sapl.schema.SchemaProblem.MISSING_TYPE;
import static io.sapl.schema.SchemaProblem.NESTED_ID;
import static io.sapl.schema.SchemaProblem.NOT;
import static io.sapl.schema.SchemaProblem.NOT_SCHEMA;
import static io.sapl.schema.SchemaProblem.OVERLAPPING_KINDS;
import static io.sapl.schema.SchemaProblem.PATTERN_PROPERTIES;
import static io.sapl.schema.SchemaProblem.PROPERTY_NAMES;
import static io.sapl.schema.SchemaProblem.REFERENCE_CYCLE;
import static io.sapl.schema.SchemaProblem.THEN;
import static io.sapl.schema.SchemaProblem.UNEVALUATED_ITEMS;
import static io.sapl.schema.SchemaProblem.UNEVALUATED_PROPERTIES;
import static io.sapl.schema.SchemaProblem.UNIQUE_ITEMS;
import static io.sapl.schema.SchemaProblem.UNKNOWN_DEFINITION;
import static io.sapl.schema.SchemaProblem.UNKNOWN_KEYWORD;
import static io.sapl.schema.SchemaProblem.UNKNOWN_VARIABLE;
import static io.sapl.schema.SchemaProblem.UNSUPPORTED_FORMAT;
import static io.sapl.schema.SchemaProblem.VOCABULARY;
import static io.sapl.schema.SchemaTestSupport.NO_VARIABLES;
import static io.sapl.schema.SchemaTestSupport.assertRejected;
import static io.sapl.schema.SchemaTestSupport.assertRejectedInVariable;
import static io.sapl.schema.SchemaTestSupport.json;
import static io.sapl.schema.SchemaTestSupport.requirement;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Schemas outside the profile")
class SchemaCompilationTests {
    private static final String REFERENCE_TO_VARIABLE_A = "{'$ref':'sapl:variable:a'}";

    static Stream<Arguments> excludedKeywords() {
        return requirement("An excluded keyword has a problem of its own and an unknown keyword is not ignored",
                keyword("not", NOT), keyword("if", IF), keyword("then", THEN), keyword("else", ELSE),
                keyword("patternProperties", PATTERN_PROPERTIES), keyword("propertyNames", PROPERTY_NAMES),
                keyword("dependentSchemas", DEPENDENT_SCHEMAS), keyword("dependentRequired", DEPENDENT_REQUIRED),
                keyword("unevaluatedProperties", UNEVALUATED_PROPERTIES),
                keyword("unevaluatedItems", UNEVALUATED_ITEMS), keyword("contains", CONTAINS),
                keyword("minContains", MIN_CONTAINS), keyword("maxContains", MAX_CONTAINS),
                keyword("uniqueItems", UNIQUE_ITEMS), keyword("$anchor", ANCHOR), keyword("$dynamicRef", DYNAMIC_REF),
                keyword("$dynamicAnchor", DYNAMIC_ANCHOR), keyword("$vocabulary", VOCABULARY),
                keyword("x-extension", UNKNOWN_KEYWORD));
    }

    private static Arguments keyword(String keyword, SchemaProblem problem) {
        return arguments("{'%s':true}".formatted(keyword), problem, "/" + keyword);
    }

    static Stream<Arguments> keywordsWithoutMatchingType() {
        return requirement(
                "A keyword for one kind of value needs a type keyword in the same schema that names the kind",
                withoutType("properties", "{}"), withoutType("additionalProperties", "true"),
                withoutType("required", "[]"), withoutType("minProperties", "0"), withoutType("maxProperties", "0"),
                withoutType("items", "false"), withoutType("prefixItems", "[{}]"), withoutType("minItems", "0"),
                withoutType("maxItems", "0"), withoutType("minLength", "0"), withoutType("maxLength", "0"),
                withoutType("pattern", "'x'"), withoutType("format", "'date-time'"), withoutType("minimum", "-1"),
                withoutType("maximum", "2"), withoutType("exclusiveMinimum", "1"), withoutType("exclusiveMaximum", "2"),
                withoutType("multipleOf", "0.5"),
                arguments("{'type':['integer','null'],'minItems':1}", MISSING_TYPE, "/minItems"));
    }

    private static Arguments withoutType(String keyword, String keywordValue) {
        return arguments("{'%s':%s}".formatted(keyword, keywordValue), MISSING_TYPE, "/" + keyword);
    }

    static Stream<Arguments> malformedDocuments() {
        return requirement(
                "A document is a Boolean or an object, names the 2020-12 dialect and has an ID only at its root",
                arguments("123", NOT_SCHEMA, ""), arguments("{'$schema':'other'}", DIALECT, "/$schema"),
                arguments("{'$defs':{'a':{'$schema':'https://json-schema.org/draft/2020-12/schema'}}}", DIALECT,
                        "/$defs/a/$schema"),
                arguments("{'$id':123}", INVALID_ID, "/$id"), arguments("{'$id':'a b'}", INVALID_ID, "/$id"),
                arguments("{'$id':'x#anchor'}", INVALID_ID, "/$id"),
                arguments("{'$id':'urn:gr\u00F6\u00DFe'}", INVALID_ID, "/$id"),
                arguments("{'$id':'http://host:8a/'}", INVALID_ID, "/$id"),
                arguments("{'$id':'http://[fe80::1%25eth0]/'}", INVALID_ID, "/$id"),
                arguments("{'$defs':{'a':{'$id':'x'}}}", NESTED_ID, "/$defs/a/$id"),
                arguments("{'$defs':[]}", EXPECTED_OBJECT, "/$defs"),
                arguments("{'$defs':{'a~/b':{'oops':true}}}", UNKNOWN_KEYWORD, "/$defs/a~0~1b/oops"));
    }

    static Stream<Arguments> unsupportedReferences() {
        return requirement("A reference names the root of a document or a definition directly below it", reference(""),
                reference("http://host"), reference("https://host/x"), reference("file:/tmp/x"), reference("/"),
                reference("other"), reference("urn:x"), reference("#/properties/x"), reference("#anchor"),
                reference("#/$defs/a/b"), reference("#/$defs/a~2"), reference("#/$defs/~~01"),
                reference("sapl:variable:"), reference("sapl:variable:a#"), reference("sapl:variable:a/b"),
                arguments("{'$ref':false}", INVALID_REFERENCE, "/$ref"),
                arguments("{'$defs':{'\uFFFD':true},'$ref':'#/$defs/%FF'}", INVALID_REFERENCE, "/$ref"),
                arguments("{'$defs':{'gr\u00F6\u00DFe':true},'$ref':'#/$defs/gr\u00F6\u00DFe'}", INVALID_REFERENCE,
                        "/$ref"),
                arguments("{'$defs':{'a[0]':true},'$ref':'#/$defs/a[0]'}", INVALID_REFERENCE, "/$ref"));
    }

    private static Arguments reference(String reference) {
        return arguments("{'$ref':'%s'}".formatted(reference), INVALID_REFERENCE, "/$ref");
    }

    static Stream<Arguments> unresolvableReferences() {
        return requirement(
                "A reference has a target and does not lead back to its schema without entering a field or an element",
                arguments("{'$ref':'#/$defs/missing'}", UNKNOWN_DEFINITION, "/$ref"),
                arguments("{'$ref':'sapl:variable:absent'}", UNKNOWN_VARIABLE, "/$ref"),
                arguments("{'$ref':'#'}", REFERENCE_CYCLE, "/$ref"),
                arguments("{'$defs':{'x':{'$ref':'#/$defs/x'}}}", REFERENCE_CYCLE, "/$defs/x/$ref"),
                arguments("{'anyOf':[{'$ref':'#'}]}", REFERENCE_CYCLE, "/anyOf/0/$ref"),
                arguments("{'allOf':[{'$ref':'#'}]}", REFERENCE_CYCLE, "/allOf/0/$ref"));
    }

    static Stream<Arguments> malformedTypes() {
        return requirement("A type is a type name or a nonempty array of type names of different kinds",
                arguments("{'type':1}", INVALID_TYPE, "/type"), arguments("{'type':'text'}", INVALID_TYPE, "/type"),
                arguments("{'type':[]}", INVALID_TYPE, "/type"),
                arguments("{'type':['null',{}]}", INVALID_TYPE, "/type/1"),
                arguments("{'type':['object','object']}", OVERLAPPING_KINDS, "/type/1"),
                arguments("{'type':['integer','number']}", OVERLAPPING_KINDS, "/type/1"));
    }

    static Stream<Arguments> malformedObjectKeywords() {
        return requirement("The object keywords take an object of schemas, a schema or an array of distinct names",
                arguments("{'type':'object','properties':1}", EXPECTED_OBJECT, "/properties"),
                arguments("{'type':'object','additionalProperties':1}", NOT_SCHEMA, "/additionalProperties"),
                arguments("{'type':'object','required':1}", EXPECTED_ARRAY, "/required"),
                arguments("{'type':'object','required':[1]}", EXPECTED_STRING, "/required/0"),
                arguments("{'type':'object','required':['a','a']}", DUPLICATE_REQUIRED, "/required/1"));
    }

    static Stream<Arguments> malformedArrayKeywords() {
        return requirement("The array keywords take a schema or a nonempty array of schemas",
                arguments("{'type':'array','items':[]}", NOT_SCHEMA, "/items"),
                arguments("{'type':'array','prefixItems':[]}", EMPTY_SCHEMA_ARRAY, "/prefixItems"),
                arguments("{'type':'array','prefixItems':{}}", EXPECTED_ARRAY, "/prefixItems"));
    }

    static Stream<Arguments> malformedStringKeywords() {
        return requirement(
                "A pattern is a regular expression of the Rust regex syntax and a format is one that the profile checks",
                arguments("{'type':'string','pattern':'(?=x)'}", INVALID_PATTERN, "/pattern"),
                arguments("{'type':'string','pattern':false}", EXPECTED_STRING, "/pattern"),
                arguments("{'type':'string','format':'email'}", UNSUPPORTED_FORMAT, "/format"),
                arguments("{'type':'string','format':1}", EXPECTED_STRING, "/format"));
    }

    static Stream<Arguments> malformedNumberKeywords() {
        return requirement("A bound is a number and a divisor is a positive number",
                arguments("{'type':'number','multipleOf':0}", INVALID_DIVISOR, "/multipleOf"),
                arguments("{'type':'number','multipleOf':-1}", INVALID_DIVISOR, "/multipleOf"),
                arguments("{'type':'integer','minimum':'x'}", EXPECTED_NUMBER, "/minimum"),
                arguments("{'type':'integer','maximum':'x'}", EXPECTED_NUMBER, "/maximum"),
                arguments("{'type':'integer','exclusiveMinimum':'x'}", EXPECTED_NUMBER, "/exclusiveMinimum"),
                arguments("{'type':'integer','exclusiveMaximum':'x'}", EXPECTED_NUMBER, "/exclusiveMaximum"),
                arguments("{'type':'integer','multipleOf':'x'}", EXPECTED_NUMBER, "/multipleOf"));
    }

    static Stream<Arguments> malformedSizes() {
        return requirement("The bound of a size is a nonnegative integer", size("object", "minProperties", "-1"),
                size("object", "minProperties", "1.5"), size("object", "maxProperties", "-1"),
                size("object", "maxProperties", "1.5"), size("array", "minItems", "-1"),
                size("array", "minItems", "1.5"), size("array", "maxItems", "-1"), size("array", "maxItems", "1.5"),
                size("string", "minLength", "-1"), size("string", "minLength", "1.5"),
                size("string", "maxLength", "-1"), size("string", "maxLength", "1.5"));
    }

    private static Arguments size(String typeName, String keyword, String bound) {
        return arguments("{'type':'%s','%s':%s}".formatted(typeName, keyword, bound), INVALID_SIZE, "/" + keyword);
    }

    static Stream<Arguments> malformedLiteralsAndAnnotations() {
        return requirement(
                "An enumeration, a list of examples and an annotation have the kind of value their keyword needs",
                arguments("{'enum':1}", EXPECTED_ARRAY, "/enum"),
                arguments("{'examples':1}", EXPECTED_ARRAY, "/examples"),
                arguments("{'deprecated':1}", EXPECTED_BOOLEAN, "/deprecated"),
                arguments("{'readOnly':1}", EXPECTED_BOOLEAN, "/readOnly"),
                arguments("{'writeOnly':'no'}", EXPECTED_BOOLEAN, "/writeOnly"),
                arguments("{'$comment':false}", EXPECTED_STRING, "/$comment"),
                arguments("{'title':false}", EXPECTED_STRING, "/title"),
                arguments("{'description':false}", EXPECTED_STRING, "/description"));
    }

    static Stream<Arguments> malformedUnions() {
        return requirement("The members of a union form a nonempty array and allow disjoint kinds",
                arguments("{'anyOf':[]}", EMPTY_SCHEMA_ARRAY, "/anyOf"),
                arguments("{'oneOf':1}", EXPECTED_ARRAY, "/oneOf"),
                arguments("{'anyOf':[{'type':'integer'},{'type':'number'}]}", OVERLAPPING_KINDS, "/anyOf"),
                arguments("{'oneOf':[{'type':'boolean'},{'enum':[false]}]}", OVERLAPPING_KINDS, "/oneOf"),
                arguments("{'anyOf':[true,{'type':'string'}]}", OVERLAPPING_KINDS, "/anyOf"));
    }

    static Stream<Arguments> malformedSchemasOfAllOf() {
        return requirement(
                "The schemas of allOf form a nonempty array, and each of them obeys the rules of the profile by itself",
                arguments("{'allOf':[]}", EMPTY_SCHEMA_ARRAY, "/allOf"),
                arguments("{'allOf':1}", EXPECTED_ARRAY, "/allOf"), arguments("{'allOf':[1]}", NOT_SCHEMA, "/allOf/0"),
                arguments("{'type':'string','allOf':[{'pattern':'a'}]}", MISSING_TYPE, "/allOf/0/pattern"),
                arguments("{'anyOf':[{'allOf':[{'type':'string'}]},{'type':'string'}]}", OVERLAPPING_KINDS, "/anyOf"));
    }

    static Stream<Arguments> unionsWithoutTagField() {
        return requirement("Members that allow objects need a tag field that each requires and gives a different const",
                arguments("{'oneOf':[{'type':'object'},{'type':'object'}]}", AMBIGUOUS_TAG, "/oneOf"),
                arguments("""
                        {'oneOf':[{'type':'object','required':['k'],'additionalProperties':{'const':1}},
                        {'type':'object','required':['k'],'additionalProperties':{'const':2}}]}""", AMBIGUOUS_TAG,
                        "/oneOf"),
                arguments("""
                        {'oneOf':[{'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':1}}}]},
                        {'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':2}}}]}]}""",
                        AMBIGUOUS_TAG, "/oneOf"),
                arguments(
                        """
                                {'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'allOf':[{'const':2},{'const':1}]}}},
                                {'type':'object','required':['k'],'properties':{'k':{'const':2}}}]}""",
                        AMBIGUOUS_TAG, "/oneOf"),
                secondObjectMember("'required':[],'properties':{'k':{'const':2}}"),
                secondObjectMember("'required':['k'],'properties':{'k':{'const':1.0}}"),
                secondObjectMember("'required':['other'],'properties':{'other':{'const':2}}"));
    }

    private static Arguments secondObjectMember(String keywordsOfSecondMember) {
        return arguments("""
                {'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':1}}},{'type':'object',%s}]}"""
                .formatted(keywordsOfSecondMember), AMBIGUOUS_TAG, "/anyOf");
    }

    @ParameterizedTest(name = "{0}: {2} at {3} in {1}")
    @DisplayName("A schema outside the profile is rejected with the problem and the pointer of the place")
    @MethodSource({ "excludedKeywords", "keywordsWithoutMatchingType", "malformedDocuments", "unsupportedReferences",
            "unresolvableReferences", "malformedTypes", "malformedObjectKeywords", "malformedArrayKeywords",
            "malformedStringKeywords", "malformedNumberKeywords", "malformedSizes", "malformedLiteralsAndAnnotations",
            "malformedUnions", "malformedSchemasOfAllOf", "unionsWithoutTagField" })
    void rejectsSchemaOutsideProfile(String requirement, String schema, SchemaProblem problem, String schemaPointer) {
        assertRejected(schema, problem, schemaPointer);
    }

    static Stream<Arguments> invalidVariableSchemas() {
        val referenceToVariableA = json(REFERENCE_TO_VARIABLE_A);
        return Stream.of(
                arguments("Variable schemas that refer to each other without entering a field or an element",
                        Map.of("a", json("{'$ref':'sapl:variable:b'}"), "b", referenceToVariableA), REFERENCE_CYCLE,
                        "/$ref", "b"),
                arguments("A schema ID that differs from the URI of the variable",
                        Map.of("a", json("{'$id':'sapl:variable:b'}")), ID_MISMATCH, "/$id", "a"),
                arguments("A variable that holds no schema", Map.of("a", Value.ONE), NOT_SCHEMA, "", "a"));
    }

    @MethodSource("invalidVariableSchemas")
    @ParameterizedTest(name = "{0}: {2} at {3} in {4}")
    @DisplayName("A problem in a referenced variable schema is located in that variable")
    void rejectsInvalidVariableSchema(String description, Map<String, Value> variables, SchemaProblem problem,
            String schemaPointer, String variable) {
        assertRejectedInVariable(json(REFERENCE_TO_VARIABLE_A), variables, SchemaLimits.defaults(), problem,
                schemaPointer, variable, "/$ref");
    }

    @Test
    @DisplayName("A definition whose name is not ASCII is referenced with the percent escapes of its UTF-8 bytes")
    void resolvesPercentEncodedReferenceToDefinitionWithNameBeyondAscii() {
        val schema = Schema.compile(
                json("{'$defs':{'gr\u00F6\u00DFe':{'type':'string'}},'$ref':'#/$defs/gr%C3%B6%C3%9Fe'}"), NO_VARIABLES,
                SchemaLimits.defaults());
        assertThat(schema).satisfies(compiled -> assertThat(compiled.isValid(Value.of("x"))).isTrue(),
                compiled -> assertThat(compiled.isValid(Value.ONE)).isFalse());
    }

    @Test
    @DisplayName("An unpaired surrogate in a reference does not name the definition whose name is its replacement character")
    void rejectsUnpairedSurrogateInReference() {
        val schema = Value.ofObject(Map.of("$defs", json("{'?':true}"), "$ref", Value.of("#/$defs/\uD800")));
        assertRejected(schema, NO_VARIABLES, SchemaLimits.defaults(), INVALID_REFERENCE, "/$ref");
    }
}
