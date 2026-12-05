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
package io.sapl.extensions.attributerepository.postgres;

import lombok.experimental.UtilityClass;

/**
 * The tables and functions of the attribute repository in PostgreSQL. Every
 * name starts with a prefix, so that several repositories can share a
 * database.
 * <p>
 * {@code <prefix>} holds the attribute values, one row per address and PDP id,
 * with the sequence number of the transaction that put the value and the time
 * its time to live ends. {@code <prefix>_transactions} holds the record of
 * every transaction: the attribute value each of its addresses has afterwards.
 * {@code <prefix>_sequence_numbers} holds the last sequence number per PDP id.
 * <p>
 * Every writer changes attribute values only through the functions
 * {@code <prefix>_commit} and {@code <prefix>_end_due}, also an application
 * outside SAPL and a job of {@code pg_cron}. Each function first takes the
 * next sequence number of the PDP id, which locks it until the database
 * transaction ends. So the transactions of a PDP id take effect one after the
 * other, in the order of their sequence numbers, with none missing, and a
 * record never contradicts the values. Each function notifies the channel
 * {@code <prefix>_transactions} with the PDP id.
 * <p>
 * {@code <prefix>_commit(pdp_id, transaction_id, operations)} takes a JSON
 * array of operations, each
 * {@code {"name": ..., "entity": ..., "arguments": [...], "value": ..., "timeToLive": ...}}
 * written as {@code AttributeEncoding} writes them, with the value
 * {@code null} to remove and the time to live in microseconds or
 * {@code null}. A transaction id it already committed is not committed again.
 * {@code <prefix>_end_due(pdp_id)} ends the values of a PDP id whose time to
 * live has passed. {@code <prefix>_end_due_everywhere()} does so for every PDP
 * id and suits a job of {@code pg_cron}.
 *
 * @since 5.0.0
 */
@UtilityClass
class PostgresSchema {

    /** The placeholder for the prefix in the statements. */
    static final String PREFIX = "{p}";

