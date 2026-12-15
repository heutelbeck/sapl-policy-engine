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

import static io.sapl.schema.SchemaTestSupport.assertErrors;
import static io.sapl.schema.SchemaTestSupport.assertValidation;
import static io.sapl.schema.SchemaTestSupport.assertValidity;
import static io.sapl.schema.SchemaTestSupport.compile;
import static io.sapl.schema.SchemaTestSupport.error;
import static io.sapl.schema.SchemaTestSupport.json;
import static io.sapl.schema.SchemaTestSupport.requirement;
import static io.sapl.schema.ValidationReason.CONST;
import static io.sapl.schema.ValidationReason.ENUM;
import static io.sapl.schema.ValidationReason.EXCLUSIVE_MAXIMUM;
import static io.sapl.schema.ValidationReason.EXCLUSIVE_MINIMUM;
import static io.sapl.schema.ValidationReason.FALSE_SCHEMA;
import static io.sapl.schema.ValidationReason.FORMAT;
import static io.sapl.schema.ValidationReason.MAXIMUM;
import static io.sapl.schema.ValidationReason.MAX_ITEMS;
import static io.sapl.schema.ValidationReason.MAX_LENGTH;
import static io.sapl.schema.ValidationReason.MAX_PROPERTIES;
import static io.sapl.schema.ValidationReason.MINIMUM;
import static io.sapl.schema.ValidationReason.MIN_ITEMS;
import static io.sapl.schema.ValidationReason.MIN_LENGTH;
import static io.sapl.schema.ValidationReason.MIN_PROPERTIES;
import static io.sapl.schema.ValidationReason.MULTIPLE_OF;
import static io.sapl.schema.ValidationReason.PATTERN;
import static io.sapl.schema.ValidationReason.REQUIRED;
import static io.sapl.schema.ValidationReason.TYPE;
import static io.sapl.schema.ValidationReason.UNION;
import static java.util.function.Function.identity;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("Validation of SAPL values")
class SchemaValidationTests {
    private static final String NULL_OR_INTEGER_OR_STRING       = "{'type':['null','integer','string'],'minimum':5,'minLength':1}";
    private static final String SEVERAL_PATTERNS                = "{'type':'string','minLength':3,'allOf':[{'type':'string','pattern':'[0-9]'},{'type':'string','pattern':'[A-Z]'}]}";
    private static final String BASE_AND_EXTENSION              = """
            {'type':'object','allOf':[{'$ref':'#/$defs/base'},
            {'type':'object','required':['extra'],'properties':{'extra':{'type':'number'}}}],
            '$defs':{'base':{'type':'object','required':['id'],'properties':{'id':{'type':'string'}}}}}
            """;
    private static final String UNION_MEMBER_NARROWED_BY_ALL_OF = "{'anyOf':[{'allOf':[{'type':['string','number']},{'type':['string','null']}]},{'type':'number'}]}";
    private static final String OWN_AND_REFERENCED_ITEMS        = "{'$defs':{'x':{'type':'array','items':{'type':'number'}}},'$ref':'#/$defs/x','type':'array','items':%s}";

    private static Arguments valid(String schema, String value) {
        return arguments(schema, value, List.of());
    }

    private static Arguments invalid(String schema, String value, ValidationError... expectedErrors) {
        return arguments(schema, value, List.of(expectedErrors));
    }

    static Stream<Arguments> booleanSchemasAndTypes() {
        return requirement("A Boolean schema allows every value or none and a type allows the kinds it names",
                valid("true", "[{},null]"), valid("{}", "{'a':true}"),
                invalid("false", "null", error("", "", FALSE_SCHEMA)), valid("{'type':'boolean'}", "true"),
                valid("{'type':'null'}", "null"), invalid("{'type':'string'}", "1", error("", "/type", TYPE)),
                valid("{'type':'integer'}", "1.0"), valid("{'type':'integer'}", "1e100"),
                invalid("{'type':'integer'}", "-0.01", error("", "/type", TYPE)));
    }

    static Stream<Arguments> keywordsForAnotherKind() {
        return requirement("A keyword for one kind of value does not constrain a value of another kind",
                valid(NULL_OR_INTEGER_OR_STRING, "null"), valid("{'type':['null','string'],'pattern':'^a'}", "null"),
                valid("{'type':['null','object'],'minProperties':1}", "null"),
                valid("{'type':['null','array'],'minItems':1}", "null"),
                invalid(NULL_OR_INTEGER_OR_STRING, "4", error("", "/minimum", MINIMUM)),
                invalid(NULL_OR_INTEGER_OR_STRING, "''", error("", "/minLength", MIN_LENGTH)));
    }

