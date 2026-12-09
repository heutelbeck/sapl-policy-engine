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
package io.sapl.node.boot;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.sapl.node.NodeApis;

/**
 * Warns when the node offers the Attribute API but no PDP API. A PDP id whose
 * configuration names no database keeps its attribute values in the memory of
 * the node, where only the PDPs of the same node read them. Without the PDP
 * API, those PDPs answer no one, so the values are lost to every client.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AttributesWithoutPdpStartupWarning {

    static final String WARN_ATTRIBUTES_IN_MEMORY_WITHOUT_PDP = """
            The Attribute API is enabled but the PDP API is disabled. A PDP id \
            whose extension attributerepository names no database keeps its \
            attribute values in the memory of this node, and no client can get a \
            decision from it. \
            Name a database in ext-attributerepository.json for each PDP id, so \
            other nodes read the values.""";

    private final NodeApis apis;

    @EventListener
    void onReady(ApplicationReadyEvent event) {
        warnIfAttributesInMemoryWithoutPdp();
    }

    void warnIfAttributesInMemoryWithoutPdp() {
        if (apis.attributes() && !apis.pdp()) {
            log.warn(WARN_ATTRIBUTES_IN_MEMORY_WITHOUT_PDP);
        }
    }
}
