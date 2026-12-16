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
package io.sapl.schema;

import static io.sapl.schema.Ascii.isDigit;
import static io.sapl.schema.Ascii.isHexDigit;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Checks a text against the grammar of a URI reference of RFC 3986, section
 * 4.1: a URI or a relative reference.
 * <p>
 * The check reads the text once from left to right and looks ahead by at most
 * five characters. It needs no memory beyond a few counters, so its time is
 * linear in the length of the text. Characters outside ASCII are refused, as
 * RFC 3986 demands. A zone identifier of RFC 6874 in an IPv6 address is
 * refused, as it is no part of RFC 3986.
 * <p>
 * In an accepted reference a number sign occurs at most once, and that number
 * sign starts the fragment.
 */
@UtilityClass
class UriReference {
    /** The result of {@link #fragmentStart(String)} for a text that is no URI reference. */
    static final int REFUSED = -1;

    // Each character class is a bit, so that one table entry holds all classes of an ASCII character.
    private static final int UNRESERVED_OR_SUB_DELIMITER = 1;
    private static final int COLON                       = 1 << 1;
    private static final int AT_SIGN                     = 1 << 2;
    private static final int SLASH                       = 1 << 3;
    private static final int QUESTION_MARK               = 1 << 4;
    private static final int SCHEME_CHARACTER            = 1 << 5;
    private static final int DIGIT                       = 1 << 6;
    // Not a class of characters: the scan of a class with this bit reads percent escapes.
    private static final int PERCENT_ESCAPE = 1 << 7;

    private static final int REG_NAME         = UNRESERVED_OR_SUB_DELIMITER | PERCENT_ESCAPE;
    private static final int USERINFO         = REG_NAME | COLON;
    private static final int SEGMENT_NO_COLON = REG_NAME | AT_SIGN;
    private static final int PATH             = SEGMENT_NO_COLON | COLON | SLASH;
    // The fragment has the same characters as the query.
    private static final int QUERY     = PATH | QUESTION_MARK;
    private static final int IP_FUTURE = UNRESERVED_OR_SUB_DELIMITER | COLON;

    private static final String UNRESERVED_MARKS = "-._~";
    private static final String SUB_DELIMITERS   = "!$&'()*+,;=";
    private static final String SCHEME_MARKS     = "+-.";

    private static final int ASCII_CHARACTERS     = 128;
    private static final int MAX_DEC_OCTET        = 255;
    private static final int MAX_DEC_OCTET_DIGITS = 3;
    private static final int IPV4_OCTETS          = 4;
    private static final int IPV4_PIECES          = 2;
    private static final int IPV6_PIECES          = 8;
    private static final int MAX_PIECE_DIGITS     = 4;

    private static final int[] CLASSES = classes();

    /**
     * @param text the text to check
     * @return whether the text is a URI reference
     */
    static boolean accepts(String text) {
        return fragmentStart(text) != REFUSED;
    }

    /**
     * Checks the text and tells where its fragment starts. The part of the text
     * before the returned index is the reference without its fragment, in
     * either case.
     *
     * @param text the text to check
     * @return the index of the number sign that starts the fragment, the
     * length of the text if it has no fragment, or {@link #REFUSED} if the text
     * is no URI reference
     */
    static int fragmentStart(String text) {
        var index = pathEnd(text);
        if (index != REFUSED && isAt(text, index, '?')) {
            index = scan(text, index + 1, QUERY);
        }
        if (index == REFUSED) {
            return REFUSED;
        }
        val beforeFragmentEnd = index;
        if (isAt(text, index, '#')) {
            index = scan(text, index + 1, QUERY);
        }
        return index == text.length() ? beforeFragmentEnd : REFUSED;
    }

    /** @return the end of the scheme, the authority and the path, or REFUSED */
    private static int pathEnd(String text) {
        val schemeEnd = isLetterAt(text, 0) ? scan(text, 1, SCHEME_CHARACTER) : 0;
        int index;
        if (schemeEnd > 0 && isAt(text, schemeEnd, ':')) {
            index = schemeEnd + 1;
            if (text.startsWith("//", index)) {
                index = authorityEnd(text, index + 2);
            }
        } else if (text.startsWith("//")) {
            index = authorityEnd(text, 2);
        } else {
            // The characters of a scheme without its colon are the start of the first segment of a relative path.
            // That segment holds no colon, or it would read as a scheme.
            index = scan(text, schemeEnd, SEGMENT_NO_COLON);
            if (index == REFUSED || isAt(text, index, ':')) {
                return REFUSED;
            }
        }
        return index == REFUSED ? REFUSED : scan(text, index, PATH);
    }

