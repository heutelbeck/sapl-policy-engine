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
package io.sapl.spring.config;

import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.NonNull;
import org.springframework.context.annotation.AdviceMode;
import org.springframework.context.annotation.AdviceModeImportSelector;
import org.springframework.context.annotation.AutoProxyRegistrar;
import org.springframework.context.annotation.ImportSelector;
import org.springframework.core.type.AnnotationMetadata;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * Dynamically determines which imports to include using the
 * {@link EnableSaplMethodSecurity} annotation.
 */
@Slf4j
final class SaplMethodSecuritySelector implements ImportSelector {

    static final String ERROR_ASPECTJ_UNSUPPORTED = "SAPL does only support AdviceMode.PROXY. AspectJ is unsupported.";

    private final ImportSelector autoProxy = new AutoProxyRegistrarSelector();

    @Override
    public String @NonNull [] selectImports(@NonNull AnnotationMetadata importMetadata) {
        if (!importMetadata.hasAnnotation(EnableSaplMethodSecurity.class.getName())) {
            return new String[0];
        }
        log.debug("Blocking SAPL method security activated.");
        val imports = new ArrayList<>(Arrays.asList(this.autoProxy.selectImports(importMetadata)));
        imports.add(SaplMethodSecurityConfiguration.class.getName());
        imports.add(SaplTransactionManagementConfiguration.class.getName());
        return imports.toArray(new String[0]);
    }

    private static final class AutoProxyRegistrarSelector extends AdviceModeImportSelector<EnableSaplMethodSecurity> {
        // Spring Security also supports AspectJ. SAPL supports only the proxy mode.
        private static final String[] IMPORTS = { AutoProxyRegistrar.class.getName() };

        @Override
        protected String[] selectImports(@NonNull AdviceMode adviceMode) {
            if (adviceMode != AdviceMode.PROXY) {
                throw new IllegalStateException(ERROR_ASPECTJ_UNSUPPORTED);
            }
            return IMPORTS;
        }

    }

}
