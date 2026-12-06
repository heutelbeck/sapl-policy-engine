---
layout: default
title: SAPL Binary Format
parent: SDKs and APIs
nav_order: 613
---

## SAPL Binary Format, Version 1

A compact binary encoding of the wire objects of a SAPL policy decision point: subscriptions,
decisions and their multi forms. It is the data format of an RSocket connection whose SETUP frame
names the data MIME type

```
application/vnd.sapl.binary
```

The MIME type is compared byte for byte. Every request and every answer of such a connection is in
this format, on every route. Every payload starts with the lead byte `0x00`, which is the version
of the format: version 1. A reader refuses a payload with any other lead byte. The one exception is
a decision on its own that has neither obligations nor advice nor a resource: it is a single byte
with its highest bit set, or the empty payload, as described under "Decision".

The lead byte also guards against a node that reads protobuf whatever the data MIME type of the
connection. No protobuf message starts with `0x00` (the key of field number 0, which is invalid),
so such a node refuses every payload in this format as malformed instead of reading a different
subscription out of it.

A connection whose SETUP names any other data MIME type is not in this format. The node of the
reference implementation speaks protobuf (`sapl_types.proto`) under `application/binary`, the
default of rsocket-java, and under its alias `application/x-protobuf`, and refuses any other data
MIME type with the RSocket error `UNSUPPORTED_SETUP`.

A client speaks this format by default and falls back to protobuf for a node that refuses it: the
node refuses the SETUP of a connection with `UNSUPPORTED_SETUP`, or refuses the first request of a
connection with `INVALID` before it has answered anything on it, as a node does that does not know
the format. The fallback is decided once per remote PDP, not per connection. The pool of
connections of the client remembers the refusal, sends the refused request again in protobuf on a
new connection whose SETUP names protobuf, opens every further connection directly in protobuf,
and logs its warning once. The client keeps protobuf for as long as it lives, also when it loses
all of its connections; a new client tries this format again. There are no timers. A client can be
told to speak this format only, and then it does not fall back: the refusal is an error and the
decision is indeterminate. A client can also be told to speak protobuf only, and then it never
tries this format.

The Java implementation is `SaplBinaryCodec` in the module `sapl-api-codecs`. The examples in the
case files next to its tests are normative: the files ending in `-binary.cases` and the `binary:`
forms in `decisions.cases`.

### Primitives

**varint**: an unsigned integer of at most 64 bits in LEB128: seven bits per byte, the least
significant group first, the high bit of each byte set if another byte follows. At most ten bytes;
the tenth byte may only be `0x00` or `0x01`. A writer uses the shortest form; a reader accepts any
form within ten bytes.

**zigzag**: a signed 64-bit integer `n` as the varint of `(n << 1) ^ (n >> 63)` (arithmetic shift),
so that numbers near zero are short: 0, -1, 1, -2, 2 become 0, 1, 2, 3, 4.

**count** and **length**: varints. A reader whose native size type is narrower than 64 bits
refuses a count or length that does not fit.

### Payload

Every payload but a plain decision on its own (see "Decision") has the same layout:

```
payload       = lead-byte region-length region structure
lead-byte     = 0x00
region-length = varint
region        = region-length bytes
```

The **region** holds the bytes of every text of the payload (texts, object keys, error messages,
subscription ids) one after the other, in the order in which the structure names them. It must be
valid UTF-8 as a whole. The **structure** follows the region and runs to the end of the payload.

A text in the structure is only its length: it is the next `length` bytes of the region. Each text
must start and end at a character boundary of the region. The region must be consumed exactly: a
payload whose region holds bytes that no text names is malformed. Nothing may follow the structure.

### Values

A value is one tag byte, followed by what the tag requires:

