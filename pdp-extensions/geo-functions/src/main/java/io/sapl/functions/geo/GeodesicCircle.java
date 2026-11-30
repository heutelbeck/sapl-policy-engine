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
import lombok.experimental.UtilityClass;
import lombok.val;
import net.sf.geographiclib.Geodesic;
import net.sf.geographiclib.GeodesicMask;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;

/**
 * Circles with a radius in meters as polygons.
 */
@UtilityClass
public class GeodesicCircle {

    static final String ERROR_CENTER_OUT_OF_RANGE = "The center of a circle must be a longitude and a latitude.";
    static final String ERROR_NOT_AN_AREA         = "A circle must not cross the antimeridian or hold a pole.";
    static final String ERROR_RADIUS_OUT_OF_RANGE = "The radius of a circle must be greater than 0 and at most %s meters.";

    static final int MAX_RADIUS = 1_000_000;

    private static final int CORNERS      = 128;
    private static final int QUARTER_TURN = 90; // No circle without a pole spans as much on a side of its center.

    private static final GeometryFactory FACTORY = new GeometryFactory();

    /**
     * The corners lie on the circle, so that the polygon is inside of it.
     *
     * @param longitude the longitude of the center
     * @param latitude the latitude of the center
     * @param radius the radius in meters
     * @return the polygon in GeoJSON, or an error
     */
    public static Value polygon(double longitude, double latitude, double radius) {
        if (!GeoJson.isInRange(new Coordinate(longitude, latitude))) {
            return Value.error(ERROR_CENTER_OUT_OF_RANGE);
        }
        if (!(radius > 0 && radius <= MAX_RADIUS)) {
            return Value.error(ERROR_RADIUS_OUT_OF_RANGE.formatted(MAX_RADIUS));
        }
        val corners = new Coordinate[CORNERS + 1];
        for (var i = 0; i < CORNERS; i++) {
            val corner = Geodesic.WGS84.Direct(latitude, longitude, i * -360.0 / CORNERS, radius,
                    GeodesicMask.LATITUDE | GeodesicMask.LONGITUDE);
            if (Math.abs(corner.lon2 - longitude) >= QUARTER_TURN) {
                return Value.error(ERROR_NOT_AN_AREA);
            }
            corners[i] = new Coordinate(corner.lon2, corner.lat2);
        }
        corners[CORNERS] = corners[0];
        return GeoJson.write(FACTORY.createPolygon(corners));
    }
}
