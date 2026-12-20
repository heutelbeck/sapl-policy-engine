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
import java.util.List;
import java.util.Map;

record Document(List<Operation> operations, Map<String, List<Fragment>> fragments) {
    static String path(String parent, String name) {
        return parent.isEmpty() ? name : parent + "." + name;
    }

    record Fragment(String condition, List<Directive> directives, List<Selection> selections) {}

    record Operation(
            String kind,
            String name,
            Map<String, Input> variables,
            boolean ambiguousVariables,
            List<Directive> directives,
            List<Selection> selections) {}

    record Input(String type, Literal defaultValue, List<Directive> directives) {
        boolean required() {
            return type.endsWith("!") && defaultValue == null;
        }
    }

    record Directive(String name, Map<String, Literal> arguments) {}

    sealed interface Selection permits Field, Spread, Inline {
        List<Directive> directives();
    }

    record Field(
            String name,
            String alias,
            Map<String, Literal> arguments,
            List<Directive> directives,
            List<Selection> children) implements Selection {
        String key() {
            return alias.isEmpty() ? name : alias;
        }
    }

    record Spread(String name, List<Directive> directives) implements Selection {}

    record Inline(String condition, List<Directive> directives, List<Selection> children) implements Selection {}

    sealed interface Literal permits Scalar, Numeric, Variable, Symbol, Items, Fields, Repeated {
    }

    record Scalar(Value value) implements Literal {}

    record Numeric(String text, boolean integer) implements Literal {
        Numeric(String text) {
            this(text, text.indexOf('.') < 0 && text.indexOf('E') < 0 && text.indexOf('e') < 0);
        }
    }

    record Variable(String name) implements Literal {}

    record Symbol(String name) implements Literal {}

    record Items(List<Literal> values) implements Literal {}

    record Repeated(List<Literal> values) implements Literal {}

    record Fields(Map<String, Literal> values) implements Literal {}
}