| tag | value | followed by |
| --- | ----- | ----------- |
| `0x00` | undefined | |
| `0x01` | null | |
| `0x02` | false | |
| `0x03` | true | |
| `0x04` | integer | zigzag of the integer |
| `0x05` | decimal | zigzag of the unscaled value, zigzag of the scale |
| `0x06` | big decimal | zigzag of the scale, the length of the unscaled value in bytes, the unscaled value as big-endian two's complement |
| `0x07` | error | the length of the message (the message is the next text of the region) |
| `0x08` | text | the length of the text |
| `0x09` | array | the count of elements, then that many values |
| `0x0A` | object | the count of entries, then that many entries |
| `0x0B` to `0x1F` | malformed | |
| `0x20` to `0x3F` | text of `tag - 0x20` bytes (0 to 31) | |
| `0x40` to `0x5F` | array of `tag - 0x40` elements (0 to 31) | that many values |
| `0x60` to `0x7F` | object of `tag - 0x60` entries (0 to 31) | that many entries |
| `0x80` to `0xFF` | the integer `tag - 0x80` (0 to 127) | |

An **entry** of an object is the length of its key (the key is the next text of the region) and
then its value. Keys carry no tag.

A writer uses the short forms (`0x20` to `0xFF`) whenever they fit, and the long forms otherwise. A
reader accepts both.

An error value carries its message only; its origin in a policy does not cross the wire.

#### Numbers

The value of a decimal is `unscaled * 10^-scale`; `2.50` is the unscaled value 250 with the scale
2, `1e1000` is 1 with the scale -1000.

A writer encodes a whole number within the range of a signed 64-bit integer as an integer (`0x80`
to `0xFF`, else `0x04`). Any other number is a decimal (`0x05`) if its unscaled value fits a signed
64-bit integer, and a big decimal (`0x06`) otherwise, with the unscaled value in the fewest bytes
of two's complement. The writer keeps the notation of the number as it is held: `2.50` stays 250
with the scale 2.

A reader builds the number from the unscaled value and the scale, so a decimal that is whole and
within 64 bits is that integer: 100 with the scale 2 is the integer 1. It refuses the payload
(invalid number) if

- the scale is beyond -1000 to 1000, or
- a big decimal has an unscaled value of no bytes or of more than 418 bytes (418 bytes hold every
  unscaled value of 1000 decimal digits, the longest number the JSON reader accepts).

#### Arrays and objects

**Depth.** An array or object directly in a part of a subscription, in an obligation, advice or
resource of a decision, or the secrets object of a subscription is at depth 1; one inside it at
depth 2, and so on. An array or object deeper than 500, empty or not, refuses the payload (too
deep). A writer refuses to write such a value. The list of obligations and the list of advice of a
decision are not arrays and do not count.

**Counts.** A count of elements or entries larger than the number of bytes left in the structure
cannot be true, since every element takes at least one byte, and refuses the payload at once. A
reader never reserves memory for a count beyond what the bytes left could hold, and never
multiplies counts across levels.

**Duplicate keys.** An object that gives a key twice refuses the payload (member twice), as in the
JSON and protobuf readers.

### Wire objects

**Subscription.** Five values in this order: subject, action, resource, environment (undefined
when the subscription has none), secrets. The secrets must be an object (`0x0A` or `0x60` to
`0x7F`; `0x60` when there are none); a value of any other kind refuses the payload (secrets not an
object), missing secrets refuse it as malformed.

**Multi-subscription.** The count of subscriptions, then per subscription its id (a length; the id
is the next text of the region) and the subscription as above. A count beyond the maximum the
reader allows refuses the payload before any subscription is read (too many subscriptions). An id
must be neither empty nor blank, and no id may occur twice.

**Decision.** A decision has a long form and a plain form.

The long form is one byte with the verdict, the count of obligations and that many values, the
count of advice and that many values, and the resource (undefined when the decision has none).

The plain form is the **plain verdict byte**: the verdict with the highest bit set, `0x80 | verdict`.
It is a complete decision without obligations, without advice and without resource. Nothing of that
decision follows it.

| verdict | long form | plain verdict byte |
| ------- | --------- | ------------------ |
| indeterminate | `0x00` | `0x80` |
| permit | `0x01` | `0x81` |
| deny | `0x02` | `0x82` |
| not applicable | `0x03` | `0x83` |
| suspend | `0x04` | `0x84` |

