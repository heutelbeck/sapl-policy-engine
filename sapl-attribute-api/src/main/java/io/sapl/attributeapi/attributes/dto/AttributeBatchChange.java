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
package io.sapl.attributeapi.attributes.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.databind.JsonNode;

/**
 * A batch change object that includes the attribute key, the value, TTL and the
 * operation to execute.
 */
public record AttributeBatchChange(
        Operation op,
        JsonNode entity,
        String name,
        List<JsonNode> arguments,
        JsonNode value,
        Long ttl) {

    /**
     * Defines the allowed operations in a batch change.
     */
    public enum Operation {
        @JsonProperty("put")
        PUT,
        @JsonProperty("delete")
        DELETE
    }
}