    static Stream<Arguments> literals() {
        return requirement("JSON equality ignores the scale of a number and the order of fields",
                valid("{'enum':[{'a':1,'b':[false]},null,1,1.0]}", "{'b':[false],'a':1.0}"),
                invalid("{'enum':[null,1]}", "true", error("", "/enum", ENUM)),
                invalid("{'enum':[]}", "[]", error("", "/enum", ENUM)),
                invalid("{'const':[1,2]}", "[2,1]", error("", "/const", CONST)), valid("{'const':[1,2]}", "[1.0,2]"),
                valid("{'const':null}", "null"),
                invalid("{'const':{'k':null}}", "{'b':null}", error("", "/const", CONST)));
    }

    static Stream<Arguments> objects() {
        return requirement(
                "An object is checked against its required names and its size and each field against its schema",
                valid("{'type':'object','required':[],'properties':{}}", "{}"),
                invalid("{'type':'object','required':['a']}", "{}", error("", "/required/0", REQUIRED)),
                invalid("{'type':'object','properties':{'a~/':{'type':'string'}}}", "{'a~/':false}",
                        error("/a~0~1", "/properties/a~0~1/type", TYPE)),
                valid("{'type':'object','properties':{'k':true},'additionalProperties':false}", "{'k':1}"),
                invalid("{'type':'object','additionalProperties':false}", "{'x':1}",
                        error("/x", "/additionalProperties", FALSE_SCHEMA)),
                valid("{'type':'object','additionalProperties':true}", "{'x':1}"),
                invalid("{'type':'object','additionalProperties':{'type':'integer'}}", "{'x':1.5}",
                        error("/x", "/additionalProperties/type", TYPE)),
                valid("{'type':'object','minProperties':1.0}", "{'x':1}"),
                invalid("{'type':'object','minProperties':1.0}", "{}", error("", "/minProperties", MIN_PROPERTIES)),
                valid("{'type':'object','maxProperties':1.0}", "{'x':1}"),
                invalid("{'type':'object','maxProperties':1.0}", "{'x':1,'y':2}",
                        error("", "/maxProperties", MAX_PROPERTIES)));
    }

    static Stream<Arguments> arrays() {
        return requirement(
                "An array is checked against its size, each prefix element against its position and each remaining element against items",
                valid("{'type':'array','prefixItems':[{'type':'string'},false],'items':false}", "[]"),
                invalid("{'type':'array','prefixItems':[true,false]}", "[1,2]",
                        error("/1", "/prefixItems/1", FALSE_SCHEMA)),
                invalid("{'type':'array','prefixItems':[true],'items':false}", "[1,2]",
                        error("/1", "/items", FALSE_SCHEMA)),
                valid("{'type':'array','prefixItems':[{'type':'string'}],'items':{'type':'integer'}}", "['x',1,2]"),
                invalid("{'type':'array','items':{'type':'integer'}}", "[0,1.5]", error("/1", "/items/type", TYPE)),
                valid("{'type':'array','minItems':1.0}", "[0]"),
                invalid("{'type':'array','minItems':1.0}", "[]", error("", "/minItems", MIN_ITEMS)),
                valid("{'type':'array','maxItems':1.0}", "[0]"),
                invalid("{'type':'array','maxItems':1.0}", "[0,1]", error("", "/maxItems", MAX_ITEMS)),
                valid("{'type':'array','maxItems':0}", "[]"));
    }

    static Stream<Arguments> strings() {
        return requirement("A string is checked against its length in code points and searched for its pattern",
                valid("{'type':'string','pattern':'[0-9]+'}", "'ab12cd'"),
                invalid("{'type':'string','pattern':'^x$'}", "'xx'", error("", "/pattern", PATTERN)),
                valid("{'type':'string','pattern':'(?i)abc'}", "'ABC'"),
                valid("{'type':'string','minLength':1,'maxLength':1}", "'\uD83C\uDF0D'"),
                valid("{'type':'string','minLength':1.0}", "'a'"),
                invalid("{'type':'string','minLength':1.0}", "''", error("", "/minLength", MIN_LENGTH)),
                valid("{'type':'string','maxLength':1.0}", "'a'"),
                invalid("{'type':'string','maxLength':1.0}", "'ab'", error("", "/maxLength", MAX_LENGTH)),
                invalid("{'type':'string','minLength':1e50}", "'x'", error("", "/minLength", MIN_LENGTH)));
    }

