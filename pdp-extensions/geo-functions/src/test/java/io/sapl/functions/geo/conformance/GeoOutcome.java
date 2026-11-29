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
package io.sapl.functions.geo.conformance;

import java.math.BigDecimal;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Compares the result of a call with the outcome a case states. Numbers agree
 * within a relative tolerance and geometries within the rounding of written
 * coordinates. Every other value agrees only if it is equal.
 */
@UtilityClass
class GeoOutcome {

    private static final String     ERROR              = "error: ";
    private static final String     GEOMETRY           = "geometry: ";
    private static final String     GEOMETRY_WITHIN    = "geometry within ";
    private static final String     VALUE              = "value: ";
    private static final String     VALUE_WITHIN       = "value within ";
    private static final String     WITHIN_END         = ": ";
    private static final String     CRS                = "crs";
    private static final String     TYPE               = "type";
    private static final BigDecimal RELATIVE_TOLERANCE = new BigDecimal("1e-9");

    static boolean agrees(String outcome, Value result) {
        if (outcome.startsWith(ERROR)) {
            return result instanceof ErrorValue;
        }
        if (outcome.startsWith(VALUE)) {
            return agreesWithValue(GeoCase.valueOf(outcome.substring(VALUE.length())), result);
        }
        if (outcome.startsWith(GEOMETRY)) {
            return GeoJsonComparison.areEqualPointSets(GeoCase.valueOf(outcome.substring(GEOMETRY.length())), result);
        }
        val end    = outcome.indexOf(WITHIN_END);
        val stated = GeoCase.valueOf(outcome.substring(end + WITHIN_END.length()));
        if (outcome.startsWith(GEOMETRY_WITHIN)) {
            val tolerance = Double.parseDouble(outcome.substring(GEOMETRY_WITHIN.length(), end));
            return GeoJsonComparison.areWithin(tolerance, stated, result);
        }
        if (outcome.startsWith(VALUE_WITHIN)) {
            val tolerance = new BigDecimal(outcome.substring(VALUE_WITHIN.length(), end));
            return result instanceof NumberValue(var actual) && stated instanceof NumberValue(var expected)
                    && expected.subtract(actual).abs().compareTo(tolerance) <= 0;
        }
        throw new IllegalArgumentException(outcome);
    }

    private static boolean agreesWithValue(Value stated, Value result) {
        if (stated instanceof NumberValue(var expected) && result instanceof NumberValue(var actual)) {
            val tolerance = expected.abs().multiply(RELATIVE_TOLERANCE);
            return expected.subtract(actual).abs().compareTo(tolerance) <= 0;
        }
        if (stated instanceof ObjectValue expected && result instanceof ObjectValue actual
                && GeoJsonComparison.isGeometry(stated)) {
            return expected.get(TYPE).equals(actual.get(TYPE)) && expected.containsKey(CRS) == actual.containsKey(CRS)
                    && GeoJsonComparison.haveEqualParts(stated, result);
        }
        return stated.equals(result);
    }
}
