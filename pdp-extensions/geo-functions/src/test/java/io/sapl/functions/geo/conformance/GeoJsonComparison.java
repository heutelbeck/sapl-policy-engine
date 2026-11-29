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

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.algorithm.distance.DiscreteHausdorffDistance;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Compares GeoJSON geometries as sets of points in the plane, whatever the
 * order of their parts and vertices and their third ordinates.
 */
@UtilityClass
class GeoJsonComparison {

    private static final double          ROUNDING = 1e-8;
    private static final GeometryFactory FACTORY  = new GeometryFactory();

    static boolean isGeometry(Value value) {
        return value instanceof ObjectValue object && geometryOf(object).isPresent();
    }

    /**
     * @return whether the geometries are of the same kind and have the same parts
     * within the rounding of written coordinates
     */
    static boolean haveEqualParts(Value expected, Value actual) {
        val first  = geometryOf(expected);
        val second = geometryOf(actual);
        return first.isPresent() && second.isPresent() && first.get().norm().equalsExact(second.get().norm(), ROUNDING);
    }

    /**
     * @return whether the geometries are the same set of points within the rounding
     * of written coordinates
     */
    static boolean areEqualPointSets(Value expected, Value actual) {
        val first  = geometryOf(expected);
        val second = geometryOf(actual);
        if (first.isEmpty() || second.isEmpty()) {
            return false;
        }
        if (first.get().isEmpty() || second.get().isEmpty()) {
            return first.get().isEmpty() && second.get().isEmpty();
        }
        val one   = first.get().union();
        val other = second.get().union();
        return one.equalsTopo(other) || one.norm().equalsExact(other.norm(), ROUNDING);
    }

    /**
     * @return whether the geometries have the same dimension and each vertex of
     * either is within the tolerance of the points and lines of the other
     */
    static boolean areWithin(double tolerance, Value expected, Value actual) {
        val first  = geometryOf(expected);
        val second = geometryOf(actual);
        if (first.isEmpty() || second.isEmpty()) {
            return false;
        }
        if (first.get().isEmpty() || second.get().isEmpty()) {
            return first.get().isEmpty() && second.get().isEmpty();
        }
        return first.get().getDimension() == second.get().getDimension()
                && DiscreteHausdorffDistance.distance(first.get(), second.get()) <= tolerance;
    }

    private static Optional<Geometry> geometryOf(Value value) {
        try {
            return Optional.of(read(value));
        } catch (ClassCastException | IllegalArgumentException | IndexOutOfBoundsException notAGeometry) {
            return Optional.empty();
        }
    }

    /**
     * Linear rings, and the curves and surfaces of GML, are lines and polygons as
     * sets of points.
     */
    private static Geometry read(Value value) {
        if (!(value instanceof ObjectValue geometry) || !(geometry.get("type") instanceof TextValue(var type))) {
            throw new IllegalArgumentException("Not a geometry.");
        }
        val parts = (ArrayValue) geometry.getOrDefault("GeometryCollection".equals(type) ? "geometries" : "coordinates",
                Value.UNDEFINED);
        return switch (type) {
        case "Point"                         -> point(parts);
        case "LineString", "LinearRing"      -> line(parts);
        case "Polygon"                       -> polygon(parts);
        case "MultiPoint"                    ->
            FACTORY.createMultiPoint(arrays(parts).stream().map(GeoJsonComparison::point).toArray(Point[]::new));
        case "MultiLineString", "MultiCurve" -> FACTORY
                .createMultiLineString(arrays(parts).stream().map(GeoJsonComparison::line).toArray(LineString[]::new));
        case "MultiPolygon", "MultiSurface"  ->
            FACTORY.createMultiPolygon(arrays(parts).stream().map(GeoJsonComparison::polygon).toArray(Polygon[]::new));
        case "GeometryCollection"            ->
            FACTORY.createGeometryCollection(parts.stream().map(GeoJsonComparison::read).toArray(Geometry[]::new));
        default                              -> throw new IllegalArgumentException("Not a geometry.");
        };
    }

    private static List<ArrayValue> arrays(ArrayValue parts) {
        return parts.stream().map(ArrayValue.class::cast).toList();
    }

    private static Point point(ArrayValue position) {
        return position.isEmpty() ? FACTORY.createPoint() : FACTORY.createPoint(coordinate(position));
    }

    private static LineString line(ArrayValue positions) {
        return FACTORY.createLineString(coordinates(positions));
    }

    private static LinearRing ring(ArrayValue positions) {
        return FACTORY.createLinearRing(coordinates(positions));
    }

    private static Polygon polygon(ArrayValue rings) {
        val read = arrays(rings).stream().map(GeoJsonComparison::ring).toArray(LinearRing[]::new);
        if (read.length == 0) {
            return FACTORY.createPolygon();
        }
        return FACTORY.createPolygon(read[0],
                IntStream.range(1, read.length).mapToObj(index -> read[index]).toArray(LinearRing[]::new));
    }

    private static Coordinate[] coordinates(ArrayValue positions) {
        return arrays(positions).stream().map(GeoJsonComparison::coordinate).toArray(Coordinate[]::new);
    }

    private static Coordinate coordinate(ArrayValue position) {
        return new Coordinate(number(position.get(0)), number(position.get(1)));
    }

    private static double number(Value value) {
        return ((NumberValue) value).value().doubleValue();
    }
}
