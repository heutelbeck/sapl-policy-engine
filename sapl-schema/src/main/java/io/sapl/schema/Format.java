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
package io.sapl.schema;

import org.jspecify.annotations.Nullable;

import lombok.val;

/** The formats that the profile checks. Every other format name fails compilation. */
enum Format {
    /** The full-date production of RFC 3339. */
    DATE("date"),
    /** The date-time production of RFC 3339. */
    DATE_TIME("date-time"),
    /** An IPv4 address in dotted decimal notation as in RFC 3986. */
    IPV4("ipv4"),
    /** An IPv6 address in one of the text forms of RFC 4291, without a zone. */
    IPV6("ipv6"),
    /** The full-time production of RFC 3339. */
    TIME("time"),
    /** The text form of a UUID of RFC 9562, of any version. */
    UUID("uuid");

    private final String nameInSchema;

    Format(String nameInSchema) {
        this.nameInSchema = nameInSchema;
    }

    /** @return the format that a schema names so, or null if the profile checks no such format */
    static @Nullable Format named(String nameInSchema) {
        for (val format : values()) {
            if (format.nameInSchema.equals(nameInSchema)) {
                return format;
            }
        }
        return null;
    }

    /** @return whether the string has the form the format demands */
    boolean accepts(String text) {
        return switch (this) {
        case DATE      -> DateTime.acceptsDate(text);
        case DATE_TIME -> DateTime.acceptsDateTime(text);
        case IPV4      -> IpAddress.acceptsIpv4(text);
        case IPV6      -> IpAddress.acceptsIpv6(text);
        case TIME      -> DateTime.acceptsTime(text);
        case UUID      -> Uuid.accepts(text);
        };
    }
}
