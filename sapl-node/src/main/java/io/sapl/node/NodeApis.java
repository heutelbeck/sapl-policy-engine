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
package io.sapl.node;

import lombok.val;

/**
 * The APIs this node offers. The one place that says which API is on.
 *
 * @param pdp whether the node answers authorization subscriptions at all
 * @param openIdAuthz whether it answers them over the OpenID Authorization
 * API, which needs the PDP API
 * @param rsocket whether it answers them over RSocket, which needs the PDP
 * API
 * @param attributes whether it offers the Attribute API
 */
public record NodeApis(boolean pdp, boolean openIdAuthz, boolean rsocket, boolean attributes) {

    /**
     * @param properties the settings of the node
     * @param attributeApiEnabled the switch of the Attribute API, which is a
     * setting of the Attribute API and not of the node
     * @return the APIs the settings turn on
     */
    public static NodeApis of(SaplNodeProperties properties, boolean attributeApiEnabled) {
        val pdp = properties.getPdpApi().isEnabled();
        return new NodeApis(pdp, pdp && properties.getOpenidAuthzApi().isEnabled(),
                pdp && properties.getRsocket().isEnabled(), attributeApiEnabled);
    }
}
