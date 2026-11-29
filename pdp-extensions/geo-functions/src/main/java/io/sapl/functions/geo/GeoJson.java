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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.val;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.CoordinateFilter;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.functions.geo.GeometryRelations.membersOf;

/**
 * Reads geometries from GeoJSON values and writes them to GeoJSON values.
 * <p>
 * A geometry is in WGS 84 with the longitude first, with eight decimals. Further
 * ordinates are ignored. Empty coordinate arrays are empty geometries, but a point has a
 * position and a multi geometry has no empty members.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class GeoJson {

    static final String ERROR_GEOMETRY_INPUT_TOO_LARGE     = "Geographic input exceeds the maximum size of %d bytes.";
    static final String ERROR_GEOMETRY_TOO_COMPLEX         = "Geometry exceeds the maximum of %d vertices or %d members.";
    static final String ERROR_INVALID_GEOJSON              = "Invalid GeoJSON geometry.";
    static final String ERROR_NESTING_TOO_DEEP             = "Geometry nesting exceeds the maximum of %d levels.";
    static final String ERROR_OUT_OF_RANGE                 = "The geometry leaves the range of longitude and latitude.";
    static final String ERROR_UNSUPPORTED_REFERENCE_SYSTEM = "Only the coordinate reference systems EPSG:4326 and CRS84 are supported.";

    static final int MAX_GEO_INPUT_BYTES   = 4 * 1024 * 1024;
    static final int MAX_GEOMETRY_COUNT    = 50_000;
    static final int MAX_GEOMETRY_VERTICES = 100_000;
    static final int MAX_NESTING_DEPTH     = 128;
    static final int MIN_RING_POSITIONS    = 4;

    static final double MAX_LATITUDE  = 90.0;
    static final double MAX_LONGITUDE = 180.0;

    private static final String COORDINATES = "coordinates";
    private static final String CRS         = "crs";
    private static final String GEOMETRIES  = "geometries";
    private static final String TYPE        = "type";

    private static final Set<String> GEOMETRY_MEMBERS  = Set.of(TYPE, COORDINATES, GEOMETRIES);
    private static final Set<String> REFERENCE_SYSTEMS = Set.of("EPSG:4326", "OGC:CRS84",
            "urn:ogc:def:crs:OGC:1.3:CRS84", "urn:ogc:def:crs:OGC::CRS84",
            "http://www.opengis.net/def/crs/OGC/1.3/CRS84");

    static final double         PRECISION = 1e8;
    private static final double ROUNDING  = 1e-6;

    private static final GeometryFactory FACTORY = new GeometryFactory();

    private int   members;
    private Value problem = Value.error(ERROR_INVALID_GEOJSON);
    private int   vertices;

    /**
     * A geometry, or the error that prevented reading it. Exactly one of the two
     * components is set.
     */
    record ParsedGeometry(Geometry geometry, Value error) {
        static ParsedGeometry of(Geometry geometry) {
            return new ParsedGeometry(geometry, null);
        }

        static ParsedGeometry failed(Value error) {
            return new ParsedGeometry(null, error);
        }
    }

    /**
     * @param geoJson a GeoJSON geometry
     * @return the geometry, or an error if it is none or exceeds a limit
     */
    static ParsedGeometry read(ObjectValue geoJson) {
        val reader   = new GeoJson();
        val geometry = reader.geometry(geoJson, 0);
        return geometry == null ? ParsedGeometry.failed(reader.problem) : ParsedGeometry.of(geometry);
    }

    /**
     * @param geometry a geometry
     * @return its GeoJSON, or an error if it is out of range or exceeds a limit
     */
    static Value write(Geometry geometry) {
        if (geometry.getNumPoints() > MAX_GEOMETRY_VERTICES || memberCount(geometry) > MAX_GEOMETRY_COUNT) {
            return tooComplex();
        }
        if (!Arrays.stream(geometry.getCoordinates()).map(GeoJson::rounded).allMatch(GeoJson::isInRange)) {
            return Value.error(ERROR_OUT_OF_RANGE);
        }
        return written(geometry);
    }

    static Value tooComplex() {
        return Value.error(ERROR_GEOMETRY_TOO_COMPLEX.formatted(MAX_GEOMETRY_VERTICES, MAX_GEOMETRY_COUNT));
    }

    static Value tooLarge() {
        return Value.error(ERROR_GEOMETRY_INPUT_TOO_LARGE.formatted(MAX_GEO_INPUT_BYTES));
    }

    static boolean exceedsInputBound(String input) {
        return input.length() > MAX_GEO_INPUT_BYTES
                || input.getBytes(StandardCharsets.UTF_8).length > MAX_GEO_INPUT_BYTES;
    }

    /**
     * @param position a position
     * @return the position with the precision of the library, or {@code null} if it
     * is out of range
     */
    static Coordinate positionInRange(Coordinate position) {
        return isInRange(position) ? rounded(position) : null;
    }

    /**
     * Gives the positions of a geometry the precision of the library.
     *
     * @param geometry a geometry
     */
    static void round(Geometry geometry) {
        geometry.apply((CoordinateFilter) position -> position.setCoordinate(rounded(position)));
        geometry.geometryChanged();
    }

    static boolean isInRange(Coordinate position) {
        return Math.abs(position.x) <= MAX_LONGITUDE && Math.abs(position.y) <= MAX_LATITUDE;
    }

    /**
     * @param geometry a geometry from a text format
     * @return whether it has a form that GeoJSON allows
     */
    static boolean isWellFormed(Geometry geometry) {
        return Arrays.stream(geometry.getCoordinates()).allMatch(GeoJson::isInRange) && hasForm(geometry);
    }

    private static boolean hasForm(Geometry geometry) {
        return switch (geometry) {
        case Point point                   -> !point.isEmpty();
        case Polygon polygon               -> polygon.isEmpty() ? polygon.getNumInteriorRing() == 0 : hasRings(polygon);
        case GeometryCollection collection -> membersOf(collection)
                .allMatch(member -> hasForm(member) && (isMixedCollection(collection) || !member.isEmpty()));
        default                            -> true;
        };
    }

    private static boolean hasRings(Polygon polygon) {
        return ringsOf(polygon).allMatch(ring -> ring.getNumPoints() >= MIN_RING_POSITIONS);
    }

    static boolean isMixedCollection(Geometry geometry) {
        return Geometry.TYPENAME_GEOMETRYCOLLECTION.equals(geometry.getGeometryType());
    }

    private static int memberCount(Geometry geometry) {
        if (!(geometry instanceof GeometryCollection collection)) {
            return 0;
        }
        return collection.getNumGeometries() + membersOf(collection).mapToInt(GeoJson::memberCount).sum();
    }

    private Geometry geometry(Value value, int depth) {
        if (depth > MAX_NESTING_DEPTH) {
            problem = Value.error(ERROR_NESTING_TOO_DEEP.formatted(MAX_NESTING_DEPTH));
            return null;
        }
        if (!(value instanceof ObjectValue geometry) || !hasReadableMembers(geometry)
                || !(geometry.get(TYPE) instanceof TextValue(var type))) {
            return null;
        }
        val content = "GeometryCollection".equals(type) ? GEOMETRIES : COORDINATES;
        if (!(geometry.get(content) instanceof ArrayValue parts)) {
            return null;
        }
        return switch (type) {
        case "Point"              -> point(parts);
        case "LineString"         -> line(parts);
        case "Polygon"            -> parts.isEmpty() ? FACTORY.createPolygon() : polygon(parts);
        case "MultiPoint"         -> collection(parts, this::point, Point[]::new, FACTORY::createMultiPoint);
        case "MultiLineString"    ->
            collection(parts, this::nonemptyLine, LineString[]::new, FACTORY::createMultiLineString);
        case "MultiPolygon"       -> collection(parts, this::polygon, Polygon[]::new, FACTORY::createMultiPolygon);
        case "GeometryCollection" -> collection(parts, member -> geometry(member, depth + 1), Geometry[]::new,
                FACTORY::createGeometryCollection);
        default                   -> null;
        };
    }

    /**
     * A reference system must be WGS 84 with the longitude first. The members that
     * are not read must not hide an error.
     */
    private boolean hasReadableMembers(ObjectValue geometry) {
        val crs = geometry.get(CRS);
        if (crs != null && !(crs instanceof NullValue) && !isWgs84(crs)) {
            problem = Value.error(ERROR_UNSUPPORTED_REFERENCE_SYSTEM);
            return false;
        }
        return geometry.entrySet().stream().allMatch(member -> GEOMETRY_MEMBERS.contains(member.getKey())
                || ValueJsonMarshaller.isJsonCompatible(member.getValue()));
    }

    private static boolean isWgs84(Value crs) {
        return crs instanceof ObjectValue named && Value.of("name").equals(named.get(TYPE))
                && named.get("properties") instanceof ObjectValue properties
                && properties.get("name") instanceof TextValue(var name) && REFERENCE_SYSTEMS.contains(name);
    }

    private <T> Geometry collection(ArrayValue parts, Function<Value, T> read, IntFunction<T[]> array,
            Function<T[], Geometry> collect) {
        members += parts.size();
        if (members > MAX_GEOMETRY_COUNT) {
            problem = tooComplex();
            return null;
        }
        val all = all(parts, read, array);
        return all == null ? null : collect.apply(all);
    }

    private static <T> T[] all(List<Value> parts, Function<Value, T> read, IntFunction<T[]> array) {
        val all = array.apply(parts.size());
        for (int i = 0; i < all.length; i++) {
            all[i] = read.apply(parts.get(i));
            if (all[i] == null) {
                return null;
            }
        }
        return all;
    }

    private Point point(Value ordinates) {
        val position = position(ordinates);
        return position == null ? null : FACTORY.createPoint(position);
    }

    private LineString line(Value value) {
        val positions = positions(value);
        return positions == null || positions.length == 1 ? null : FACTORY.createLineString(positions);
    }

    private LineString nonemptyLine(Value value) {
        val line = line(value);
        return line == null || line.isEmpty() ? null : line;
    }

    private Polygon polygon(Value value) {
        if (!(value instanceof ArrayValue parts) || parts.isEmpty()) {
            return null;
        }
        val rings = all(parts, this::ring, LinearRing[]::new);
        return rings == null ? null : FACTORY.createPolygon(rings[0], Arrays.copyOfRange(rings, 1, rings.length));
    }

    private LinearRing ring(Value value) {
        val positions = positions(value);
        if (positions == null || positions.length < MIN_RING_POSITIONS
                || !positions[0].equals2D(positions[positions.length - 1])) {
            return null;
        }
        return FACTORY.createLinearRing(positions);
    }

    private Coordinate[] positions(Value value) {
        return value instanceof ArrayValue parts ? all(parts, this::position, Coordinate[]::new) : null;
    }

    private Coordinate position(Value value) {
        vertices++;
        if (vertices > MAX_GEOMETRY_VERTICES) {
            problem = tooComplex();
            return null;
        }
        if (!(value instanceof ArrayValue ordinates) || ordinates.size() < 2
                || !ordinates.stream().allMatch(NumberValue.class::isInstance)) {
            return null;
        }
        return positionInRange(new Coordinate(ordinate(ordinates.get(0)), ordinate(ordinates.get(1))));
    }

    private static double ordinate(Value number) {
        return ((NumberValue) number).value().doubleValue();
    }

    private static Value written(Geometry geometry) {
        if (isMixedCollection(geometry)) {
            return geoJson("GeometryCollection", GEOMETRIES, array(membersOf(geometry).map(GeoJson::written)));
        }
        return geoJson(kindOf(geometry), COORDINATES, coordinates(geometry));
    }

    private static String kindOf(Geometry geometry) {
        return switch (geometry) {
        case Point ignored           -> "Point";
        case LineString ignored      -> "LineString";
        case Polygon ignored         -> "Polygon";
        case MultiPoint ignored      -> "MultiPoint";
        case MultiLineString ignored -> "MultiLineString";
        default                      -> "MultiPolygon";
        };
    }

    private static Value coordinates(Geometry geometry) {
        return switch (geometry) {
        case Point point                   -> position(point.getCoordinate());
        case Polygon polygon               -> array(ringsOf(polygon).map(GeoJson::coordinates));
        case GeometryCollection collection -> array(membersOf(collection).map(GeoJson::coordinates));
        default                            -> array(Arrays.stream(geometry.getCoordinates()).map(GeoJson::position));
        };
    }

    private static Value geoJson(String type, String content, Value parts) {
        return ObjectValue.builder().put(TYPE, Value.of(type)).put(content, parts).build();
    }

    private static Value array(Stream<Value> elements) {
        return Value.ofArray(elements.toArray(Value[]::new));
    }

    private static Stream<LinearRing> ringsOf(Polygon polygon) {
        if (polygon.isEmpty()) {
            return Stream.empty();
        }
        return Stream.concat(Stream.of(polygon.getExteriorRing()),
                IntStream.range(0, polygon.getNumInteriorRing()).mapToObj(polygon::getInteriorRingN));
    }

    private static Value position(Coordinate coordinate) {
        val position = rounded(coordinate);
        return Value.ofArray(Value.of(position.x), Value.of(position.y));
    }

    private static Coordinate rounded(Coordinate position) {
        return new Coordinate(rounded(position.x, MAX_LONGITUDE), rounded(position.y, MAX_LATITUDE));
    }

    /**
     * An ordinate with eight decimals. What rounding put out of range is put back.
     */
    private static double rounded(double ordinate, double limit) {
        val inRange = Math.abs(ordinate) <= limit + ROUNDING ? Math.clamp(ordinate, -limit, limit) : ordinate;
        return Math.floor(inRange * PRECISION + 0.5) / PRECISION + 0.0;
    }
}
