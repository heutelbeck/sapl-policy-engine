---
layout: default
title: Expressions
parent: The SAPL Policy Language
nav_order: 107
---

## SAPL Expressions

To ensure flexibility, various parts of a policy can be **expressions** that are evaluated at runtime. For example, a policy's target must be an expression evaluating to `true` or `false`. SAPL contains a uniform expression language that offers various useful features while still being easy to read and write.

Since JSON is the base data model, each expression evaluates to a JSON data type. This section covers the lexical building blocks, data types, and expression syntax.

### Identifiers

Multiple elements in policies or policy sets require identifiers. For example, object keys in dot notation, function name components, and variable names all use identifiers.

An identifier consists of alphanumeric characters, `_` and `$`, and must not start with a number.

Valid Identifiers

```
a_long_name
aLongName
$name
_name
name123
```

Invalid Identifiers

```
a#name
1name
```

#### Reserved Identifiers

Certain SAPL keywords can also be used as identifiers in expression contexts such as dot notation key steps, object keys, and function name components. These reserved identifiers are:

- The authorization subscription attributes: `subject`, `action`, `resource`, `environment`
- The combining algorithm keywords: `abstain`, `errors`, `first`, `or`, `priority`, `propagate`, `strict`, `unanimous`, `unique`

For example, `object.subject` uses `subject` as a key step, and `{priority: 5}` uses `priority` as an object key.

#### Variable Names

Variable names (after the `var` keyword) accept plain identifiers and the combining algorithm keywords listed above, all without escaping. Hard keywords (such as `permit`, `deny`, `var`, `in`, `true`) must use the backtick escape to be used as variable names (e.g., `` var `permit` = ... ``). The names `subject`, `action`, `resource`, `environment`, `@` and `#` are bound by the authorization subscription and the evaluation. A variable cannot be defined under one of them, also not with the backtick escape.

#### Backtick Escape

