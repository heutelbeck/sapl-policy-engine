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
lexer grammar SAPLLexer;

// Keywords
IMPORT      : 'import';
AS          : 'as';
SET         : 'set';
POLICY      : 'policy';
PERMIT      : 'permit';
DENY        : 'deny';
SUSPEND     : 'suspend';
VAR         : 'var';
SCHEMA      : 'schema';
ENFORCED    : 'enforced';
OBLIGATION  : 'obligation';
ADVICE      : 'advice';
TRANSFORM   : 'transform';
TRUE        : 'true';
FALSE       : 'false';
NULL        : 'null';
UNDEFINED   : 'undefined';
IN          : 'in';
HAS         : 'has';
ANY         : 'any';
ALL         : 'all';
EACH        : 'each';
FOR         : 'for';

// Reserved Identifiers (also valid as identifiers)
SUBJECT     : 'subject';
ACTION      : 'action';
RESOURCE    : 'resource';
ENVIRONMENT : 'environment';

// Combining Algorithm Components
KW_OR               : 'or';
ERRORS              : 'errors';
ABSTAIN             : 'abstain';
PROPAGATE           : 'propagate';
FIRST               : 'first';
PRIORITY            : 'priority';
STRICT              : 'strict';
UNANIMOUS           : 'unanimous';
UNIQUE              : 'unique';

// Operators
FILTER      : '|-';
SUBTEMPLATE : '::';
OR          : '||';
AND         : '&&';
BITOR       : '|';
BITXOR      : '^';
BITAND      : '&';
EQ          : '==';
NEQ         : '!=';
REGEX       : '=~';
LT          : '<';
LE          : '<=';
GT          : '>';
GE          : '>=';
PLUS        : '+';
MINUS       : '-';
STAR        : '*';
SLASH       : '/';
PERCENT     : '%';
NOT         : '!';
AT          : '@';
HASH        : '#';
DOT         : '.';
DOTDOT      : '..';
COMMA       : ',';
COLON       : ':';
SEMI        : ';';
ASSIGN      : '=';
LPAREN      : '(';
RPAREN      : ')';
LBRACKET    : '[';
RBRACKET    : ']';
LBRACE      : '{';
RBRACE      : '}';
PIPE_LT     : '|<';
QUESTION    : '?';

// Literals
NUMBER
    : ('0' | [1-9] DIGIT*) ([eE] [+\-]? DIGIT+)?
    | ('0' | [1-9] DIGIT*) '.' DIGIT+ ([eE] [+\-]? DIGIT+)?
    ;

// A text ends on the line it starts on. A line break in a text is written as an escape.
STRING
    : '"' (ESC | ~["\\\r\n])* '"'
    | '\'' (ESC | ~['\\\r\n])* '\''
    ;

// Identifiers
ID
    : [a-zA-Z_$] [a-zA-Z_$0-9]*
    ;

// A name in backticks: any characters of one line, also none, even when they spell a keyword.
BACKTICK_ID
    : '`' (BACKTICK_ESC | ~[`\\\r\n])* '`'
    ;

// Whitespace and Comments (hidden)
WS
    : [ \t\r\n]+ -> channel(HIDDEN)
    ;

ML_COMMENT
    : '/*' .*? '*/' -> channel(HIDDEN)
    ;

SL_COMMENT
    : '//' ~[\r\n]* -> channel(HIDDEN)
    ;

// Fragments
fragment DIGIT
    : [0-9]
    ;

fragment ESC
    : '\\' (["'\\/bfnrt] | UNICODE)
    ;

fragment BACKTICK_ESC
    : '\\' ([`"'\\/bfnrt] | UNICODE)
    ;

fragment UNICODE
    : 'u' HEX HEX HEX HEX
    ;

fragment HEX
    : [0-9a-fA-F]
    ;
