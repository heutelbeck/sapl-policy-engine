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

import io.sapl.api.model.Value;
import io.sapl.graphql.Document.Directive;
import io.sapl.graphql.Document.Input;
import lombok.val;

import java.util.*;

import static io.sapl.api.model.Value.*;
import static io.sapl.graphql.Check.*;

final class Schema {
    // Only output positions use the two introspection enums. They are leaves.
    private static final String              INTROSPECTION = """
            { schema:__Schema! type(name:String!):__Type }
            type __Schema {
                types:[__Type!]! directives:[__Directive!]! description:String
                queryType:__Type! mutationType:__Type subscriptionType:__Type
            }
            type __Type {
                name:String kind:__TypeKind! description:String specifiedByURL:String isOneOf:Boolean
                ofType:__Type interfaces:[__Type!] possibleTypes:[__Type!]
                fields(includeDeprecated:Boolean!=false):[__Field!]
                enumValues(includeDeprecated:Boolean!=false):[__EnumValue!]
                inputFields(includeDeprecated:Boolean!=false):[__InputValue!]
            }
            type __Field {
                type:__Type! name:String! description:String isDeprecated:Boolean! deprecationReason:String
                args(includeDeprecated:Boolean!=false):[__InputValue!]!
            }
            type __InputValue {
                type:__Type! name:String! description:String defaultValue:String isDeprecated:Boolean! deprecationReason:String
            }
            type __EnumValue { name:String! description:String isDeprecated:Boolean! deprecationReason:String }
            type __Directive {
                name:String! description:String locations:[__DirectiveLocation!]! isRepeatable:Boolean!
                args(includeDeprecated:Boolean!=false):[__InputValue!]!
            }
            """;
    private static final String              BUILTINS      = """
            directive @include(if:Boolean!) on FIELD | FRAGMENT_SPREAD | INLINE_FRAGMENT
            directive @skip(if:Boolean!) on FIELD | FRAGMENT_SPREAD | INLINE_FRAGMENT
            directive @deprecated(reason:String = "No longer supported") on FIELD_DEFINITION | ARGUMENT_DEFINITION | INPUT_FIELD_DEFINITION | ENUM_VALUE
            directive @oneOf on INPUT_OBJECT
            directive @specifiedBy(url:String!) on SCALAR
            """;
    private static final Set<String>         LOCATIONS     = Set.of("QUERY", "MUTATION", "SUBSCRIPTION", "FIELD",
            "FRAGMENT_DEFINITION", "FRAGMENT_SPREAD", "INLINE_FRAGMENT", "VARIABLE_DEFINITION", "SCHEMA", "SCALAR",
            "OBJECT", "FIELD_DEFINITION", "ARGUMENT_DEFINITION", "INTERFACE", "UNION", "ENUM", "ENUM_VALUE",
            "INPUT_OBJECT", "INPUT_FIELD_DEFINITION");
    private static final Set<String>         SCALARS       = Set.of("String", "Boolean", "Float", "Int", "ID");
    private final Map<String, String>        roots         = new TreeMap<>();
    private final Map<String, Type>          types         = new TreeMap<>();
    private final Map<String, DirectiveType> directives    = new TreeMap<>();
    private final Check                      check;
    private List<Directive>                  applications  = List.of();

    record FieldType(String type, Map<String, Input> arguments, List<Directive> directives) {}

    record DirectiveType(Map<String, Input> arguments, boolean repeatable, Set<String> locations, boolean builtin) {}

    record Type(
            String kind,
            Map<String, FieldType> fields,
            Map<String, Input> inputs,
            Map<String, List<Directive>> values,
            Set<String> members,
            List<Directive> directives) {
        boolean composite() {
            return "type".equals(kind) || "interface".equals(kind) || "union".equals(kind);
        }

        boolean oneOf() {
            return directives.stream().anyMatch(d -> "oneOf".equals(d.name()));
        }
    }

    Schema(String source, Check check) {
        this.check = check;
        val builtins = new Parser(BUILTINS, check);
        while (builtins.eat("directive"))
            directive(builtins, true);
        val parser = new Parser(source, check);
        while (!parser.done()) {
            parser.description();
            val kind = parser.name();
            switch (kind) {
            case "schema"    -> rootTypes(parser);
            case "directive" -> directive(parser, false);
            case "extend"    -> check.require(false, ERROR_UNSUPPORTED);
            default          -> {
                val name = parser.name();
                check.require(!name.startsWith("__"), ERROR_SCHEMA);
                check.require(!builtin(name), ERROR_UNSUPPORTED);
                parser.insert(types, name, readType(parser, kind));
            }
            }
        }
        parser.unique();
        if (roots.isEmpty()) {
            for (val name : List.of("Query", "Mutation", "Subscription")) {
                if (types.containsKey(name))
                    roots.put(name.toLowerCase(Locale.ROOT), name);
            }
        }
    }

    Map<String, String> roots() {
        return Collections.unmodifiableMap(roots);
    }

    Map<String, DirectiveType> directives() {
        return Collections.unmodifiableMap(directives);
    }

    List<Directive> applications() {
        return List.copyOf(applications);
    }

    static String base(String type) {
        var start = 0;
        var end   = type.length();
        while (start < end && type.charAt(start) == '[')
            start++;
        while (end > start && (type.charAt(end - 1) == '!' || type.charAt(end - 1) == ']'))
            end--;
        return type.substring(start, end);
    }

