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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.testcontainers.mongodb.MongoDBContainer;

import io.sapl.extensions.attributerepository.TransportSecurity;

import lombok.val;

@DisplayName("MongoDB that goes down")
class MongoOutageIT {

    private static final Duration WITHIN_SECONDS = Duration.ofSeconds(15);
    private static final String   PDP_ID         = "default";

    @Test
    @DisplayName("A read after the database went down fails within seconds, so the subscribed values become unavailable while the database is down")
    void whenDatabaseGoesDownThenReadFailsWithinSeconds() {
        try (val mongo = new MongoDBContainer("mongo:8.0").withReplicaSet()) {
            mongo.start();
            val fields = new Binder(new MapConfigurationPropertySource(
                    Map.of("host", mongo.getHost(), "port", mongo.getFirstMappedPort(), "database", "sapl")));
            val store  = new MongoAttributeRepositoryProvider().createStore(fields, TransportSecurity.plainText());
            try {
                assertThat(store.transactionsAfter(PDP_ID, 0, Long.MAX_VALUE).complete()).isTrue();
                mongo.stop();
                val startedAt = System.nanoTime();
                assertThatThrownBy(() -> store.transactionsAfter(PDP_ID, 0, Long.MAX_VALUE))
                        .isInstanceOf(IllegalStateException.class);
                assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(WITHIN_SECONDS);
            } finally {
                store.close();
            }
        }
    }
}
