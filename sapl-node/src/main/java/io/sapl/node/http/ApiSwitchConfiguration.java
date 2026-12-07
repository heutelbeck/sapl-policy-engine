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
package io.sapl.node.http;

import java.util.HashSet;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import lombok.val;

import io.sapl.attributeapi.attributes.controller.AttributeApiController;
import io.sapl.node.NodeApis;
import io.sapl.node.SaplNodeProperties;
import io.sapl.node.http.openidauthz.OpenIdAuthorizationApiController;

/**
 * Switches the APIs of the node on and off. An API that is off is not
 * registered when the node starts, so it answers {@code 404} like any path
 * that does not exist and is left out of the OpenAPI document. Loading the
 * configuration of the PDPs runs in any case.
 * <p>
 * The switches are read when the node starts instead of with
 * {@code @Conditional}, so they also work in a native image, whose conditions
 * are fixed when it is built.
 */
@Configuration(proxyBeanMethods = false)
class ApiSwitchConfiguration {

    @Bean
    NodeApis nodeApis(SaplNodeProperties properties,
            @Value("${io.sapl.attribute-api.enabled:true}") boolean attributeApiEnabled) {
        return NodeApis.of(properties, attributeApiEnabled);
    }

    /**
     * Keeps the controllers of an API that is off out of the request mappings.
     * The servlets of the SAPL HTTP API are not registered by their own
     * registrations.
     */
    @Bean
    WebMvcRegistrations controllersOfEnabledApis(NodeApis apis) {
        val disabled = disabledControllers(apis);
        return new WebMvcRegistrations() {
            @Override
            public RequestMappingHandlerMapping getRequestMappingHandlerMapping() {
                return new RequestMappingHandlerMapping() {
                    @Override
                    protected boolean isHandler(Class<?> beanType) {
                        return super.isHandler(beanType) && !disabled.contains(ClassUtils.getUserClass(beanType));
                    }
                };
            }
        };
    }

    static Set<Class<?>> disabledControllers(NodeApis apis) {
        val disabled = new HashSet<Class<?>>();
        if (!apis.openIdAuthz()) {
            disabled.add(OpenIdAuthorizationApiController.class);
        }
        if (!apis.attributes()) {
            disabled.add(AttributeApiController.class);
        }
        return disabled;
    }
}
