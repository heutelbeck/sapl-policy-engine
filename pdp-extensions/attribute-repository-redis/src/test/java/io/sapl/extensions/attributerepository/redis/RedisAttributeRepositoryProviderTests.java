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

import io.sapl.api.model.Value;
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
    protected Map<String, Value> requiredSettings() {
        return Map.of("host", Value.of("database.invalid"), "port", Value.of(6379));
    }

    @Override
    protected Stream<Arguments> optionalSettings() {
        return Stream.of(
                arguments("with password and database",
                        Map.of("password", Value.of("secret"), "database", Value.of(3))),
                arguments("with a blank password", Map.of("password", Value.of("  "))),
                arguments("with a key prefix", Map.of("keyPrefix", Value.of("my_attributes"))),
                arguments("for a Redis Cluster", Map.of("cluster", Value.TRUE)),
                arguments("for a Redis Cluster with the database 0",
                        Map.of("cluster", Value.TRUE, "database", Value.of(0))),
                arguments("for one Redis", Map.of("cluster", Value.FALSE)));
    }

    @Override
    protected Stream<Arguments> invalidSettings() {
        return Stream.of(arguments("a fractional port", Map.of("port", Value.of(5432.5))),
                arguments("a port beyond its range", Map.of("port", Value.of(70_000))),
                arguments("a port of zero", Map.of("port", Value.of(0))),
                arguments("a port written as a fractional text", Map.of("port", Value.of("5432.5"))),
                arguments("a port written as words", Map.of("port", Value.of("five"))),
                arguments("a host given as a number", Map.of("host", Value.of(1))),
                arguments("a negative database", Map.of("database", Value.of(-1))),
                arguments("a key prefix given as a number", Map.of("keyPrefix", Value.of(1))),
                arguments("an invalid key prefix", Map.of("keyPrefix", Value.of("a-b"))),
                arguments("a password given as a number", Map.of("password", Value.of(1))),
                arguments("a cluster flag given as text", Map.of("cluster", Value.of("true"))),
                arguments("a Redis Cluster with a database other than 0",
                        Map.of("cluster", Value.TRUE, "database", Value.of(1))));
    }
}
