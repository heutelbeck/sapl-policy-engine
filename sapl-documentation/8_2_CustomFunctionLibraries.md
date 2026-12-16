---
layout: default
title: Custom Function Libraries
parent: Extending SAPL
nav_order: 802
---

## Custom Function Libraries

The standard functions can be extended by custom function libraries. SAPL functions are pure data transformations. They must not perform IO operations or access external resources.

### Declaring a Function Library

A class annotated with `@FunctionLibrary` is recognized as a function library:

| Attribute              | Description                                              | Default          |
|------------------------|----------------------------------------------------------|------------------|
| `name`                 | Library name as used in SAPL policies (e.g., `"time"`)   | Java class name  |
| `description`          | Short description for documentation                      | `""`             |
| `libraryDocumentation` | Detailed documentation (supports Markdown)               | `""`             |

```java
@FunctionLibrary(name = "sample", description = "A sample function library")
public class SampleFunctionLibrary {
    ...
}
```

### Declaring Functions

Methods annotated with `@Function` are exposed as SAPL functions:

| Attribute      | Description                                           | Default          |
|----------------|-------------------------------------------------------|------------------|
| `name`         | Function name in SAPL (overrides Java method name)    | Method name      |
| `docs`         | Function documentation                                | `""`             |
| `schema`       | Inline schema of the return value in the [SAPL profile of JSON Schema](../2_10_Schemas/) | `""` |
| `pathToSchema` | Classpath path to a file with such a schema           | `""`             |
| `acceptsErrors`| Whether the function receives errors as arguments     | `false`          |

The editors propose the paths of the return value from this schema. A schema outside the profile gives no proposals.

The name of a library and the name of a function must be names that a policy can write without backticks. A keyword of the SAPL language such as `all`, `in` or `transform` is refused, and the PDP does not load a library with such a name. The [reserved identifiers](../2_7_Expressions/#reserved-identifiers), such as `first` or `subject`, are allowed, because the language accepts them in function names.

Function methods must be `static` and return `Value`. Parameters use `Value` subtypes directly for type safety:

| SAPL Type | Java Parameter Type |
|-----------|---------------------|
| String    | `TextValue`         |
| Number    | `NumberValue`       |
| Boolean   | `BooleanValue`      |
| Object    | `ObjectValue`       |
| Array     | `ArrayValue`        |
| Any       | `Value`             |

The PDP validates parameter types before calling the function. If a policy passes a value of the wrong type, the function is not invoked and the expression evaluates to an error.

**Single parameter:**

```java
@Function(docs = "Converts the string to lower case.")
public static Value toLowerCase(TextValue str) {
    return Value.of(str.value().toLowerCase());
}
```

**Multiple parameters with mixed types:**

```java
@Function(docs = "Adds a number of days to a UTC timestamp.")
public static Value plusDays(TextValue startTime, NumberValue days) {
    try {
        var instant = Instant.parse(startTime.value());
        return Value.of(instant.plus(days.value().longValue(), ChronoUnit.DAYS).toString());
    } catch (Exception e) {
        return Value.error("Invalid temporal input.", e);
    }
}
```

**No parameters:**

```java
@Function(docs = "Returns a random float between 0.0 and 1.0.")
public static Value randomFloat() {
    return Value.of(SECURE_RANDOM.nextDouble());
}
```

**Variable arguments:**

```java
@Function(docs = "Concatenates all strings.")
public static Value concat(TextValue... strings) {
    var result = new StringBuilder();
    for (var str : strings) {
        result.append(str.value());
    }
    return Value.of(result.toString());
}
```

**Several functions of one name:**

Functions of one name are told apart by the number of arguments of a call. A function that takes exactly the arguments of a call comes before one that takes them as variable arguments. A library with functions of one name that a call could not tell apart is not loaded: two functions with the same number of parameters before any variable arguments, and two functions that both take variable arguments.

**Polymorphic input using generic `Value`:**

```java
@Function(docs = "Returns the length of a string, array, or object.")
public static Value length(Value value) {
    return switch (value) {
        case TextValue text     -> Value.of(text.value().length());
        case ArrayValue array   -> Value.of(array.size());
        case ObjectValue object -> Value.of(object.size());
        default                 -> Value.error("Argument must be a string, array, or object.");
    };
}
```

**Custom function name:**

```java
@Function(name = "toString", docs = "Converts any value to its string representation.")
public static Value asString(Value value) {
    // Exposed as "toString" in SAPL policies, but the Java method is named
    // "asString" to avoid conflicts with Object.toString().
    ...
}
```

### Error Handling

Functions must never throw exceptions. When an operation cannot succeed, return an error value using `Value.error()`:

```java
@Function(docs = "Parses a UTC timestamp.")
public static Value parseUTC(TextValue input) {
    try {
        var instant = Instant.parse(input.value());
        return Value.of(instant.toString());
    } catch (DateTimeParseException e) {
        return Value.error("Not a valid UTC timestamp: " + input.value(), e);
    }
}
```

An error value propagates through the policy evaluation and causes the enclosing condition to evaluate to `INDETERMINATE`.

An error in an argument is the result of the function call, and the function is not invoked. A function therefore never sees an error in its parameters, unless it declares `acceptsErrors = true`. Declare this only for functions whose purpose is to inspect or replace errors. Such a function is invoked with the `ErrorValue` as the argument, so the parameter must be of type `Value`:

```java
@Function(acceptsErrors = true, docs = "Returns the fallback if the value is an error.")
public static Value onErrorMap(Value value, Value fallback) {
    if (value instanceof ErrorValue) {
        return fallback;
    }
    return value;
}
```

### Registering Custom Libraries

Custom function libraries are registered with the PDP by passing an instance to the builder. The `@Function` methods are static, but the builder holds an instance, so the library class needs an accessible constructor:

```java
// Library with a default constructor
var pdpComponents = PolicyDecisionPointBuilder.withDefaults()
    .withFunctionLibrary(new SampleFunctionLibrary())
    .build();

// Library that needs constructor dependencies
var pdpComponents = PolicyDecisionPointBuilder.withDefaults()
    .withFunctionLibrary(new SampleFunctionLibrary(dependency))
    .build();
```

In a Spring Boot application, any bean annotated with `@FunctionLibrary` is automatically discovered and registered with the PDP.

{: .note }
> Add the `-parameters` flag to the Java compiler to ensure that automatically generated documentation includes parameter names from the source code.
