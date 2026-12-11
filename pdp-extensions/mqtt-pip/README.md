# SAPL MQTT PIP

## Overview

The MQTT policy information point (PIP) subscribes to topics of an MQTT broker. A policy
reads the messages of the topics as an attribute stream and is evaluated again with every
message. The connection speaks MQTT 5.

The complete reference is the documentation of the PIP itself, which the SAPL documentation
and the editors show for the library `mqtt`. This file is an introduction.

## The attribute `messages`

| Policy syntax | Meaning |
|---|---|
| `topic.<mqtt.messages>` | Subscribe with the default QoS level at the default MQTT broker. |
| `topic.<mqtt.messages(qos)>` | Subscribe with the given QoS level (0, 1 or 2) at the default MQTT broker. |
| `topic.<mqtt.messages(qos, "staging")>` | Subscribe with the given QoS level at the MQTT broker named `"staging"`. |

`topic` is one topic filter as text or an array of topic filters. The wildcards `+` and `#`
of MQTT are supported.

A policy selects an MQTT broker only by its name or uses the default. A policy cannot hand
over the settings of a connection. An object as the second parameter is an error value.

```sapl
policy "enter while the door is unlocked"
permit
    action == "enter";
    "doors/main/state".<mqtt.messages(1)> == "unlocked";
```

## Values of the attribute

* A message with the UTF-8 payload format indicator and the content type `application/json`
  is parsed and returned as a JSON value.
* Any other message whose payload is valid UTF-8 is returned as text.
* A binary payload is an error value. Publish text, JSON, or binary data in a text encoding.
* If no message arrives within `defaultResponseTimeoutMillis` after the subscription, the
  attribute emits the default response, which is `undefined` or an error value.
* With `emitAtRetry` set to `true` the attribute emits `undefined` whenever the connection
  is lost or an attempt to connect fails. The PIP connects again by itself and makes its
  subscriptions again.

## Configuration

The settings are read from the variable `mqtt` and the credentials from the secret `mqtt`
of the PDP configuration.

```json
{
  "variables": {
    "mqtt": {
      "defaultServerName": "production",
      "tls": true,
      "servers": [
        { "name": "production", "host": "mqtt.example.com", "port": 8883, "clientId": "sapl-prod" },
        { "name": "staging", "host": "mqtt-staging.example.com", "port": 8883, "clientId": "sapl-staging" }
      ]
    }
  },
  "secrets": {
    "mqtt": {
      "production": { "username": "prod-user", "password": "prod-secret" },
      "staging": { "username": "staging-user", "password": "staging-secret" }
    }
  }
}
```

Settings of `variables.mqtt`:

| Setting | Meaning | Default |
|---|---|---|
| `servers` | One MQTT broker as an object or several named MQTT brokers as an array. | |
| `defaultServerName` | The `name` of the MQTT broker a policy gets that names none. | `"default"` |
| `defaultQos` | The QoS level of `topic.<mqtt.messages>`. | 0 |
| `defaultResponse` | The response when no message arrives in time, `"undefined"` or `"error"`. | `"undefined"` |
| `defaultResponseTimeoutMillis` | The time in milliseconds before the default response. Zero or less emits none. | 2000 |
| `emitAtRetry` | Emit `undefined` whenever the connection is lost or an attempt to connect fails. | `false` |
| `tls` | Encrypt the connection with TLS and verify the certificate of the MQTT broker. | `false` |
| `allowInsecureTransport` | Permit credentials on a connection without TLS. | `false` |
| `maxPayloadBytes` | The largest payload of a message in bytes. | 1048576 |
| `maxTopicFilters` | The largest number of topic filters of one subscription. | 32 |
| `maxTopicFilterBytes` | The largest total of UTF-8 bytes of the topic filters of one subscription. | 8192 |

Settings of one MQTT broker in `servers`:

| Setting | Meaning | Default |
|---|---|---|
| `name` | The name a policy and the secrets use for this MQTT broker. | |
| `host` | The host name or IP address. | `"localhost"` |
| `port` | The port. | 1883 |
| `clientId` | The prefix of the client identifier. Every connection adds a random part. | `mqtt_pip` |

An MQTT broker in `servers` can set `tls`, `allowInsecureTransport`, `defaultResponse` and
`defaultResponseTimeoutMillis` for itself.

## Credentials

The secret `mqtt` holds one object per name of an MQTT broker with `username` and `password`.
The same keys directly under `secrets.mqtt` hold for the default MQTT broker only. Credentials
are never read from the variables or from a policy.

Credentials are sent only over a connection with TLS. On a connection without TLS they are
refused unless `allowInsecureTransport` is `true`.

## Trust

With `tls` the certificate of the MQTT broker is verified against the trust store of the JVM.
An MQTT broker whose certificate a private authority issued is trusted by adding the
authority to that trust store, for example with `-Djavax.net.ssl.trustStore`. No setting of
the PDP configuration, of its secrets or of a policy changes the trust.
