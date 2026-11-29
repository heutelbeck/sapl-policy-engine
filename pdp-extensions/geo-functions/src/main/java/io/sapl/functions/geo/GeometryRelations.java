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

import lombok.experimental.UtilityClass;
import org.locationtech.jts.algorithm.locate.SimplePointInAreaLocator;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Location;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygonal;

import java.util.List;
import java.util.function.BiPredicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The spatial relations of geometries. The members of a geometry collection
 * count on their own.
 */
@UtilityClass
class GeometryRelations {

    /**
     * @param geometry a geometry
     * @return its nonempty parts that are no geometry collections
     */
    static List<Geometry> partsOf(Geometry geometry) {
        return streamOfParts(geometry).toList();
    }

    /**
     * @param geometry a geometry
     * @return its members, itself if it is neither a multi geometry nor a collection
     */
    static Stream<Geometry> membersOf(Geometry geometry) {
        return IntStream.range(0, geometry.getNumGeometries()).mapToObj(geometry::getGeometryN);
    }

    private static Stream<Geometry> streamOfParts(Geometry geometry) {
        if (GeoJson.isMixedCollection(geometry)) {
            return membersOf(geometry).flatMap(GeometryRelations::streamOfParts);
        }
        return geometry.isEmpty() ? Stream.empty() : Stream.of(geometry);
    }

    static boolean intersects(List<Geometry> parts, List<Geometry> others) {
        return parts.stream().anyMatch(part -> others.stream().anyMatch(other -> intersects(part, other)));
    }

    static boolean covers(List<Geometry> outer, List<Geometry> inner) {
        return eachInOne(outer, inner, GeometryRelations::covers);
    }

    static boolean contains(List<Geometry> outer, List<Geometry> inner) {
        return eachInOne(outer, inner, GeometryRelations::contains);
    }

    private static boolean intersects(Geometry geometry, Geometry other) {
        if (geometry instanceof Polygonal && other instanceof Point point) {
            return isInOrOn(geometry, point);
        }
        if (geometry instanceof Point point && other instanceof Polygonal) {
            return isInOrOn(other, point);
        }
        return geometry.intersects(other);
    }

    private static boolean covers(Geometry outer, Geometry inner) {
        if (outer instanceof Polygonal && inner instanceof Point point) {
            return isInOrOn(outer, point);
        }
        return outer.covers(inner);
    }

    private static boolean contains(Geometry outer, Geometry inner) {
        if (outer instanceof Polygonal && inner instanceof Point point) {
            return locate(outer, point) == Location.INTERIOR;
        }
        return outer.contains(inner);
    }

    /**
     * @param area a polygon or multi polygon
     * @param point a point
     * @return whether the point is in the area or on its edge
     */
    static boolean isInOrOn(Geometry area, Point point) {
        return locate(area, point) != Location.EXTERIOR;
    }

    private static int locate(Geometry area, Point point) {
        return SimplePointInAreaLocator.locate(point.getCoordinate(), area);
    }

    private static boolean eachInOne(List<Geometry> outer, List<Geometry> inner,
            BiPredicate<Geometry, Geometry> contains) {
        return !inner.isEmpty()
                && inner.stream().allMatch(part -> outer.stream().anyMatch(other -> contains.test(other, part)));
    }

    /**
     * @param geometry a geometry
     * @param other another geometry
     * @return whether they are the same set of points and not empty
     */
    static boolean areEqual(Geometry geometry, Geometry other) {
        return !geometry.isEmpty() && !other.isEmpty() && geometry.equalsTopo(other);
    }
}
