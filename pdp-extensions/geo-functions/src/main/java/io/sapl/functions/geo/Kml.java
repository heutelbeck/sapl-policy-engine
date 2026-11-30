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

import io.sapl.functions.geo.GeoJson.ParsedGeometry;
import io.sapl.api.model.Value;
import lombok.val;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LinearRing;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reads the geometries of the placemarks of a KML document. Nothing is lost: a
 * geometry that cannot be read or that stands elsewhere is an error.
 */
final class Kml extends MarkupReader {

    static final String ERROR_FAILED_TO_PARSE_KML  = "Failed to parse KML.";
    static final String ERROR_NO_GEOMETRIES_IN_KML = "No geometries in KML.";

    private static final String LINEAR_RING    = "LinearRing";
    private static final String MULTI_GEOMETRY = "MultiGeometry";
    private static final String PLACEMARK      = "Placemark";

    private static final Set<String> CONTAINERS = Set.of("kml", "Document", "Folder");
    private static final Set<String> GEOMETRIES = Set.of("Point", "LineString", LINEAR_RING, "Polygon", MULTI_GEOMETRY);
    private static final Set<String> NAMESPACES = Set.of("", "http://www.opengis.net/kml/2.1",
            "http://www.opengis.net/kml/2.2", "http://www.opengis.net/kml/2.3", "https://www.opengis.net/kml/2.1",
            "https://www.opengis.net/kml/2.2", "https://www.opengis.net/kml/2.3", "http://earth.google.com/kml/2.0",
            "http://earth.google.com/kml/2.1", "http://earth.google.com/kml/2.2", "http://www.google.com/kml/ext/2.2");
    private static final Set<String> STYLES     = Set.of("extrude", "tessellate", "altitudeMode", "altitudeOffset",
            "drawOrder");
    private static final Set<String> UNREADABLE = Set.of("Model", "Track", "MultiTrack", "NetworkLink", "coord",
            "coordinates", PLACEMARK);

    private final List<Geometry> found = new ArrayList<>();

    private boolean hasVacant;

    private Kml() {
        super(Value.error(ERROR_FAILED_TO_PARSE_KML));
    }

    /**
     * @param document a KML document
     * @return its geometry or the collection of its geometries, or an error
     */
    static ParsedGeometry read(String document) {
        return new Kml().read(document, Value.error(ERROR_NO_GEOMETRIES_IN_KML));
    }

    @Override
    List<Geometry> geometriesOf(XmlElement root) {
        if (isOneOf(GEOMETRIES, root)) {
            val geometry = geometry(root, 0);
            return geometry == null ? null : List.of(geometry);
        }
        return isRead(root) && (!found.isEmpty() || !hasVacant) ? found : null;
    }

    private boolean isRead(XmlElement element) {
        if (isOneOf(CONTAINERS, element)) {
            for (val child : element.children()) {
                if (!isRead(child)) {
                    return false;
                }
            }
            return true;
        }
        return isPlacemark(element) ? isPlacemarkRead(element) : !holdsGeometry(element);
    }

    private static boolean isPlacemark(XmlElement element) {
        return isOneOf(Set.of(PLACEMARK), element);
    }

    private boolean isPlacemarkRead(XmlElement placemark) {
        val parts = new ArrayList<Geometry>();
        for (val child : placemark.children()) {
            if (isOneOf(GEOMETRIES, child) && isVacant(child)) {
                hasVacant = true;
            } else if (isOneOf(GEOMETRIES, child)) {
                val geometry = geometry(child, 0);
                if (geometry == null) {
                    return false;
                }
                parts.add(geometry);
            } else if (holdsGeometry(child)) {
                return false;
            }
        }
        if (!parts.isEmpty()) {
            found.add(oneOrCollection(parts));
        }
        return true;
    }

    /**
     * @return whether an element is, or holds, positions or what could be meant as a
     * geometry, whatever its namespace
     */
    private static boolean holdsGeometry(XmlElement element) {
        if (GEOMETRIES.contains(element.name()) || UNREADABLE.contains(element.name())) {
            return true;
        }
        for (val child : element.children()) {
            if (holdsGeometry(child)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return whether an element holds no positions and nothing that could be meant
     * as such
     */
    private static boolean isVacant(XmlElement element) {
        if (!element.isBlank()) {
            return false;
        }
        for (val part : content(element)) {
            if (!isVacant(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isOneOf(Set<String> names, XmlElement element) {
        return names.contains(element.name()) && NAMESPACES.contains(element.namespace());
    }

    private Geometry geometry(XmlElement element, int depth) {
        return switch (element.name()) {
        case "Point"      -> point(positions(element));
        case "LineString" -> line(positions(element));
        case LINEAR_RING  -> lineOf(ring(positions(element)));
        case "Polygon"    -> polygon(element);
        default           -> multiGeometry(element, depth);
        };
    }

    private Geometry polygon(XmlElement element) {
        val shells = new ArrayList<LinearRing>();
        val holes  = new ArrayList<LinearRing>();
        for (val child : content(element)) {
            val rings = switch (child.name()) {
            case "outerBoundaryIs" -> shells;
            case "innerBoundaryIs" -> holes;
            default                -> null;
            };
            if (rings == null || !addRings(child, rings)) {
                return null;
            }
        }
        return polygon(shells, holes);
    }

    private boolean addRings(XmlElement boundary, List<LinearRing> rings) {
        for (val child : boundary.children()) {
            val ring = isOneOf(Set.of(LINEAR_RING), child) ? ring(positions(child)) : null;
            if (ring == null) {
                return false;
            }
            rings.add(ring);
        }
        return !boundary.children().isEmpty();
    }

    /**
     * A multi geometry of one kind is the multi geometry of that kind, or a
     * collection of polygons that are no valid multi polygon.
     */
    private Geometry multiGeometry(XmlElement element, int depth) {
        val members = new ArrayList<Geometry>();
        for (val child : content(element)) {
            if (isOneOf(GEOMETRIES, child) && isVacant(child)) {
                continue;
            }
            val member = isOneOf(GEOMETRIES, child) && isWithinDepth(depth) ? geometry(child, depth + 1) : null;
            if (member == null) {
                return null;
            }
            members.add(member);
        }
        val kinds = members.stream().map(Geometry::getGeometryType).distinct().toList();
        if (kinds.size() != 1) {
            return collection(members);
        }
        return switch (kinds.getFirst()) {
        case Geometry.TYPENAME_POINT      -> multiPoint(members);
        case Geometry.TYPENAME_LINESTRING -> multiLine(members);
        case Geometry.TYPENAME_POLYGON    -> areaOrCollection(members);
        default                           -> collection(members);
        };
    }

    private Coordinate[] positions(XmlElement element) {
        val content = content(element);
        if (content.size() != 1 || !isOneOf(Set.of("coordinates"), content.getFirst())
                || !content.getFirst().children().isEmpty()) {
            return null;
        }
        val text = Ordinates.withoutWhitespaceAroundCommas(content.getFirst().text());
        return all(List.of(Ordinates.words(text)), this::position, Coordinate[]::new);
    }

    private Coordinate position(String tuple) {
        return position(Ordinates.numbers(tuple.split(",", -1)), ReferenceSystem.GEOGRAPHIC, null);
    }

    private static List<XmlElement> content(XmlElement element) {
        return element.children().stream().filter(child -> !isOneOf(STYLES, child)).toList();
    }
}
