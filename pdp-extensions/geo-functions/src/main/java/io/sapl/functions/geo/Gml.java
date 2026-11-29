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
import java.util.Objects;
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

    private static final Set<String> BOUNDS     = Set.of("Box", "Envelope", "EnvelopeWithTimePeriod", "Null", "null");
    private static final Set<String> COLLECTION = Set.of("FeatureCollection");
    private static final Set<String> CURVES     = Set.of("LineString", "Curve");
    private static final Set<String> GEOMETRIES = Set.of("Point", "LineString", "LinearRing", "Polygon", "Curve",
            "Surface", "PolyhedralSurface", "MultiPoint", "MultiLineString", "MultiPolygon", "MultiCurve",
            "MultiSurface", "MultiGeometry");
    private static final Set<String> MEMBER     = Set.of("pointMember", "lineStringMember", "polygonMember",
            "curveMember", "surfaceMember", "geometryMember");
    private static final Set<String> MEMBERS    = Set.of("pointMembers", "curveMembers", "surfaceMembers",
            "geometryMembers");
    private static final Set<String> METADATA   = Set.of("metaDataProperty", "description", "descriptionReference",
            "identifier", "name");
    private static final Set<String> NAMESPACES = Set.of("http://www.opengis.net/gml",
            "http://www.opengis.net/gml/3.2");
    private static final Set<String> POSITIONS  = Set.of("coord", "coordinates", "lowerCorner", "pos", "posList",
            "upperCorner");
    private static final Set<String> SURFACES   = Set.of("Polygon", "Surface", "PolyhedralSurface");

    private static final Pattern REFERENCE = Pattern.compile(".+(?:Members?|Property)");

    private final List<Geometry> geometries = new ArrayList<>();
    private final boolean        swapAxes;

    private boolean         isWithoutNamespace;
    private ReferenceSystem system = ReferenceSystem.GEOGRAPHIC;
    private String          systemName;

    private Gml(boolean swapAxes) {
        super(Value.error(ERROR_FAILED_TO_PARSE_GML));
        this.swapAxes = swapAxes;
    }

    /**
     * What a geometry takes over from the elements around it.
     */
    private record Context(String systemName, String dimension) {

        Context in(XmlElement element) {
            val ownSystem    = element.attribute("srsName");
            val ownDimension = element
                    .attribute(element.attribute("srsDimension") == null ? "dimension" : "srsDimension");
            return new Context(ownSystem == null ? systemName : ownSystem,
                    ownDimension == null ? dimension : ownDimension);
        }
    }

    /**
     * @param document a GML document
     * @param swapAxes whether the first two ordinates are in the other order than
     * the reference system says
     * @return its geometry or the collection of its geometries, or an error
     */
    static ParsedGeometry read(String document, boolean swapAxes) {
        return new Gml(swapAxes).read(document, Value.error(ERROR_NO_GEOMETRIES_IN_GML));
    }

    @Override
    List<Geometry> geometriesOf(XmlElement root) {
        isWithoutNamespace = root.namespace().isEmpty() && GEOMETRIES.contains(root.name());
        return isRead(root, new Context(null, null), false) ? geometries : null;
    }

    private boolean isRead(XmlElement element, Context outer, boolean isInObject) {
        val context = inBounds(element, outer);
        if (isOneOf(GEOMETRIES, element)) {
            val geometry = isInObject ? null : geometry(element, context, 0);
            return geometry != null && geometries.add(geometry);
        }
        if (isOneOf(POSITIONS, element) || isInGml(element) && isReferenceToGeometry(element)) {
            return false;
        }
        val isObject = isInObject || isInGml(element) && Character.isUpperCase(element.name().charAt(0))
                && !COLLECTION.contains(element.name());
        return element.children().stream().filter(child -> !isBounds(element, child))
                .allMatch(child -> isRead(child, context, isObject));
    }

    /**
     * The reference system of the bounds of a feature holds for its geometries.
     */
    private Context inBounds(XmlElement element, Context outer) {
        var context = outer;
        for (val child : element.children()) {
            for (val bounds : child.children()) {
                if (isBounds(child, bounds)) {
                    context = context.in(bounds);
                }
            }
        }
        return context;
    }

    private boolean isBounds(XmlElement parent, XmlElement element) {
        return "boundedBy".equals(parent.name()) && isOneOf(BOUNDS, element);
    }

    private static boolean isReferenceToGeometry(XmlElement element) {
        return element.isReference() && REFERENCE.matcher(element.name()).matches()
                && !METADATA.contains(element.name());
    }

    private boolean isOneOf(Set<String> names, XmlElement element) {
        return names.contains(element.name()) && isInGml(element) && !element.isReference();
    }

    private boolean isInGml(XmlElement element) {
        return NAMESPACES.contains(element.namespace()) || isWithoutNamespace && element.namespace().isEmpty();
    }

    private Geometry geometry(XmlElement element, Context outer, int depth) {
        val context = outer.in(element);
        return switch (element.name()) {
        case "Point"                         -> point(positions(element, context));
        case "LineString", "Curve"           -> line(curve(element, context));
        case "LinearRing"                    -> lineOf(ring(positions(element, context)));
        case "Polygon"                       -> polygon(element, context);
        case "Surface", "PolyhedralSurface"  -> surface(element, context, depth);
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
     * A surface of several patches is no polygon, its multi surface is a collection.
     */
    private Geometry multiSurface(XmlElement element, Context context, int depth) {
        val members = members(element, context, depth);
        if (areAll(Geometry.TYPENAME_POLYGON, members)) {
            return multiPolygon(members);
        }
        val areSurfaces = content(element).stream().flatMap(property -> content(property).stream())
                .allMatch(part -> SURFACES.contains(part.name()));
        return areSurfaces ? collection(members) : null;
    }

    private List<Geometry> members(XmlElement element, Context context, int depth) {
        val members = new ArrayList<Geometry>();
        for (val property : content(element)) {
            val parts = content(property);
            if (parts.isEmpty() || !isOneOf(MEMBERS, property) && (!isOneOf(MEMBER, property) || parts.size() > 1)) {
                return List.of();
            }
            for (val part : parts) {
                val member = isOneOf(GEOMETRIES, part) && isWithinDepth(depth) ? geometry(part, context, depth + 1)
                        : null;
                if (member == null) {
                    return List.of();
                }
                members.add(member);
            }
        }
        return members;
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
        val context = outer.in(element);
        if (isOneOf(Set.of("LinearRing"), element)) {
            return ring(positions(element, context));
        }
        if (!isOneOf(Set.of("Ring"), element)) {
            return null;
        }
        val curves = all(content(element), member -> {
            val curve = isOneOf(Set.of("curveMember"), member) ? only(content(member)) : null;
            return curve != null && isOneOf(CURVES, curve) ? curve(curve, context.in(curve)) : null;
        }, Coordinate[][]::new);
        return ring(joined(curves));
    }

    /**
     * Patches share edges, which the members of a multi polygon must not.
     */
    private Geometry surface(XmlElement element, Context context, int depth) {
        val patches = only(content(element));
        if (patches == null || !isOneOf(Set.of("patches"), patches)) {
            return null;
        }
        val parts = content(patches);
        if (parts.size() > 1 && !isWithinDepth(depth)) {
            return null;
        }
        val polygons = all(parts,
                patch -> isOneOf(Set.of("PolygonPatch"), patch) && isInterpolated(patch, "planar")
                        ? polygon(patch, context)
                        : null,
                Geometry[]::new);
        return polygons == null || polygons.length == 0 ? null : oneOrCollection(polygons);
    }

    private static Geometry oneOrCollection(Geometry[] polygons) {
        return polygons.length == 1 ? polygons[0] : collection(List.of(polygons));
    }

    private Coordinate[] curve(XmlElement element, Context context) {
        if ("LineString".equals(element.name())) {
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
        val context = outer.in(first);
        return switch (first.name()) {
        case "coordinates"  -> content.size() == 1 && isText(first) ? tuples(first, context) : null;
        case "posList"      -> content.size() == 1 && isText(first) ? positionList(first, context) : null;
        case "pos", "coord" -> all(content,
                part -> first.name().equals(part.name()) ? position(part, outer.in(part)) : null, Coordinate[]::new);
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
        val size    = context.dimension() == null ? 2 : dimension(context);
        val count   = list.attribute("count");
        if (numbers == null || size == 0 || numbers.length % size != 0
                || count != null && !count.trim().equals(Integer.toString(numbers.length / size))) {
            return null;
        }
        return all(IntStream.range(0, numbers.length / size).boxed().toList(),
                i -> position(Arrays.copyOfRange(numbers, i * size, (i + 1) * size), context), Coordinate[]::new);
    }

    private Coordinate position(double[] ordinates, Context context) {
        if (ordinates == null || context.dimension() != null && ordinates.length != dimension(context)) {
            return null;
        }
        if (!Objects.equals(systemName, context.systemName())) {
            systemName = context.systemName();
            system     = ReferenceSystem.named(systemName);
        }
        return position(ordinates, system, system != null && system.isNorthFirst() != swapAxes);
    }

    private static int dimension(Context context) {
        return switch (context.dimension().trim()) {
        case "2" -> 2;
        case "3" -> 3;
        default  -> 0;
        };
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