    /** Creates what is missing and replaces the functions. Safe to run by several applications at once. */
    static final String CREATE = """
            SELECT pg_advisory_xact_lock(hashtext('sapl-attribute-repository:{p}'));

            CREATE TABLE IF NOT EXISTS {p} (
                pdp_id          text        NOT NULL,
                name            text        NOT NULL,
                entity          jsonb       NOT NULL,
                arguments       jsonb       NOT NULL,
                value           jsonb       NOT NULL,
                expires_at      timestamptz,
                sequence_number bigint      NOT NULL,
                CONSTRAINT {p}_address PRIMARY KEY (pdp_id, name, entity, arguments)
            );

            CREATE INDEX IF NOT EXISTS {p}_due ON {p} (pdp_id, expires_at) WHERE expires_at IS NOT NULL;

            CREATE TABLE IF NOT EXISTS {p}_sequence_numbers (
                pdp_id          text   PRIMARY KEY,
                sequence_number bigint NOT NULL
            );

            CREATE TABLE IF NOT EXISTS {p}_transactions (
                pdp_id          text        NOT NULL,
                sequence_number bigint      NOT NULL,
                transaction_id  uuid        UNIQUE,
                recorded_at     timestamptz NOT NULL,
                changes         jsonb       NOT NULL,
                PRIMARY KEY (pdp_id, sequence_number)
            );

            CREATE INDEX IF NOT EXISTS {p}_transactions_recorded_at ON {p}_transactions (recorded_at);

            CREATE OR REPLACE FUNCTION {p}_next_sequence_number(p_pdp_id text) RETURNS bigint
            LANGUAGE sql AS $f$
                INSERT INTO {p}_sequence_numbers AS s (pdp_id, sequence_number) VALUES (p_pdp_id, 1)
                ON CONFLICT (pdp_id) DO UPDATE SET sequence_number = s.sequence_number + 1
                RETURNING s.sequence_number
            $f$;

            CREATE OR REPLACE FUNCTION {p}_record(p_pdp_id text, p_sequence_number bigint, p_transaction_id uuid,
                    p_changes jsonb) RETURNS void
            LANGUAGE plpgsql AS $f$
            BEGIN
                INSERT INTO {p}_transactions (pdp_id, sequence_number, transaction_id, recorded_at, changes)
                VALUES (p_pdp_id, p_sequence_number, p_transaction_id, clock_timestamp(), p_changes);
                PERFORM pg_notify('{p}_transactions',
                        CASE WHEN octet_length(p_pdp_id) < 7000 THEN p_pdp_id ELSE '' END);
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_commit(p_pdp_id text, p_transaction_id uuid, p_operations jsonb)
                    RETURNS bigint
            LANGUAGE plpgsql AS $f$
            DECLARE
                v_sequence_number bigint;
                v_now             timestamptz;
                v_operation       jsonb;
                v_entity          jsonb;
                v_expires_at      timestamptz;
                v_changes         jsonb := '[]';
            BEGIN
                IF p_transaction_id IS NOT NULL THEN
                    SELECT t.sequence_number INTO v_sequence_number FROM {p}_transactions t
                    WHERE t.transaction_id = p_transaction_id;
                    IF FOUND THEN
                        RETURN v_sequence_number;
                    END IF;
                END IF;
                v_sequence_number := {p}_next_sequence_number(p_pdp_id);
                v_now := clock_timestamp();
                FOR v_operation IN SELECT o.value FROM jsonb_array_elements(p_operations) AS o LOOP
                    v_entity := coalesce(v_operation->'entity', 'null');
                    IF coalesce(v_operation->'value', 'null') = 'null' THEN
                        DELETE FROM {p} a WHERE a.pdp_id = p_pdp_id AND a.name = v_operation->>'name'
                            AND a.entity = v_entity AND a.arguments = v_operation->'arguments';
                        v_expires_at := NULL;
                    ELSE
                        v_expires_at := CASE WHEN coalesce(v_operation->'timeToLive', 'null') = 'null' THEN NULL
                            ELSE v_now + (v_operation->>'timeToLive')::bigint * interval '1 microsecond' END;
                        INSERT INTO {p} AS a (pdp_id, name, entity, arguments, value, expires_at, sequence_number)
                        VALUES (p_pdp_id, v_operation->>'name', v_entity, v_operation->'arguments',
                                v_operation->'value', v_expires_at, v_sequence_number)
                        ON CONFLICT ON CONSTRAINT {p}_address DO UPDATE SET value = EXCLUDED.value,
                            expires_at = EXCLUDED.expires_at, sequence_number = EXCLUDED.sequence_number;
                    END IF;
                    v_changes := v_changes || jsonb_build_array(jsonb_build_object(
                        'name', v_operation->'name', 'entity', v_entity, 'arguments', v_operation->'arguments',
                        'value', v_operation->'value',
                        'expiresAt', (extract(epoch FROM v_expires_at) * 1000000)::bigint));
                END LOOP;
                PERFORM {p}_record(p_pdp_id, v_sequence_number, p_transaction_id, v_changes);
                RETURN v_sequence_number;
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_end_due(p_pdp_id text) RETURNS bigint
            LANGUAGE plpgsql AS $f$
            DECLARE
                v_sequence_number bigint;
                v_changes         jsonb;
            BEGIN
                IF NOT EXISTS (SELECT 1 FROM {p} a WHERE a.pdp_id = p_pdp_id AND a.expires_at <= clock_timestamp())
                THEN
                    RETURN NULL;
                END IF;
                v_sequence_number := {p}_next_sequence_number(p_pdp_id);
                WITH ended AS (
                    DELETE FROM {p} a WHERE a.pdp_id = p_pdp_id AND a.expires_at <= clock_timestamp()
                    RETURNING a.name, a.entity, a.arguments)
                SELECT coalesce(jsonb_agg(jsonb_build_object('name', e.name, 'entity', e.entity,
                        'arguments', e.arguments, 'value', NULL, 'expiresAt', NULL)), '[]')
                INTO v_changes FROM ended e;
                PERFORM {p}_record(p_pdp_id, v_sequence_number, NULL, v_changes);
                RETURN v_sequence_number;
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_end_due_everywhere() RETURNS void
            LANGUAGE plpgsql AS $f$
            DECLARE
                v_pdp_id text;
            BEGIN
                FOR v_pdp_id IN SELECT DISTINCT a.pdp_id FROM {p} a WHERE a.expires_at <= clock_timestamp() LOOP
                    PERFORM {p}_end_due(v_pdp_id);
                END LOOP;
            END
            $f$;
            """;

    static final String COMMIT = "SELECT {p}_commit(?, ?, ?::jsonb)";

    static final String END_DUE = "SELECT {p}_end_due(?)";

    static final String TRIM = """
            DELETE FROM {p}_transactions WHERE recorded_at < clock_timestamp() - ? * interval '1 millisecond'
            """;

    static final String POINT = """
            SELECT coalesce((SELECT s.sequence_number FROM {p}_sequence_numbers s WHERE s.pdp_id = ?), 0),
                   (extract(epoch FROM clock_timestamp()) * 1000000)::bigint
            """;

    static final String TRANSACTIONS_AFTER = """
            SELECT t.sequence_number, t.changes::text FROM {p}_transactions t
            WHERE t.pdp_id = ? AND t.sequence_number > ? ORDER BY t.sequence_number
            """;

    static final String VALUES = """
            SELECT r.ord, a.value::text, (extract(epoch FROM a.expires_at) * 1000000)::bigint
            FROM ROWS FROM (jsonb_to_recordset(?::jsonb) AS (name text, entity jsonb, arguments jsonb))
                 WITH ORDINALITY AS r(name, entity, arguments, ord)
            JOIN {p} a ON a.pdp_id = ? AND a.name = r.name AND a.entity = coalesce(r.entity, 'null')
                       AND a.arguments = r.arguments
            """;

    static final String CHANNEL = "{p}_transactions";

    /**
     * @param statement a statement with the placeholder
     * @param prefix the prefix
     * @return the statement for the prefix
     */
    static String withPrefix(String statement, String prefix) {
        return statement.replace(PREFIX, prefix);
    }
}