    static Stream<Arguments> numbers() {
        return requirement("A number is checked against its bounds and its divisor without rounding",
                valid("{'type':'number','minimum':0.1,'maximum':0.1}", "0.1"),
                invalid("{'type':'number','exclusiveMinimum':0.1}", "0.1",
                        error("", "/exclusiveMinimum", EXCLUSIVE_MINIMUM)),
                invalid("{'type':'number','exclusiveMaximum':0.1}", "0.1",
                        error("", "/exclusiveMaximum", EXCLUSIVE_MAXIMUM)),
                invalid("{'type':'number','minimum':0.1}", "0.09", error("", "/minimum", MINIMUM)),
                invalid("{'type':'number','maximum':0.1}", "0.11", error("", "/maximum", MAXIMUM)),
                valid("{'type':'number','exclusiveMinimum':-1,'exclusiveMaximum':1}", "0"),
                valid("{'type':'number','multipleOf':0.1}", "-0.3"),
                invalid("{'type':'number','multipleOf':0.01}", "0.011", error("", "/multipleOf", MULTIPLE_OF)));
    }

    static Stream<Arguments> unionsOfDisjointKinds() {
        return requirement("The kind of the value selects the member of a union",
                valid("{'oneOf':[{'type':'integer'},{'type':'null'}]}", "null"),
                valid("{'anyOf':[{'enum':['a']},{'const':false}]}", "'a'"), valid("{'oneOf':[false,true]}", "[]"),
                invalid("{'oneOf':[{'type':'string'},{'type':'integer'}]}", "false", error("", "/oneOf", UNION)),
                invalid("{'anyOf':[{'type':'integer'},{'type':'null'}]}", "1.5", error("", "/anyOf/0/type", TYPE)));
    }

    static Stream<Arguments> references() {
        return requirement(
                "A reference adds the keywords of the schema it names to the keywords beside it, each reported at its own place",
                invalid("""
                        {'type':'object','properties':{'x':{'type':'string','maxLength':2}},'$ref':'#/$defs/a',
                        '$defs':{'a':{'type':'object','properties':{'x':{'type':'string','minLength':2}},'$ref':'#/$defs/b'},
                        'b':{'type':'object','properties':{'x':{'type':'string','pattern':'^z'}}}}}
                        """,
                        "{'x':'a'}", error("/x", "/$defs/a/properties/x/minLength", MIN_LENGTH),
                        error("/x", "/$defs/b/properties/x/pattern", PATTERN)),
                invalid("""
                        {'type':'object','properties':{'x':{'type':'string','maxLength':2}},'$ref':'#/$defs/base',
                        '$defs':{'base':{'type':'object','properties':{'x':{'type':'string','pattern':'^z'}}}}}
                        """, "{'x':'abc'}", error("/x", "/properties/x/maxLength", MAX_LENGTH),
                        error("/x", "/$defs/base/properties/x/pattern", PATTERN)),
                invalid("{'$defs':{'a~/ b':{'type':'string'}},'$ref':'#/$defs/a~0~1%20b'}", "0",
                        error("", "/$defs/a~0~1 b/type", TYPE)),
                invalid("{'$defs':{'~1':{'type':'string'}},'$ref':'#/$defs/~01'}", "0",
                        error("", "/$defs/~01/type", TYPE)),
                invalid("{'$defs':{'x':{'type':'number'}},'$ref':'#/$defs/x','type':'integer'}", "1.2",
                        error("", "/type", TYPE)),
                invalid(OWN_AND_REFERENCED_ITEMS.formatted("{'type':'integer'}"), "[1.2]",
                        error("/0", "/items/type", TYPE)),
                invalid(OWN_AND_REFERENCED_ITEMS.formatted("true"), "['x']", error("/0", "/$defs/x/items/type", TYPE)));
    }

