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
import org.locationtech.jts.geom.LinearRing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Reads the geometries of a GML 2 or 3 document: its root, or the geometries of
 * its features. Nothing is lost: a geometry that cannot be read is an error.
 */
final class Gml extends MarkupReader {

    static final String ERROR_FAILED_TO_PARSE_GML  = "Failed to parse GML.";
    static final String ERROR_NO_GEOMETRIES_IN_GML = "No geometries in GML.";

    private static final String CURVE              = "Curve";
    private static final String LINEAR_RING        = "LinearRing";
    private static final String LINE_STRING        = "LineString";
    private static final String POLYGON            = "Polygon";
    private static final String POLYHEDRAL_SURFACE = "PolyhedralSurface";
    private static final String SURFACE            = "Surface";

    private static final Set<String> BOUNDS     = Set.of("Box", "Envelope", "EnvelopeWithTimePeriod", "Null", "null");
    private static final Set<String> COLLECTION = Set.of("FeatureCollection");
    private static final Set<String> CURVES     = Set.of(LINE_STRING, CURVE);
    private static final Set<String> GEOMETRIES = Set.of("Point", LINE_STRING, LINEAR_RING, POLYGON, CURVE, SURFACE,
            POLYHEDRAL_SURFACE, "MultiPoint", "MultiLineString", "MultiPolygon", "MultiCurve", "MultiSurface",
            "MultiGeometry");
    private static final Set<String> MEMBER     = Set.of("pointMember", "lineStringMember", "polygonMember",
            "curveMember", "surfaceMember", "geometryMember");
    private static final Set<String> MEMBERS    = Set.of("pointMembers", "curveMembers", "surfaceMembers",
            "geometryMembers");
    private static final Set<String> METADATA   = Set.of("metaDataProperty", "description", "descriptionReference",
            "identifier", "name");
    static final Set<String>         NAMESPACES = Set.of("http://www.opengis.net/gml",
            "http://www.opengis.net/gml/3.2");
    private static final Set<String> OTHERS     = Set.of("Arc", "ArcByBulge", "ArcByCenterPoint", "ArcString",
            "ArcStringByBulge", "BSpline", "Bezier", "Circle", "CircleByCenterPoint", "Clothoid", "CompositeCurve",
            "CompositeSolid", "CompositeSurface", "Cone", "CubicSpline", "Cylinder", "Geodesic", "GeodesicString",
            "GeometricComplex", "Grid", "LineStringSegment", "MultiSolid", "OffsetCurve", "OrientableCurve",
            "OrientableSurface", "PolygonPatch", "Rectangle", "RectifiedGrid", "Ring", "Shell", "Solid", "Sphere",
            "Tin", "Triangle", "TriangulatedSurface");
    private static final Set<String> POSITIONS  = Set.of("coord", "coordinates", "lowerCorner", "pos", "posList",
            "upperCorner");
    private static final Set<String> SURFACES   = Set.of(POLYGON, SURFACE, POLYHEDRAL_SURFACE);

    private static final String ADDITIONAL_OBJECTS  = "additionalObjects";
    private static final int    DIMENSION_INVALID   = -1;
    private static final int    DIMENSION_NOT_KNOWN = 0;
    private static final String WFS                 = "http://www.opengis.net/wfs/2.0";

    private final List<Geometry> found       = new ArrayList<>();
    private final Set<String>    geometryIds = new HashSet<>();
    private final Set<String>    ids         = new HashSet<>();
    private final Boolean        swapAxes;

    private boolean         hasVacant;
    private boolean         isWithoutNamespace;
    private ReferenceSystem system;
    private String          systemName;

    private Gml(Boolean swapAxes) {
        super(Value.error(ERROR_FAILED_TO_PARSE_GML));
        this.swapAxes = swapAxes;
    }

    /**
     * What a geometry takes over from the elements around it.
     */
    private record Context(ReferenceSystem system, String systemName, int dimension) {}

