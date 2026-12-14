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
package io.sapl.compiler.util;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The number of schemas a JSON schema applies within one another, counted
 * through its references. The validator applies them by recursion, so a schema
 * that applies too many of them exhausts the stack. A reference back to a
 * schema that is being applied applies it again for a part of the value, and
 * it counts once. A reference that leads back to it for the same value applies
 * it without end. A reference to a meta-schema is not followed.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SchemaApplicationDepth {

    static final String ERROR_ENDLESS_REFERENCE = "The reference '%s' leads back to its own schema without reading further into the value.";
    static final String ERROR_SCHEMA_TOO_DEEP   = "The schema applies more than %d schemas within one another.";

    /**
     * The most schemas a schema applies within one another, counted through its
     * references. A reference back to a schema that is being applied counts once.
     */
    static final int MAX_SCHEMA_DEPTH = 128;

    private static final String ANCHOR_SEPARATOR       = "#";
    private static final URI    BASE                   = URI.create("mem://inline");
    private static final String CONTENT_SCHEMA         = "contentSchema";
    private static final String DEFS                   = "$defs";
    private static final String DEPENDENCIES           = "dependencies";
    private static final String DEPENDENT_SCHEMAS      = "dependentSchemas";
    private static final String DYNAMIC_REFERENCE      = "$dynamicRef";
    private static final String PREFIX_ITEMS           = "prefixItems";
    private static final String RECURSIVE_REFERENCE    = "$recursiveRef";
    private static final int    RETURNS                = -2;
    private static final int    TOO_DEEP               = -1;
    private static final String UNEVALUATED_ITEMS      = "unevaluatedItems";
    private static final String UNEVALUATED_PROPERTIES = "unevaluatedProperties";

    /** The keywords whose value is a subschema. */
    private static final Set<String> SUBSCHEMA_KEYWORDS = Set.of("additionalItems", "additionalProperties", "contains",
            CONTENT_SCHEMA, "else", "if", "items", "not", "propertyNames", "then", UNEVALUATED_ITEMS,
            UNEVALUATED_PROPERTIES);

    /** The keywords whose value is an array of subschemas. */
    private static final Set<String> SUBSCHEMA_ARRAY_KEYWORDS = Set.of("allOf", "anyOf", "oneOf", PREFIX_ITEMS,
            "items");

    /**
     * The keywords whose value is an object of subschemas, without the
     * definitions, which a schema applies only where a reference names them.
     */
    private static final Set<String> SUBSCHEMA_OBJECT_KEYWORDS = Set.of(DEPENDENCIES, DEPENDENT_SCHEMAS,
            "patternProperties", "properties");

    /** The keywords whose subschemas a schema applies only where a reference names them. */
    private static final Set<String> DEFINITION_KEYWORDS = Set.of(DEFS, "definitions");

    /** The keywords that apply their subschemas to the same value as their own schema. */
    private static final Set<String> IN_PLACE_KEYWORDS = Set.of("allOf", "anyOf", DEPENDENCIES, DEPENDENT_SCHEMAS,
            "else", "if", "not", "oneOf", "then");

    /** The keywords that apply the schema they name to the same value as their own schema. */
    private static final List<String> REFERENCE_KEYWORDS = List.of("$ref", DYNAMIC_REFERENCE, RECURSIVE_REFERENCE);

    private final Map<URI, JsonNode>     resources = new HashMap<>();
    private final Map<String, JsonNode>  anchors   = new HashMap<>();
    private final Map<JsonNode, URI>     bases     = new IdentityHashMap<>();
    private final Map<JsonNode, Draft>   drafts    = new IdentityHashMap<>();
    private final Map<JsonNode, Integer> heights   = new IdentityHashMap<>();
    private final Set<JsonNode>          open      = Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * The schemas a schema applies within one another to the same value, itself
     * included, for every schema that was asked whether it leads back to itself.
     */
    private final Map<JsonNode, Integer> heightsInPlace = new IdentityHashMap<>();

    /** Whether a schema that was asked applies too many schemas to the same value. */
    private boolean tooDeepInPlace;

    /** The provided documents that no reference has named. */
    private final Set<JsonNode> unnamed = Collections.newSetFromMap(new IdentityHashMap<>());

    /** The documents whose references are not asked yet. */
    private final Deque<JsonNode> unchecked = new ArrayDeque<>();

    /**
     * Describes why a schema cannot be applied to a value: it applies more than
     * {@link #MAX_SCHEMA_DEPTH} schemas within one another, or one of its
     * references leads back to its own schema without reading further into the
     * value. Such a schema states nothing about a value, and validating with it
     * would never end. A reference below a keyword that reads a part of the value,
     * such as {@code properties} or {@code items}, is the ordinary way to describe
     * a recursive structure and ends with the value.
     *
     * @param schema the schema to validate with
     * @param provided the schemas the schema may reference, by their {@code $id}
     * @return the reason as a sentence for a message to end with, or empty if the
     * schema can be applied
     */
    public static Optional<String> problemOfApplying(JsonNode schema, Map<String, JsonNode> provided) {
        val walk = new SchemaApplicationDepth();
        walk.resources.put(BASE, schema);
        walk.index(schema, BASE, Draft.DRAFT_2020_12);
        // A provided schema that declares no dialect is read by the dialect of the schema.
        val draft = Draft.of(schema, Draft.DRAFT_2020_12);
        for (val resource : provided.entrySet()) {
            val base = asUri(resource.getKey());
            if (base != null) {
                walk.resources.put(withoutFragment(base), resource.getValue());
                walk.index(resource.getValue(), base, draft);
                walk.unnamed.add(resource.getValue());
            }
        }
        if (walk.height(schema, 1) == TOO_DEEP) {
            return Optional.of(ERROR_SCHEMA_TOO_DEEP.formatted(MAX_SCHEMA_DEPTH));
        }
        val endlessReference = walk.endlessReference(schema);
        if (walk.tooDeepInPlace) {
            return Optional.of(ERROR_SCHEMA_TOO_DEEP.formatted(MAX_SCHEMA_DEPTH));
        }
        return Optional.ofNullable(endlessReference).map(ERROR_ENDLESS_REFERENCE::formatted);
    }

    /**
     * Notes the base, the dialect, the identified resources and the anchors of
     * every object of a document.
     */
    private void index(JsonNode node, URI parentBase, Draft parentDraft) {
        if (node.isArray()) {
            for (val item : node.values()) {
                index(item, parentBase, parentDraft);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }
        val draft = Draft.of(node, parentDraft);
        var base  = parentBase;
        val id    = node.get("$id");
        if (id != null && id.isString()) {
            val identified = asUri(id.asString());
            if (identified != null) {
                base = withoutFragment(parentBase.resolve(identified));
                resources.putIfAbsent(base, node);
            }
        }
        bases.put(node, base);
        drafts.put(node, draft);
        for (val anchorKeyword : List.of("$anchor", "$dynamicAnchor")) {
            val anchor = node.get(anchorKeyword);
            if (anchor != null && anchor.isString()) {
                anchors.putIfAbsent(base + ANCHOR_SEPARATOR + anchor.asString(), node);
            }
        }
        for (val member : node.properties()) {
            index(member.getValue(), base, draft);
        }
    }

    /**
     * The schemas the schema applies within one another, itself included, or
     * {@link #TOO_DEEP} if applying it at the level reaches beyond the limit.
     */
    private int height(JsonNode schema, int level) {
        if (open.contains(schema)) {
            return 0;
        }
        val known = heights.get(schema);
        if (known != null) {
            return level + known - 1 <= MAX_SCHEMA_DEPTH ? known : TOO_DEEP;
        }
        if (level > MAX_SCHEMA_DEPTH) {
            return TOO_DEEP;
        }
        if (!schema.isObject()) {
            return 1;
        }
        open.add(schema);
        var deepest = 0;
        for (val subschema : applied(schema)) {
            val height = height(subschema, level + 1);
            if (height == TOO_DEEP) {
                return TOO_DEEP;
            }
            deepest = Math.max(deepest, height);
        }
        open.remove(schema);
        heights.put(schema, deepest + 1);
        return deepest + 1;
    }

    /**
     * The reference, as it is written, of the first schema that leads back to
     * itself, or {@code null} if no schema does. Every schema with a reference is
     * asked, also a definition that no reference names, in the schema and in every
     * provided document a reference names. The walk ends early and notes it if one
     * of them applies too many schemas to the same value.
     */
    private @Nullable String endlessReference(JsonNode schema) {
        unchecked.add(schema);
        while (!unchecked.isEmpty()) {
            val reference = endlessReferenceIn(unchecked.remove());
            if (reference != null || tooDeepInPlace) {
                return reference;
            }
        }
        return null;
    }

    private @Nullable String endlessReferenceIn(JsonNode schema) {
        if (!schema.isObject()) {
            return null;
        }
        val draft = drafts.getOrDefault(schema, Draft.DRAFT_2020_12);
        for (val keyword : draft.referenceKeywords()) {
            val reference = schema.get(keyword);
            if (reference != null && reference.isString()) {
                val height = heightInPlace(schema, 1);
                if (height == RETURNS) {
                    return reference.asString();
                }
                if (height == TOO_DEEP) {
                    tooDeepInPlace = true;
                    return null;
                }
            }
        }
        val subschemas = new ArrayList<JsonNode>();
        for (val member : schema.properties()) {
            if (draft.reads(member.getKey())) {
                addSubschemas(member.getKey(), member.getValue(), subschemas);
                addDefinitions(member.getKey(), member.getValue(), subschemas);
            }
        }
        for (val subschema : subschemas) {
            val reference = endlessReferenceIn(subschema);
            if (reference != null || tooDeepInPlace) {
                return reference;
            }
        }
        return null;
    }

    /**
     * The schemas the schema applies within one another to the same value, itself
     * included: through references and through the keywords that apply a subschema
     * to the same value. {@link #RETURNS} if applying it leads back to a schema
     * that is being applied without reading further into the value, and
     * {@link #TOO_DEEP} if applying it at the level reaches beyond the limit. The
     * limit also keeps the walk itself from descending without end.
     */
    private int heightInPlace(JsonNode schema, int level) {
        if (!schema.isObject()) {
            return 1;
        }
        if (open.contains(schema)) {
            return RETURNS;
        }
        val known = heightsInPlace.get(schema);
        if (known != null) {
            return level + known - 1 <= MAX_SCHEMA_DEPTH ? known : TOO_DEEP;
        }
        if (level > MAX_SCHEMA_DEPTH) {
            return TOO_DEEP;
        }
        open.add(schema);
        var deepest = 0;
        for (val subschema : applied(schema, IN_PLACE_KEYWORDS::contains)) {
            val height = heightInPlace(subschema, level + 1);
            if (height < 0) {
                return height;
            }
            deepest = Math.max(deepest, height);
        }
        open.remove(schema);
        heightsInPlace.put(schema, deepest + 1);
        return deepest + 1;
    }

    /**
     * The subschemas the schema applies to a value, its own and those its
     * references name.
     */
    private List<JsonNode> applied(JsonNode schema) {
        return applied(schema, drafts.getOrDefault(schema, Draft.DRAFT_2020_12)::reads);
    }

    /**
     * The subschemas the schema applies to a value under the keywords, and those
     * its references name. Up to draft 7, a schema with a reference is that
     * reference and nothing else.
     */
    private List<JsonNode> applied(JsonNode schema, Predicate<String> keywords) {
        val draft   = drafts.getOrDefault(schema, Draft.DRAFT_2020_12);
        val applied = new ArrayList<JsonNode>();
        if (!(draft.isOnlyAReference() && schema.has("$ref"))) {
            for (val member : schema.properties()) {
                if (keywords.test(member.getKey())) {
                    addSubschemas(member.getKey(), member.getValue(), applied);
                }
            }
        }
        for (val keyword : REFERENCE_KEYWORDS) {
            addTarget(schema, schema.get(keyword), applied);
        }
        applied.removeIf(subschema -> !subschema.isObject() && !subschema.isBoolean());
        return applied;
    }

    /** Adds the subschemas the value of a keyword holds. */
    private static void addSubschemas(String keyword, JsonNode value, List<JsonNode> applied) {
        if (SUBSCHEMA_KEYWORDS.contains(keyword)) {
            applied.add(value);
        }
        if ((SUBSCHEMA_ARRAY_KEYWORDS.contains(keyword) && value.isArray())
                || (SUBSCHEMA_OBJECT_KEYWORDS.contains(keyword) && value.isObject())) {
            value.values().forEach(applied::add);
        }
    }

    /** Adds the definitions the value of a keyword holds. */
    private static void addDefinitions(String keyword, JsonNode value, List<JsonNode> definitions) {
        if (DEFINITION_KEYWORDS.contains(keyword) && value.isObject()) {
            value.values().forEach(definitions::add);
        }
    }

    /** Adds the schema a reference names, if the walk holds it. */
    private void addTarget(JsonNode schema, @Nullable JsonNode reference, List<JsonNode> applied) {
        if (reference != null && reference.isString()) {
            val target = target(schema, reference.asString());
            if (target != null) {
                applied.add(target);
            }
        }
    }

    /**
     * The schema a reference names in a document of the walk, or {@code null}
     * for a meta-schema and for a schema that was not provided. A provided
     * document belongs to the schema once a reference names it, and only then its
     * own references are asked.
     */
    private @Nullable JsonNode target(JsonNode schema, String reference) {
        val written = asUri(reference);
        if (written == null) {
            return null;
        }
        val resolved = resolve(bases.getOrDefault(schema, BASE), written);
        val document = resources.get(withoutFragment(resolved));
        if (document == null) {
            return null;
        }
        if (unnamed.remove(document)) {
            unchecked.add(document);
        }
        val fragment = resolved.getFragment();
        if (fragment == null || fragment.isEmpty()) {
            return document;
        }
        if (fragment.startsWith("/")) {
            return pointedAt(document, fragment);
        }
        return anchors.get(withoutFragment(resolved) + ANCHOR_SEPARATOR + fragment);
    }

    private static @Nullable JsonNode pointedAt(JsonNode document, String pointer) {
        try {
            val target = document.at(JsonPointer.compile(pointer));
            return target.isMissingNode() ? null : target;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The reference as its base reads it. A base without a hierarchy, such as a
     * URN, reads a reference that is only a fragment as a place in its own
     * document.
     */
    private static URI resolve(URI base, URI reference) {
        val isOnlyAFragment = !reference.isAbsolute() && reference.getRawSchemeSpecificPart().isEmpty();
        if (!base.isOpaque() || !isOnlyAFragment) {
            return base.resolve(reference);
        }
        try {
            return new URI(base.getScheme(), base.getSchemeSpecificPart(), reference.getFragment());
        } catch (URISyntaxException e) {
            return reference;
        }
    }

    private static @Nullable URI asUri(String text) {
        try {
            return new URI(text);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static URI withoutFragment(URI uri) {
        try {
            return new URI(uri.getScheme(), uri.getSchemeSpecificPart(), null);
        } catch (URISyntaxException e) {
            return uri;
        }
    }

    /** The dialects, as far as they differ in the keywords that apply subschemas. */
    private enum Draft {
        DRAFT_4,
        DRAFT_6,
        DRAFT_7,
        DRAFT_2019_09,
        DRAFT_2020_12;

        private static final Map<Draft, Set<String>> UNREAD = Map.of(DRAFT_4,
                Set.of("contains", "propertyNames", "if", "then", "else", DEFS, DEPENDENT_SCHEMAS, UNEVALUATED_ITEMS,
                        UNEVALUATED_PROPERTIES, CONTENT_SCHEMA, PREFIX_ITEMS),
                DRAFT_6,
                Set.of("if", "then", "else", DEFS, DEPENDENT_SCHEMAS, UNEVALUATED_ITEMS, UNEVALUATED_PROPERTIES,
                        CONTENT_SCHEMA, PREFIX_ITEMS),
                DRAFT_7, Set.of(DEFS, DEPENDENT_SCHEMAS, UNEVALUATED_ITEMS, UNEVALUATED_PROPERTIES, CONTENT_SCHEMA,
                        PREFIX_ITEMS),
                DRAFT_2019_09, Set.of(PREFIX_ITEMS), DRAFT_2020_12, Set.of("additionalItems"));

        static Draft of(JsonNode schema, Draft inherited) {
            val declared = schema.get("$schema");
            if (declared == null || !declared.isString()) {
                return inherited;
            }
            val name = declared.asString();
            if (name.contains("draft-04")) {
                return DRAFT_4;
            }
            if (name.contains("draft-06")) {
                return DRAFT_6;
            }
            if (name.contains("draft-07")) {
                return DRAFT_7;
            }
            if (name.contains("2019-09")) {
                return DRAFT_2019_09;
            }
            return DRAFT_2020_12;
        }

        boolean reads(String keyword) {
            return !UNREAD.get(this).contains(keyword);
        }

        boolean isOnlyAReference() {
            return this == DRAFT_4 || this == DRAFT_6 || this == DRAFT_7;
        }

        /** The keywords with which a schema of the dialect names a schema to apply. */
        List<String> referenceKeywords() {
            return switch (this) {
            case DRAFT_4, DRAFT_6, DRAFT_7 -> List.of("$ref");
            case DRAFT_2019_09             -> List.of("$ref", RECURSIVE_REFERENCE);
            case DRAFT_2020_12             -> List.of("$ref", DYNAMIC_REFERENCE);
            };
        }
    }

}