    /**
     * Reads an authority without knowing whether it has a userinfo. Its start
     * reads as a host and a port first. A reg-name holds no colon, so the first
     * colon starts the port. If no end of the authority follows, the text read
     * so far is the start of a userinfo, which an at sign must end.
     *
     * @return the end of the authority, or REFUSED
     */
    private static int authorityEnd(String text, int start) {
        if (isAt(text, start, '[')) {
            return hostAndPortEnd(text, start);
        }
        var index = scan(text, start, REG_NAME);
        if (index != REFUSED && isAt(text, index, ':')) {
            index = scan(text, index + 1, DIGIT);
        }
        if (index == REFUSED || isAuthorityEnd(text, index)) {
            return index;
        }
        index = scan(text, index, USERINFO);
        if (index == REFUSED || !isAt(text, index, '@')) {
            return REFUSED;
        }
        return hostAndPortEnd(text, index + 1);
    }

    /** @return the end of the authority after its userinfo, or REFUSED */
    private static int hostAndPortEnd(String text, int start) {
        var index = isAt(text, start, '[') ? ipLiteralEnd(text, start + 1) : scan(text, start, REG_NAME);
        if (index != REFUSED && isAt(text, index, ':')) {
            index = scan(text, index + 1, DIGIT);
        }
        return index != REFUSED && isAuthorityEnd(text, index) ? index : REFUSED;
    }

    /** @return the index after the closing bracket of an IP literal, or REFUSED */
    private static int ipLiteralEnd(String text, int start) {
        val isFuture = isAt(text, start, 'v') || isAt(text, start, 'V');
        val end      = isFuture ? ipFutureEnd(text, start + 1) : ipv6End(text, start);
        return end != REFUSED && isAt(text, end, ']') ? end + 1 : REFUSED;
    }

    /** @return the end of an IPvFuture address after its letter v, or REFUSED */
    private static int ipFutureEnd(String text, int start) {
        var versionEnd = start;
        while (isHexDigitAt(text, versionEnd)) {
            versionEnd++;
        }
        if (versionEnd == start || !isAt(text, versionEnd, '.')) {
            return REFUSED;
        }
        val end = scan(text, versionEnd + 1, IP_FUTURE);
        return end > versionEnd + 1 ? end : REFUSED;
    }

    /**
     * Reads pieces of 16 bits separated by colons. A double colon may stand
     * for one or more pieces of zeros, once. An IPv4 address may stand for the
     * last two pieces.
     *
     * @return the end of an IPv6 address, or REFUSED
     */
    private static int ipv6End(String text, int start) {
        if (text.startsWith("::", start)) {
            return compressedEnd(text, start + 2, 0);
        }
        val head = piecesOf(text, start);
        if (head.end() == REFUSED) {
            return REFUSED;
        }
        if (!head.endsWithIpv4() && text.startsWith("::", head.end())) {
            return compressedEnd(text, head.end() + 2, head.count());
        }
        return head.count() == IPV6_PIECES ? head.end() : REFUSED;
    }

    /**
     * Reads the pieces after the double colon, which stands for at least one
     * piece of zeros.
     *
     * @return the end of an IPv6 address, or REFUSED
     */
    private static int compressedEnd(String text, int start, int headCount) {
        if (isAt(text, start, ']')) {
            return headCount < IPV6_PIECES ? start : REFUSED;
        }
        val tail = piecesOf(text, start);
        if (tail.end() == REFUSED || text.startsWith("::", tail.end())) {
            return REFUSED;
        }
        return headCount + tail.count() < IPV6_PIECES ? tail.end() : REFUSED;
    }

