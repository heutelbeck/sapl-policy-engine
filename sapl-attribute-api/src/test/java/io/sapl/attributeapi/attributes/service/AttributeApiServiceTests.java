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
package io.sapl.attributeapi.attributes.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import io.sapl.api.model.Value;
import io.sapl.attributeapi.attributes.backend.AttributeStore;
import io.sapl.attributeapi.attributes.dto.AttributeBatchChange;
import io.sapl.attributeapi.attributes.dto.AttributeBatchChange.Operation;
import io.sapl.attributeapi.attributes.dto.AttributePublishRequest;
import io.sapl.attributeapi.auth.AttributeApiSecurityProperties;
import tools.jackson.databind.node.JsonNodeFactory;

class AttributeApiServiceTests {
    private AttributeStore                 store;
    private AttributeApiSecurityProperties properties;
    private AttributePublishRequest        publishRequest = new AttributePublishRequest(null,
            JsonNodeFactory.instance.stringNode("x"));

    @BeforeEach
    void setUp() {
        store      = mock(AttributeStore.class);
        properties = new AttributeApiSecurityProperties();
    }

    @Test
    @DisplayName("A request with more requests than a custom maximum of 25 is rejected by the API server")
    void whenArgumentsLimitExceededACustomMaximumThenRequestIsRejected() {
        properties.setMaxArguments(25);
        var service = new AttributeApiService(store, properties);
        var args    = generateXArguments(26);

        assertThatThrownBy(() -> service.get("entity", "sapl.attribute", args, null))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.publish("entity", "sapl.attribute", args, publishRequest, null), "pdp-id")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.delete("entity", "sapl.attribute", args, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("A request with more requests than the default maximum of 50 is rejected by the API server")
    void whenArgumentsLimitExceededTheDefaultMaximumThenRequestIsRejected() {
        var service = new AttributeApiService(store, properties);
        var args    = generateXArguments(51);

        assertThatThrownBy(() -> service.get("entity", "sapl.attribute", args, null))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.publish("entity", "sapl.attribute", args, publishRequest, null), "pdp-id")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.delete("entity", "sapl.attribute", args, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("A request with exactly 50 arguments and a default maximum of 50 is accepted by the API server")
    void whenArgumentsLimitIsNotReachedThenTheRequestIsAccepted() {
        when(store.get(any(), any())).thenReturn(Value.UNDEFINED);

        var service = new AttributeApiService(store, properties);
        var args    = generateXArguments(50);

        assertThatThrownBy(() -> service.get("entity", "sapl.attribute", args, null))
                .isInstanceOf(NoSuchElementException.class);

        assertThatCode(() -> service.publish("entity", "sapl.attribute", args, publishRequest, null))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> service.delete("entity", "sapl.attribute", args, null))
                .isInstanceOf(NoSuchElementException.class);

        when(store.getAll(any(), any(), any())).thenReturn(List.of());
        assertThat(service.getAll("aTenant", null, null)).isEmpty();

        assertThatThrownBy(() -> service.get(" ", "sapl.attribute", args, null))
                .isInstanceOf(NoSuchElementException.class);

        assertThatCode(() -> service.publish("entity", "sapl.attribute", args,
                new AttributePublishRequest(0L, JsonNodeFactory.instance.stringNode("x")), null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("When a getall() is called with a negative limit then exception is thrown")
    void whenLimitIsZeroOrNegativeThenThrows() {
        var service = new AttributeApiService(store, properties);
        assertThatThrownBy(() -> service.getAll("aTenant", -1, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("When a getall() is called with a limit greater than the configured maximum then exception is thrown")
    void whenLimitExceedsMaxThenThrows() {
        var service = new AttributeApiService(store, properties);
        assertThatThrownBy(() -> service.getAll("aTenant", 1001, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("When a getall() is called with a negative offset then exception is thrown")
    void whenOffsetIsNegativeThenThrows() {
        var service = new AttributeApiService(store, properties);
        assertThatThrownBy(() -> service.getAll("aTenant", 5, -1)).isInstanceOf(IllegalArgumentException.class);

    }

    @Test
    @DisplayName("When the TTL is exactly zero then the change object of the patch contains null as ttl")
    void whenTTLIsZeroThenChangeTTLInPatchIsNull() {
        var                  service = new AttributeApiService(store, properties);
        AttributeBatchChange change  = new AttributeBatchChange(Operation.PUT, null, "company.department", null,
                JsonNodeFactory.instance.stringNode("IT"), 0L);

        service.patchBatchChange(null, List.of(change));

        // one change sent including zero ttl, expect one change including a non set ttl
        verify(store).applyAll(argThat(changes -> changes.size() == 1 && changes.getFirst().ttl() == null), any());

    }

    // Return a list of arguments like ["1","2",...,"n"]
    private static List<String> generateXArguments(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(String::valueOf).toList();
    }
}
