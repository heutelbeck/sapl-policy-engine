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

import static io.sapl.schema.Ascii.isDigit;
import static io.sapl.schema.Ascii.isHexDigit;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Checks a string against the text forms of an IP address. No name is
 * resolved and no address is built.
 */
@UtilityClass
class IpAddress {
    private static final int IPV4_OCTETS      = 4;
    private static final int MAX_OCTET        = 255;
    private static final int MAX_OCTET_DIGITS = 3;
    private static final int IPV6_GROUPS      = 8;
    private static final int MAX_GROUP_DIGITS = 4;
    // An IPv4 address at the end of an IPv6 address stands for its last two groups.
    private static final int GROUPS_OF_IPV4_ADDRESS = 2;
    private static final int NO_OCTET               = -1;
    private static final int NO_GROUP               = -1;

    /** @return whether the string is four decimal octets joined by points, none with a leading zero */
    static boolean acceptsIpv4(String text) {
        return isIpv4From(text, 0);
    }

    /**
     * @return whether the string is an IPv6 address: eight groups of
     * hexadecimal digits joined by colons, where one double colon may stand
     * for one or more groups of zeros and an IPv4 address may stand for the
     * last two groups. A zone or a prefix length is no part of an address.
     */
    static boolean acceptsIpv6(String text) {
        var compressed = text.startsWith("::");
        var index      = compressed ? 2 : 0;
        var groups     = 0;
        while (index < text.length()) {
            val groupEnd = endOfHexGroup(text, index);
            if (groupEnd == index) {
                return false;
            }
            if (groupEnd < text.length() && text.charAt(groupEnd) == '.') {
                return isIpv4From(text, index) && isCompleteIpv6(groups + GROUPS_OF_IPV4_ADDRESS, compressed);
            }
            groups++;
            if (groupEnd == text.length()) {
                break;
            }
            val nextGroup     = startOfGroupBehindSeparator(text, groupEnd);
            val isDoubleColon = nextGroup == groupEnd + 2;
            if (nextGroup == NO_GROUP || isDoubleColon && compressed) {
                return false;
            }
            compressed |= isDoubleColon;
            index       = nextGroup;
        }
        return isCompleteIpv6(groups, compressed);
    }

    /**
     * @return the position behind the colon or the double colon that stands at
     * the separator position, or NO_GROUP if no colon stands there or a single
     * colon ends the string
     */
    private static int startOfGroupBehindSeparator(String text, int separator) {
        if (text.charAt(separator) != ':' || separator + 1 == text.length()) {
            return NO_GROUP;
        }
        if (text.charAt(separator + 1) == ':') {
            return separator + 2;
        }
        return separator + 1;
    }

    // A double colon stands for at least one group.
    private static boolean isCompleteIpv6(int groups, boolean compressed) {
        if (compressed) {
            return groups < IPV6_GROUPS;
        }
        return groups == IPV6_GROUPS;
    }

    private static int endOfHexGroup(String text, int start) {
        var index = start;
        while (index < text.length() && index - start < MAX_GROUP_DIGITS && isHexDigit(text.charAt(index))) {
            index++;
        }
        return index;
    }

    private static boolean isIpv4From(String text, int start) {
        var index = start;
        for (var octet = 0; octet < IPV4_OCTETS; octet++) {
            if (octet > 0) {
                if (index == text.length() || text.charAt(index) != '.') {
                    return false;
                }
                index++;
            }
            index = endOfDecimalOctet(text, index);
            if (index == NO_OCTET) {
                return false;
            }
        }
        return index == text.length();
    }

    /** @return the index behind the octet that starts at the given index, or NO_OCTET */
    private static int endOfDecimalOctet(String text, int start) {
        var octet = 0;
        var index = start;
        while (index < text.length() && index - start < MAX_OCTET_DIGITS && isDigit(text.charAt(index))) {
            octet = 10 * octet + text.charAt(index) - '0';
            index++;
        }
        val digits         = index - start;
        val hasLeadingZero = digits > 1 && text.charAt(start) == '0';
        if (digits == 0 || octet > MAX_OCTET || hasLeadingZero) {
            return NO_OCTET;
        }
        return index;
    }
}