A name in backticks (e.g. `` `permit` `` or `` `first name` ``) is a name of any characters, also blanks, even when it spells a keyword. Inside the backticks the escape sequences of a [string](#strings) apply, and `` \` `` writes a backtick. A name in backticks stands wherever a name stands: as a variable name, as the name at the start of an expression, as a key after a dot (e.g. `` object.`first name` `` or `` object.`in` ``) and as an object key. Use it for names that are no plain identifiers and for hard keywords that are not [reserved identifiers](#reserved-identifiers): `as`, `advice`, `deny`, `each`, `enforced`, `for`, `import`, `in`, `obligation`, `permit`, `policy`, `schema`, `set`, `transform`, `true`, `false`, `null`, `undefined`, `var`. After a dot stands a name, never a string. Inside brackets a key is written as a string (e.g. `object["first name"]`), never as a name in backticks. Reserved identifiers never need escaping. The `^` character is exclusively the bitwise-XOR operator, so `a^b` parses as XOR with no whitespace required.

### Strings

Whenever strings are expected, the SAPL document must contain any sequence of characters enclosed by double quotes `"` or by single quotes `'`. A quote character of the enclosing kind occurring in the string must be escaped by a preceding `\`, e.g., `"the name is \"John Doe\""` or `'it\'s'`. The other kind needs no escape, e.g., `'the name is "John Doe"'`.

A string ends on the line on which it starts. A line break inside a string is written as the escape `\n`. The escape `\uXXXX` denotes a character by its code. A character outside the basic multilingual plane is written as itself or as a surrogate pair of two such escapes, e.g., `"\uD83D\uDE00"`. One half of a surrogate pair on its own is not a character, and a string that holds one is rejected. An escape that denotes a bidirectional control character (U+202A to U+202E and U+2066 to U+2069) is rejected as well. The same holds for a name in backticks.

### Comments

Comments are used to store information in a SAPL document which is only intended for human readers and has no meaning for the PDP. Comments are simply ignored when the PDP evaluates a document.

SAPL supports single-line and multi-line comments. A single-line comment starts with `//` and ends at the end of the line, no matter which characters follow.

Sample Single-Line Comment

```
policy "test" // a policy for testing
```

Multi-line comments start with `/*` and end with `*/`. Everything in between is ignored.

Sample Multi-Line Comment

```
policy "test"
/* A policy for testing.
Remove before deployment! */
```

### JSON Data Types

SAPL is based on the **JavaScript Object Notation** or **JSON**, an [ECMA Standard](http://www.ecma-international.org/publications/files/ECMA-ST/ECMA-404.pdf) for the representation of structured data. Any value occurring within the SAPL language is a JSON data type, and any expression within a policy evaluates to a JSON data type. The types and their JSON notations are:

- Primitive Types 
  - **Number**: A signed decimal number, e.g., `-1.9`. There is no distinction between integer and floating-point numbers. In case an integer is expected (e.g., for a numeric index), the decimal number is rounded to an integer number.
  - **String**: A sequence of zero or more characters, written in double or single quotes, e.g., `"a string"` or `'a string'`.
  - **Boolean**: Either `true` or `false`.
  - **null**: Marks an empty value, `null`.
- Structured Types 
  - **Object**: An unordered set of name/value pairs. The name is a string. The value must be one of the available data types. It can also be an object itself. The name/value pair is also called an attribute of the object. E.g.

    { "firstAttribute" : "first value", "secondAttribute" : 123 }
  - **Array**: An ordered sequence of zero or more values of any JSON data type. E.g.

    \[ "A value", 123, {"attribute" : "value"} \]

### Expression Types

SAPL knows **basic expressions** and **operator expressions** (created from other expressions using operators).

A **basic expression** is either a

- **Value Expression**: a value explicitly defined in the corresponding JSON notation (e.g., `"a value"`)
- **Identifier Expression**: any [identifier](#identifiers), typically the name of a variable or an authorization subscription attribute (`subject`, `resource`, `action`, or `environment`)
- **Function Expression**: a function call (e.g., `simple.get_minimum(resource.array)`)
- **Relative Expression**: `@` or `#`, which refer to context-dependent values (current element and its position)
- **Grouped Expression**: any expression enclosed in parentheses, e.g., `(1 + 1)`

Each of these basic expressions can contain one or more **selection steps** (e.g., `subject.name`, which is the identifier expression `subject` followed by the selection step `.name` selecting the value of the `name` attribute). Additionally, a basic expression can contain a **filter component** (`|- Filter`) which will be applied to the evaluation result. If the expression evaluates to an array, instead of applying a filter, each item can be transformed using a **subtemplate component** (`:: Subtemplate`).

**Operator expressions** can be constructed using prefix or infix **operators** (e.g., `1 + subject.age` or `! subject.isBlocked`). SAPL supports infix and prefix operators. They may be applied in connection with any expression. An operator expression within parentheses (e.g., `(1 + subject.age)`) is a basic expression again and thus may contain selection steps, filter, or subtemplate statements.

### Value Expressions

A basic value expression is the simplest type. The value is denoted in the corresponding JSON format.

`true`, `false`, `null`, and `undefined` are value expressions as well as `"a string"` or any number (like `6` or `100.51`).

For denoting objects, the keys can be strings or bare identifiers, and the values can be any expression, e.g.

```sapl
{
    "id" : (3+5),
    "name" : string.toUpperCase(subject.name)
}
```

For arrays, the items can be any expression, e.g.

```sapl
[
    (3+5),
    subject.name
]
```

### Identifier Expressions

A basic identifier expression consists of any [identifier](#identifiers), typically the name of a variable or an authorization subscription attribute (i.e., `subject`, `resource`, `action`, or `environment`). Any [reserved identifier](#reserved-identifiers) is also valid here.

It evaluates to the variable’s or the subscription attribute’s value.

### Function Expressions

A basic function expression consists of a function name and any number of arguments between parentheses which are separated by commas. The arguments must be expressions, e.g.

```sapl
math.max(subject.clearance, (environment.threatLevel + 1))
```

Each function is available under its fully qualified name. The fully qualified name consists of exactly two identifiers separated by a period `.`: the library name (e.g., `string`) followed by the function name (e.g., `string.append`). A name with more than two parts is an error. A fully qualified name has at most 255 characters. Which function libraries are available depends on the configuration of the PDP. A call of a function that is not available, or with a number of arguments that no function of the name takes, is refused when the document is loaded.

[Imports](../2_9_Imports/) at the beginning of a SAPL document can be used to make functions available under shorter names. A basic import makes a function available under its simple name (e.g., `import string.append` makes `append` available). An aliased import provides an alternative name (e.g., `import string.append as add` makes it available as `add`).

If there are no arguments passed to the function, empty parentheses have to be denoted (e.g., `random_number()`).

If an argument evaluates to an error, the function is not called and the error is the result of the function call. The only exceptions are functions that declare that they accept errors. Such a function is called with the error as its argument, so that it can inspect or replace it. The standard libraries have four of them: `standard.onErrorMap`, `reflect.isError`, `reflect.isDefined` and `reflect.typeOf`. For example, `standard.onErrorMap(1/0, 999)` is `999`, while `standard.length(1/0)` is the error of the division.

When evaluating a function expression, the expressions representing the function call arguments are evaluated first. Afterward, the results are passed to the function as arguments. The expression evaluates to the function's return value.

For the conceptual model of functions (purity, determinism, safety in for-expressions) and how they differ from attribute finders, see [Functions and Attribute Finders](../2_8_FunctionsAndAttributes/).

### Relative Expressions

SAPL provides two relative expressions: `@` (relative value) and `#` (relative location).

These can be used in contexts characterized by an implicit loop, where they dynamically evaluate based on the current iteration:

- **`@` (relative value)**: References the current element's value
- **`#` (relative location)**: References the current element's position, i.e., an index (number) for arrays, or a key (string) for objects

Assuming the variable `array` contains an array with multiple numbers, the expression `array[?(@ > 10)]` can be used to return any element greater than 10. In this context, `@` evaluates to the array item for which the condition is currently checked, and `#` evaluates to its index.

The contexts in which `@` and `#` can be used are:

- Expressions within a condition step (`@` evaluates to the array item or attribute value, `#` evaluates to the index or key)
- Subtemplate (`@` evaluates to the current element, `#` evaluates to its index or key)
- Arguments of a filter function if `each` is used (`@` evaluates to the array item or attribute value to which the filter function is going to be applied, `#` evaluates to its index or key)
- Arguments of the filter function of a filter statement whose target expression has selection steps (`@` evaluates to the selected part to which the filter function is going to be applied, `#` evaluates to its index or key)

Where no array and no object is iterated, `#` is `undefined`. This is the case for a subtemplate or `each` applied to a value that is neither an array nor an object.

## Operators

SAPL provides a collection of arithmetic, comparison, logical, string and filtering operators, which can be used to build expressions from other expressions.

### Arithmetic Operators

Assuming `exp1` and `exp2` are expressions evaluating to numbers, the following operators can be applied. All of them evaluate to number.

- `+exp1` (unary plus, no-op)
- `-exp1` (negation)
- `exp1 * exp2` (multiplication)
- `exp1 / exp2` (division)
- `exp1 % exp2` (modulo)
- `exp1 + exp2` (addition)
- `exp1 - exp2` (subtraction)

An expression can contain multiple arithmetic operators. The order in which they are evaluated can be specified using **parentheses**, e.g., `(1 + 2) * 3`.

In case multiple operators are used without parentheses (e.g., `4 + 3 * 2`), the **operator precedence** determines how the expression is evaluated. Operators with higher precedence are evaluated first. The following precedence is assigned to arithmetic operators:

- `+` (unary plus), `-` (negation): precedence **10** (highest)
- `*` (multiplication), `/` (division), `%` (modulo): precedence **9**
- `+` (addition), `-` (subtraction): precedence **8**

As `*` has a higher precedence than `+`, `4 + 3 * 2` would be evaluated as `4 + (3 * 2)`.

Except for the unary operators, multiple operators with the same precedence (e.g., `5 - 2 + 1`) are **left-associative**, i.e., `5 - 2 + 1` is evaluated like `(5 - 2) + 1`. Unary operators are non-associative, i.e., `--1` needs to be replaced by `-(-1)`.

### Comparison Operators

1. Number comparison

   Assuming `exp1` and `exp2` are expressions evaluating to numbers, the following operators can be applied. All of them evaluate to `true` or `false`.
   1. `exp1 < exp2` (`true` if `exp2` is greater than `exp1`)
   2. `exp1 > exp2` (`true` if `exp1` is greater than `exp2`)
   3. `exp1 <= exp2` (`true` if `exp2` is equal to or greater than `exp1`)
   4. `exp1 >= exp2` (`true` if `exp1` is equal to or greater than `exp2`)
2. Equals and Not Equals

   Assuming `exp1` and `exp2` are expressions, the equals and not-equals operators can be used to compare the results:

   `exp1 == exp2` evaluates to `true` if the results are equal.

   `exp1 != exp2` evaluates to `true` if the results are not equal.

3. Regular Expression

   Assuming `exp1` and `exp2` are expressions evaluating to strings, the regular expression match operator can be used:

   `exp1 =~ exp2`

   The expression evaluates to `true` if the result of evaluating `exp1` matches the pattern contained in the result of evaluating `exp2`. The pattern must match the whole text: `"administrator" =~ "admin"` is `false`, `"administrator" =~ "admin.*"` is `true`. If `exp1` is not a string, the expression evaluates to `false`. If `exp2` is not a string or not a valid pattern, the expression evaluates to an error. A constant pattern that is not a string or not valid, such as `subject =~ 5`, is reported when the policy is compiled.

   Patterns are written in the syntax of the Rust [regex crate](https://docs.rs/regex/1.13.2/regex/#syntax) and are matched in time linear in the length of the text, without backtracking. A text the engine cannot search, because it is longer than the text limit or holds an unpaired surrogate, makes the expression an error. See [Regular Expressions](#regular-expressions) for the syntax and its limits.

4. `in` (element of)

   Assuming `exp1` is an expression and `exp2` is an expression evaluating to an array, the `in` operator can be used:

   `exp1 in exp2`

   The expression evaluates to `true` if the array `exp2` evaluates to contains the result of evaluating `exp1`. Otherwise, the expression evaluates to `false`.

5. `any in` / `all in` (collection membership)

   The `in` operator can be prefixed with `any` or `all` to check multiple values at once. The left-hand side must be an array:

   `exp1 any in exp2` evaluates to `true` if at least one element of `exp1` is contained in `exp2`. Evaluates to `false` if `exp1` is empty.

   `exp1 all in exp2` evaluates to `true` if every element of `exp1` is contained in `exp2`. Evaluates to `true` if `exp1` is empty (vacuously true).

   ```
   subject.roles any in resource.requiredRoles
   ["read", "write"] all in subject.permissions
   ```

6. Precedence and Associativity

   Comparison operators (`<`, `>`, `<=`, `>=`, `in`, `any in`, `all in`) have precedence **7**. The `has` operator (see below) has precedence **6.5**. Equality operators (`==`, `!=`, `=~`) have precedence **6**. This is important for combining them with logical operators (see below).

   All comparison and equality operators are **non-associative**, i.e., an expression may not contain multiple comparison operators (like `3 < var < 5`). However, they can be combined with logical operators which have a different precedence (thus, the faulty example could be replaced by `3 < var && var < 5`).

### Regular Expressions

SAPL uses the syntax of the Rust [regex crate](https://docs.rs/regex/1.13.2/regex/#syntax), version 1.13.2, for every regular expression: the `=~` operator, the functions of the `patterns` library, the `pattern` and `patternProperties` keywords of [JSON schemas](../2_10_Schemas/#patterns-in-schemas), the `=~` conditions of the content filter of the [Spring integration](../6_3_Spring/), and the `text with regex` matcher of the [test language](../5_5_Matchers/). The engine uses the crate through the library [rustregex4j](https://github.com/heutelbeck/rustregex4j). The engine matches in time linear in the length of the text and never backtracks, even if the pattern or the text comes from the authorization subscription. Up to SAPL 4.1.x, patterns followed `java.util.regex`. The changelog lists the differences.

#### Whole Text or Any Part

The `=~` operator, the `=~` conditions of the content filter and the `text with regex` matcher match the whole text: `"administrator" =~ "admin"` is `false`, `"administrator" =~ "admin.*"` is `true`. The `pattern` and `patternProperties` keywords of JSON schemas match if the pattern matches any part of the text, as the JSON Schema specification demands. The functions of the `patterns` library state in their documentation whether they match the whole text or search it.

#### Syntax

- Look-ahead, look-behind, backreferences and atomic groups do not exist. A pattern that uses them is invalid. There are no possessive quantifiers either: `a*+` is a repetition of `a*`.
- The classes `\d`, `\w`, `\s` and the word boundary `\b` follow Unicode: `\d` holds every decimal digit such as the Arabic-Indic `٣`, `\w` every letter, mark and digit such as `é`. To restrict them to ASCII, use `(?-u:\d)`, `(?-u:\w)` and `(?-u:\b)`, or explicit classes such as `[0-9]` and `[A-Za-z0-9_]`. The POSIX classes such as `[[:alpha:]]` hold ASCII characters only. Unicode classes such as `\p{L}`, `\p{Lu}`, `\p{Nd}` or `\p{Greek}` select scripts and categories, also in their long forms such as `\p{Letter}`.
- `(?i)` matches without regard to case by the simple case folding of Unicode.
- A backslash escapes only characters that have a meaning in patterns, such as `\.`, `\*` or `\-`. A backslash before a letter or digit without a meaning, such as `\h`, `\Z` or `\1`, makes the pattern invalid. There is no quoted section `\Q...\E`; escape each metacharacter instead. Within a class, `&&`, `--` and `~~` are the intersection, difference and symmetric difference of classes, so `[a-z&&[^aeiou]]` holds the consonants.
- `.` matches every character except the line feed, `^` and `$` match at the start and the end of the text only. The flags `(?s)` and `(?m)` change this.

#### Limits

Every pattern and every text is bounded, so that no pattern and no text can exhaust the time or memory of the engine:

| Limit | Default | Compiler option |
|---|---|---|
| Length of a pattern | 1024 bytes in UTF-8 | [`regexMaxPatternBytes`](../2_2_PDPConfiguration/#regexMaxPatternBytes) |
| Size of the compiled pattern | 256 kilobytes | [`regexSizeLimitKilobytes`](../2_2_PDPConfiguration/#regexSizeLimitKilobytes) |
| Length of a text matched against a pattern | 65536 bytes in UTF-8 | [`regexMaxTextBytes`](../2_2_PDPConfiguration/#regexMaxTextBytes) |
| Nesting of groups, classes and repetitions | 64 levels | [`regexNestLimit`](../2_2_PDPConfiguration/#regexNestLimit) |
| Cache of the lazy DFA per search | 2048 kilobytes | [`regexDfaSizeLimitKilobytes`](../2_2_PDPConfiguration/#regexDfaSizeLimitKilobytes) |

A kilobyte is 1024 bytes. The compiler options apply to the `=~` operator and to the patterns of enforced schemas. The function libraries, the content filter of the Spring integration and the test language always use the defaults.

Repetitions are expanded when a pattern is compiled, so nested repetitions multiply: `(?:a{1000}){1000}` is too large. A bounded repetition copies the Unicode class for each occurrence. The compiled size depends on the target architecture. For example, `\w{1,5}` fits the default size budget on 32-bit WASI and 64-bit Linux, and `\w{1,32}` exceeds it on both. An unbounded repetition such as `\w+` or `\p{L}*` does not copy the class and is always small. For a bounded repetition, restrict the class to ASCII or name the characters: `(?-u:\w){1,1000}`, `[A-Za-z0-9_]{3,32}` and `[0-9]{1,1000}` are small.

An invalid pattern, or one beyond these limits, is reported with the reason the parser gives: a constant pattern in a policy when the policy is compiled, a pattern computed at evaluation time as an error of the expression. A text beyond the text limit, or one holding an unpaired surrogate, makes the match an error: the `=~` operator and the functions of the `patterns` and `jsonschema` libraries evaluate to an error, an enforced schema yields an error, and a content filter condition denies access. Such a text is never treated as a non-match, so that a negated pattern cannot let it through.

### Key Membership Operator

The `has` operator checks whether an object contains a key or keys.

1. `exp1 has exp2` evaluates to `true` if the object `exp1` contains the string key `exp2`. Non-object left-hand sides (arrays, strings, numbers, Booleans, null, undefined) return `false`. The right-hand side must be a string. Non-string values produce an error. If either side is `undefined`, the result is `false`.

2. `exp1 has any exp2` evaluates to `true` if the object `exp1` contains at least one key from the string array `exp2`. Returns `false` for an empty array.

3. `exp1 has all exp2` evaluates to `true` if the object `exp1` contains all keys from the string array `exp2`. Returns `true` for an empty array (vacuously true).

```
// Single key check
closureResult has "dept_0"

// Any key from array
user.permissions has any ["read", "write", "admin"]

// All keys required
config has all ["host", "port", "protocol"]
```

The `has` operator has precedence **6.5** (between comparison and equality). This means `obj has "key" == true` parses as `(obj has "key") == true`.

### Logical Operators

Assuming `exp1` and `exp2` are expressions evaluating to `true` or `false`, the following operators can be applied. The new expression evaluates to `true` or `false`:

- `!exp1` (negation), precedence **10** (highest)
- `exp1 & exp2` (AND), precedence **5**
- `exp1 ^ exp2` (XOR), precedence **4**
- `exp1 | exp2` (OR), precedence **3**
- `exp1 && exp2` (AND), precedence **2**
- `exp1 || exp2` (OR), precedence **1** (lowest)

SAPL provides two forms of AND (`&`, `&&`) and two forms of OR (`|`, `||`). Both forms produce identical authorization decisions. They differ in two ways: precedence and streaming stratum behavior.

#### Precedence

`&` and `|` bind tighter than `&&` and `||`. For example, `a && b | c` is parsed as `a && (b | c)`, not `(a && b) | c`.

This allows policy authors to group conditions naturally without parentheses. For example:

```sapl
(subject.role == "doctor" | subject.role == "nurse") && resource.type == "patient_record"
```

can be written without parentheses as:

```sapl
subject.role == "doctor" | subject.role == "nurse" && resource.type == "patient_record"
```

because `|` binds tighter than `&&`.

The XOR operator (`^`) always evaluates both operands since both are needed to determine the result.

`&&`, `||`, `&`, `|`, and `^` are left-associative. `!` is non-associative, i.e., `!!true` must be replaced by `!(!true)`.

#### Cost-Stratified Short-Circuit Evaluation

All AND and OR operators (`&`, `&&`, `|`, `||`) use **cost-stratified short-circuit evaluation**. The engine categorizes operands into three cost strata (constants, pure expressions, streaming expressions) and evaluates cheaper strata first, regardless of operand position in the source. If a cheaper operand short-circuits the result, more expensive operands are never evaluated and their subscriptions are never created.

This cross-strata short-circuit applies equally to all four operators. There is no way to override it, and no reason to: if a constant or pure expression already determines the result, subscribing to an attribute finder would be wasted work.

```sapl
false & <pip.a> & <pip.b>
```

Neither PIP is ever contacted. The constant `false` short-circuits the AND across strata, regardless of whether `&` or `&&` is used.

Only the dominating value short-circuits: `false` for AND, `true` for OR. An operand that is not `true` or `false`, an error, `undefined`, or any other non-Boolean value, does not short-circuit. AND and OR follow Kleene strong three-valued logic, in which errors and undefined are treated alike as a third value, *unknown*. A dominating `false` (AND) or `true` (OR) in any operand wins regardless of position or stratum, so `(1/0 > 0) || true` is `true`, not an error. The result is an error only when no operand carries the dominating value.

For the full evaluation rules, examples, and implications for attribute finder subscriptions, see [Evaluation Semantics](../2_11_EvaluationSemantics/).

#### Lazy vs Eager: Subscription Strategy Within the Streaming Stratum

The `&`/`|` vs `&&`/`||` choice only matters when multiple attribute finder subscriptions survive the cross-strata gate. When the engine has determined that it needs to subscribe to multiple streaming sources, the operator form controls how it manages those subscriptions:

- `&&` / `||` (**lazy**, resource-optimized): Subscribes to attribute sources one at a time. If one source short-circuits the result, the next source is never subscribed to. This minimizes the number of concurrent PDP connections and network resources consumed.

- `&` / `|` (**eager**, latency-optimized): Subscribes to all attribute sources in parallel immediately. The result is updated as soon as any source emits a new value. This trades higher resource consumption for lower latency.

```sapl
subject.isActive & <pip.a> & <pip.b>
```

If `subject.isActive` is `false` at runtime, neither PIP is contacted (pure gates streaming, same as `&&`). If `subject.isActive` is `true`, both PIPs are subscribed in parallel. With `&&` instead, PIP A would be subscribed first, and PIP B only if A does not short-circuit.

A policy using `&` produces the same authorization decisions as one using `&&` (given the same precedence grouping). The difference is purely in runtime behavior. Choosing between the two forms will never change whether access is granted or denied.

**When to use which form:** Use `&&` / `||` when minimizing concurrent attribute subscriptions is important, for example when attribute finders connect to rate-limited external services. Use `&` / `|` when low decision latency matters more than connection count, for example when combining multiple fast attribute sources where waiting sequentially would add unnecessary delay.

### String Concatenation

The operator `+` concatenates two strings, e.g., `"Hello" + " World!"` evaluates to `"Hello World!"`.

String concatenation is applied if the left operand is an expression evaluating to a string. If the right expression evaluates to a string as well, the two strings are concatenated. Otherwise, the text form of the right value is appended, as error messages write values too. Numbers have one lossless text representation for each numeric value. For example, `"n=" + 1.50` yields `"n=1.5"`, and `standard.toString(1E+3)` yields `"1000"`. Zero is written as `0`. Nonzero absolute values from `1e-6` inclusive to `1e21` exclusive use plain decimal notation. Smaller or larger magnitudes use scientific notation, for example `1E-7` or `1E+21`.

#### Selection Steps

SAPL provides an easy way of accessing attributes of an object (or items of an array). The **basic access** mechanism has a similar syntax to programming languages like JavaScript or Java (e.g., `object.attribute`, `user.address.street` or `array[10]`). Beyond that, SAPL offers **extended possibilities** for expressing more sophisticated queries against JSON structures (e.g., `persons[?(@.age >= 50)]`).

### Overview

The following table provides an overview of the different types of selection steps.

Given that the following object is stored in the variable `object`:

Structure of `object`

```json
{
    "key" : "value1",
    "array1" : [
        { "key" : "value2" },
        { "key" : "value3" }
    ],
    "array2" : [
        1, 2, 3, 4, 5
    ]
}
```

| Expression                                                  | Returned Value                                                                                                                         | Explanation                                                                                                                                     |
|-------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------|
| `object.key`  <br>`object["key"]`                            | `"value1"`                                                                                                                             | **Key step** in dot notation and bracket notation                                                                                               |
| `object.array1[0]`                                          | `{ "key" : "value2" }`                                                                                                                 | **Index step**                                                                                                                                  |
| `object.array2[-1]`                                         | `5`                                                                                                                                    | **Index step** with negative value n returns the n-th last element                                                                              |
| `object.*`  <br>`object[*]`                                 | ["value1",<br>      [<br>        { "key" : "value2" },<br>        { "key" : "value3" }<br>      ],<br>      [ 1, 2, 3, 4, 5 ]<br>    ] | **Wildcard step** applied to an object, it returns an array with the value of each attribute. Applied to an array, it returns the array itself |
| `object.array2[0:-2:2]`                                     | `[ 1, 3 ]`                                                                                                                             | **Array slicing step** starting from first to second last element with a step size of two                                                       |
| `object..key`  <br>`object..["key"]`                         | `[ "value1", "value2", "value3" ]`                                                                                                     | **Recursive descent step** looking for an attribute                                                                                             |
| `object..[0]`                                               | `[ { "key" : "value2" }, 1 ]`                                                                                                          | **Recursive descent step** looking for an array index                                                                                           |
| `object.array2[(3+1)]`                                      | `5`                                                                                                                                    | **Expression step** that evaluates to number (index); can also evaluate to an attribute name                                                   |
| `object.array2[?(@>2)]`                                     | `[ 3, 4, 5 ]`                                                                                                                          | **Condition step** that evaluates to true/false, `@` references the current item, `#` its index/key. Can also be applied to an object           |
| `object.array2[2,3]`                                        | `[ 3 , 4 ]`                                                                                                                            | **Union step** for more than one array index                                                                                                    |
| `object["key","array2"]`                                    | `[ "value1", [ 1, 2, 3, 4, 5 ] ]`                                                                                                      | **Union step** for more than one attribute                                                                                                      |

*Table 1. Selection Steps Overview*

### Basic Access

The basic access syntax is quite similar to accessing an object’s attributes in JavaScript or Java:

- **Attributes of an object** can be accessed by their key (**key step**) using the *dot notation* (`resource.key`) or the *bracket notation* (`resource["key"]`). Both expressions return the value of the specified attribute. For using the dot notation, the specified key must be an [identifier](#identifiers). Otherwise, the bracket notation with a string between square brackets is necessary, e.g., if the key contains whitespace characters (`resource["another key"]`).
- **Indices of an array** may be accessed by putting the index between square brackets (**index step**, `array[3]`). The index can be a negative number `-n`, which evaluates to the `n`\-th element from the end of the array, starting with -1 as the last element's index. `array[-2]` would return the second last element of the array `array`.

**Handling missing data:**

- **Missing keys:** When a key step accesses an attribute that doesn't exist in an object, the result is `undefined`. This allows policies to gracefully handle optional attributes using conditional logic.
- **Out-of-bounds indices:** When an index step accesses an array index that doesn't exist (either beyond the array length or more negative than the array allows), an error is returned. Unlike missing object keys, out-of-bounds array access is treated as a programming error since array lengths are typically known or should be checked beforehand.

Multiple selection steps can be **chained**. The steps are evaluated from left to right. Each step is applied to the result returned from the previous step.

{: .info }
**Example** <br /><br />The expression `object.array\[2\]` first selects the attribute with key array from the object `object` (first step). Then it returns the third element (index 2) of that array (second step). |


### Extended Possibilities

SAPL supports querying for specific parts of a JSON structure. Except for an **expression step**, all of these steps return an array since the number of elements found can vary. Even if only a single result is retrieved, the expression returns an array containing one item.

#### Expression Step `[(Expression)]`

An expression step returns the value of an attribute with a key or an array item with an index specified by an expression. `Expression` must evaluate to a string or a number. If `Expression` evaluates to a string, the step selects like a key step with this key: applied to an object it returns the value of the attribute, and applied to an array it returns the values of the attribute in the items that are objects (see [Attribute Selection on Array](#attribute-selection-on-array)). If `Expression` evaluates to a number, the step selects like an index step with this index and can only be applied to an array. The number must be an integer. A number with a fraction (e.g., `1.5`) is an error.

`Expression` must not depend on an attribute finder (`<...>`). A document with such an expression step is refused when it is loaded.


> The expression step can be used to refer to custom variables (`object.array[(anIndex+2)]`) or apply functions (`object.array[(standard.length(object.array) - 1)]` returns the last item).


#### Wildcard Step `.*` or `[*]`

A wildcard step can be applied to an object or an array. When applied to an object, it returns an array containing all attribute values. As attributes of an object have no order, the sorting of the result is not defined. When applied to an array, the step just leaves the array untouched.


> Applied to an object
>```sapl
> {
>   "key1":"value1",
>   "key2":"value2"
> }
>```
> the selection step `.*` or `[*]` returns the following array: `["value1", "value2"]` (possibly with a different sorting of the items). Applied to an array `[1, 2, 3]`, the selection step `.*` **or** `[*]` returns the original array `[1, 2, 3]`.


#### Recursive Descent Step `..key`, `..["key"]`, `..[1]`, `..*` or `..[*]`

Looks for the specified key or array index in the current object or array and, recursively, in its children (i.e., the values of its attributes or its items). The recursive descent step can be applied to both an object and an array. It returns an array containing all attribute values or array items found. If the specified key is an asterisk (`..*` **or** `..[*]`, wildcard), all attribute values and array items in the whole structure are returned.

As attributes of an object are not sorted, the order of items in the result array may vary.

{: .info }
**Depth limit:** To prevent runaway recursion on deeply nested structures, recursive descent is limited to a maximum depth of 500 levels. If this limit is exceeded, an error is returned.


> Applied to an `object`
>
>```sapl
> {
>   "key" : "value1",
>   "anotherkey" : {
>       "key" : "value2"
>   }
> }
>```
>
> The selection step `object..key` returns the following array: `["value1", "value2"]` (any attribute value with key `key`, the items may be in a different order).
>
> The wildcard selection step `object..*` **or** `object..[*]` returns `["value1", {"key":"value2"}, "value2"]` (recursively each attribute value and array item in the whole structure `object`, the sorting may be different).


#### Condition `[?(Condition)]`

Condition steps return an array containing all attribute values or array items for which `Condition` evaluates to `true`. It can be applied to both an object (then it checks each attribute value) and an array (then it checks each item). `Condition` must be an expression in which [relative expressions](#relative-expressions) `@` and `#` can be used. `@` evaluates to the current attribute value or array item, and `#` to its key or index. Both can be followed by further selection steps.

As attributes have no order, the sorting of the result array of a condition step applied to an object is not specified.

`Condition` must evaluate to `true` or `false` for every attribute value or array item. Any other result is an error. An empty object or array has nothing to check and yields an empty array. Applied to a value that is neither an object nor an array, a condition step is an error.

`Condition` must not depend on an attribute finder (`<...>`). A document with such a condition step is refused when it is loaded.


> Applied to the array `[1, 2, 3, 4, 5]`, the selection step `[?(@ > 2)]` returns the array `[3, 4, 5]` (containing all values that are greater than 2).


#### Array Slicing `[Start:Stop:Step]`

The slice contains the items with indices between `Start` and `Stop`, with `Start` being inclusive and `Stop` being exclusive. `Step` describes the distance between the elements to be included in the slice, i.e., with a `Step` of 2, only each second element would be included (with `Start` as the first element's index). All parts except the first colon are optional. `Step` defaults to 1.

**Default values:** When `Step` is positive (or omitted), `Start` defaults to `0` and `Stop` defaults to the array length. When `Step` is negative, `Start` defaults to the last index and `Stop` defaults to before the first element, allowing the slice to traverse the array in reverse. A `Step` of `0` selects no elements, so the result is an empty array.

**Negative indices:** Both `Start` and `Stop` support negative indices, which count from the end of the array. For example, `-1` refers to the last element, `-2` to the second-to-last, and so on. These indices are converted to their positive equivalents before slicing. A `Start` or `Stop` outside the array stands for the end of the array it lies beyond.

**How slicing works:** The `Step` value determines both the direction and stride of iteration:

- **Positive step:** Iteration proceeds forward from `Start` toward `Stop`, selecting every `Step`-th element
- **Negative step:** Iteration proceeds backward from `Start` toward `Stop`, selecting every `|Step|`-th element

If the direction of `Step` is inconsistent with the range (e.g., trying to go forward when `Start > Stop`, or backward when `Start < Stop`), the result is an empty array.

{: .warning }
**Changed in SAPL 4.0:** In SAPL 3.x, negative step values did not reverse iteration direction. Starting with SAPL 4.0, a negative step now iterates backward through the array. For example, `[::-1]` previously returned elements in their original order, but now returns the array reversed. Review any policies using negative step values when upgrading.

**Examples:**

> Applied to `[0, 1, 2, 3, 4, 5, 6, 7, 8, 9]`:
> - `[1:4]` returns `[1, 2, 3]` (elements from index 1 up to, but not including, index 4)
> - `[::3]` returns `[0, 3, 6, 9]` (every third element, starting from the beginning)
> - `[::-1]` returns `[9, 8, 7, 6, 5, 4, 3, 2, 1, 0]` (all elements in reverse order)
> - `[::-3]` returns `[9, 6, 3, 0]` (every third element, in reverse)
> - `[5:2:-1]` returns `[5, 4, 3]` (from index 5 down to, but not including, index 2)
> - `[1:5:-1]` returns `[]` (empty, cannot go backward from 1 to 5)
> - `[-3:]` returns `[7, 8, 9]` (the last three elements)
> - `[:-3]` returns `[0, 1, 2, 3, 4, 5, 6]` (all but the last three elements)
> - `[20::-2]` returns `[9, 7, 5, 3, 1]` (a start beyond the array begins at the last element)
> - `[::0]` returns `[]` (a step of 0 selects no elements)


#### Index Union `[index1, index2, …​]`

By using the bracket notation, a set of multiple array indices (numbers) can be denoted separated by commas. This returns an array containing the items of the original array if the item’s index is contained in the specified indices. Since a **set** of indices is specified, the indices' order is ignored, and duplicate elements are removed. The result array contains the specified elements in their original order. Indices that do not exist in the original array are ignored.


> Both `[3, 2, 2]` and `[2, 3]` return the same result.


#### Attribute Union `["attribute1", "attribute2", …​]`

By using the bracket notation, a set of multiple attribute keys (strings) can be denoted separated by commas. This returns an array containing the values of the denoted attributes, in the order in which the keys are written. Since a **set** of attribute keys is specified, a key that is written more than once selects its value once, at its first position. Attributes that do not exist are ignored.


> `["b", "a"]` returns the value of `b` before the value of `a`. Both `["a", "a", "b"]` and `["a", "b"]` return the same result.

#### Attribute Selection on Array

Although arrays do not have attributes (they have items), a key step can be applied to an array (e.g., `array.value`). This will loop through each item of the array and look for the specified attribute in this item. An array containing all values of the attributes found is returned. In other words, the selection step is not applied to the result of the previous step (the array) but to each item of the result, and the (sub-)results are concatenated. In case an array item is no object or does not contain the specified attribute, it is skipped.


> Applied to an object
>
>```sapl
> {
>   "array":[
>       {"key":"value1"},
>       {"key":"value2"}
>   ]
> }
>```
>
> `array.key` returns the following array: `["value1", "value2"]` (the value of the `key` attribute of each item of `array`).


#### Attribute Finder `.<finder.name>`

In SAPL, it is possible to receive attributes that are not contained in the authorization subscription. Those attributes can be provided by external PIPs and obtained through attribute finders.

The standard attributes in SAPL are intended to gather more information in regard to a given JSON value, i.e., the subject, action, resource, environment objects in the subscription, or any other JSON value.

A standard attribute finder is called via the selection step `.<finder.name>`. Where `finder.name` either is a fully qualified attribute finder name or can be a shorter name if imports are used (the finder name or the library alias followed by a period `.` and the finder name). Any number of selection steps can be appended after such a step.

An attribute accessed this way is treated as a subscription. I.e., the PDP will subscribe to the data source, and whenever a new value is returned, the policy is reevaluated, and a new decision is calculated.

The attribute finder receives the result of the previous selection as an argument and returns a JSON value. Optionally, an attribute finder may be supplied with a list of parameters: `.<finder.name(p1,p2,...)>`. Additionally, an attribute finder may accept options in brackets: `.<finder.name[optionsExpression]>`. The options expression is evaluated and passed to the attribute finder alongside the regular parameters.

Attribute finders may be nested: `subject.<finder.name2>.<finder.name(p1,action.<finder.name3>,…​)>`. Here, whenever the attributes with `name2` and `name3` all have an initial result, and whenever one of the results change, the attribute with name `name` is re-subscribed with the new input parameters.

An environment attribute finder is an attribute finder intended for accessing information possibly independent of subscription data, e.g., current time or an organization-wide emergency level. These environment attributes are not to be confused with the data which is contained in the environment object in the subscription. The data contained there is environment data provided by the PEP from its application context at subscription time and may not be accessible from the PDP otherwise. Environment attributes do not require a left-hand input and can be accessed without a leading value, variable, or sequence of selection steps: `<organization.emergencyLevel>` may refer to a stream indicating an emergency level in an organization. Analogous to standard attributes, these attributes may be parameterized and nested.

All attribute finders may be followed by arbitrary selection steps.

In some scenarios, it may not be the right thing to subscribe to attributes, but to just retrieve the data once on subscription time. For this, SAPL offers the head operator for both standard and environment attributes. Prepending the pipe symbol `|` in front of an attribute finder step will only return the first value returned by the attribute finder. E.g.: `subject.id.|<geo.location>`. However, such an attribute may still return a stream if used with nested attributes which do not employ the head operator.


> Assuming a doctor should only be allowed to access patient data from patients on her unit. The following expression retrieves the unit (attribute finder `hospital_units.by_patientid`) by the requested patient id (`action.patientid`) and selects the id of the supervising doctor (`.doctorid`):
>
> action.patientid.<hospital_units.by_patientid>.doctorid


For the conceptual model of attribute finders, streaming, and the attribute broker, see [Functions and Attribute Finders](../2_8_FunctionsAndAttributes/).

## Filtering

SAPL provides syntax elements filtering values by applying **filters**, and that can potentially modify the value.

Filters can only be applied to basic expressions (remember that an expression in parentheses is a basic expression). Filtering is denoted by the `|-` operator after the expression. Which **filter function** is applied in what way can be defined by a **simple filtering component** or by an **extended filtering component**, which consists of several filter statements.

### Filter Functions

SAPL provides three **built-in filter functions**:

filter.remove

Removes a whole attribute (key and value pair) of an object or an item of an array without leaving a replacement.

filter.replace(replacement)

Replaces an attribute or an element by the result of evaluating the expression `replacement`.

filter.blacken(discloseLeft=0, discloseRight=0, replacement="X")

Replaces each char of an attribute or item (which must be a string) by `replacement`, leaving `discloseLeft` chars from the beginning and `discloseRight` chars from the end unchanged. By default, no chars are visible, and each char is replaced by `X`.


> `filter.blacken` could be used to reveal only the first digit of the credit card number and replace the other digits by `X`.



> `filter.remove`, `filter.replace` and `filter.blacken` are part of the library `filter`. Importing a function, for example through `import filter.blacken`, makes it available under its simple name.


Example:

We take the following object:

Object Structure

```sapl
{
    "value" : "aValue",
    "id" : 5
}
```

If value is removed, the resulting object is ```{ "id" : 5 }```.

If instead ```filter.replace``` is applied to value with the Expression null, the resulting object is ```{ "value" : null, "id" : 5 }```.

If the function ```filter.blacken``` is applied to value without specifying any arguments, the result would be ```{ "value" : "XXXXXX", "id" : 5 }```.

### Simple Filtering

A simple filter component applies a **filter function** to the preceding value. The syntax is:

```
BasicExpression |- Function
```

`BasicExpression` is evaluated to a value, the function is applied to this value, and the result is returned. If no other arguments are passed to the function, the empty parentheses `()` after the function name can be omitted.

In case `BasicExpression` evaluates to an array or an object, the whole array or object is passed to the filter function. The **keyword** `each` before `Function` can be used to apply the function to each array item or to each attribute value instead:

```
Expression |- each Function
```

Example:

Let us assume our resource contains an array of credit card numbers:

```sapl
{
    "numbers": [
        "1234123412341234",
        "2345234523452345",
        "3456345634563456"
    ]
}
```

The function ```filter.blacken(1)``` without any additional parameters takes a string and replaces everything by ```X``` except the first character. We can receive the blackened numbers through the basic expression ```resource.numbers |- each filter.blacken(1)```:

```sapl
[
    "1XXXXXXXXXXXXXXX",
    "2XXXXXXXXXXXXXXX",
    "3XXXXXXXXXXXXXXX"
]
```
Without the keyword `each`, the function `filter.blacken` would be applied to the array itself, resulting in an error, as stated above, `filter.blacken` can only be applied to a string.

In the arguments of `Function`, `@` and `#` reference each item or attribute value and its index or key if `each` is used: `[5, 6] |- each filter.replace(#)` evaluates to `[0, 1]`. Without `each`, a simple filter binds neither. They keep what they reference around the filter expression, and are undefined if nothing binds them there.

### Extended Filtering

Extended filtering can be used to state more precisely how a value should be altered.

E.g., the expression

```sapl
resource |- { @.credit_card : filter.blacken }
```

would return the original resource except for the value of the attribute `credit_card` being blackened.

Extended filtering components consist of one or more **filter statements**. Each filter statement has a target expression and specifies a filter function that shall be applied to the attribute value (or to each of its items if the keyword `each` is used). The basic syntax is:

```sapl
Expression |- { 
				FilterStatement, 
				FilterStatement, 
				... 
}
```

The syntax of a filter statement is:

```sapl
each TargetRelativeExpression : Function
```

`each` is an optional keyword. If used, `Function` is applied to each item of the selected array or to each attribute value of the selected object, instead of to the array or object as a whole. A selected value that is neither an array nor an object is filtered as it is.

`TargetRelativeExpression` contains a basic relative expression starting with `@`. The character `@` references the result of the evaluation of `Expression`, so attributes of the value to filter can be accessed easily. Bear in mind that attribute finder steps are not allowed at this place. The value of the attribute selected by the target expression is replaced by the result of the filter function.

In the arguments of `Function`, `@` references the part selected by the target expression, and `#` its index or key. `[10, 20] |- { @[*] : filter.replace(#) }` evaluates to `[0, 1]`, and `{"a": 1} |- { @.a : filter.replace(#) }` to `{"a": "a"}`. With `each`, they reference each item and its index or key. A filter statement whose target expression is `@` alone and that has no `each` binds neither, like a simple filter.

In an expression step of the target expression, `@` references the value to filter as a whole: `{"i": 1, "l": [1, 2, 3]} |- { @.l[(@.i)] : filter.remove }` evaluates to `{"i": 1, "l": [1, 3]}`. After a step that selects several parts (a wildcard, a union, a slice or a condition), `@` references the part at hand and `#` its index or key: `[[1, 2], [3, 4]] |- { @[*][(#)] : filter.remove }` evaluates to `[[2], [3]]`.

A target expression that selects several parts applies `Function` to each of them where it stands: `{"key1": 1, "key2": 2} |- { @.* : filter.replace(0) }` evaluates to `{"key1": 0, "key2": 0}`. The keyword `each` is not needed for this.

A recursive descent step with a key or an index in a target expression does not look inside a part it has selected: `{"a": {"a": 1}} |- { @..a : filter.replace("x") }` evaluates to `{"a": "x"}`, while the selection `{"a": {"a": 1}}..a` returns `[{"a": 1}, 1]`. A recursive wildcard in a target expression applies `Function` from the inside out, to the parts of an array or object first and then to the array or object itself: `{"a": {"b": 1}} |- { @..* : filter.replace("x") }` evaluates to `{"a": "x"}`.

The filter statements are applied successively from top to bottom.

### Custom Filter Functions

Any function available in SAPL can be used in a filter statement. Hence, it is easy to add custom filter functions.

When used in a filter statement, the value to filter is passed to the function as its first argument. Consequently, the arguments specified in the function call are passed as second, third, etc., arguments.


> Assuming a filter function `roundto` should round a value to the closest multiple of a given number, e.g., `207 |- roundto(100)` should return `200`. In its definition, the function needs two formal parameters. The first parameter is reserved for the original value and the second one for the number to round to.


## Subtemplate

A subtemplate applies a template expression to a value, enabling transformation of data structures. The subtemplate is denoted after a double colon using the `::` operator. A subtemplate component is an optional part of a basic expression.

E.g., the basic expression:

```
resource.patients :: { "name" : @.name }
```

This expression would return the `patients` array from the resource but with each item containing only one attribute `name`.

The subtemplate syntax is:

```
Value :: Expression
```

The `Expression` represents the replacement template. Within this expression, the relative expressions `@` and `#` can be used:

- **`@` (relative value)**: References the current element being transformed
- **`#` (relative location)**: References the current position, i.e., index for arrays, key for objects

**Subtemplate behavior:**

- **Arrays:** The template is mapped over each array element. For each item, `Expression` is evaluated with `@` referencing that item and `#` referencing its index (0, 1, 2, ...). The result is an array of the transformed elements. Empty arrays remain empty.

- **Objects:** The template is mapped over each object value. For each entry, `Expression` is evaluated with `@` referencing the value and `#` referencing the key (as a string). The result is an **array** containing the transformed values. Empty objects return an empty array.

- **Undefined results:** A result of the template that is `undefined` is left out of the array, as an array leaves out an element that is `undefined`. `[{"x": 1}, {"y": 2}] :: @.x` evaluates to `[1]`.

- **Scalar values:** The template is applied directly to the value, with `@` referencing that value. `#` is `undefined`, as no array and no object is iterated. The result is the evaluation of the template expression.

- **Error and undefined values:** Error and undefined values are propagated without applying the template.

`Expression` must not depend on an attribute finder (`<...>`). A document with such a subtemplate is refused when it is loaded.

**Example: Array transformation**

Given the variable `array` contains the following array:

```json
[
    { "id" : 1 },
    { "id" : 2 }
]
```

The basic expression

```sapl
array :: {
    "aKey" : "aValue",
    "identifier" : @.id
}
```

would evaluate to:

```json
[
    {"aKey" : "aValue", "identifier" : 1 },
    {"aKey" : "aValue", "identifier" : 2 }
]
```

**Example: Using `#` for index access**

The `#` symbol provides access to the current index (for arrays) or key (for objects):

```sapl
[10, 20, 30] :: #
```

evaluates to `[0, 1, 2]` (the indices).

```sapl
[10, 20, 30] :: (@ + #)
```

evaluates to `[10, 21, 32]` (each value plus its index).

{: .warning }
**Operator precedence:** The `::` operator binds tighter than arithmetic and comparison operators. This means `[1, 2, 3] :: @ * 2` parses as `([1, 2, 3] :: @) * 2`, not `[1, 2, 3] :: (@ * 2)`. Always use parentheses around complex template expressions: `[1, 2, 3] :: (@ * 2)`, `array :: (@ > 5)`, etc. A template can start with a prefix operator without parentheses: `flags :: !@` negates each element and `[1, 2, 3] :: -@` evaluates to `[-1, -2, -3]`.

**Example: Object transformation**

When a subtemplate is applied to an object, it iterates over the object's values and returns an **array**:

Given the variable `scores` contains:

```json
{
    "alice" : 95,
    "bob" : 87,
    "carol" : 92
}
```

The expression `scores :: @` returns `[95, 87, 92]` (an array of values).

The expression `scores :: #` returns `["alice", "bob", "carol"]` (an array of keys).

The expression:

```sapl
scores :: { "player" : #, "score" : @ }
```

returns an array of objects:

```json
[
    { "player" : "alice", "score" : 95 },
    { "player" : "bob", "score" : 87 },
    { "player" : "carol", "score" : 92 }
]
```

**Example: Scalar transformation**

Given the variable `temperature` contains the number `21.5`.

The basic expression

```sapl
temperature :: {
    "value" : @,
    "unit" : "celsius"
}
```

would evaluate to:

```json
{
    "value" : 21.5,
    "unit" : "celsius"
}
```

Note: A number is not iterated, so `@` references the number itself and `#` is `undefined`. An object is never treated this way. The template is applied to each of its values, as shown above.