    static Stream<Arguments> schemasOfAllOf() {
        return requirement(
                "Every schema of allOf holds for the value together with the keywords beside it, each reported at its own place",
                valid(SEVERAL_PATTERNS, "'A1b'"),
                invalid(SEVERAL_PATTERNS, "'a1b'", error("", "/allOf/1/pattern", PATTERN)),
                invalid(SEVERAL_PATTERNS, "'x'", error("", "/minLength", MIN_LENGTH),
                        error("", "/allOf/0/pattern", PATTERN), error("", "/allOf/1/pattern", PATTERN)),
                valid(BASE_AND_EXTENSION, "{'id':'a','extra':1}"),
                invalid(BASE_AND_EXTENSION, "{'id':1}", error("", "/allOf/1/required/0", REQUIRED),
                        error("/id", "/$defs/base/properties/id/type", TYPE)),
                invalid("{'allOf':[{'$ref':'#/$defs/a'},{'$ref':'#/$defs/a'}],'$defs':{'a':{'type':'string'}}}", "1",
                        error("", "/$defs/a/type", TYPE)),
                invalid("{'allOf':[{'allOf':[{'type':'null'}]}]}", "1", error("", "/allOf/0/allOf/0/type", TYPE)),
                invalid("{'allOf':[true,false]}", "1", error("", "/allOf/1", FALSE_SCHEMA)),
                invalid("{'allOf':[{'anyOf':[{'type':'string'},{'type':'number','minimum':5}]}]}", "1",
                        error("", "/allOf/0/anyOf/1/minimum", MINIMUM)),
                invalid("{'type':'array','items':{'allOf':[{'type':'number'},{'type':'number','minimum':1}]}}", "[0]",
                        error("/0", "/items/allOf/1/minimum", MINIMUM)),
                valid(UNION_MEMBER_NARROWED_BY_ALL_OF, "'a'"), valid(UNION_MEMBER_NARROWED_BY_ALL_OF, "1"),
                invalid(UNION_MEMBER_NARROWED_BY_ALL_OF, "null", error("", "/anyOf", UNION)));
    }

    static Stream<Arguments> annotations() {
        return requirement("An annotation constrains no value, also one that the schema would not allow", valid(
                "{'title':'T','description':'D','deprecated':true,'readOnly':true,'writeOnly':false,'default':false,'examples':[1,null],'$comment':'x'}",
                "[]"), valid("{'type':'string','default':1}", "'x'"), valid("{'type':'string','examples':[1]}", "'x'"),
                invalid("{'type':'string','examples':['x']}", "1", error("", "/type", TYPE)));
    }

    @ParameterizedTest(name = "{0}: {1} on {2}")
    @DisplayName("A value is valid or is reported with the place in the value, the keyword it violates and the reason")
    @MethodSource({ "booleanSchemasAndTypes", "keywordsForAnotherKind", "literals", "objects", "arrays", "strings",
            "numbers", "unionsOfDisjointKinds", "references", "schemasOfAllOf", "annotations" })
    void validatesValue(String requirement, String schema, String value, List<ValidationError> expectedErrors) {
        assertValidation(schema, value, expectedErrors);
    }

