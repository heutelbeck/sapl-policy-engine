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

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.val;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An element of an XML document with its children, its text and the attributes
 * that have no namespace or that of GML.
 * <p>
 * Documents are read without what could reach outside of them. A document type
 * is refused, and with it every entity but the predefined ones. Schema
 * locations are attributes like any other.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class XmlElement {

    static final int MAX_ATTRIBUTES    = 100;
    static final int MAX_ELEMENTS      = 200_000;
    static final int MAX_ELEMENT_DEPTH = 200;
    static final int MAX_NAMESPACES    = 128;

    private static final String BYTE_ORDER_MARK = "\uFEFF";
    private static final int    NO_LIMIT        = 0; // The limits of this class and the size of the text apply.

    private static final List<String> LIMITS_OF_ENTITIES_AND_NAMES = List.of("jdk.xml.entityExpansionLimit",
            "jdk.xml.entityReplacementLimit", "jdk.xml.maxElementDepth", "jdk.xml.maxGeneralEntitySizeLimit",
            "jdk.xml.maxParameterEntitySizeLimit", "jdk.xml.maxXMLNameLimit", "jdk.xml.totalEntitySizeLimit");

    private static final String XLINK = "http://www.w3.org/1999/xlink";

    private final String              namespace;
    private final String              name;
    private final Map<String, String> attributes;
    private final String              id;
    private final String              reference;
    private final List<XmlElement>    children = new ArrayList<>(0);
    private final StringBuilder       text     = new StringBuilder(0);

    /**
     * @param document an XML document, with at most one leading byte order mark
     * @return its root, or {@code null} if it is malformed, has a document type or
     * exceeds a limit
     */
    static XmlElement rootOf(String document) {
        val text = document.startsWith(BYTE_ORDER_MARK) ? document.substring(1) : document;
        if (hasTooManyDeclarations(text)) {
            return null;
        }
        try {
            val reader = hardenedFactory().createXMLStreamReader(new StringReader(text));
            val root   = read(reader);
            reader.close();
            return root;
        } catch (XMLStreamException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The parser compares each declaration of a namespace with all others of the
     * element.
     */
    private static boolean hasTooManyDeclarations(String text) {
        var declarations = 0;
        for (var i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '<') {
                declarations = 0;
            } else if (text.startsWith(XMLConstants.XMLNS_ATTRIBUTE, i)) {
                declarations++;
            }
            if (declarations > MAX_ATTRIBUTES + MAX_NAMESPACES) {
                return true;
            }
        }
        return false;
    }

    private static XMLInputFactory hardenedFactory() {
        val factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty("jdk.xml.elementAttributeLimit", MAX_ATTRIBUTES + MAX_NAMESPACES);
        LIMITS_OF_ENTITIES_AND_NAMES.forEach(limit -> factory.setProperty(limit, NO_LIMIT));
        return factory;
    }

    private static XmlElement read(XMLStreamReader reader) throws XMLStreamException {
        if (reader.getVersion() != null && !"1.0".equals(reader.getVersion())) {
            return null;
        }
        val        open       = new ArrayDeque<XmlElement>();
        var        elements   = 0;
        var        namespaces = 0;
        XmlElement root       = null;
        while (reader.hasNext()) {
            switch (reader.next()) {
            case XMLStreamConstants.START_ELEMENT                            -> {
                elements++;
                namespaces += reader.getNamespaceCount();
                if (elements > MAX_ELEMENTS || open.size() >= MAX_ELEMENT_DEPTH || namespaces > MAX_NAMESPACES
                        || reader.getAttributeCount() > MAX_ATTRIBUTES) {
                    return null;
                }
                val element = opened(reader);
                if (element == null) {
                    return null;
                }
                if (!open.isEmpty()) {
                    open.peek().children.add(element);
                }
                open.push(element);
            }
            case XMLStreamConstants.END_ELEMENT                              -> {
                namespaces -= reader.getNamespaceCount();
                root        = open.pop();
            }
            case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA     -> append(reader, open);
            case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> {
                return null;
            }
            default                                                          -> { /* no content */ }
            }
        }
        return root;
    }

    private static XmlElement opened(XMLStreamReader reader) {
        val    attributes = new HashMap<String, String>();
        String id         = null;
        String reference  = null;
        for (var i = 0; i < reader.getAttributeCount(); i++) {
            val namespace = orEmpty(reader.getAttributeNamespace(i));
            val attribute = reader.getAttributeLocalName(i);
            val value     = reader.getAttributeValue(i);
            val isInGml   = Gml.NAMESPACES.contains(namespace);
            if (XLINK.equals(namespace) && "href".equals(attribute)) {
                reference = value;
            } else if (isInGml && "id".equals(attribute)) {
                id = value;
            } else if ((isInGml || namespace.isEmpty()) && attributes.put(attribute, value) != null) {
                return null;
            }
        }
        return new XmlElement(orEmpty(reader.getNamespaceURI()), reader.getLocalName(), attributes, id, reference);
    }

    private static String orEmpty(String namespace) {
        return namespace == null ? "" : namespace;
    }

    private static void append(XMLStreamReader reader, Deque<XmlElement> open) {
        if (!open.isEmpty()) {
            open.peek().text.append(reader.getTextCharacters(), reader.getTextStart(), reader.getTextLength());
        }
    }

    String namespace() {
        return namespace;
    }

    String name() {
        return name;
    }

    /**
     * @param attribute the name of an attribute without a namespace or of GML
     * @return its value, or {@code null} if the element does not have it
     */
    String attribute(String attribute) {
        return attributes.get(attribute);
    }

    /**
     * @return the {@code gml:id}, or {@code null} if there is none
     */
    String id() {
        return id;
    }

    /**
     * @return the place of the content, or {@code null} if no XLink names it
     */
    String reference() {
        return reference;
    }

    boolean isReference() {
        return reference != null;
    }

    /**
     * @return whether there is only white space as text and the content is not in
     * another place
     */
    boolean isBlank() {
        return !isReference() && text().trim().isEmpty();
    }

    List<XmlElement> children() {
        return children;
    }

    String text() {
        return text.toString();
    }
}
