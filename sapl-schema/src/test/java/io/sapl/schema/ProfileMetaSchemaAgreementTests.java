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
import static io.sapl.schema.SchemaTestSupport.json;
import static io.sapl.schema.SchemaTestSupport.nestedArrays;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.model.Value;
import lombok.val;

/**
 * Holds the meta-schema that the module ships against the compiler. The
 * meta-schema matches every schema of the profile. It does not match a schema
 * that breaks a rule on the form of a schema. A rule on what a schema means is
 * left to the compiler. Each case states both results.
 */
@DisplayName("The meta-schema and the compiler")
class ProfileMetaSchemaAgreementTests {
    private static final String REFERENCE_TO_VARIABLE_A = "{'$ref':'sapl:variable:a'}";

    @ParameterizedTest(name = "{0}")
    @DisplayName("A schema that compiles matches the meta-schema")
    @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
            true
            {}
            false
            {'type':'boolean'}
            {'type':'null'}
            {'type':'string'}
            {'type':'integer'}
            {'type':['null','integer','string'],'minimum':5,'minLength':1}
            {'type':['null','string'],'pattern':'^a'}
            {'type':['null','object'],'minProperties':1}
            {'type':['null','array'],'minItems':1}
            {'enum':[{'a':1,'b':[false]},null,1,1.0]}
            {'enum':[null,1]}
            {'enum':[]}
            {'const':[1,2]}
            {'const':null}
            {'const':{'k':null}}
            {'type':'object','required':[],'properties':{}}
            {'type':'object','required':['a']}
            {'type':'object','properties':{'a~/':{'type':'string'}}}
            {'type':'object','properties':{'k':true},'additionalProperties':false}
            {'type':'object','additionalProperties':false}
            {'type':'object','additionalProperties':true}
            {'type':'object','additionalProperties':{'type':'integer'}}
            {'type':'object','minProperties':1.0}
            {'type':'object','maxProperties':1.0}
            {'type':'array','prefixItems':[{'type':'string'},false],'items':false}
            {'type':'array','prefixItems':[true,false]}
            {'type':'array','prefixItems':[true],'items':false}
            {'type':'array','prefixItems':[{'type':'string'}],'items':{'type':'integer'}}
            {'type':'array','items':{'type':'integer'}}
            {'type':'array','minItems':1.0}
            {'type':'array','maxItems':1.0}
            {'type':'array','maxItems':0}
            {'type':'string','pattern':'[0-9]+'}
            {'type':'string','pattern':'^x$'}
            {'type':'string','pattern':'(?i)abc'}
            {'type':'string','minLength':1,'maxLength':1}
            {'type':'string','minLength':1.0}
            {'type':'string','maxLength':1.0}
            {'type':'string','minLength':1e50}
            {'type':'number','minimum':0.1,'maximum':0.1}
            {'type':'number','exclusiveMinimum':0.1}
            {'type':'number','exclusiveMaximum':0.1}
            {'type':'number','minimum':0.1}
            {'type':'number','maximum':0.1}
            {'type':'number','exclusiveMinimum':-1,'exclusiveMaximum':1}
            {'type':'number','multipleOf':0.1}
            {'type':'number','multipleOf':0.01}
            {'oneOf':[{'type':'integer'},{'type':'null'}]}
            {'anyOf':[{'enum':['a']},{'const':false}]}
            {'oneOf':[false,true]}
            {'oneOf':[{'type':'string'},{'type':'integer'}]}
            {'anyOf':[{'type':'integer'},{'type':'null'}]}
            {'type':'object','properties':{'x':{'type':'string','maxLength':2}},'$ref':'#/$defs/a', '$defs':{'a':{'type':'object','properties':{'x':{'type':'string','minLength':2}},'$ref':'#/$defs/b'}, 'b':{'type':'object','properties':{'x':{'type':'string','pattern':'^z'}}}}}
            {'$defs':{'a~/ b':{'type':'string'}},'$ref':'#/$defs/a~0~1%20b'}
            {'$defs':{'~1':{'type':'string'}},'$ref':'#/$defs/~01'}
            {'$defs':{'x':{'type':'number'}},'$ref':'#/$defs/x','type':'integer'}
            {'$defs':{'x':{'type':'array','items':{'type':'number'}}},'$ref':'#/$defs/x','type':'array','items':{'type':'integer'}}
            {'$defs':{'x':{'type':'array','items':{'type':'number'}}},'$ref':'#/$defs/x','type':'array','items':true}
            {'title':'T','description':'D','deprecated':true,'readOnly':true,'writeOnly':false,'default':false,'examples':[1,null],'$comment':'x'}
            {'type':'string','minLength':3,'allOf':[{'type':'string','pattern':'[0-9]'},{'type':'string','pattern':'[A-Z]'}]}
            {'allOf':[{'$ref':'#/$defs/a'},{'allOf':[true,false]}],'$defs':{'a':{'type':'string'}}}
            {'anyOf':[{'allOf':[{'type':['string','number']},{'type':['string','null']}]},{'type':'number'}]}
            {'type':'string','format':'date'}
            {'type':'string','format':'time'}
            {'type':'string','format':'uuid'}
            {'type':'string','format':'ipv4'}
            {'type':['string','null'],'format':'ipv6'}
            {'type':'array'}
            {'type':'object','additionalProperties':{'type':'object','properties':{'x':true}}}
            {'type':'object','properties':{'z':true,'a':false}}
            {'$defs':{'x':{'type':'array'}},'$ref':'#/$defs/x'}
            {'type':'object','properties':{'x':{'$ref':'#'}}}
            {'type':'array','items':{'$ref':'#'}}
            {'type':['null','object','array'],'properties':{'a':true}}
            {'type':'array','prefixItems':[{'type':'object','properties':{'z':true}},{'type':'object','properties':{'z':true,'x':true}}], 'items':{'type':'object','properties':{'a':true}}}
            {'oneOf':[{'type':'object','required':['k'],'properties':{'k':{'const':0},'x':true}}, {'type':'object','required':['k'],'properties':{'k':{'const':1},'y':true}},{'type':'array'}]}
            {'$ref':'#/$defs/base','type':'object','properties':{'own':true}, '$defs':{'base':{'type':'object','properties':{'inherited':true}}}}
            {'type':'object','properties':{'a.b':true,'a':{'type':'object','properties':{'b':true}}}}
            {'type':'object','properties':{'a':{'$ref':'#/$defs/list'},'b':{'$ref':'#/$defs/list'}},'$defs':{'list':{'type':'array'}}}
            {'type':'array','prefixItems':[{'type':'integer'}]}
            {'type':'object','properties':{'id':{'type':['number','null']}}, '$ref':'#/$defs/base','$defs':{'base':{'type':'object','properties':{'id':{'type':'integer'}}}}}
            {'type':'array','items':true, '$ref':'#/$defs/base','$defs':{'base':{'type':'array','items':{'type':'number'}}}}
            {'type':'array','$ref':'#/$defs/base','$defs':{'base':{'type':'array','items':{'type':'number'}}}}
            {'type':'array','prefixItems':[{'type':'null'},{'type':'boolean'}],'maxItems':2}
            {'type':'array','prefixItems':[{'type':['null','string']}], '$ref':'#/$defs/base','$defs':{'base':{'type':'array','items':{'type':['string','number']}}}}
            {'type':'object','properties':{'x':{'type':'number'}}, 'anyOf':[{'type':'object','properties':{'x':{'type':['number','string']}}}]}
            """)
    void matchesSchemaThatCompiles(String schema) {
        val compiledSchema = Schema.compile(json(schema), NO_VARIABLES, SchemaLimits.defaults());
        assertThat(compiledSchema).isNotNull()
                .satisfies(compiled -> assertThat(ProfileMetaSchema.matches(json(schema))).isTrue());
    }

    @ParameterizedTest(name = "{0} has {1} and matches the meta-schema = {2}")
    @DisplayName("A schema that the compiler rejects does not match the meta-schema, unless the rule is one on meaning")
    @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
            # A rule on the form of a schema. The meta-schema states it too.
            {'allOf':true} | EXPECTED_ARRAY | false
            {'allOf':[]} | EMPTY_SCHEMA_ARRAY | false
            {'type':'string','allOf':[{'pattern':'a'}]} | MISSING_TYPE | false
            {'readOnly':1} | EXPECTED_BOOLEAN | false
            {'writeOnly':'no'} | EXPECTED_BOOLEAN | false
            {'not':true} | NOT | false
            {'if':true} | IF | false
            {'then':true} | THEN | false
            {'else':true} | ELSE | false
            {'patternProperties':true} | PATTERN_PROPERTIES | false
            {'propertyNames':true} | PROPERTY_NAMES | false
            {'dependentSchemas':true} | DEPENDENT_SCHEMAS | false
            {'dependentRequired':true} | DEPENDENT_REQUIRED | false
            {'unevaluatedProperties':true} | UNEVALUATED_PROPERTIES | false
            {'unevaluatedItems':true} | UNEVALUATED_ITEMS | false
            {'contains':true} | CONTAINS | false
            {'minContains':true} | MIN_CONTAINS | false
            {'maxContains':true} | MAX_CONTAINS | false
            {'uniqueItems':true} | UNIQUE_ITEMS | false
            {'$anchor':true} | ANCHOR | false
            {'$dynamicRef':true} | DYNAMIC_REF | false
            {'$dynamicAnchor':true} | DYNAMIC_ANCHOR | false
            {'$vocabulary':true} | VOCABULARY | false
            {'x-extension':true} | UNKNOWN_KEYWORD | false
            {'properties':1} | MISSING_TYPE | false
            {'required':1} | MISSING_TYPE | false
            {'additionalProperties':1} | MISSING_TYPE | false
            {'minProperties':1} | MISSING_TYPE | false
            {'maxProperties':1} | MISSING_TYPE | false
            {'items':1} | MISSING_TYPE | false
            {'prefixItems':1} | MISSING_TYPE | false
            {'minItems':1} | MISSING_TYPE | false
            {'maxItems':1} | MISSING_TYPE | false
            {'minLength':1} | MISSING_TYPE | false
            {'maxLength':1} | MISSING_TYPE | false
            {'pattern':1} | MISSING_TYPE | false
            {'format':1} | MISSING_TYPE | false
            {'minimum':1} | MISSING_TYPE | false
            {'maximum':1} | MISSING_TYPE | false
            {'exclusiveMinimum':1} | MISSING_TYPE | false
            {'exclusiveMaximum':1} | MISSING_TYPE | false
            {'multipleOf':1} | MISSING_TYPE | false
            123 | NOT_SCHEMA | false
            {'$schema':'other'} | DIALECT | false
            {'$defs':{'a':{'$schema':'https://json-schema.org/draft/2020-12/schema'}}} | DIALECT | false
            {'$id':123} | INVALID_ID | false
            {'$id':'a b'} | INVALID_ID | false
            {'$id':'x#anchor'} | INVALID_ID | false
            {'$defs':{'a':{'$id':'x'}}} | NESTED_ID | false
            {'$defs':[]} | EXPECTED_OBJECT | false
            {'$defs':{'a~/b':{'oops':true}}} | UNKNOWN_KEYWORD | false
            {'$ref':false} | INVALID_REFERENCE | false
            {'$ref':''} | INVALID_REFERENCE | false
            {'$ref':'http://host'} | INVALID_REFERENCE | false
            {'$ref':'https://host/x'} | INVALID_REFERENCE | false
            {'$ref':'file:/tmp/x'} | INVALID_REFERENCE | false
            {'$ref':'/'} | INVALID_REFERENCE | false
            {'$ref':'other'} | INVALID_REFERENCE | false
            {'$ref':'urn:x'} | INVALID_REFERENCE | false
            {'$ref':'#/properties/x'} | INVALID_REFERENCE | false
            {'$ref':'#anchor'} | INVALID_REFERENCE | false
            {'$ref':'#/$defs/a/b'} | INVALID_REFERENCE | false
            {'$ref':'#/$defs/a~2'} | INVALID_REFERENCE | false
            {'$ref':'#/$defs/~~01'} | INVALID_REFERENCE | false
            {'$ref':'sapl:variable:'} | INVALID_REFERENCE | false
            {'$ref':'sapl:variable:a#'} | INVALID_REFERENCE | false
            {'$ref':'sapl:variable:a/b'} | INVALID_REFERENCE | false
            {'type':1} | INVALID_TYPE | false
            {'type':'text'} | INVALID_TYPE | false
            {'type':[]} | INVALID_TYPE | false
            {'type':['null',{}]} | INVALID_TYPE | false
            {'type':['object','object']} | OVERLAPPING_KINDS | false
            {'type':['integer','number']} | OVERLAPPING_KINDS | false
            {'enum':1} | EXPECTED_ARRAY | false
            {'type':'object','properties':1} | EXPECTED_OBJECT | false
            {'type':'object','additionalProperties':1} | NOT_SCHEMA | false
            {'type':'object','required':1} | EXPECTED_ARRAY | false
            {'type':'object','required':[1]} | EXPECTED_STRING | false
            {'type':'object','required':['a','a']} | DUPLICATE_REQUIRED | false
            {'type':'array','items':[]} | NOT_SCHEMA | false
            {'type':'array','prefixItems':[]} | EMPTY_SCHEMA_ARRAY | false
            {'type':'array','prefixItems':{}} | EXPECTED_ARRAY | false
            {'type':'string','pattern':false} | EXPECTED_STRING | false
            {'type':'string','format':'email'} | UNSUPPORTED_FORMAT | false
            {'type':'string','format':1} | EXPECTED_STRING | false
            {'type':'number','multipleOf':0} | INVALID_DIVISOR | false
            {'type':'number','multipleOf':-1} | INVALID_DIVISOR | false
            {'type':'integer','minimum':'x'} | EXPECTED_NUMBER | false
            {'type':'integer','maximum':'x'} | EXPECTED_NUMBER | false
            {'type':'integer','exclusiveMinimum':'x'} | EXPECTED_NUMBER | false
            {'type':'integer','exclusiveMaximum':'x'} | EXPECTED_NUMBER | false
            {'type':'integer','multipleOf':'x'} | EXPECTED_NUMBER | false
            {'type':'object','minProperties':-1} | INVALID_SIZE | false
            {'type':'object','minProperties':1.5} | INVALID_SIZE | false
            {'type':'object','maxProperties':-1} | INVALID_SIZE | false
            {'type':'object','maxProperties':1.5} | INVALID_SIZE | false
            {'type':'array','minItems':-1} | INVALID_SIZE | false
            {'type':'array','minItems':1.5} | INVALID_SIZE | false
            {'type':'array','maxItems':-1} | INVALID_SIZE | false
            {'type':'array','maxItems':1.5} | INVALID_SIZE | false
            {'type':'string','minLength':-1} | INVALID_SIZE | false
            {'type':'string','minLength':1.5} | INVALID_SIZE | false
            {'type':'string','maxLength':-1} | INVALID_SIZE | false
            {'type':'string','maxLength':1.5} | INVALID_SIZE | false
            {'examples':1} | EXPECTED_ARRAY | false
            {'deprecated':1} | EXPECTED_BOOLEAN | false
            {'$comment':false} | EXPECTED_STRING | false
            {'title':false} | EXPECTED_STRING | false
            {'description':false} | EXPECTED_STRING | false
            {'anyOf':[]} | EMPTY_SCHEMA_ARRAY | false
            {'oneOf':1} | EXPECTED_ARRAY | false
            {'$defs':{'\uFFFD':true},'$ref':'#/$defs/%FF'} | INVALID_REFERENCE | false
            {'type':['integer','null'],'minItems':1} | MISSING_TYPE | false
            # A rule on what a schema means. Only the compiler checks it.
            {'$ref':'#/$defs/missing'} | UNKNOWN_DEFINITION | true
            {'$ref':'sapl:variable:absent'} | UNKNOWN_VARIABLE | true
            {'$ref':'#'} | REFERENCE_CYCLE | true
            {'$defs':{'x':{'$ref':'#/$defs/x'}}} | REFERENCE_CYCLE | true
            {'anyOf':[{'$ref':'#'}]} | REFERENCE_CYCLE | true
            {'allOf':[{'$ref':'#'}]} | REFERENCE_CYCLE | true
            {'anyOf':[{'allOf':[{'type':'string'}]},{'type':'string'}]} | OVERLAPPING_KINDS | true
            {'type':'string','pattern':'(?=x)'} | INVALID_PATTERN | true
            {'anyOf':[{'type':'integer'},{'type':'number'}]} | OVERLAPPING_KINDS | true
            {'oneOf':[{'type':'boolean'},{'enum':[false]}]} | OVERLAPPING_KINDS | true
            {'anyOf':[true,{'type':'string'}]} | OVERLAPPING_KINDS | true
            {'oneOf':[{'type':'object'},{'type':'object'}]} | AMBIGUOUS_TAG | true
            {'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':1}}},{'type':'object','required':[],'properties':{'k':{'const':2}}}]} | AMBIGUOUS_TAG | true
            {'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':1}}},{'type':'object','required':['k'],'properties':{'k':{'const':1.0}}}]} | AMBIGUOUS_TAG | true
            {'anyOf':[{'type':'object','required':['k'],'properties':{'k':{'const':1}}},{'type':'object','required':['other'],'properties':{'other':{'const':2}}}]} | AMBIGUOUS_TAG | true
            """)
    void judgesSchemaThatCompilerRejects(String schema, SchemaProblem problem, boolean matchesMetaSchema) {
        val source   = json(schema);
        val defaults = SchemaLimits.defaults();
        assertThatExceptionOfType(InvalidSchemaException.class)
                .isThrownBy(() -> Schema.compile(source, NO_VARIABLES, defaults))
                .satisfies(failure -> assertThat(failure.problem()).isEqualTo(problem),
                        failure -> assertThat(ProfileMetaSchema.matches(source)).isEqualTo(matchesMetaSchema));
    }

    static Stream<Arguments> variableSchemasThatCompilerRejects() {
        return Stream.of(
                arguments("A schema ID that differs from the URI of the variable is a rule on meaning",
                        json("{'$id':'sapl:variable:b'}"), SchemaProblem.ID_MISMATCH, true),
                arguments("A variable that holds no schema breaks a rule on form", Value.ONE, SchemaProblem.NOT_SCHEMA,
                        false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("variableSchemasThatCompilerRejects")
    @DisplayName("A variable schema that the compiler rejects is judged like the schema")
    void judgesVariableSchemaThatCompilerRejects(String description, Value variableSchema, SchemaProblem problem,
            boolean matchesMetaSchema) {
        val schema    = json(REFERENCE_TO_VARIABLE_A);
        val variables = Map.of("a", variableSchema);
        val defaults  = SchemaLimits.defaults();
        assertThatExceptionOfType(InvalidSchemaException.class)
                .isThrownBy(() -> Schema.compile(schema, variables, defaults))
                .satisfies(failure -> assertThat(failure.problem()).isEqualTo(problem),
                        failure -> assertThat(ProfileMetaSchema.matches(variableSchema)).isEqualTo(matchesMetaSchema));
    }

    @Test
    @DisplayName("Every level of a schema of a hundred thousand nested arrays matches the meta-schema")
    void matchesEveryLevelOfDeepSchema() {
        assertThat(ProfileMetaSchema.matchesEachItemsSubschema(DeepSchemas.integerBelowArrays())).isTrue();
    }

    @Test
    @DisplayName("A chain of a hundred thousand references matches the meta-schema")
    void matchesLongChainOfReferences() {
        assertThat(ProfileMetaSchema.matches(DeepSchemas.chainOfReferences())).isTrue();
    }

    static Stream<Arguments> schemasWithDeepLiteral() {
        return Stream.of(arguments("const", (UnaryOperator<Value>) DeepSchemas::constant),
                arguments("enum", (UnaryOperator<Value>) DeepSchemas::enumeration),
                arguments("tag value", (UnaryOperator<Value>) DeepSchemas::unionWithTagValue));
    }

    @ParameterizedTest(name = "A deep {0}")
    @MethodSource("schemasWithDeepLiteral")
    @DisplayName("A schema with a literal of a hundred thousand levels matches the meta-schema")
    void matchesSchemaWithDeepLiteral(String place, UnaryOperator<Value> schemaWithLiteral) {
        val schema = schemaWithLiteral.apply(nestedArrays(DeepSchemas.LEVELS, Value.ONE));
        assertThat(ProfileMetaSchema.matchesWithDeepLiteral(schema)).isTrue();
    }
}
