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
                types:[__Type!]! directives(includeDeprecated:Boolean!=false):[__Directive!]! description:String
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
                name:String! description:String isDeprecated:Boolean! deprecationReason:String locations:[__DirectiveLocation!]! isRepeatable:Boolean!
                args(includeDeprecated:Boolean!=false):[__InputValue!]!
            }
            """;
    private static final Set<String>         META_TYPES    = Set.of("__Schema", "__Type", "__TypeKind", "__Field",
            "__InputValue", "__EnumValue", "__Directive", "__DirectiveLocation");
    private static final String              BUILTINS      = """
            directive @include(if:Boolean!) on FIELD | FRAGMENT_SPREAD | INLINE_FRAGMENT
            directive @skip(if:Boolean!) on FIELD | FRAGMENT_SPREAD | INLINE_FRAGMENT
            directive @deprecated(reason:String! = "No longer supported") on FIELD_DEFINITION | ARGUMENT_DEFINITION | INPUT_FIELD_DEFINITION | ENUM_VALUE | DIRECTIVE_DEFINITION
            directive @oneOf on INPUT_OBJECT
            directive @specifiedBy(url:String!) on SCALAR
            """;
    private static final Set<String>         LOCATIONS     = Set.of("QUERY", "MUTATION", "SUBSCRIPTION", "FIELD",
            "FRAGMENT_DEFINITION", "FRAGMENT_SPREAD", "INLINE_FRAGMENT", "VARIABLE_DEFINITION", "SCHEMA", "SCALAR",
            "OBJECT", "FIELD_DEFINITION", "ARGUMENT_DEFINITION", "INTERFACE", "UNION", "ENUM", "ENUM_VALUE",
            "INPUT_OBJECT", "INPUT_FIELD_DEFINITION", "DIRECTIVE_DEFINITION");
    private static final Set<String>         SCALARS       = Set.of("String", "Boolean", "Float", "Int", "ID");
    private final Map<String, String>        roots         = new TreeMap<>();
    private final Map<String, Type>          types         = new TreeMap<>();
    private final Map<String, DirectiveType> directives    = new TreeMap<>();
    private final Check                      check;
    private final List<Directive>            applications  = new ArrayList<>();

    private final Set<String> unavailable = new HashSet<>();

    record FieldType(String type, Map<String, Input> arguments, List<Directive> directives) {}

    record DirectiveType(
            Map<String, Input> arguments,
            boolean repeatable,
            Set<String> locations,
            List<Directive> directives,
            boolean builtin) {}

    record Type(
            String kind,
            Map<String, FieldType> fields,
            Map<String, Input> inputs,
            Map<String, List<Directive>> values,
            Set<String> members,
            List<Directive> directives) {
        boolean hasBody() {
            return !fields.isEmpty() || !inputs.isEmpty() || !values.isEmpty()
                    || "union".equals(kind) && !members.isEmpty();
        }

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
        check.require(!parser.done(), ERROR_SYNTAX);
        val extensions = new Extensions();
        while (!parser.done()) {
            val described = parser.description();
            if (parser.eat("extend")) {
                check.require(!described, ERROR_SYNTAX);
                extensions.read(parser);
            } else {
                val kind = parser.name();
                switch (kind) {
                case "schema"    -> {
                    if (!roots.isEmpty())
                        omit(ERROR_DUPLICATE, "roots");
                    rootTypes(parser, roots, applications, false);
                }
                case "directive" -> directive(parser, false);
                default          -> {
                    val name = parser.name();
                    if (META_TYPES.contains(name))
                        check.report(ERROR_INTROSPECTION_TYPE);
                    else if (name.startsWith("__"))
                        check.report(ERROR_SCHEMA);
                    else if (builtin(name))
                        check.report(ERROR_BUILTIN_SCALAR);
                    parser.insert(types, name, readType(parser, kind));
                    checkTypeKeys(parser);
                }
                }
            }
        }
        if (roots.isEmpty()) {
            for (val name : List.of("Query", "Mutation", "Subscription")) {
                if (types.containsKey(name))
                    roots.put(name.toLowerCase(Locale.ROOT), name);
            }
        }
        if (check.ok()) {
            if (parser.ambiguousApplications())
                omit(ERROR_DUPLICATE, "applications");
            extensions.apply(parser);
        }
    }

    private void omit(String error, String... fields) {
        check.report(error);
        Collections.addAll(unavailable, fields);
    }

    private void checkTypeKeys(Parser parser) {
        if (parser.takeDuplicates())
            omit(ERROR_DUPLICATE, "types", "applications");
    }

    // Resolve against all base definitions before validating the assembled schema.
    private final class Extensions {
        private final Map<String, String>           operations       = new TreeMap<>();
        private final List<Directive>               schemaDirectives = new ArrayList<>();
        private final Map<String, List<Directive>>  annotations      = new TreeMap<>();
        private final List<Map.Entry<String, Type>> additions        = new ArrayList<>();

        void read(Parser parser) {
            val kind = parser.name();
            switch (kind) {
            case "schema"    -> rootTypes(parser, operations, schemaDirectives, true);
            case "directive" -> {
                parser.need("@");
                val name = parser.name();
                val dirs = parser.directives(true);
                check.require(!dirs.isEmpty(), ERROR_SYNTAX);
                annotations.computeIfAbsent(name, ignored -> new ArrayList<>()).addAll(dirs);
            }
            default          -> {
                val name = parser.name();
                val type = readType(parser, kind);
                check.require(type.hasBody() || !type.members().isEmpty() || !type.directives().isEmpty(),
                        ERROR_SYNTAX);
                if (type.oneOf())
                    check.report(ERROR_SCHEMA);
                checkTypeKeys(parser);
                additions.add(Map.entry(name, type));
            }
            }
        }

        void apply(Parser parser) {
            if (!roots.containsKey("query"))
                check.report(ERROR_SCHEMA);
            operations.forEach((key, value) -> parser.insert(roots, key, value));
            if (parser.takeDuplicates())
                omit(ERROR_DUPLICATE, "roots");
            applications.addAll(schemaDirectives);
            for (val entry : annotations.entrySet()) {
                val directive = directives.get(entry.getKey());
                if (directive == null)
                    omit(ERROR_SCHEMA, "applications");
                else
                    directive.directives().addAll(entry.getValue());
            }
            for (val entry : additions) {
                val name  = entry.getKey();
                val extra = entry.getValue();
                if (builtin(name) && "scalar".equals(extra.kind()))
                    types.putIfAbsent(name,
                            new Type("scalar", Map.of(), Map.of(), Map.of(), Set.of(), new ArrayList<>()));
                val original = types.get(name);
                if (original == null || !original.kind().equals(extra.kind())) {
                    omit(ERROR_SCHEMA, "types", "applications");
                    continue;
                }
                original.directives().addAll(extra.directives());
                extra.fields().forEach((key, value) -> parser.insert(original.fields(), key, value));
                extra.inputs().forEach((key, value) -> parser.insert(original.inputs(), key, value));
                extra.values().forEach((key, value) -> parser.insert(original.values(), key, value));
                checkTypeKeys(parser);
                for (val member : extra.members())
                    if (!original.members().add(member))
                        check.report(ERROR_DUPLICATE);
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

    private void rootTypes(Parser parser, Map<String, String> operations, List<Directive> target, boolean extension) {
        val dirs = parser.directives(true);
        target.addAll(dirs);
        if (!parser.eat("{")) {
            check.require(extension && !dirs.isEmpty(), ERROR_SYNTAX);
            return;
        }
        do {
            val kind = parser.operationKind();
            parser.need(":");
            parser.insert(operations, kind, parser.name());
        } while (check.ok() && !parser.eat("}"));
        if (parser.takeDuplicates())
            omit(ERROR_DUPLICATE, "roots");
    }

    private void directive(Parser parser, boolean builtin) {
        parser.need("@");
        val name = parser.name();
        if (name.startsWith("__"))
            check.report(ERROR_SCHEMA);
        val arguments  = parser.inputs(false);
        val dirs       = parser.directives(true);
        val repeatable = parser.eat("repeatable");
        parser.need("on");
        val locations = names(parser, "|", ERROR_DIRECTIVE_LOCATION);
        check.require(LOCATIONS.containsAll(locations), ERROR_SYNTAX);
        val existing = directives.get(name);
        if (existing != null && existing.builtin()) {
            omit(ERROR_BUILTIN_DIRECTIVE, "directives", "applications");
        } else
            parser.insert(directives, name, new DirectiveType(arguments, repeatable, locations, dirs, builtin));
        if (parser.takeDuplicates())
            omit(ERROR_DUPLICATE, "directives", "applications");
    }

    private Set<String> names(Parser parser, String separator, String duplicate) {
        val result = new TreeSet<String>();
        parser.eat(separator);
        do {
            if (!result.add(parser.name()))
                check.report(duplicate);
        } while (parser.eat(separator));
        return result;
    }

    private Type readType(Parser parser, String kind) {
        Set<String> members = new TreeSet<>();
        if (("type".equals(kind) || "interface".equals(kind)) && parser.eat("implements"))
            members = names(parser, "&", ERROR_DUPLICATE);
        val dirs   = parser.directives(true);
        val fields = new TreeMap<String, FieldType>();
        val inputs = new TreeMap<String, Input>();
        val values = new TreeMap<String, List<Directive>>();
        switch (kind) {
        case "union"                              -> {
            if (parser.eat("="))
                members = names(parser, "|", ERROR_DUPLICATE);
        }
        case "scalar"                             -> {}
        case "type", "interface", "input", "enum" -> {
            if (!parser.eat("{"))
                break;
            readMembers(parser, kind, fields, inputs, values);
        }
        default                                   -> check.require(false, ERROR_SYNTAX);
        }
        return new Type(kind, fields, inputs, values, members, dirs);
    }

    private void readMembers(Parser parser, String kind, Map<String, FieldType> fields, Map<String, Input> inputs,
            Map<String, List<Directive>> values) {
        do {
            parser.description();
            val name = parser.name();
            if (name.startsWith("__"))
                check.report(ERROR_SCHEMA);
            switch (kind) {
            case "enum"  -> {
                check.require(!"true".equals(name) && !"false".equals(name) && !"null".equals(name), ERROR_SYNTAX);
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
            output.applications(applied, "@" + name, d.directives());
            if (!d.builtin()) {
                output.argumentDirectives(applied, "@" + name, d.arguments());
                declared.put(name, ofObject(Map.of("arguments", output.inputs(d.arguments()), "repeatable",
                        of(d.repeatable()), "locations", strings(d.locations()))));
            }
        });
        val result = check.status();
        result.put("roots", ofObject(operations));
        result.put("types", ofObject(declarations));
        result.put("directives", ofObject(declared));
        result.put("applications", ofObject(applied));
        unavailable.forEach(result::remove);
        return output.finish(ofObject(result));
    }

    private static Value strings(Set<String> names) {
        val values = new ArrayList<Value>();
        for (val name : names)
            values.add(of(name));
        return ofArray(values);
    }
}
