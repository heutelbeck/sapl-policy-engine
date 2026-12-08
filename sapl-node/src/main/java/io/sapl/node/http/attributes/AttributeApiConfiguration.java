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
package io.sapl.node.http.attributes;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.sapl.node.NodeApis;
import io.sapl.node.SaplNodeProperties;
import io.sapl.node.http.RequestBodySizeLimitFilter;
import lombok.val;

@Configuration(proxyBeanMethods = false)
class AttributeApiConfiguration {

    /**
     * Caps the request bodies of the Attribute API at their own limit, which
     * is far larger than that of the PDP API, since a write may carry long
     * texts. Off with the API, so that its paths answer 404 for any body.
     */
    @Bean
    FilterRegistrationBean<RequestBodySizeLimitFilter> attributeApiRequestBodySizeLimitFilter(
            SaplNodeProperties properties, NodeApis apis) {
        val registration = new FilterRegistrationBean<>(
                new RequestBodySizeLimitFilter(properties.getAttributeApi().getMaxRequestBodyBytes()));
        registration.addUrlPatterns(AttributeApiController.ROOT + "/*");
        registration.setName("attributeApiRequestBodySizeLimitFilter");
        registration.setEnabled(apis.attributes());
        return registration;
    }
}
