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
import static io.sapl.schema.SchemaTestSupport.compile;
import static io.sapl.schema.SchemaTestSupport.error;
import static io.sapl.schema.SchemaTestSupport.json;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("A schema that is shared")
class SharedSchemaTests {
    private static final int CONCURRENT_REQUESTS = 2000;

    private record Request(Value value, boolean isValid) {}

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    @DisplayName("A compiled schema serves concurrent requests")
    void servesConcurrentRequests() {
        val schema   = compile("""
                {'type':'array','items':{'oneOf':[{'type':'string','pattern':'^a+$'},{'const':{'k':[1]}}]}}
                """);
        val requests = List.of(new Request(json("['aa',{'k':[1]}]"), true), new Request(json("['ab']"), false),
                new Request(json("[{'k':[2]}]"), false));
        assertThat(IntStream.range(0, CONCURRENT_REQUESTS).parallel().allMatch(index -> {
            val request = requests.get(index % requests.size());
            return schema.isValid(request.value()) == request.isValid()
                    && schema.validate(request.value()).isValid() == request.isValid()
                    && schema.proposals("", 1).entries().size() == 1;
        })).isTrue();
    }

    @Test
    @DisplayName("A schema that an element reaches through two references reports an error of the element once")
    void reportsErrorOncePerSchema() {
        val schema = compile("""
                {'$defs':{'r':{'type':['array','integer'],'items':{'$ref':'#/$defs/r'}}},
                 'type':'array','items':{'$ref':'#/$defs/r'},'$ref':'#/$defs/r'}
                """);
        assertErrors(schema, json("[[[false]]]"), error("/0/0/0", "/$defs/r/type", ValidationReason.TYPE));
    }
}
