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
package io.sapl.pdp.configuration;

import java.util.TreeSet;

import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import io.sapl.pdp.configuration.PreparationResult.Rejected;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The default {@link ExtensionsProcessor} for a PDP with no extension
 * capabilities. It declares an empty capability set, so it accepts any
 * configuration that requires none, warning about each extension it ignores,
 * and rejects any that declares a required capability it cannot deploy. {@link #commit} and {@link #remove} are no-ops.
 * This keeps a plain PDP neutral to the extension feature while still refusing
 * to go live on a configuration whose required dependency it cannot satisfy.
 */
@Slf4j
public final class EmptyExtensionsProcessor implements ExtensionsProcessor {

    static final String ERROR_REQUIRED_EXTENSIONS_UNSUPPORTED = "Required extensions are not supported by this PDP: %s.";
    static final String WARN_EXTENSION_UNSUPPORTED            = "The extension {} of the PDP id {} is not supported by this PDP and is ignored.";

    /**
     * Rejects a configuration that requires an extension, since this
     * processor supports none. Accepts every other configuration and warns
     * about each extension it carries, naming the extension and the PDP id.
     */
    @Override
    public PreparationResult prepare(String pdpId, PDPConfiguration configuration) {
        if (!configuration.requiredExtensions().isEmpty()) {
            return new Rejected(ERROR_REQUIRED_EXTENSIONS_UNSUPPORTED
                    .formatted(String.join(", ", new TreeSet<>(configuration.requiredExtensions()))));
        }
        val unsupported = new TreeSet<>(configuration.extensions().keySet());
        unsupported.addAll(configuration.extensionSecrets().keySet());
        unsupported.forEach(extension -> log.warn(WARN_EXTENSION_UNSUPPORTED, extension, pdpId));
        return new Accepted();
    }

    @Override
    public void commit(String pdpId, PDPConfiguration configuration) {
        // No capabilities to deploy.
    }

    @Override
    public void remove(String pdpId) {
        // No capabilities to tear down.
    }
}