    /**
     * Reads pieces separated by single colons up to a double colon or the
     * end of the address. A piece that a period follows is the start of an
     * IPv4 address, which is why up to five hexadecimal digits are read ahead.
     * The IPv4 address ends the pieces.
     */
    private static Pieces piecesOf(String text, int start) {
        var index = start;
        var count = 0;
        while (true) {
            val digitsEnd = hexDigitsEnd(text, index, MAX_PIECE_DIGITS + 1);
            if (isAt(text, digitsEnd, '.')) {
                return new Pieces(ipv4End(text, index), count + IPV4_PIECES, true);
            }
            if (digitsEnd == index || digitsEnd - index > MAX_PIECE_DIGITS) {
                return new Pieces(REFUSED, count, false);
            }
            count++;
            index = digitsEnd;
            if (!isAt(text, index, ':') || text.startsWith("::", index)) {
                return new Pieces(index, count, false);
            }
            index++;
        }
    }

    /** @return the end of four decimal octets separated by periods, or REFUSED */
    private static int ipv4End(String text, int start) {
        var index = decOctetEnd(text, start);
        for (var octet = 1; octet < IPV4_OCTETS && index != REFUSED; octet++) {
            index = isAt(text, index, '.') ? decOctetEnd(text, index + 1) : REFUSED;
        }
        return index;
    }

    /** @return the end of a number from 0 to 255 without a leading zero, or REFUSED */
    private static int decOctetEnd(String text, int start) {
        if (isAt(text, start, '0')) {
            return start + 1;
        }
        var value = 0;
        var index = start;
        while (index - start < MAX_DEC_OCTET_DIGITS && isDigitAt(text, index)) {
            value = value * 10 + text.charAt(index) - '0';
            index++;
        }
        return index > start && value <= MAX_DEC_OCTET ? index : REFUSED;
    }

    /** @return the end of at most the given number of hexadecimal digits */
    private static int hexDigitsEnd(String text, int start, int maxDigits) {
        var index = start;
        while (index - start < maxDigits && isHexDigitAt(text, index)) {
            index++;
        }
        return index;
    }

    /**
     * @return the end of the characters of the class from the start on, or
     * REFUSED if a percent sign that the class reads has no two hexadecimal
     * digits after it
     */
    private static int scan(String text, int start, int characterClass) {
        val readsPercentEscapes = (characterClass & PERCENT_ESCAPE) != 0;
        var index               = start;
        while (index < text.length()) {
            val character = text.charAt(index);
            if (readsPercentEscapes && character == '%') {
                if (!isHexDigitAt(text, index + 1) || !isHexDigitAt(text, index + 2)) {
                    return REFUSED;
                }
                index += 3;
            } else if (character < CLASSES.length && (CLASSES[character] & characterClass) != 0) {
                index++;
            } else {
                return index;
            }
        }
        return index;
    }

    private static boolean isAuthorityEnd(String text, int index) {
        return index == text.length() || isAt(text, index, '/') || isAt(text, index, '?') || isAt(text, index, '#');
    }

    private static boolean isAt(String text, int index, char character) {
        return index < text.length() && text.charAt(index) == character;
    }

    private static boolean isDigitAt(String text, int index) {
        return index < text.length() && isDigit(text.charAt(index));
    }

    private static boolean isHexDigitAt(String text, int index) {
        return index < text.length() && isHexDigit(text.charAt(index));
    }

    private static boolean isLetterAt(String text, int index) {
        return index < text.length() && isLetter(text.charAt(index));
    }

    private static boolean isLetter(char character) {
        return character >= 'a' && character <= 'z' || character >= 'A' && character <= 'Z';
    }

    private static int[] classes() {
        val classes = new int[ASCII_CHARACTERS];
        for (var code = 0; code < classes.length; code++) {
            val character = (char) code;
            if (isLetter(character) || isDigit(character) || UNRESERVED_MARKS.indexOf(character) >= 0
                    || SUB_DELIMITERS.indexOf(character) >= 0) {
                classes[code] |= UNRESERVED_OR_SUB_DELIMITER;
            }
            if (isLetter(character) || isDigit(character) || SCHEME_MARKS.indexOf(character) >= 0) {
                classes[code] |= SCHEME_CHARACTER;
            }
            if (isDigit(character)) {
                classes[code] |= DIGIT;
            }
        }
        classes[':'] |= COLON;
        classes['@'] |= AT_SIGN;
        classes['/'] |= SLASH;
        classes['?'] |= QUESTION_MARK;
        return classes;
    }

    /** The end of pieces of an IPv6 address, or REFUSED, and their number. */
    private record Pieces(int end, int count, boolean endsWithIpv4) {}
}
