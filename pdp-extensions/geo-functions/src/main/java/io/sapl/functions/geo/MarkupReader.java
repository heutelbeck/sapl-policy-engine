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
import lombok.val;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import java.util.List;
import java.util.function.Function;
import java.util.function.IntFunction;

/**
 * Builds the geometries of an XML document. What cannot be built is
 * {@code null}, and the problem says why.
 */
abstract class MarkupReader {

    static final String ERROR_UNKNOWN_REFERENCE_SYSTEM = "The coordinate reference system of the document is not supported.";

    private static final int MAX_DIMENSION = 3;

    private static final GeometryFactory FACTORY = new GeometryFactory();

    private Value problem;

    MarkupReader(Value malformed) {
        problem = malformed;
    }

    /**
     * @param root the root of a document
     * @return its geometries, or {@code null} if one cannot be read
     */
    abstract List<Geometry> geometriesOf(XmlElement root);

    final ParsedGeometry read(String document, Value withoutGeometries) {
        if (GeoJson.exceedsInputBound(document)) {
            return ParsedGeometry.failed(GeoJson.tooLarge());
        }
        val root       = XmlElement.rootOf(document);
        val geometries = root == null ? null : geometriesOf(root);
        if (geometries == null) {
            return ParsedGeometry.failed(problem);
        }
        return geometries.isEmpty() ? ParsedGeometry.failed(withoutGeometries)
                : ParsedGeometry.of(oneOrCollection(geometries));
    }

    static Geometry oneOrCollection(List<Geometry> geometries) {
        return geometries.size() == 1 ? geometries.getFirst() : collection(geometries);
    }

    static Geometry collection(List<Geometry> members) {
        return members.isEmpty() ? null : FACTORY.createGeometryCollection(members.toArray(Geometry[]::new));
    }

    static Geometry multiPoint(List<Geometry> members) {
        return FACTORY.createMultiPoint(members.toArray(Point[]::new));
    }

    static Geometry multiLine(List<Geometry> members) {
        return FACTORY.createMultiLineString(members.toArray(LineString[]::new));
    }

    static Geometry multiPolygon(List<Geometry> members) {
        return FACTORY.createMultiPolygon(members.toArray(Polygon[]::new));
    }

    static Geometry point(Coordinate[] positions) {
        return positions == null || positions.length != 1 ? null : FACTORY.createPoint(positions[0]);
    }

    static Geometry line(Coordinate[] positions) {
        return positions == null || positions.length < 2 ? null : FACTORY.createLineString(positions);
    }

    static LinearRing ring(Coordinate[] positions) {
        return positions == null || positions.length < GeoJson.MIN_RING_POSITIONS
                || !positions[0].equals2D(positions[positions.length - 1]) ? null : FACTORY.createLinearRing(positions);
    }

    static Geometry lineOf(LinearRing ring) {
        return ring == null ? null : line(ring.getCoordinates());
    }

    static Geometry polygon(List<LinearRing> shells, List<LinearRing> holes) {
        return shells.size() != 1 ? null : FACTORY.createPolygon(shells.getFirst(), holes.toArray(LinearRing[]::new));
    }

    static <S, T> T[] all(List<S> sources, Function<S, T> read, IntFunction<T[]> array) {
        val all = array.apply(sources.size());
        for (var i = 0; i < all.length; i++) {
            all[i] = read.apply(sources.get(i));
            if (all[i] == null) {
                return null;
            }
        }
        return all;
    }

    /**
     * @param ordinates two or three ordinates, the third is ignored
     * @param system their reference system, {@code null} if it is not supported
     * @param isNorthFirst whether the first two are in the order north, east
     * @return the position in WGS 84
     */
    final Coordinate position(double[] ordinates, ReferenceSystem system, boolean isNorthFirst) {
        if (ordinates == null || ordinates.length < 2 || ordinates.length > MAX_DIMENSION) {
            return null;
        }
        if (system == null) {
            problem = Value.error(ERROR_UNKNOWN_REFERENCE_SYSTEM);
            return null;
        }
        val position  = isNorthFirst ? new Coordinate(ordinates[1], ordinates[0])
                : new Coordinate(ordinates[0], ordinates[1]);
        val converted = system.toWgs84(position);
        if (converted == null) {
            problem = Value.error(GeoJson.ERROR_OUT_OF_RANGE);
        }
        return converted;
    }

    final boolean isWithinDepth(int depth) {
        if (depth < GeoJson.MAX_NESTING_DEPTH) {
            return true;
        }
        problem = Value.error(GeoJson.ERROR_NESTING_TOO_DEEP.formatted(GeoJson.MAX_NESTING_DEPTH));
        return false;
    }
}
