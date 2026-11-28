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
package io.sapl.functions.libraries;

import inet.ipaddr.IPAddress;
import inet.ipaddr.IPAddressString;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Global reachability classification from pinned IANA address allocations.
 */
@UtilityClass
class PublicAddresses {

    // IANA IPv4 Special-Purpose Address Space, 2025-10-09.
    // https://www.iana.org/assignments/iana-ipv4-special-registry/
    // Ordinary IPv4 defaults to public. Multicast is outside the unicast space.
    private static final List<Rule> IPV4_RULES = rules(Map.entry("0.0.0.0/0", true), Map.entry("224.0.0.0/4", false),
            Map.entry("0.0.0.0/8", false), Map.entry("0.0.0.0/32", false), Map.entry("10.0.0.0/8", false),
            Map.entry("100.64.0.0/10", false), Map.entry("127.0.0.0/8", false), Map.entry("169.254.0.0/16", false),
            Map.entry("172.16.0.0/12", false), Map.entry("192.0.0.0/24", false), Map.entry("192.0.0.0/29", false),
            Map.entry("192.0.0.8/32", false), Map.entry("192.0.0.9/32", true), Map.entry("192.0.0.10/32", true),
            Map.entry("192.0.0.170/32", false), Map.entry("192.0.0.171/32", false), Map.entry("192.0.2.0/24", false),
            Map.entry("192.31.196.0/24", true), Map.entry("192.52.193.0/24", true), Map.entry("192.88.99.0/24", false),
            Map.entry("192.88.99.2/32", false), Map.entry("192.168.0.0/16", false), Map.entry("192.175.48.0/24", true),
            Map.entry("198.18.0.0/15", false), Map.entry("198.51.100.0/24", false), Map.entry("203.0.113.0/24", false),
            Map.entry("240.0.0.0/4", false), Map.entry("255.255.255.255/32", false));

    // IANA IPv6 Special-Purpose Address Space, 2025-10-09.
    // https://www.iana.org/assignments/iana-ipv6-special-registry/
    // Ordinary IPv6 is public within 2000::/3 per the IANA IPv6 Address Space,
    // 2025-10-23. https://www.iana.org/assignments/ipv6-address-space/
    private static final List<Rule> IPV6_RULES = rules(Map.entry("2000::/3", true), Map.entry("::1/128", false),
            Map.entry("::/128", false), Map.entry("::ffff:0:0/96", false), Map.entry("64:ff9b::/96", true),
            Map.entry("64:ff9b:1::/48", false), Map.entry("100::/64", false), Map.entry("100:0:0:1::/64", false),
            Map.entry("2001::/23", false), Map.entry("2001::/32", false), Map.entry("2001:1::1/128", true),
            Map.entry("2001:1::2/128", true), Map.entry("2001:1::3/128", true), Map.entry("2001:2::/48", false),
            Map.entry("2001:3::/32", true), Map.entry("2001:4:112::/48", true), Map.entry("2001:10::/28", false),
            Map.entry("2001:20::/28", true), Map.entry("2001:30::/28", true), Map.entry("2001:db8::/32", false),
            Map.entry("2002::/16", false), Map.entry("2620:4f:8000::/48", true), Map.entry("3fff::/20", false),
            Map.entry("5f00::/16", false), Map.entry("fc00::/7", false), Map.entry("fe80::/10", false));

    private record Rule(BigInteger lower, BigInteger upper, int prefixLength, boolean globallyReachable) {
        boolean covers(BigInteger address) {
            return lower.compareTo(address) <= 0 && address.compareTo(upper) <= 0;
        }
    }

    /**
     * Tests whether every address represented by the input belongs to a globally
     * reachable allocation.
     *
     * @param address a single address or a block
     * @return true if all addresses are globally reachable
     */
    static boolean isPublic(IPAddress address) {
        val rules = address.isIPv4() ? IPV4_RULES : IPV6_RULES;
        val lower = address.getLower().getValue();
        val upper = address.getUpper().getValue();
        if (!isGloballyReachable(lower, rules)) {
            return false;
        }
        // The matching allocation can change only where a rule starts or ends.
        for (val rule : rules) {
            if (lower.compareTo(rule.lower()) < 0 && rule.lower().compareTo(upper) <= 0
                    && !isGloballyReachable(rule.lower(), rules)) {
                return false;
            }
            if (lower.compareTo(rule.upper()) <= 0 && rule.upper().compareTo(upper) < 0
                    && !isGloballyReachable(rule.upper().add(BigInteger.ONE), rules)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isGloballyReachable(BigInteger address, List<Rule> rules) {
        for (val rule : rules) {
            if (rule.covers(address)) {
                return rule.globallyReachable();
            }
        }
        return false;
    }

    @SafeVarargs
    private static List<Rule> rules(Map.Entry<String, Boolean>... allocations) {
        return List.of(allocations).stream().map(allocation -> {
            val block = new IPAddressString(allocation.getKey()).getAddress().toPrefixBlock();
            return new Rule(block.getLower().getValue(), block.getUpper().getValue(), block.getNetworkPrefixLength(),
                    allocation.getValue());
        }).sorted(Comparator.comparingInt(Rule::prefixLength).reversed()).toList();
    }
}
