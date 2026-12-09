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
package io.sapl.extensions.attributerepository.redis;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.provider.Arguments;

import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.AttributeRepositoryProviderContractTests;

import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests the redis provider without a running database. The repository itself
 * is tested with a database in its own tests.
 */
@DisplayName("RedisAttributeRepositoryProvider")
class RedisAttributeRepositoryProviderTests extends AttributeRepositoryProviderContractTests {

    @Override
    protected AttributeRepositoryProvider provider() {
        return new RedisAttributeRepositoryProvider();
    }

    @Override
    protected String type() {
        return "redis";
    }

    @Override
    protected Map<String, Object> requiredFields() {
        return Map.of("host", "database.invalid", "port", "6379");
    }

    @Override
    protected Stream<Arguments> optionalFields() {
        return Stream.of(arguments("with password and database", Map.of("password", "secret", "database", "3")),
                arguments("with a blank password", Map.of("password", "  ")),
                arguments("with a key prefix", Map.of("key-prefix", "my_attributes")),
                arguments("for a Redis Cluster", Map.of("cluster", "true")),
                arguments("for a Redis Cluster with the database 0", Map.of("cluster", "true", "database", "0")),
                arguments("for one Redis", Map.of("cluster", "false")));
    }

    @Override
    protected Stream<Arguments> invalidFields() {
        return Stream.of(arguments("a fractional port", Map.of("port", "5432.5")),
                arguments("a port beyond its range", Map.of("port", "70000")),
                arguments("a port of zero", Map.of("port", "0")),
                arguments("a port written as words", Map.of("port", "five")),
                arguments("a negative database", Map.of("database", "-1")),
                arguments("a database beyond its range", Map.of("database", "1000001")),
                arguments("an invalid key prefix", Map.of("key-prefix", "a-b")),
                arguments("a cluster flag that is no boolean", Map.of("cluster", "maybe")),
                arguments("a Redis Cluster with a database other than 0", Map.of("cluster", "true", "database", "1")));
    }
}
