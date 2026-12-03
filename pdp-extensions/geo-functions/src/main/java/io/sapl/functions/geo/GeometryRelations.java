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
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Compares geometries. The members of a geometry collection count on their own.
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

    /**
     * @param geometry a geometry
     * @return the polygons in it
     */
    static List<Geometry> polygonsOf(Geometry geometry) {
        return streamOfParts(geometry).filter(Polygonal.class::isInstance).flatMap(GeometryRelations::membersOf)
                .toList();
    }

    private static Stream<Geometry> streamOfParts(Geometry geometry) {
        if (GeoJson.isMixedCollection(geometry)) {
            return membersOf(geometry).flatMap(GeometryRelations::streamOfParts);
        }
        return geometry.isEmpty() ? Stream.empty() : Stream.of(geometry);
    }

    /**
     * @param parts the parts of a geometry
     * @param others the parts of another geometry
     * @param relation a relation
     * @param work counts the steps
     * @return whether any part and any other one are in the relation
     */
    static boolean any(List<GeometryPart> parts, List<GeometryPart> others, SpatialRelation relation,
            ComparisonWork work) {
        return parts.stream().anyMatch(part -> others.stream().anyMatch(other -> relation.holds(part, other, work)));
    }

    /**
     * @param outer the parts of a geometry
     * @param inner the parts of another geometry
     * @param relation a relation
     * @param work counts the steps
     * @return whether each inner part has an outer one that is in the relation to it
     */
    static boolean each(List<GeometryPart> outer, List<GeometryPart> inner, SpatialRelation relation,
            ComparisonWork work) {
        return inner.stream().allMatch(part -> outer.stream().anyMatch(other -> relation.holds(other, part, work)));
    }

    /**
     * @param area a polygon or multi polygon
     * @param point a point
     * @return whether the point is in the area or on its edge
     */
    static boolean isInOrOn(Geometry area, Point point) {
        return SimplePointInAreaLocator.locate(point.getCoordinate(), area) != Location.EXTERIOR;
    }
}
