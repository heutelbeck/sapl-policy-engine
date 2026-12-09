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
package io.sapl.extensions.attributerepository.mongo;

import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.provider.Arguments;

import io.sapl.extensions.attributerepository.AttributeRepositoryProvider;
import io.sapl.extensions.attributerepository.AttributeRepositoryProviderContractTests;

import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests the mongo provider without a running database. The repository itself
 * is tested with a database in its own tests.
 */
@DisplayName("MongoAttributeRepositoryProvider")
class MongoAttributeRepositoryProviderTests extends AttributeRepositoryProviderContractTests {

    @Override
    protected AttributeRepositoryProvider provider() {
        return new MongoAttributeRepositoryProvider();
    }

    @Override
    protected String type() {
        return "mongo";
    }

    @Override
    protected Map<String, Object> requiredFields() {
        return Map.of("host", "database.invalid", "port", "27017", "database", "sapl");
    }

    @Override
    protected Stream<Arguments> optionalFields() {
        return Stream.of(arguments("with credentials", Map.of("username", "sapl", "password", "secret")),
                arguments("with credentials and an authentication database",
                        Map.of("username", "sapl", "password", "secret", "auth-database", "admin")),
                arguments("with a blank user name and no password", Map.of("username", " ")),
                arguments("with a collection name", Map.of("collection-name", "my_attributes")));
    }

    @Override
    protected Stream<Arguments> invalidFields() {
        return Stream.of(arguments("a fractional port", Map.of("port", "5432.5")),
                arguments("a port beyond its range", Map.of("port", "70000")),
                arguments("a port of zero", Map.of("port", "0")),
                arguments("a port written as words", Map.of("port", "five")),
                arguments("a user name without a password", Map.of("username", "sapl")),
                arguments("an invalid collection name", Map.of("collection-name", "a-b")));
    }
}
