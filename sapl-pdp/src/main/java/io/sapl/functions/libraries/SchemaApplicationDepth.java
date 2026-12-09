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
package io.sapl.functions.libraries;

import lombok.val;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JsonPointer;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The number of schemas a JSON schema applies within one another, counted
 * through its references. The validator applies them by recursion, so a schema
 * that applies too many of them exhausts the stack. A reference back to a
 * schema that is being applied applies it again for a part of the value, and
 * it counts once. A reference to a meta-schema is not followed.
 */
final class SchemaApplicationDepth {

    private static final String ANCHOR_SEPARATOR       = "#";
    private static final URI    BASE                   = URI.create("mem://inline");
    private static final String CONTENT_SCHEMA         = "contentSchema";
    private static final String DEPENDENCIES           = "dependencies";
    private static final String DEPENDENT_SCHEMAS      = "dependentSchemas";
    private static final String PREFIX_ITEMS           = "prefixItems";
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

    /** The keywords that apply the schema they name. */
    private static final List<String> REFERENCE_KEYWORDS = List.of("$ref", "$dynamicRef", "$recursiveRef");

    private final int                    maximum;
    private final Map<URI, JsonNode>     resources = new HashMap<>();
    private final Map<String, JsonNode>  anchors   = new HashMap<>();
    private final Map<JsonNode, URI>     bases     = new IdentityHashMap<>();
    private final Map<JsonNode, Draft>   drafts    = new IdentityHashMap<>();
    private final Map<JsonNode, Integer> heights   = new IdentityHashMap<>();
    private final Set<JsonNode>          open      = Collections.newSetFromMap(new IdentityHashMap<>());

    private SchemaApplicationDepth(int maximum) {
        this.maximum = maximum;
    }

    /**
     * Whether the schema applies more than the maximum of schemas within one
     * another.
     *
     * @param schema the schema to validate with
     * @param provided the schemas handed to the function, by their {@code $id}
     * @param maximum the most schemas the schema may apply within one another
     * @return whether the schema applies more schemas within one another
     */
    static boolean exceeds(JsonNode schema, Map<String, JsonNode> provided, int maximum) {
        val walk = new SchemaApplicationDepth(maximum);
        walk.resources.put(BASE, schema);
        walk.index(schema, BASE, Draft.DRAFT_2020_12);
        for (val resource : provided.entrySet()) {
            val base = asUri(resource.getKey());
            if (base != null) {
                walk.resources.put(withoutFragment(base), resource.getValue());
                walk.index(resource.getValue(), base, Draft.DRAFT_2020_12);
            }
        }
        return walk.height(schema, 1) == TOO_DEEP;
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
     * {@link #TOO_DEEP} if applying it at the level reaches beyond the maximum.
     */
    private int height(JsonNode schema, int level) {
        if (open.contains(schema)) {
            return 0;
        }
        val known = heights.get(schema);
        if (known != null) {
            return level + known - 1 <= maximum ? known : TOO_DEEP;
        }
        if (level > maximum) {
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
     * The subschemas the schema applies to a value, its own and those its
     * references name. Up to draft 7, a schema with a reference is that
     * reference and nothing else.
     */
    private List<JsonNode> applied(JsonNode schema) {
        val draft   = drafts.getOrDefault(schema, Draft.DRAFT_2020_12);
        val applied = new ArrayList<JsonNode>();
        if (!(draft.isOnlyAReference() && schema.has("$ref"))) {
            for (val member : schema.properties()) {
                if (draft.reads(member.getKey())) {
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
     * for a meta-schema and for a schema the function was not handed.
     */
    private @Nullable JsonNode target(JsonNode schema, String reference) {
        val written = asUri(reference);
        if (written == null) {
            return null;
        }
        val resolved = bases.getOrDefault(schema, BASE).resolve(written);
        val document = resources.get(withoutFragment(resolved));
        if (document == null) {
            return null;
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
                Set.of("contains", "propertyNames", "if", "then", "else", DEPENDENT_SCHEMAS, UNEVALUATED_ITEMS,
                        UNEVALUATED_PROPERTIES, CONTENT_SCHEMA, PREFIX_ITEMS),
                DRAFT_6,
                Set.of("if", "then", "else", DEPENDENT_SCHEMAS, UNEVALUATED_ITEMS, UNEVALUATED_PROPERTIES,
                        CONTENT_SCHEMA, PREFIX_ITEMS),
                DRAFT_7,
                Set.of(DEPENDENT_SCHEMAS, UNEVALUATED_ITEMS, UNEVALUATED_PROPERTIES, CONTENT_SCHEMA, PREFIX_ITEMS),
                DRAFT_2019_09, Set.of(DEPENDENCIES, PREFIX_ITEMS), DRAFT_2020_12,
                Set.of(DEPENDENCIES, "additionalItems"));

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
    }

}
