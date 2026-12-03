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
package io.sapl.api.attributes;

import java.time.Duration;

import lombok.NonNull;

/**
 * How an attribute is fetched.
 *
 * @param initialTimeOut how long to wait for the first value of the attribute
 * @param pollInterval how often a polled attribute is fetched again
 * @param backoff how long to wait before fetching again after a failure
 * @param gracePeriod how long an attribute subscription stays open after the
 * last attribute dependency on it is gone, where zero closes it at once
 * @param retries how often fetching is tried again after a failure
 * @param fresh whether a value already known for the attribute must not be
 * reused
 */
public record AttributeOptions(
        @NonNull Duration initialTimeOut,
        @NonNull Duration pollInterval,
        @NonNull Duration backoff,
        @NonNull Duration gracePeriod,
        long retries,
        boolean fresh) {}