    /**
     * @param document a GML document
     * @param swapAxes whether the first two ordinates are in the other order than
     * the reference system says
     * @return its geometry or the collection of its geometries, or an error
     */
    static ParsedGeometry read(String document, boolean swapAxes) {
        return new Gml(swapAxes).read(document, Value.error(ERROR_NO_GEOMETRIES_IN_GML));
    }

    /**
     * @param document a GML document, whose reference systems state the order of
     * their axes
     * @return its geometry or the collection of its geometries, or an error
     */
    static ParsedGeometry read(String document) {
        return new Gml(null).read(document, Value.error(ERROR_NO_GEOMETRIES_IN_GML));
    }

    @Override
    List<Geometry> geometriesOf(XmlElement root) {
        isWithoutNamespace = root.namespace().isEmpty() && GEOMETRIES.contains(root.name());
        addIds(root);
        val context = new Context(ReferenceSystem.GEOGRAPHIC, null, DIMENSION_NOT_KNOWN);
        return isRead(root, context, false) && (!found.isEmpty() || !hasVacant) ? found : null;
    }

    private void addIds(XmlElement element) {
        if (element.id() != null) {
            ids.add(element.id());
        }
        if (element.id() != null && (isOneOf(GEOMETRIES, element) || isOneOf(OTHERS, element))) {
            geometryIds.add(element.id());
        }
        for (val child : element.children()) {
            addIds(child);
        }
    }

