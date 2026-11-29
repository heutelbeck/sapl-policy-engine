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

import lombok.val;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.proj4j.ProjCoordinate;
import org.locationtech.proj4j.datum.Ellipsoid;
import org.locationtech.proj4j.proj.ExtendedTransverseMercatorProjection;
import org.locationtech.proj4j.proj.MercatorProjection;
import org.locationtech.proj4j.proj.Projection;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A coordinate reference system from which positions are converted to WGS 84.
 * ETRS89 is taken as WGS 84, which is off by less than a meter.
 *
 * @param projection what is undone, {@code null} for longitude and latitude
 * @param minimum the smallest first and second ordinate, east first
 * @param maximum the largest first and second ordinate, east first
 * @param isNorthFirst whether positions are written with the latitude first
 * @param dimension how many ordinates positions have, the third is a height
 * @param isOrderStated whether the name says which axis is first
 */
record ReferenceSystem(
        Projection projection,
        Coordinate minimum,
        Coordinate maximum,
        boolean isNorthFirst,
        int dimension,
        boolean isOrderStated) {

    static final int MAX_NAME_LENGTH = 200;

    private static final Set<String> CRS84 = Set.of("crs:84", "ogc:crs84", "urn:ogc:def:crs:crs::84",
            "urn:ogc:def:crs:crs:1.3:84", "urn:ogc:def:crs:ogc::crs84", "urn:ogc:def:crs:ogc:1.3:crs84",
            "urn:ogc:def:crs:ogc:2:84", "http://www.opengis.net/def/crs/ogc/0/crs84",
            "http://www.opengis.net/def/crs/ogc/1.3/crs84");

    // The names of the surveying authorities of Germany.
    private static final Map<String, Integer> ADV = Map.of("urn:adv:crs:etrs89_utm31", 25831,
            "urn:adv:crs:etrs89_utm32", 25832, "urn:adv:crs:etrs89_utm33", 25833);

    private static final Pattern COMPOUND_ADV = Pattern.compile("(urn:adv:crs:[^*]*+)\\*.*+");
    private static final Pattern COMPOUND_EPSG = Pattern.compile("(epsg:[^+]*+)\\+.*+");
    private static final Pattern COMPOUND_URI = Pattern
            .compile("http://www\\.opengis\\.net/def/crs-compound\\?1=([^&]*+)&2=.*+");
    private static final Pattern COMPOUND_URN = Pattern.compile("urn:ogc:def:crs,crs:([^,]*+),crs:.*+");

    // These names do not state an order.
    private static final Pattern EAST_FIRST = Pattern
            .compile("(?:epsg:|http://www\\.opengis\\.net/gml/srs/epsg\\.xml#)([1-9][0-9]{3,4})");
    private static final Pattern NORTH_FIRST = Pattern.compile(
            "(?:urn:(?:x-)?ogc:def:crs:epsg:(?:[0-9.]*:)?|http://www\\.opengis\\.net/def/crs/epsg/[0-9.]+/)([1-9][0-9]{3,4})");

    private static final int ETRS89 = 4258;
    private static final int ETRS89_3D = 4937;
    private static final int ETRS89_UTM = 25800;
    private static final int ETRS89_UTM_FIRST_ZONE = 28;
    private static final int ETRS89_UTM_LAST_ZONE = 38;
    private static final int WGS84 = 4326;
    private static final int WGS84_3D = 4979;
    private static final int WGS84_UTM_NORTH = 32600;
    private static final int WGS84_UTM_SOUTH = 32700;
    private static final int WGS84_UTM_LAST_ZONE = 60;
    private static final int WGS84_WEB_MERCATOR = 3857;

    private static final double UTM_EASTING = 500_000.0;
    private static final double UTM_NORTHING_SOUTH = 10_000_000.0;
    private static final double UTM_SCALE = 0.9996;
    private static final double WEB_MERCATOR_EXTENT = 20_037_508.342_789_244;
    private static final double WEB_MERCATOR_RADIUS = 6_378_137.0;

    /**
     * Longitude and latitude on WGS 84.
     */
    static final ReferenceSystem GEOGRAPHIC = geographic(false);

    /**
     * @param name the name of a reference system
     * @return the reference system, or {@code null} if it is not supported
     */
    static ReferenceSystem named(String name) {
        if (name.length() > MAX_NAME_LENGTH) {
            return null;
        }
        val lowerCase  = name.trim().toLowerCase(Locale.ROOT);
        val unified    = lowerCase.startsWith("https:") ? "http:" + lowerCase.substring("https:".length()) : lowerCase;
        val horizontal = horizontalPartOf(unified);
        return horizontal == null ? simple(unified) : withHeight(simple(horizontal));
    }

    /**
     * @return the name of the horizontal part of a reference system that has
     * heights as another part, or {@code null} if it has no such parts
     */
    private static String horizontalPartOf(String name) {
        val urn = COMPOUND_URN.matcher(name);
        if (urn.matches()) {
            return "urn:ogc:def:crs:" + urn.group(1);
        }
        return Stream.of(COMPOUND_ADV, COMPOUND_EPSG, COMPOUND_URI).map(pattern -> pattern.matcher(name))
                .filter(Matcher::matches).map(matcher -> matcher.group(1)).findFirst().orElse(null);
    }

    private static ReferenceSystem withHeight(ReferenceSystem system) {
        return system == null ? null
                : new ReferenceSystem(system.projection, system.minimum, system.maximum, system.isNorthFirst, 3,
                        system.isOrderStated);
    }

    /**
     * The east of projected systems is first whatever the name.
     */
    private static ReferenceSystem withoutOrder(ReferenceSystem system) {
        return system == null || system.projection != null ? system
                : new ReferenceSystem(null, system.minimum, system.maximum, false, system.dimension, false);
    }

    private static ReferenceSystem simple(String name) {
        if (CRS84.contains(name)) {
            return GEOGRAPHIC;
        }
        if (ADV.containsKey(name)) {
            return ofCode(ADV.get(name), false);
        }
        val eastFirst = EAST_FIRST.matcher(name);
        if (eastFirst.matches()) {
            return withoutOrder(ofCode(Integer.parseInt(eastFirst.group(1)), false));
        }
        val northFirst = NORTH_FIRST.matcher(name);
        return northFirst.matches() ? ofCode(Integer.parseInt(northFirst.group(1)), true) : null;
    }

    private static ReferenceSystem ofCode(int code, boolean isNorthFirst) {
        if (code == WGS84 || code == ETRS89) {
            return geographic(isNorthFirst);
        }
        if (code == WGS84_3D || code == ETRS89_3D) {
            return withHeight(geographic(isNorthFirst));
        }
        if (code == WGS84_WEB_MERCATOR) {
            return webMercator();
        }
        if (code >= ETRS89_UTM + ETRS89_UTM_FIRST_ZONE && code <= ETRS89_UTM + ETRS89_UTM_LAST_ZONE) {
            return utm(Ellipsoid.GRS80, code - ETRS89_UTM, 0.0);
        }
        if (code > WGS84_UTM_NORTH && code <= WGS84_UTM_NORTH + WGS84_UTM_LAST_ZONE) {
            return utm(Ellipsoid.WGS84, code - WGS84_UTM_NORTH, 0.0);
        }
        if (code > WGS84_UTM_SOUTH && code <= WGS84_UTM_SOUTH + WGS84_UTM_LAST_ZONE) {
            return utm(Ellipsoid.WGS84, code - WGS84_UTM_SOUTH, UTM_NORTHING_SOUTH);
        }
        return null;
    }

    private static ReferenceSystem geographic(boolean isNorthFirst) {
        val limit = new Coordinate(GeoJson.MAX_LONGITUDE, GeoJson.MAX_LATITUDE);
        return new ReferenceSystem(null, new Coordinate(-limit.x, -limit.y), limit, isNorthFirst, 2, true);
    }

    private static ReferenceSystem webMercator() {
        val projection = new MercatorProjection();
        projection.setEllipsoid(new Ellipsoid("", WEB_MERCATOR_RADIUS, WEB_MERCATOR_RADIUS, 0.0, ""));
        projection.initialize();
        return new ReferenceSystem(projection, new Coordinate(-WEB_MERCATOR_EXTENT, -WEB_MERCATOR_EXTENT),
                new Coordinate(WEB_MERCATOR_EXTENT, WEB_MERCATOR_EXTENT), false, 2, true);
    }

    private static ReferenceSystem utm(Ellipsoid ellipsoid, int zone, double northing) {
        val centralMeridian = Math.toRadians(zone * 6.0 - 183.0);
        return new ReferenceSystem(
                new ExtendedTransverseMercatorProjection(ellipsoid, centralMeridian, 0.0, UTM_SCALE, UTM_EASTING,
                        northing),
                new Coordinate(0.0, 0.0), new Coordinate(2 * UTM_EASTING, UTM_NORTHING_SOUTH), false, 2, true);
    }

    /**
     * @param position a position in this reference system, east first
     * @return its longitude and latitude, or {@code null} if it is out of range
     */
    Coordinate toWgs84(Coordinate position) {
        if (!(position.x >= minimum.x && position.x <= maximum.x && position.y >= minimum.y
                && position.y <= maximum.y)) {
            return null;
        }
        if (projection == null) {
            return position;
        }
        val converted  = projection.inverseProject(new ProjCoordinate(position.x, position.y), new ProjCoordinate());
        val geographic = new Coordinate(converted.x, converted.y);
        return GeoJson.isInRange(geographic) ? geographic : null;
    }
}
