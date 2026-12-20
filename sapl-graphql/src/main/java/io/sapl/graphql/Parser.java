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

import static io.sapl.api.model.Value.of;
import static io.sapl.graphql.Check.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import io.sapl.api.model.Value;
import io.sapl.graphql.Document.*;
import io.sapl.graphql.Lexer.Kind;
import io.sapl.graphql.Lexer.Token;
import lombok.val;

final class Parser {
    static final int           MAX_SELECTION_LEVELS = 32;
    static final int           MAX_LIST_LEVELS      = 16;
    static final int           MAX_VALUE_LEVELS     = 32;
    private static final Token END                  = new Token(Kind.END, "");
    private final Check        check;
    private final List<Token>  tokens;
    private int                index;
    private int                duplicates;
    private boolean            ambiguousApplications;

    Parser(String source, Check check) {
        this.check = check;
        tokens     = new Lexer(source, check).tokens();
    }

    boolean done() {
        return !check.ok() || index >= tokens.size();
    }

    boolean eat(String token) {
        if (!at(token))
            return false;
        index++;
        return true;
    }

    void need(String token) {
        check.require(eat(token), ERROR_SYNTAX);
    }

    boolean description() {
        if (peek().kind() != Kind.STRING)
            return false;
        index++;
        return true;
    }

    String name() {
        if (!check.require(peek().kind() == Kind.NAME, ERROR_SYNTAX))
            return "";
        return tokens.get(index++).text();
    }

    <T> void insert(Map<String, T> map, String key, T value) {
        if (map.put(key, value) != null)
            duplicates++;
    }

    boolean ambiguousApplications() {
        return ambiguousApplications;
    }

    boolean takeDuplicates() {
        val found = duplicates > 0;
        duplicates = 0;
        return found;
    }

    Document document() {
        val operations = new ArrayList<Operation>();
        val fragments  = new TreeMap<String, List<Fragment>>();
        check.require(!done(), ERROR_SYNTAX);
        while (!done()) {
            if (!description() && at("{")) {
                operations.add(new Operation("query", "", Map.of(), false, List.of(), selections(1)));
            } else if (eat("fragment")) {
                check.require(!at("on"), ERROR_SYNTAX);
                val name = name();
                need("on");
                val definitions = fragments.computeIfAbsent(name, ignored -> new ArrayList<>());
                if (!definitions.isEmpty())
                    duplicates++;
                definitions.add(new Fragment(name(), directives(false), selections(1)));
            } else {
                val kind      = operationKind();
                val name      = peek().kind() == Kind.NAME ? name() : "";
                val before    = duplicates;
                val variables = inputs(true);
                operations.add(
                        new Operation(kind, name, variables, duplicates != before, directives(false), selections(1)));
            }
        }
        if (duplicates > 0 || ambiguousApplications)
            check.report(ERROR_DUPLICATE);
        return new Document(operations, fragments);
    }

    String operationKind() {
        val kind = name();
        check.require("query".equals(kind) || "mutation".equals(kind) || "subscription".equals(kind), ERROR_SYNTAX);
        return kind;
    }

    Map<String, Input> inputs(boolean variables) {
        val result = new TreeMap<String, Input>();
        if (eat("(")) {
            do {
                description();
                if (variables)
                    need("$");
                val name     = name();
                val input    = input();
                val previous = result.putIfAbsent(name, input);
                if (previous != null) {
                    duplicates++;
                    // The variable map is ambiguous, but all applications are still observable.
                    if (variables)
                        previous.directives().addAll(input.directives());
                }
            } while (check.ok() && !eat(")"));
        }
        return result;
    }

    Input input() {
        need(":");
        val type  = type();
        val value = eat("=") ? literal(true, 0) : null;
        return new Input(type, value, directives(true));
    }

    String type() {
        var lists = 0;
        while (eat("[")) {
            if (!check.require(++lists <= MAX_LIST_LEVELS, ERROR_LIMIT))
                return "";
        }
        val type = new StringBuilder("[".repeat(lists)).append(name());
        if (eat("!"))
            type.append('!');
        for (int i = 0; i < lists; i++) {
            need("]");
            type.append(']');
            if (eat("!"))
                type.append('!');
        }
        return type.toString();
    }

    List<Directive> directives(boolean constant) {
        val result = new ArrayList<Directive>();
        val before = duplicates;
        while (eat("@"))
            result.add(new Directive(name(), arguments(constant)));
        if (duplicates != before) {
            ambiguousApplications = true;
            duplicates            = before;
        }
        return result;
    }

    private Token peek() {
        return done() ? END : tokens.get(index);
    }

    private boolean at(String token) {
        return peek().kind() != Kind.STRING && token.equals(peek().text());
    }

    private List<Selection> selections(int level) {
        if (!check.require(level <= MAX_SELECTION_LEVELS, ERROR_LIMIT))
            return List.of();
        need("{");
        val result = new ArrayList<Selection>();
        do {
            result.add(eat("...") ? fragment(level) : field(level));
        } while (check.ok() && !eat("}"));
        return result;
    }

    private Selection fragment(int level) {
        if (peek().kind() == Kind.NAME && !at("on"))
            return new Spread(name(), directives(false));
        val condition = eat("on") ? name() : "";
        return new Inline(condition, directives(false), selections(level + 1));
    }

    private Field field(int level) {
        val first      = name();
        val alias      = eat(":") ? first : "";
        val name       = alias.isEmpty() ? first : name();
        val arguments  = arguments(false);
        val directives = directives(false);
        return new Field(name, alias, arguments, directives, at("{") ? selections(level + 1) : List.of());
    }

    private Map<String, Literal> arguments(boolean constant) {
        return eat("(") ? entries(")", constant, 0) : Map.of();
    }

    private Map<String, Literal> entries(String end, boolean constant, int level) {
        val result = new TreeMap<String, Literal>();
        do {
            val key = name();
            need(":");
            val value    = literal(constant, level);
            val previous = result.putIfAbsent(key, value);
            if (previous != null) {
                duplicates++;
                if (previous instanceof Repeated(var values))
                    values.add(value);
                else
                    result.put(key, new Repeated(new ArrayList<>(List.of(previous, value))));
            }
        } while (check.ok() && !eat(end));
        return result;
    }

    private Literal literal(boolean constant, int level) {
        if (level >= MAX_VALUE_LEVELS && (at("[") || at("{")))
            check.require(false, ERROR_LIMIT);
        if (!constant && eat("$"))
            return new Variable(name());
        if (eat("[")) {
            val items = new ArrayList<Literal>();
            while (check.ok() && !eat("]"))
                items.add(literal(constant, level + 1));
            return new Items(items);
        }
        if (eat("{"))
            return new Fields(eat("}") ? Map.of() : entries("}", constant, level + 1));
        val token = peek();
        if (!done())
            index++;
        return switch (token.kind()) {
        case NUMBER      -> new Numeric(token.text());
        case STRING      -> new Scalar(of(token.text()));
        case NAME        -> switch (token.text()) {
                     case "true"      -> new Scalar(Value.TRUE);
                     case "false"     -> new Scalar(Value.FALSE);
                     case "null"      -> new Scalar(Value.NULL);
                     default          -> new Symbol(token.text());
                     };
        case END, SYMBOL -> {
            check.require(false, ERROR_SYNTAX);
            yield new Scalar(Value.NULL);
        }
        };
    }
}
