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

import static io.sapl.api.model.Value.*;
import static io.sapl.graphql.Check.*;
import static java.util.Collections.addAll;
import static java.util.Collections.unmodifiableMap;
import static java.util.List.copyOf;
import static java.util.Map.entry;

import java.util.*;

import io.sapl.api.model.Value;
import io.sapl.graphql.Document.Directive;
import io.sapl.graphql.Document.Input;
import lombok.val;

final class Schema {
    private static final String      DIRECTIVE           = "directive";
    private static final String      KIND_ENUM           = "enum";
    private static final String      KIND_INPUT          = "input";
    private static final String      KIND_INTERFACE      = "interface";
    private static final String      KIND_OBJECT         = "type";
    private static final String      KIND_SCALAR         = "scalar";
    private static final String      KIND_UNION          = "union";
    private static final String      REPORT_APPLICATIONS = "applications";
    private static final String      REPORT_ROOTS        = "roots";
    private static final String      REPORT_TYPES        = "types";
    private static final Set<String> TYPES_WITH_BODY     = Set.of(KIND_OBJECT, KIND_INTERFACE, KIND_INPUT, KIND_ENUM);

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
        boolean isInputObject() {
            return KIND_INPUT.equals(kind);
        }

        boolean isInterface() {
            return KIND_INTERFACE.equals(kind);
        }

        boolean isObject() {
            return KIND_OBJECT.equals(kind);
        }

        boolean isScalar() {
            return KIND_SCALAR.equals(kind);
        }

        boolean isUnion() {
            return KIND_UNION.equals(kind);
        }

        String location() {
            return switch (kind) {
            case KIND_OBJECT -> "OBJECT";
            case KIND_INPUT  -> "INPUT_OBJECT";
            default          -> kind.toUpperCase(Locale.ROOT);
            };
        }

        boolean hasBody() {
            return !fields.isEmpty() || !inputs.isEmpty() || !values.isEmpty() || isUnion() && !members.isEmpty();
        }

        boolean composite() {
            return isObject() || isInterface() || isUnion();
        }

