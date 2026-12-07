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

import lombok.experimental.UtilityClass;

/**
 * The paths of the SAPL HTTP API. Its servlets, its admission limits and the
 * security configuration of the node all refer to these.
 */
@UtilityClass
public class PdpHttpPaths {

    public static final String ROOT = "/api/pdp";

    public static final String DECIDE                = ROOT + "/decide";
    public static final String DECIDE_ONCE           = ROOT + "/decide-once";
    public static final String MULTI_DECIDE          = ROOT + "/multi-decide";
    public static final String MULTI_DECIDE_ALL      = ROOT + "/multi-decide-all";
    public static final String MULTI_DECIDE_ALL_ONCE = ROOT + "/multi-decide-all-once";

    /** The servlet pattern that matches every path of the API. */
    public static final String ALL = ROOT + "/*";
}
