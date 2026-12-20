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
package io.sapl.graphql;

import static io.sapl.api.model.Value.*;
import static io.sapl.graphql.Check.ERROR_LIMIT;
import static io.sapl.graphql.Check.ERROR_WEIGHTS;
import static io.sapl.graphql.Lexer.isName;
import static java.lang.Math.max;
import static java.math.BigDecimal.valueOf;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.graphql.Document.Field;
import io.sapl.graphql.Document.Numeric;
import lombok.val;

final class Cost {
    private static final long        MAX_NODES         = 1_000_000_000_000L;
    private static final int         MAX_WEIGHTS       = 4096;
    private static final BigDecimal  MAX_WEIGHT_POINTS = valueOf(Integer.MAX_VALUE);
    private static final Set<String> SIZES             = Set.of("first", "last", "limit", "take");
    private final Map<String, Long>  weights           = new TreeMap<>();
    private final Check              check;
    private long                     nodes;
    private boolean                  bounded           = true;

    Cost(ObjectValue supplied, Check check) {
        this.check = check;
        if (!check.require(supplied.size() <= MAX_WEIGHTS, ERROR_WEIGHTS) || !check.charge(supplied.size()))
            return;
        for (val entry : supplied.entrySet()) {
            if (!isName(entry.getKey()) || !(entry.getValue() instanceof NumberValue(BigDecimal weight))
                    || weight.signum() < 0 || weight.compareTo(MAX_WEIGHT_POINTS) > 0
                    || weight.stripTrailingZeros().scale() > 0) {
                check.require(false, ERROR_WEIGHTS);
                return;
            }
            weights.put(entry.getKey(), weight.longValue());
        }
    }

    // Only children inherit the size of this field.
    long field(Field field, String type, long multiplier) {
        if (!check.charge(1 + field.arguments().size()))
            return 0;
        val weight = weights.getOrDefault(field.name(), 1L);
        if (!check.require(multiplier == 0 || weight <= (MAX_NODES - nodes) / multiplier, ERROR_LIMIT))
            return 0;
        nodes += weight * multiplier;
        return type.startsWith("[") ? listMultiplier(field, type, multiplier) : multiplier;
    }

    Value result() {
        val result = check.status();
        addTo(result);
        return ofObject(result);
    }

    void addTo(Map<String, Value> result) {
        result.put("bounded", of(bounded));
        result.put("nodes", bounded ? of(nodes) : NULL);
    }

    private long listMultiplier(Field field, String type, long multiplier) {
        long size    = -1;
        var  unknown = type.startsWith("[[");
        for (val entry : field.arguments().entrySet()) {
            if (!SIZES.contains(entry.getKey().toLowerCase(Locale.ROOT)))
                continue;
            if (entry.getValue() instanceof Numeric(String text, boolean integer) && integer && !text.startsWith("-")) {
                val limit = new BigDecimal(text);
                if (!check.require(limit.compareTo(valueOf(MAX_NODES)) <= 0, ERROR_LIMIT))
                    return 0;
                size = max(size, limit.longValue());
            } else {
                unknown = true;
            }
        }
        if (unknown || size < 0) {
            bounded = false;
            return 0;
        }
        if (!check.require(multiplier == 0 || size <= MAX_NODES / multiplier, ERROR_LIMIT))
            return 0;
        return multiplier * size;
    }
}
