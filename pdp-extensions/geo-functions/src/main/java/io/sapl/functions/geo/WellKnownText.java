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
package io.sapl.functions.geo;

import io.sapl.api.model.Value;
import io.sapl.functions.geo.GeoJson.ParsedGeometry;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.CoordinateFilter;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKTReader;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Reads geometries in WKT, held to the structure of GeoJSON. Ordinates beyond
 * the second are ignored.
 */
@UtilityClass
class WellKnownText {

    static final String ERROR_INVALID_WKT = "Invalid WKT.";

    private static final String COLLECTION = "GEOMETRYCOLLECTION(%s)";
    // What the parser accepts beyond WKT: empty parts, numbers with a suffix,
    // dimension tags that repeat or follow no kind of geometry, and points with and
    // without parentheses in a multi point.
    private static final List<Pattern> NO_WKT           = Stream
            .of("\\(\\s*EMPTY", "[\\d.][A-DF-Z]", "(?:[ZM]\\s+|[,(]\\s*)(?:ZM|Z|M)\\b", "[\\d.]\\s*,\\s*\\(")
            .map(regex -> Pattern.compile(regex, Pattern.CASE_INSENSITIVE)).toList();
    private static final String        OTHER_THAN_ALNUM = " \t\r\n,+-.()";

    /**
     * @param wkt a geometry in WKT
     * @param swapAxes whether the latitude comes first
     * @return the geometry, or an error if it is none or exceeds a limit
     */
    static ParsedGeometry read(String wkt, boolean swapAxes) {
        if (GeoJson.exceedsInputBound(wkt)) {
            return ParsedGeometry.failed(GeoJson.tooLarge());
        }
        val depth = depthOf(wkt);
        if (depth > GeoJson.MAX_NESTING_DEPTH) {
            return ParsedGeometry.failed(Value.error(GeoJson.ERROR_NESTING_TOO_DEEP, GeoJson.MAX_NESTING_DEPTH));
        }
        if (depth < 0 || NO_WKT.stream().anyMatch(pattern -> pattern.matcher(wkt).find())) {
            return invalid();
        }
        val geometry = parse(wkt);
        if (geometry == null) {
            return invalid();
        }
        if (swapAxes) {
            geometry.apply((CoordinateFilter) WellKnownText::swap);
            geometry.geometryChanged();
        }
        if (!GeoJson.isWellFormed(geometry)) {
            return invalid();
        }
        return ParsedGeometry.of(geometry);
    }

    /**
     * The parser stops after the first geometry. As the only member of a
     * collection, the text must be a geometry up to its end.
     */
    private static Geometry parse(String wkt) {
        val reader = new WKTReader();
        reader.setIsOldJtsCoordinateSyntaxAllowed(false);
        try {
            val collection = reader.read(COLLECTION.formatted(wkt));
            return collection.getNumGeometries() == 1 && !hasRing(collection.getGeometryN(0))
                    ? collection.getGeometryN(0)
                    : null;
        } catch (ParseException | RuntimeException e) {
            return null;
        }
    }

    /**
     * @return the depth of the parentheses, or a negative number if they do not
     * nest in pairs or other characters than those of WKT occur
     */
    private static int depthOf(String wkt) {
        var depth   = 0;
        var deepest = 0;
        for (var i = 0; i < wkt.length(); i++) {
            val character = wkt.charAt(i);
            if (character == '(') {
                depth++;
                deepest = Math.max(deepest, depth);
            } else if (character == ')') {
                depth--;
            }
            if (depth < 0 || !isPartOfWkt(character)) {
                return -1;
            }
        }
        return deepest;
    }

    private static boolean isPartOfWkt(char character) {
        return character < 128 && Character.isLetterOrDigit(character) || OTHER_THAN_ALNUM.indexOf(character) >= 0;
    }

    private static boolean hasRing(Geometry geometry) {
        return geometry instanceof LinearRing || geometry instanceof GeometryCollection && IntStream
                .range(0, geometry.getNumGeometries()).anyMatch(member -> hasRing(geometry.getGeometryN(member)));
    }

    private static void swap(Coordinate position) {
        val first = position.x;
        position.x = position.y;
        position.y = first;
    }

    private static ParsedGeometry invalid() {
        return ParsedGeometry.failed(Value.error(ERROR_INVALID_WKT));
    }
}