    @ParameterizedTest(name = "{0}: {1} is valid = {2}")
    @DisplayName("A format checks the string against its grammar, and dates and times are those that the time functions of SAPL read")
    @CsvSource({ "date-time,2024-02-29T23:59:59Z,true", "date-time,2000-02-29t00:00:00.123456789z,true",
            "date-time,0000-01-01T00:00:00-00:00,true", "date-time,1991-01-01T04:05:06-18:00,true",
            "date-time,1991-01-01T04:05:06+18:00,true", "date-time,2017-01-01T00:59:60+01:00,true",
            "date-time,2016-12-31T23:59:60Z,true", "date-time,2016-12-30T23:59:60Z,true",
            "date-time,2017-01-02T00:59:60+01:00,true", "date-time,2016-12-31T23:58:60Z,false",
            "date-time,2016-12-31T22:59:60Z,false", "date-time,2000-02-29T00:00:00.1234567890Z,false",
            "date-time,1991-01-01T04:05:06-18:01,false", "date-time,1991-01-01T04:05:06+23:59,false",
            "date-time,1900-02-29T00:00:00Z,false", "date-time,2024-04-31T00:00:00Z,false",
            "date-time,2024-01-01T00:00:00,false", "date-time,2024-01-01T24:00:00Z,false",
            "date-time,2024-01-01T23:60:00Z,false", "date-time,2024-01-01T23:59:61Z,false",
            "date-time,2024-01-01T00:00:00+24:00,false", "date-time,2024-01-01T00:00:00-03:60,false",
            "date-time,2024-01-01T00:00:00.Z,false", "date-time,2024-01-01 00:00:00Z,false",
            "date-time,2024-01-01T00:00:00Zx,false", "date-time,'',false", "date,2024-02-29,true",
            "date,1900-02-29,false", "date,2024-04-31,false", "date,2024-13-01,false", "date,2024-00-10,false",
            "date,2024-01-00,false", "date,2024-1-01,false", "date,24-01-01,false", "date,2024/01/01,false",
            "date,2024-01/01,false", "date,20x4-01-01,false", "date,2024-0a-01,false", "date,2024-01-0a,false",
            "date,2024-01-01T00:00:00Z,false", "date,'',false", "time,23:59:59Z,true", "time,00:00:00.123456789z,true",
            "time,12:00:00+01:30,true", "time,12:00:00-18:00,true", "time,12:00:00-18:01,false",
            "time,12:00:00.1234567890Z,false", "time,23:59:60Z,true", "time,00:59:60+01:00,true",
            "time,15:59:60-08:00,true", "time,22:59:60Z,false", "time,23:59:60+01:00,false", "time,12:00:00,false",
            "time,24:00:00Z,false", "time,12:60:00Z,false", "time,12:00:61Z,false", "time,12:00:00.Z,false",
            "time,12:00:00+24:00,false", "time,12:00Z,false", "time,1:00:00Z,false", "time,12:00:00Zx,false",
            "time,12-00:00Z,false", "time,12:00-00Z,false", "time,x2:00:00Z,false", "time,12:x0:00Z,false",
            "time,12:00:0xZ,false", "time,12:00:00.5,false", "time,12:00:00X,false", "time,12:00:00+0100,false",
            "time,12:00:00*01:00,false", "time,12:00:00+01-00,false", "time,12:00:00+x1:00,false", "time,'',false",
            "uuid,2eb8aa08-aa98-11ea-b4aa-73b441d16380,true", "uuid,2EB8AA08-AA98-11EA-B4AA-73B441D16380,true",
            "uuid,99c17cbb-656f-f64f-fb7f-000000000000,true", "uuid,2eb8aa08aa9811eab4aa73b441d16380,false",
            "uuid,2eb8aa08-aa98-11ea-b4aa-73b441d1638,false", "uuid,2eb8aa08-aa98-11ea-b4aa-73b441d163800,false",
            "uuid,2eb8aa08-aa98-11ea-b4aa73b44-1d16380,false", "uuid,2eb8aa08-aa98-11ea-b4aa-73b441d1638g,false",
            "uuid,{2eb8aa08-aa98-11ea-b4aa-73b441d16380},false", "uuid,'',false", "ipv4,192.168.0.1,true",
            "ipv4,0.0.0.0,true", "ipv4,255.255.255.255,true", "ipv4,256.0.0.1,false", "ipv4,1.2.3,false",
            "ipv4,1.2.3.4.5,false", "ipv4,01.2.3.4,false", "ipv4,1.2.3.04,false", "ipv4,1..3.4,false",
            "ipv4,1.2.3.4.,false", "ipv4,1.2.3.-4,false", "ipv4,0x7f.0.0.1,false", "ipv4,1.2.3.4/24,false",
            "ipv4,' 1.2.3.4',false", "ipv4,1.2.3.1000,false", "ipv4,'',false", "ipv6,::,true", "ipv6,::1,true",
            "ipv6,1:2:3:4:5:6:7:8,true", "ipv6,1::8,true", "ipv6,1:2:3:4:5:6:7::,true", "ipv6,::2:3:4:5:6:7:8,true",
            "ipv6,ABCD:ef01::,true", "ipv6,::ffff:192.168.0.1,true", "ipv6,1:2:3:4:5:6:1.2.3.4,true",
            "ipv6,::1.2.3.4,true", "ipv6,1:2:3:4:5:6:7,false", "ipv6,1:2:3:4:5:6:7:8:9,false",
            "ipv6,1::2:3:4:5:6:7:8,false", "ipv6,1::2::3,false", "ipv6,:::1,false", "ipv6,:2:3:4:5:6:7:8,false",
            "ipv6,1:2:3:4:5:6:7:,false", "ipv6,12345::,false", "ipv6,g::,false", "ipv6,fe80::1%eth0,false",
            "ipv6,fe80::/64,false", "ipv6,1:2:3:4:5:6:7:1.2.3.4,false", "ipv6,1.2.3.4::,false",
            "ipv6,::ffff:1.2.3,false", "ipv6,::ffff:256.1.1.1,false", "ipv6,::1.2.3.4:5,false", "ipv6,1,false",
            "ipv6,' ::1',false", "ipv6,'',false" })
    void checksFormat(String format, String string, boolean isValid) {
        val schema = compile("{'type':'string','format':'%s'}".formatted(format));
        if (isValid) {
            assertErrors(schema, Value.of(string));
        } else {
            assertErrors(schema, Value.of(string), error("", "/format", FORMAT));
        }
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("A format constrains only strings")
    @ValueSource(strings = { "date", "time", "uuid", "ipv4", "ipv6", "date-time" })
    void appliesFormatOnlyToStrings(String format) {
        val schema = compile("{'type':['string','number'],'format':'%s'}".formatted(format));
        assertErrors(schema, Value.ONE);
    }

    static Stream<Arguments> objectsWithTagValueBelowAllOf() {
        val schema = """
                {'oneOf':[
                  {'allOf':[{'$ref':'#/$defs/base'},
                    {'type':'object','required':['kind'],'properties':{'kind':{'const':'file'}}}]},
                  {'allOf':[{'$ref':'#/$defs/base'},{'$ref':'#/$defs/listing'},
                    {'type':'object','required':['kind'],'properties':{'kind':{'const':'folder'}}}]}],
                 '$defs':{'base':{'type':'object','required':['name']},
                  'listing':{'type':'object','required':['children'],'allOf':[{'$ref':'#/$defs/base'}]}}}
                """;
        return requirement("A member that takes its tag field from a schema of allOf is selected by the tag value",
                arguments(schema, "{'kind':'file','name':'a'}", true),
                arguments(schema, "{'kind':'folder','name':'a','children':[]}", true),
                arguments(schema, "{'kind':'folder','name':'a'}", false), arguments(schema, "{'kind':'file'}", false),
                arguments(schema, "{'kind':'link','name':'a'}", false));
    }

    static Stream<Arguments> arraysBelowSchemaWithAllOfThatNamesItself() {
        val schema = "{'type':'array','items':{'$ref':'#'},'allOf':[{'type':'array','maxItems':1}]}";
        return requirement(
                "The schemas of allOf hold at every level of a value below a schema that names itself for its elements",
                arguments(schema, "[]", true), arguments(schema, "[[[]]]", true), arguments(schema, "[[],[]]", false),
                arguments(schema, "[[[[],[]]]]", false), arguments(schema, "[[[1]]]", false));
    }

    static Stream<Arguments> objectsWithTagValueFromReferencedSchemas() {
        val schema = """
                {'oneOf':[
                  {'type':'object','required':['name'],'$ref':'#/$defs/named',
                   'allOf':[{'$ref':'#/$defs/named'},{'$ref':'#/$defs/tagged'}],
                   'properties':{'kind':{'$ref':'#/$defs/fileKind'}}},
                  {'type':'object','required':['children'],'$ref':'#/$defs/tagged',
                   'properties':{'kind':{'allOf':[{'const':'folder'}]}}}],
                 '$defs':{'named':{'type':'object','required':['name']},
                  'tagged':{'type':'object','required':['kind']},'fileKind':{'const':'file'}}}
                """;
        return requirement(
                "A member is selected by a tag field that a referenced schema requires and whose const a further schema gives",
                arguments(schema, "{'kind':'file','name':'a'}", true),
                arguments(schema, "{'kind':'folder','children':[]}", true),
                arguments(schema, "{'kind':'folder','name':'a'}", false),
                arguments(schema, "{'kind':'link','name':'a'}", false), arguments(schema, "{'name':'a'}", false));
    }

    static Stream<Arguments> objectsWithTagFieldOfSeveralConsts() {
        val schema = """
                {'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'allOf':[{'const':2},{'const':1}]}}},
                  {'type':'object','required':['k'],'properties':{'k':{'const':1}}}]}
                """;
        return requirement("The first const of a tag field in schema order is the tag value of the member",
                arguments(schema, "{'k':1}", true), arguments(schema, "{'k':2}", false));
    }

    static Stream<Arguments> arraysBelowRecursiveUnion() {
        val schema = "{'anyOf':[{'type':'null'},{'type':'array','items':{'$ref':'#'}}]}";
        return requirement("A union that refers to itself through its elements selects a member again at every element",
                arguments(schema, "[[[null]],null]", true), arguments(schema, "[[[0]]]", false));
    }

    @ParameterizedTest(name = "{0}: {2} is valid = {3}")
    @DisplayName("The members, the schemas of allOf and the references that apply to a value decide its validity")
    @MethodSource({ "objectsWithTagValueBelowAllOf", "arraysBelowSchemaWithAllOfThatNamesItself",
            "objectsWithTagValueFromReferencedSchemas", "objectsWithTagFieldOfSeveralConsts",
            "arraysBelowRecursiveUnion" })
    void decidesValidityBySelectedSchemas(String requirement, String schema, String value, boolean isValid) {
        assertValidity(compile(schema), json(value), isValid);
    }

    static Stream<Arguments> stringsThatRustAndEcmaScriptJudgeDifferently() {
        return Stream.of(
                requirement("The dot matches every character but the line feed", arguments("^.$", "\r", true),
                        arguments("^.$", "\u2028", true), arguments("^.$", "\n", false)),
                requirement("A digit is a Unicode decimal digit", arguments("^\\d$", "\u07C0", true),
                        arguments("^\\D$", "\u07C0", false)),
                requirement("A word character is a Unicode letter, digit or connector",
                        arguments("^\\w$", "\u00E9", true), arguments("^\\W$", "\u00E9", false)),
                requirement("The byte order mark is no whitespace", arguments("^\\s$", "\uFEFF", false),
                        arguments("^\\S$", "\uFEFF", true)))
                .flatMap(identity());
    }

    @ParameterizedTest(name = "{0}: {1} is valid = {3}")
    @MethodSource("stringsThatRustAndEcmaScriptJudgeDifferently")
    @DisplayName("A pattern has the meaning of the Rust regex syntax where ECMAScript differs")
    void searchesWithRustRegexSyntax(String difference, String pattern, String string, boolean isValid) {
        val schema = Schema.compile(Value.ofObject(Map.of("type", Value.of("string"), "pattern", Value.of(pattern))),
                Map.of(), SchemaLimits.defaults());
        assertValidity(schema, Value.of(string), isValid);
    }

    static Stream<Arguments> objectsWithTagValues() {
        return Stream.of("oneOf", "anyOf")
                .flatMap(keyword -> Stream.of(arguments(keyword, "{'tag':{'k':[1.0]},'x':true}", true),
                        arguments(keyword, "{'tag':null,'y':true}", true), arguments(keyword, "1", true),
                        arguments(keyword, "{'tag':null,'x':true}", false), arguments(keyword, "{}", false),
                        arguments(keyword, "{'tag':false}", false)));
    }

    @MethodSource("objectsWithTagValues")
    @ParameterizedTest(name = "{0}: {1} is valid = {2}")
    @DisplayName("The tag value of an object selects the member, also a tag value that is an object")
    void selectsMemberByTagValue(String unionKeyword, String value, boolean isValid) {
        val schema = compile("""
                {'%s':[\
                  {'type':'object','required':['tag','x'],'properties':{'tag':{'const':{'k':[1]}}}},\
                  {'type':'object','required':['tag','y'],'properties':{'tag':{'const':null}}},\
                  {'type':'number'}]}\
                """.formatted(unionKeyword));
        assertValidity(schema, json(value), isValid);
    }

    @ParameterizedTest(name = "{0} is valid = {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = { "[{'a':[{}]}]|true", "[{'a':[true]}]|false" })
    @DisplayName("Variable schemas that refer to each other through fields and elements are resolved when the schema is compiled")
    void resolvesVariableSchemasAtCompileTime(String value, boolean isValid) {
        val variables = new HashMap<String, Value>();
        variables.put("a",
                json("{'$id':'sapl:variable:a','type':'array','items':{'$ref':'sapl:variable:b#/$defs/node'}}"));
        variables.put("b", json(
                "{'$defs':{'node':{'type':'object','properties':{'a':{'$ref':'sapl:variable:a'}}}},'$ref':'#/$defs/node'}"));
        val schema = Schema.compile(json("{'$ref':'sapl:variable:a'}"), variables, SchemaLimits.defaults());
        variables.clear();
        assertValidity(schema, json(value), isValid);
    }
}