    static boolean builtin(String name) {
        return SCALARS.contains(name);
    }

    String root(String kind) {
        return roots.get(kind);
    }

    Type type(String name) {
        return types.get(name);
    }

    Map<String, Type> types() {
        return Collections.unmodifiableMap(types);
    }

    DirectiveType directive(String name) {
        return directives.get(name);
    }

    // Add implicit fields only after validating the user schema in isolation.
    void addIntrospection() {
        val parser = new Parser(INTROSPECTION, check);
        val meta   = readType(parser, "type");
        val query  = type(root("query"));
        meta.fields().forEach((name, field) -> query.fields().put("__" + name, field));
        while (!parser.done()) {
            parser.need("type");
            types.put(parser.name(), readType(parser, "type"));
        }
    }

    private void rootTypes(Parser parser) {
        if (!check.require(roots.isEmpty(), ERROR_DUPLICATE))
            return;
        applications = parser.directives(true);
        parser.need("{");
        do {
            val kind = parser.operationKind();
            parser.need(":");
            parser.insert(roots, kind, parser.name());
        } while (check.ok() && !parser.eat("}"));
    }

    private void directive(Parser parser, boolean builtin) {
        parser.need("@");
        val name = parser.name();
        check.require(!name.startsWith("__"), ERROR_SCHEMA);
        val arguments  = parser.inputs(false);
        val repeatable = parser.eat("repeatable");
        parser.need("on");
        val locations = names(parser, "|");
        check.require(LOCATIONS.containsAll(locations), ERROR_SCHEMA);
        parser.insert(directives, name, new DirectiveType(arguments, repeatable, locations, builtin));
    }

    private Set<String> names(Parser parser, String separator) {
        val result = new TreeSet<String>();
        parser.eat(separator);
        do {
            check.require(result.add(parser.name()), ERROR_DUPLICATE);
        } while (parser.eat(separator));
        return result;
    }

    private Type readType(Parser parser, String kind) {
        var members = Set.<String>of();
        if ("type".equals(kind) && parser.eat("implements"))
            members = names(parser, "&");
        val dirs   = parser.directives(true);
        val fields = new TreeMap<String, FieldType>();
        val inputs = new TreeMap<String, Input>();
        val values = new TreeMap<String, List<Directive>>();
        switch (kind) {
        case "union"                              -> {
            parser.need("=");
            members = names(parser, "|");
        }
        case "scalar"                             -> {}
        case "type", "interface", "input", "enum" -> {
            parser.need("{");
            do {
                parser.description();
                val name = parser.name();
                check.require(!name.startsWith("__"), ERROR_SCHEMA);
                switch (kind) {
                case "enum"  -> {
                    check.require(!"true".equals(name) && !"false".equals(name) && !"null".equals(name), ERROR_SCHEMA);
                    parser.insert(values, name, parser.directives(true));
                }
                case "input" -> parser.insert(inputs, name, parser.input());
                default      -> {
                    val args = parser.inputs(false);
                    parser.need(":");
                    parser.insert(fields, name, new FieldType(parser.type(), args, parser.directives(true)));
                }
                }
            } while (check.ok() && !parser.eat("}"));
        }
        default                                   -> check.require(false, ERROR_SYNTAX);
        }
        return new Type(kind, fields, inputs, values, members, dirs);
    }

    Value report() {
        if (!check.ok())
            return check.failure();
        val output       = new Output(check);
        val declarations = new TreeMap<String, Value>();
        val applied      = new TreeMap<String, Value>();
        output.applications(applied, "", applications);
        types.forEach((name, def) -> {
            output.applications(applied, name, def.directives());
            def.values().forEach((key, dirs) -> output.applications(applied, name + "." + key, dirs));
            def.inputs().forEach((key, input) -> output.applications(applied, name + "." + key, input.directives()));
            val fields = new TreeMap<String, Value>();
            def.fields().forEach((key, field) -> {
                val coordinate = name + "." + key;
                output.applications(applied, coordinate, field.directives());
                output.argumentDirectives(applied, coordinate, field.arguments());
                fields.put(key,
                        ofObject(Map.of("type", of(field.type()), "arguments", output.inputs(field.arguments()))));
            });
            declarations.put(name,
                    ofObject(Map.of("kind", of(def.kind()), "fields", ofObject(fields), "inputs",
                            output.inputs(def.inputs()), "values", strings(def.values().keySet()), "members",
                            strings(def.members()))));
        });
        val operations = new TreeMap<String, Value>();
        roots.forEach((key, type) -> operations.put(key, of(type)));
        val declared = new TreeMap<String, Value>();
        directives.forEach((name, d) -> {
            if (!d.builtin()) {
                output.argumentDirectives(applied, "@" + name, d.arguments());
                declared.put(name, ofObject(Map.of("arguments", output.inputs(d.arguments()), "repeatable",
                        of(d.repeatable()), "locations", strings(d.locations()))));
            }
        });
        return output.finish(ofObject(Map.of("valid", TRUE, "roots", ofObject(operations), "types",
                ofObject(declarations), "directives", ofObject(declared), "applications", ofObject(applied))));
    }

    private static Value strings(Set<String> names) {
        val values = new ArrayList<Value>();
        for (val name : names)
            values.add(of(name));
        return ofArray(values);
    }
}
