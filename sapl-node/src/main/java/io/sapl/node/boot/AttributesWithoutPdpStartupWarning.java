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

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Warns when the node offers the Attribute API but no PDP API. A PDP id whose
 * configuration names no database keeps its attribute values in the memory of
 * the node, where only the PDPs of the same node read them. Without the PDP
 * API, those PDPs answer no one, so the values are lost to every client.
 */
@Slf4j
@Component
class AttributesWithoutPdpStartupWarning {

    static final String WARN_ATTRIBUTES_IN_MEMORY_WITHOUT_PDP = """
            The Attribute API is enabled but the PDP API is disabled. A PDP id \
            without the extension attributerepository keeps its attribute values \
            in the memory of this node, and no client can get a decision from it. \
            Name a database in ext-attributerepository.json for each PDP id, so \
            other nodes read the values.""";

    private final boolean pdpApiEnabled;
    private final boolean attributeApiEnabled;

    AttributesWithoutPdpStartupWarning(@Value("${io.sapl.node.pdp-api.enabled:true}") boolean pdpApiEnabled,
            @Value("${io.sapl.attribute-api.enabled:true}") boolean attributeApiEnabled) {
        this.pdpApiEnabled       = pdpApiEnabled;
        this.attributeApiEnabled = attributeApiEnabled;
    }

    @EventListener
    void onReady(ApplicationReadyEvent event) {
        warnIfAttributesInMemoryWithoutPdp();
    }

    void warnIfAttributesInMemoryWithoutPdp() {
        if (attributeApiEnabled && !pdpApiEnabled) {
            log.warn(WARN_ATTRIBUTES_IN_MEMORY_WITHOUT_PDP);
        }
    }
}