        boolean oneOf() {
            return directives.stream().anyMatch(directive -> "oneOf".equals(directive.name()));
        }
    }

    Schema(String source, Check check) {
        this.check = check;
        val builtins = new Parser(BUILTINS, check);
        while (builtins.eat(DIRECTIVE))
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
                definition(parser);
            }
        }
        if (roots.isEmpty())
            inferRoots();
        if (check.ok()) {
            if (parser.ambiguousApplications())
                omit(ERROR_DUPLICATE, REPORT_APPLICATIONS);
            extensions.apply(parser);
        }
    }

    Map<String, String> roots() {
        return unmodifiableMap(roots);
    }

    Map<String, DirectiveType> directives() {
        return unmodifiableMap(directives);
    }

    List<Directive> applications() {
        return copyOf(applications);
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
        return unmodifiableMap(types);
    }

    DirectiveType directive(String name) {
        return directives.get(name);
    }

    // Add implicit fields only after validating the user schema in isolation.
    void addIntrospection() {
        val parser = new Parser(INTROSPECTION, check);
        val meta   = readType(parser, KIND_OBJECT);
        val query  = type(root("query"));
        meta.fields().forEach((name, field) -> query.fields().put("__" + name, field));
        while (!parser.done()) {
            parser.need(KIND_OBJECT);
            types.put(parser.name(), readType(parser, KIND_OBJECT));
        }
    }

    Value report() {
        if (!check.ok())
            return check.failure();
        val output       = new Output(check);
        val declarations = new TreeMap<String, Value>();
        val applied      = new TreeMap<String, Value>();
        output.applications(applied, "", applications);
        types.forEach((name, definition) -> {
            output.applications(applied, name, definition.directives());
            definition.values().forEach(
                    (key, declaredDirectives) -> output.applications(applied, name + "." + key, declaredDirectives));
            definition.inputs()
                    .forEach((key, input) -> output.applications(applied, name + "." + key, input.directives()));
            val fields = new TreeMap<String, Value>();
            definition.fields().forEach((key, field) -> {
                val coordinate = name + "." + key;
                output.applications(applied, coordinate, field.directives());
                output.argumentDirectives(applied, coordinate, field.arguments());
                fields.put(key,
                        ofObject(Map.of("type", of(field.type()), "arguments", output.inputs(field.arguments()))));
            });
            declarations.put(name,
                    ofObject(Map.of("kind", of(definition.kind()), "fields", ofObject(fields), "inputs",
                            output.inputs(definition.inputs()), "values", strings(definition.values().keySet()),
                            "members", strings(definition.members()))));
        });
        val operations = new TreeMap<String, Value>();
        roots.forEach((key, type) -> operations.put(key, of(type)));
        val declared = new TreeMap<String, Value>();
        directives.forEach((name, directive) -> {
            output.applications(applied, "@" + name, directive.directives());
            if (!directive.builtin()) {
                output.argumentDirectives(applied, "@" + name, directive.arguments());
                declared.put(name, ofObject(Map.of("arguments", output.inputs(directive.arguments()), "repeatable",
                        of(directive.repeatable()), "locations", strings(directive.locations()))));
            }
        });
        val result = check.status();
        result.put(REPORT_ROOTS, ofObject(operations));
        result.put(REPORT_TYPES, ofObject(declarations));
        result.put("directives", ofObject(declared));
        result.put(REPORT_APPLICATIONS, ofObject(applied));
        unavailable.forEach(result::remove);
        return output.finish(ofObject(result));
    }

    private void definition(Parser parser) {
        val kind = parser.name();
        switch (kind) {
        case "schema"  -> {
            if (!roots.isEmpty())
                omit(ERROR_DUPLICATE, REPORT_ROOTS);
            rootTypes(parser, roots, applications, false);
        }
        case DIRECTIVE -> directive(parser, false);
        default        -> {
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

    private void inferRoots() {
        for (val name : List.of("Query", "Mutation", "Subscription")) {
            if (types.containsKey(name))
                roots.put(name.toLowerCase(Locale.ROOT), name);
        }
    }

    private void omit(String error, String... fields) {
        check.report(error);
        addAll(unavailable, fields);
    }

    private void checkTypeKeys(Parser parser) {
        if (parser.takeDuplicates())
            omit(ERROR_DUPLICATE, REPORT_TYPES, REPORT_APPLICATIONS);
    }

    // Resolve against all base definitions before validating the assembled schema.
    private final class Extensions {
        private final Map<String, String>           operations       = new TreeMap<>();
        private final List<Directive>               schemaDirectives = new ArrayList<>();
        private final Map<String, List<Directive>>  annotations      = new TreeMap<>();
        private final List<Map.Entry<String, Type>> additions        = new ArrayList<>();

        private void read(Parser parser) {
            val kind = parser.name();
            switch (kind) {
            case "schema"  -> rootTypes(parser, operations, schemaDirectives, true);
            case DIRECTIVE -> {
                parser.need("@");
                val name               = parser.name();
                val declaredDirectives = parser.directives(true);
                check.require(!declaredDirectives.isEmpty(), ERROR_SYNTAX);
                annotations.computeIfAbsent(name, ignored -> new ArrayList<>()).addAll(declaredDirectives);
            }
            default        -> {
                val name = parser.name();
                val type = readType(parser, kind);
                check.require(type.hasBody() || !type.members().isEmpty() || !type.directives().isEmpty(),
                        ERROR_SYNTAX);
                if (type.oneOf())
                    check.report(ERROR_SCHEMA);
                checkTypeKeys(parser);
                additions.add(entry(name, type));
            }
            }
        }

        private void apply(Parser parser) {
            if (!roots.containsKey("query"))
                check.report(ERROR_SCHEMA);
            operations.forEach((key, value) -> parser.insert(roots, key, value));
            if (parser.takeDuplicates())
                omit(ERROR_DUPLICATE, REPORT_ROOTS);
            applications.addAll(schemaDirectives);
            for (val entry : annotations.entrySet()) {
                val directive = directives.get(entry.getKey());
                if (directive == null)
                    omit(ERROR_SCHEMA, REPORT_APPLICATIONS);
                else
                    directive.directives().addAll(entry.getValue());
            }
            for (val entry : additions)
                extendType(parser, entry.getKey(), entry.getValue());
        }

        private void extendType(Parser parser, String name, Type extra) {
            if (builtin(name) && extra.isScalar())
                types.putIfAbsent(name,
                        new Type(KIND_SCALAR, Map.of(), Map.of(), Map.of(), Set.of(), new ArrayList<>()));
            val original = types.get(name);
            if (original == null || !original.kind().equals(extra.kind())) {
                omit(ERROR_SCHEMA, REPORT_TYPES, REPORT_APPLICATIONS);
                return;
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

    private void rootTypes(Parser parser, Map<String, String> operations, List<Directive> target, boolean extension) {
        val declaredDirectives = parser.directives(true);
        target.addAll(declaredDirectives);
        if (!parser.eat("{")) {
            check.require(extension && !declaredDirectives.isEmpty(), ERROR_SYNTAX);
            return;
        }
        do {
            val kind = parser.operationKind();
            parser.need(":");
            parser.insert(operations, kind, parser.name());
        } while (check.ok() && !parser.eat("}"));
        if (parser.takeDuplicates())
            omit(ERROR_DUPLICATE, REPORT_ROOTS);
    }

    private void directive(Parser parser, boolean builtin) {
        parser.need("@");
        val name = parser.name();
        if (name.startsWith("__"))
            check.report(ERROR_SCHEMA);
        val arguments          = parser.inputs(false);
        val declaredDirectives = parser.directives(true);
        val repeatable         = parser.eat("repeatable");
        parser.need("on");
        val locations = names(parser, "|", false);
        check.require(LOCATIONS.containsAll(locations), ERROR_SYNTAX);
        val previous = directives.put(name,
                new DirectiveType(arguments, repeatable, locations, declaredDirectives, builtin));
        if (parser.takeDuplicates() || previous != null && !previous.builtin())
            omit(ERROR_DUPLICATE, "directives", REPORT_APPLICATIONS);
    }

    private Set<String> names(Parser parser, String separator, boolean requireUnique) {
        val result = new TreeSet<String>();
        parser.eat(separator);
        do {
            if (!result.add(parser.name()) && requireUnique)
                check.report(ERROR_DUPLICATE);
        } while (parser.eat(separator));
        return result;
    }

    private Type readType(Parser parser, String kind) {
        Set<String> members = new TreeSet<>();
        if ((KIND_OBJECT.equals(kind) || KIND_INTERFACE.equals(kind)) && parser.eat("implements"))
            members = names(parser, "&", true);
        val declaredDirectives = parser.directives(true);
        if (KIND_UNION.equals(kind) && parser.eat("="))
            members = names(parser, "|", true);
        val type = new Type(kind, new TreeMap<>(), new TreeMap<>(), new TreeMap<>(), members, declaredDirectives);
        if (type.isScalar() || type.isUnion())
            return type;
        if (check.require(TYPES_WITH_BODY.contains(kind), ERROR_SYNTAX) && parser.eat("{"))
            readMembers(parser, type);
        return type;
    }

    private void readMembers(Parser parser, Type type) {
        do {
            parser.description();
            val name = parser.name();
            if (name.startsWith("__"))
                check.report(ERROR_SCHEMA);
            switch (type.kind()) {
            case KIND_ENUM  -> {
                check.require(!"true".equals(name) && !"false".equals(name) && !"null".equals(name), ERROR_SYNTAX);
                parser.insert(type.values(), name, parser.directives(true));
            }
            case KIND_INPUT -> parser.insert(type.inputs(), name, parser.input());
            default         -> {
                val arguments = parser.inputs(false);
                parser.need(":");
                parser.insert(type.fields(), name, new FieldType(parser.type(), arguments, parser.directives(true)));
            }
            }
        } while (check.ok() && !parser.eat("}"));
    }

    private static Value strings(Set<String> names) {
        val values = new ArrayList<Value>();
        for (val name : names)
            values.add(of(name));
        return ofArray(values);
    }
}