    private boolean isRead(XmlElement element, Context outer, boolean isInObject) {
        val context = inBounds(element, outer);
        if (isOneOf(GEOMETRIES, element)) {
            if (isVacant(element)) {
                hasVacant = true;
                return true;
            }
            val geometry = isInObject ? null : geometry(element, context, 0);
            return geometry != null && found.add(geometry);
        }
        if (POSITIONS.contains(element.name()) || isOneOf(OTHERS, element) || isReferenceToGeometry(element)
                || WFS.equals(element.namespace()) && ADDITIONAL_OBJECTS.equals(element.name())) {
            return false;
        }
        val isObject = isInObject || isInGml(element) && Character.isUpperCase(element.name().charAt(0))
                && !COLLECTION.contains(element.name());
        for (val child : element.children()) {
            if (!isBounds(element, child) && !isRead(child, context, isObject)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return what holds within an element that states a reference system or a
     * dimension
     */
    private Context in(Context outer, XmlElement element) {
        val name   = element.attribute("srsName");
        val stated = element.attribute(element.attribute("srsDimension") == null ? "dimension" : "srsDimension");
        if (name == null && stated == null) {
            return outer;
        }
        val inner     = name == null || name.equals(outer.systemName()) ? outer
                : new Context(systemNamed(name), name, dimensionIn(systemNamed(name), outer.dimension()));
        val dimension = stated == null ? inner.dimension() : dimensionOf(stated);
        return new Context(inner.system(), inner.systemName(), dimension);
    }

    /**
     * The dimension around another reference system must be that of the system.
     */
    private static int dimensionIn(ReferenceSystem system, int outer) {
        return system == null || outer == DIMENSION_NOT_KNOWN || outer == system.dimension() ? outer
                : DIMENSION_INVALID;
    }

    private ReferenceSystem systemNamed(String name) {
        if (!name.equals(systemName)) {
            systemName = name;
            system     = ReferenceSystem.named(name);
        }
        return system;
    }

    private static int dimensionOf(String dimension) {
        if (dimension.length() > ReferenceSystem.MAX_NAME_LENGTH) {
            return DIMENSION_INVALID;
        }
        return switch (dimension.trim()) {
        case "2" -> 2;
        case "3" -> 3;
        default  -> DIMENSION_INVALID;
        };
    }

    /**
     * The reference system of the bounds of a feature holds for its geometries.
     */
    private Context inBounds(XmlElement element, Context outer) {
        val bounds = element.children().stream()
                .flatMap(child -> child.children().stream().filter(part -> isBounds(child, part))).toList();
        return switch (bounds.size()) {
        case 0  -> outer;
        case 1  -> in(outer, bounds.getFirst());
        default -> new Context(null, null, DIMENSION_INVALID);
        };
    }

    private boolean isBounds(XmlElement parent, XmlElement element) {
        return "boundedBy".equals(parent.name()) && isOneOf(BOUNDS, element);
    }

    /**
     * @return whether an element refers to a geometry of the document, or is an
     * element of GML that refers to what is not in the document
     */
    private boolean isReferenceToGeometry(XmlElement element) {
        if (!element.isReference()) {
            return false;
        }
        val id = element.reference().startsWith("#") ? element.reference().substring(1) : null;
        return geometryIds.contains(id) || isInGml(element) && !METADATA.contains(element.name()) && !ids.contains(id);
    }

    /**
     * @return whether an element holds no positions and nothing that could be meant
     * as such
     */
    private boolean isVacant(XmlElement element) {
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

    private boolean isOneOf(Set<String> names, XmlElement element) {
        return names.contains(element.name()) && isInGml(element) && !element.isReference();
    }

    private boolean isInGml(XmlElement element) {
        return NAMESPACES.contains(element.namespace()) || isWithoutNamespace && element.namespace().isEmpty();
    }

    private Geometry geometry(XmlElement element, Context outer, int depth) {
        val context = in(outer, element);
        return switch (element.name()) {
        case "Point"                         -> point(positions(element, context));
        case LINE_STRING, CURVE              -> line(curve(element, context));
        case LINEAR_RING                     -> lineOf(ring(positions(element, context)));
        case POLYGON                         -> polygon(element, context);
        case SURFACE, POLYHEDRAL_SURFACE     -> surface(element, context);
        case "MultiPoint"                    ->
            multi(element, context, depth, Geometry.TYPENAME_POINT, MarkupReader::multiPoint);
        case "MultiLineString", "MultiCurve" ->
            multi(element, context, depth, Geometry.TYPENAME_LINESTRING, MarkupReader::multiLine);
        case "MultiPolygon", "MultiSurface"  -> multiSurface(element, context, depth);
        default                              -> collection(members(element, context, depth));
        };
    }

    private Geometry multi(XmlElement element, Context context, int depth, String kind,
            Function<List<Geometry>, Geometry> collect) {
        val members = members(element, context, depth);
        return areAll(kind, members) ? collect.apply(members) : null;
    }

    private static boolean areAll(String kind, List<Geometry> members) {
        return !members.isEmpty() && members.stream().allMatch(member -> kind.equals(member.getGeometryType()));
    }

    /**
     * A surface can have several polygons.
     */
    private Geometry multiSurface(XmlElement element, Context context, int depth) {
        val members     = members(element, context, depth);
        val areSurfaces = content(element).stream().flatMap(property -> content(property).stream())
                .allMatch(part -> SURFACES.contains(part.name()));
        return members.isEmpty() || !areSurfaces ? null
                : multiPolygon(members.stream().flatMap(GeometryRelations::membersOf).toList());
    }

    private List<Geometry> members(XmlElement element, Context context, int depth) {
        val members = new ArrayList<Geometry>();
        for (val property : content(element)) {
            val parts = content(property);
            if (!holdsMembers(property, parts.size())) {
                return List.of();
            }
            for (val part : parts) {
                val isVacant = isOneOf(GEOMETRIES, part) && isVacant(part);
                val member   = isVacant ? null : member(part, context, depth);
                if (member != null) {
                    members.add(member);
                } else if (!isVacant) {
                    return List.of();
                }
            }
        }
        return members;
    }

    private boolean holdsMembers(XmlElement property, int parts) {
        return parts > 0 && isOneOf(MEMBERS, property) || parts == 1 && isOneOf(MEMBER, property);
    }

    private Geometry member(XmlElement element, Context context, int depth) {
        return isOneOf(GEOMETRIES, element) && isWithinDepth(depth) ? geometry(element, context, depth + 1) : null;
    }

    private Geometry polygon(XmlElement element, Context context) {
        val shells = new ArrayList<LinearRing>();
        val holes  = new ArrayList<LinearRing>();
        for (val boundary : content(element)) {
            val rings = switch (boundary.name()) {
                      case "outerBoundaryIs", "exterior" -> shells;
                      case "innerBoundaryIs", "interior" -> holes;
                      default                            -> null;
                      };
            val part  = only(content(boundary));
            val ring  = rings == null || part == null || !isInGml(boundary) || boundary.isReference() ? null
                    : ringOf(part, context);
            if (ring == null) {
                return null;
            }
            rings.add(ring);
        }
        return polygon(shells, holes);
    }

    private LinearRing ringOf(XmlElement element, Context outer) {
        val context = in(outer, element);
        if (isOneOf(Set.of(LINEAR_RING), element)) {
            return ring(positions(element, context));
        }
        if (!isOneOf(Set.of("Ring"), element)) {
            return null;
        }
        val curves = all(content(element), member -> {
            val curve = isOneOf(Set.of("curveMember"), member) ? only(content(member)) : null;
            return curve != null && isOneOf(CURVES, curve) ? curve(curve, in(context, curve)) : null;
        }, Coordinate[][]::new);
        return ring(joined(curves));
    }

    /**
     * @return the area of the patches
     */
    private Geometry surface(XmlElement element, Context context) {
        val patches = only(content(element));
        if (patches == null || !isOneOf(Set.of("patches"), patches)) {
            return null;
        }
        val polygons = all(content(patches),
                patch -> isOneOf(Set.of("PolygonPatch"), patch) && isInterpolated(patch, "planar")
                        ? polygon(patch, context)
                        : null,
                Geometry[]::new);
        if (polygons == null || polygons.length == 0) {
            return null;
        }
        return polygons.length == 1 ? validated(polygons[0]) : united(List.of(polygons));
    }

    private Coordinate[] curve(XmlElement element, Context context) {
        if (LINE_STRING.equals(element.name())) {
            return positions(element, context);
        }
        val segments = only(content(element));
        if (segments == null || !isOneOf(Set.of("segments"), segments)) {
            return null;
        }
        return joined(all(content(segments),
                segment -> isOneOf(Set.of("LineStringSegment"), segment) && isInterpolated(segment, "linear")
                        ? positions(segment, context)
                        : null,
                Coordinate[][]::new));
    }

    private static boolean isInterpolated(XmlElement element, String interpolation) {
        val own = element.attribute("interpolation");
        return own == null || own.equals(interpolation);
    }

    /**
     * Each curve starts where the one before ends.
     */
    private static Coordinate[] joined(Coordinate[][] curves) {
        if (curves == null) {
            return null;
        }
        val joined = new ArrayList<Coordinate>();
        for (val curve : curves) {
            if (curve.length < 2 || !joined.isEmpty() && !joined.removeLast().equals2D(curve[0])) {
                return null;
            }
            joined.addAll(Arrays.asList(curve));
        }
        return joined.toArray(Coordinate[]::new);
    }

    private Coordinate[] positions(XmlElement element, Context outer) {
        val content = content(element);
        if (content.isEmpty()) {
            return null;
        }
        val first   = content.getFirst();
        val context = in(outer, first);
        return switch (first.name()) {
        case "coordinates"  -> content.size() == 1 && isText(first) ? tuples(first, context) : null;
        case "posList"      -> content.size() == 1 && isText(first) ? positionList(first, context) : null;
        case "pos", "coord" -> all(content,
                part -> first.name().equals(part.name()) ? position(part, in(outer, part)) : null, Coordinate[]::new);
        default             -> null;
        };
    }

    private Coordinate position(XmlElement element, Context context) {
        if ("pos".equals(element.name())) {
            return isText(element) ? position(Ordinates.numbers(Ordinates.words(element.text())), context) : null;
        }
        val ordinates = element.children();
        val names     = ordinates.stream().map(XmlElement::name).toList();
        val isCoord   = isInGml(element) && ordinates.stream().allMatch(this::isText)
                && (List.of("X", "Y").equals(names) || List.of("X", "Y", "Z").equals(names));
        return isCoord
                ? position(Ordinates.numbers(ordinates.stream().map(XmlElement::text).toArray(String[]::new)), context)
                : null;
    }

    /**
     * Tuples whose separators the attributes name, by default commas between
     * ordinates and white space between tuples.
     */
    private Coordinate[] tuples(XmlElement coordinates, Context context) {
        val decimal  = attribute(coordinates, "decimal", ".");
        val ordinate = attribute(coordinates, "cs", ",");
        val tuple    = attribute(coordinates, "ts", " ");
        if (!Stream.of(decimal, ordinate, tuple).allMatch(Gml::isCharacter) || decimal.equals(ordinate)
                || decimal.equals(tuple) || ordinate.equals(tuple)) {
            return null;
        }
        val text  = isWhitespace(tuple) ? String.join(ordinate, separated(coordinates.text(), ordinate))
                : coordinates.text();
        val words = Arrays.stream(separated(text, tuple)).filter(word -> !word.isEmpty()).toList();
        return all(words, word -> {
            val ordinates = Arrays.stream(separated(word, ordinate)).map(number -> number.replace(decimal, "."));
            return position(Ordinates.numbers(ordinates.toArray(String[]::new)), context);
        }, Coordinate[]::new);
    }

    private static String attribute(XmlElement element, String name, String byDefault) {
        val own = element.attribute(name);
        return own == null ? byDefault : own;
    }

    private static boolean isCharacter(String separator) {
        return separator.codePointCount(0, separator.length()) == 1;
    }

    private static boolean isWhitespace(String separator) {
        return separator.trim().isEmpty();
    }

    /**
     * White space of any length separates like a single space.
     */
    private static String[] separated(String text, String separator) {
        return isWhitespace(separator) ? Ordinates.words(text)
                : Arrays.stream(text.split(Pattern.quote(separator), -1)).map(String::trim).toArray(String[]::new);
    }

    private Coordinate[] positionList(XmlElement list, Context context) {
        val numbers = Ordinates.numbers(Ordinates.words(list.text()));
        val size    = context.dimension() == DIMENSION_NOT_KNOWN && context.system() != null
                ? context.system().dimension()
                : Math.max(context.dimension(), 2);
        if (numbers == null || numbers.length % size != 0) {
            return null;
        }
        return all(IntStream.range(0, numbers.length / size).boxed().toList(),
                i -> position(Arrays.copyOfRange(numbers, i * size, (i + 1) * size), context), Coordinate[]::new);
    }

    private Coordinate position(double[] ordinates, Context context) {
        if (ordinates == null
                || context.dimension() != DIMENSION_NOT_KNOWN && ordinates.length != context.dimension()) {
            return null;
        }
        return position(ordinates, context.system(), swapAxes);
    }

    private boolean isText(XmlElement element) {
        return isInGml(element) && element.children().isEmpty() && !element.isReference();
    }

    private static XmlElement only(List<XmlElement> elements) {
        return elements.size() == 1 ? elements.getFirst() : null;
    }

    /**
     * What a geometry is made of. A reference or an element that is not of GML is
     * content that cannot be read.
     */
    private List<XmlElement> content(XmlElement element) {
        return element.children().stream().filter(child -> !METADATA.contains(child.name()) || !isInGml(child))
                .toList();
    }
}