Any other verdict, in the long form or in the low seven bits of a plain verdict byte, is read as
indeterminate, so that a newer node cannot make an older client grant access.

A writer always uses the plain form for a decision that has no obligations, no advice and an
undefined resource, and the long form for every other decision. A reader accepts both, also the
long form of a decision without content.

The payload of a decision on its own is one of three:

```
decision-payload = empty                                  ; indeterminate, plain
                 / plain-verdict-byte                     ; plain
                 / lead-byte region-length region long-form
```

A plain decision on its own is exactly its one byte, without lead byte and without text region.
This is unambiguous, because every other payload starts with the lead byte `0x00`. A payload that
starts with a byte with the highest bit set and holds further bytes is malformed, and so is a plain
verdict byte behind a lead byte and a region.

The empty payload, read as a decision, is the decision indeterminate without obligations, advice
and resource. A writer writes that decision as the empty payload, as protobuf does. A reader also
accepts `0x80` for it, which a writer never produces for a decision on its own. The empty payload
is a decision only here: as a subscription, a multi-subscription, an identifiable decision, a
multi-decision or a value it is malformed.

**Identifiable decision.** The id of the subscription (a length and the next text of the region),
then the decision: its plain verdict byte if it is plain, `0x80` for a plain indeterminate, else its
long form. The payload keeps its lead byte and its text region, which holds the id.

**Multi-decision.** The count of decisions, then per decision the id and the decision, as in an
identifiable decision. The payload keeps its lead byte and its text region. No id may occur twice.

**Value.** One value, an array or object of it at depth 1. Function plugins exchange their
arguments, an array of them, and their result in this form.

### Refusals

A reader refuses a payload as **malformed** if it is empty or does not start with the lead byte
`0x00`, unless it is read as a decision on its own and is empty or a single plain verdict byte, if
it is cut off anywhere, if anything follows its end,
if the region is not UTF-8 or a text does not start and end at a character boundary, if a text
reaches beyond the region or the region holds bytes no text names, if a tag is unknown, if a count
reaches beyond the payload, or if a varint is longer than ten bytes or beyond 64 bits. Further
refusals are **invalid number**, **member twice** for an object that gives a key twice, **too
deep**, **secrets not an object**, **too many subscriptions**, and a **blank or repeated id**. The node answers a refused request with the
RSocket error `INVALID` and the message `Bad request`, as for protobuf.

The format carries no checksum; the integrity of a payload is the job of the transport (TLS).

### Example

The subscription with the subject `"alice"`, the action `"read"`, the resource `{"id":7}`, the
environment `null` and the secrets `{"token":"s3cr3t"}`:

```
00                                   lead byte, version 1
16                                   region of 22 bytes:
61 6c 69 63 65 72 65 61 64 69 64     "alice" "read" "id"
74 6f 6b 65 6e 73 33 63 72 33 74     "token" "s3cr3t"
25                                   subject: text of 5 bytes, "alice"
24                                   action: text of 4 bytes, "read"
61 02 87                             resource: object of 1 entry, key of 2 bytes "id", integer 7
01                                   environment: null
61 05 26                             secrets: object of 1 entry, key "token", text "s3cr3t"
```

A permit without obligations, advice or resource is the single byte `81`, its plain verdict byte.
A reader also accepts its long form `00 00 01 00 00 00`: the lead byte, an empty region, the
verdict, no obligations, no advice, an undefined resource.

The identifiable decision that permits under the id `a` without obligations, advice or resource is
`00 01 61 01 81`: the lead byte, a region of one byte with the id, the length of the id, the plain
verdict byte.

The multi-decision that denies under the id `b` and is indeterminate under the id `a`, both plain,
is `00 02 62 61 02 01 82 01 80`: the lead byte, a region of two bytes with the ids, the count of
decisions, then per decision the length of its id and its plain verdict byte.
