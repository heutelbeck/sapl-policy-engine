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

import io.sapl.attributes.repository.TimeToLive;
import lombok.experimental.UtilityClass;

/**
 * The tables and functions of the attribute repository in PostgreSQL. Every
 * name starts with a prefix and ends with a suffix, so that several
 * repositories can share a database and no name is a key word.
 * <p>
 * {@code <prefix>_values} holds the attribute values, one row per address and
 * PDP id, with the sequence number of the transaction that put the value and
 * the time its time to live ends. Address and value are text as
 * {@code AttributeEncoding} writes it. The row is found by a hash of the
 * address and its text is compared, so an address of any length fits. The
 * column {@code address_parts} derives the address as {@code jsonb} from its
 * text, so that a reader can select values by the name, the entity and the
 * arguments of their addresses. Since the text is canonical and every number
 * of SAPL fits {@code numeric}, equal values are equal there too.
 * {@code <prefix>_transactions} holds the record of every transaction: the
 * attribute value each of its addresses has afterwards, as
 * {@code RecordEncoding} lists it. {@code <prefix>_sequence_numbers} holds the
 * last sequence number per PDP id. {@code <prefix>_receipts} holds the
 * sequence number of every committed transaction id, kept longer than the
 * records.
 * <p>
 * Every writer changes attribute values only through the functions
 * {@code <prefix>_commit} and {@code <prefix>_end_due}, also an application
 * outside SAPL and a job of {@code pg_cron}. Each function first locks the
 * sequence number of the PDP id until the database transaction ends. So the
 * transactions of a PDP id take effect one after the other, in the order of
 * their sequence numbers, with none missing, and a record never contradicts
 * the values. Each function notifies the channel {@code <prefix>_transactions}
 * with the PDP id.
 * <p>
 * {@code <prefix>_commit(pdp_id, transaction_id, operations)} takes a JSON
 * array of operations, each
 * {@code {"address": "...", "value": "...", "timeToLive": ...}} with the
 * address and the value as JSON strings that hold their text, the value
 * {@code null} to remove and the time to live in microseconds or
 * {@code null}, longer than zero and at most 100 years. The time to live
 * counts from the call. A transaction id it
 * already committed is not committed again, also not by two calls at once.
 * {@code <prefix>_end_due(pdp_id)} ends the values of a PDP id whose time to
 * live has passed. {@code <prefix>_end_due_everywhere()} does so for every PDP
 * id and {@code <prefix>_trim(records, receipts)} deletes records and receipts
 * older than the given intervals. Both suit a job of {@code pg_cron}.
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

            DO $d$
            BEGIN
                IF to_regprocedure('{p}_schema_version()') IS NOT NULL THEN
                    IF {p}_schema_version() > {version} THEN
                        RAISE EXCEPTION 'The tables of the attribute repository are of a newer version.'
                            USING ERRCODE = '55000';
                    END IF;
                END IF;
            END
            $d$;

            CREATE OR REPLACE FUNCTION {p}_address_parts(p_address text) RETURNS jsonb
            LANGUAGE plpgsql IMMUTABLE AS $f$
            BEGIN
                RETURN p_address::jsonb;
            EXCEPTION WHEN others THEN
                RETURN NULL;
            END
            $f$;

            CREATE TABLE IF NOT EXISTS {p}_values (
                pdp_id          text        NOT NULL,
                address_hash    bytea       NOT NULL,
                address         text        NOT NULL,
                value           text        NOT NULL,
                expires_at      timestamptz,
                sequence_number bigint      NOT NULL,
                address_parts   jsonb       GENERATED ALWAYS AS ({p}_address_parts(address)) STORED,
                CONSTRAINT {p}_values_address PRIMARY KEY (pdp_id, address_hash)
            );

            ALTER TABLE {p}_values ADD COLUMN IF NOT EXISTS address_parts jsonb
                GENERATED ALWAYS AS ({p}_address_parts(address)) STORED;

            CREATE INDEX IF NOT EXISTS {p}_values_due ON {p}_values (pdp_id, expires_at)
                WHERE expires_at IS NOT NULL;

            CREATE INDEX IF NOT EXISTS {p}_values_name ON {p}_values (pdp_id, ((address_parts->>'name') COLLATE "C"));

            CREATE TABLE IF NOT EXISTS {p}_sequence_numbers (
                pdp_id          text   PRIMARY KEY,
                sequence_number bigint NOT NULL
            );

            CREATE TABLE IF NOT EXISTS {p}_transactions (
                pdp_id          text        NOT NULL,
                sequence_number bigint      NOT NULL,
                recorded_at     timestamptz NOT NULL,
                changes         jsonb       NOT NULL,
                PRIMARY KEY (pdp_id, sequence_number)
            );

            CREATE INDEX IF NOT EXISTS {p}_transactions_recorded_at ON {p}_transactions (recorded_at);

            CREATE TABLE IF NOT EXISTS {p}_receipts (
                transaction_id  uuid        PRIMARY KEY,
                sequence_number bigint      NOT NULL,
                committed_at    timestamptz NOT NULL
            );

            CREATE INDEX IF NOT EXISTS {p}_receipts_committed_at ON {p}_receipts (committed_at);

            CREATE OR REPLACE FUNCTION {p}_schema_version() RETURNS integer
            LANGUAGE sql IMMUTABLE AS $f$ SELECT {version} $f$;

            CREATE OR REPLACE FUNCTION {p}_address_hash(p_address text) RETURNS bytea
            LANGUAGE sql IMMUTABLE AS $f$
                SELECT sha256(convert_to(p_address, 'UTF8'))
            $f$;

            CREATE OR REPLACE FUNCTION {p}_lock(p_pdp_id text) RETURNS bigint
            LANGUAGE plpgsql AS $f$
            DECLARE
                v_sequence_number bigint;
            BEGIN
                INSERT INTO {p}_sequence_numbers (pdp_id, sequence_number) VALUES (p_pdp_id, 0)
                ON CONFLICT (pdp_id) DO NOTHING;
                SELECT s.sequence_number INTO v_sequence_number FROM {p}_sequence_numbers s
                WHERE s.pdp_id = p_pdp_id FOR UPDATE;
                RETURN v_sequence_number;
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_record(p_pdp_id text, p_sequence_number bigint, p_changes jsonb)
                    RETURNS void
            LANGUAGE plpgsql AS $f$
            BEGIN
                UPDATE {p}_sequence_numbers SET sequence_number = p_sequence_number WHERE pdp_id = p_pdp_id;
                INSERT INTO {p}_transactions (pdp_id, sequence_number, recorded_at, changes)
                VALUES (p_pdp_id, p_sequence_number, clock_timestamp(), p_changes);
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
                v_address         text;
                v_expires_at      timestamptz;
                v_changes         jsonb := '[]';
            BEGIN
                v_now := clock_timestamp();
                IF p_transaction_id IS NOT NULL THEN
                    INSERT INTO {p}_receipts (transaction_id, sequence_number, committed_at)
                    VALUES (p_transaction_id, 0, clock_timestamp()) ON CONFLICT (transaction_id) DO NOTHING;
                    IF NOT FOUND THEN
                        SELECT r.sequence_number INTO v_sequence_number FROM {p}_receipts r
                        WHERE r.transaction_id = p_transaction_id;
                        RETURN v_sequence_number;
                    END IF;
                END IF;
                v_sequence_number := {p}_lock(p_pdp_id) + 1;
                FOR v_operation IN SELECT o.value FROM jsonb_array_elements(p_operations) AS o LOOP
                    v_address := v_operation->>'address';
                    IF v_address IS NULL THEN
                        RAISE EXCEPTION 'An operation has no address.' USING ERRCODE = '22023';
                    END IF;
                    IF coalesce(v_operation->'value', 'null') = 'null' THEN
                        DELETE FROM {p}_values a WHERE a.pdp_id = p_pdp_id
                            AND a.address_hash = {p}_address_hash(v_address) AND a.address = v_address;
                        v_expires_at := NULL;
                    ELSE
                        IF coalesce(v_operation->'timeToLive', 'null') = 'null' THEN
                            v_expires_at := NULL;
                        ELSIF jsonb_typeof(v_operation->'timeToLive') <> 'number'
                                OR (v_operation->>'timeToLive')::numeric <= 0
                                OR (v_operation->>'timeToLive')::numeric > {max_ttl_micros} THEN
                            RAISE EXCEPTION 'A time to live must be longer than zero and at most 100 years.'
                                USING ERRCODE = '22023';
                        ELSE
                            v_expires_at := v_now + (v_operation->>'timeToLive')::bigint * interval '1 microsecond';
                        END IF;
                        INSERT INTO {p}_values AS a (pdp_id, address_hash, address, value, expires_at, sequence_number)
                        VALUES (p_pdp_id, {p}_address_hash(v_address), v_address, v_operation->>'value',
                                v_expires_at, v_sequence_number)
                        ON CONFLICT ON CONSTRAINT {p}_values_address DO UPDATE SET value = EXCLUDED.value,
                            expires_at = EXCLUDED.expires_at, sequence_number = EXCLUDED.sequence_number
                        WHERE a.address = EXCLUDED.address;
                        IF NOT FOUND THEN
                            RAISE EXCEPTION 'Two addresses have the same hash.' USING ERRCODE = '23505';
                        END IF;
                    END IF;
                    v_changes := v_changes || jsonb_build_array(jsonb_build_object(
                        'address', v_address, 'value', v_operation->'value',
                        'expiresAt', (extract(epoch FROM v_expires_at) * 1000000)::bigint));
                END LOOP;
                PERFORM {p}_record(p_pdp_id, v_sequence_number, v_changes);
                IF p_transaction_id IS NOT NULL THEN
                    UPDATE {p}_receipts SET sequence_number = v_sequence_number
                    WHERE transaction_id = p_transaction_id;
                END IF;
                RETURN v_sequence_number;
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_end_due(p_pdp_id text) RETURNS bigint
            LANGUAGE plpgsql AS $f$
            DECLARE
                v_sequence_number bigint;
                v_changes         jsonb;
            BEGIN
                IF NOT EXISTS (SELECT 1 FROM {p}_values a WHERE a.pdp_id = p_pdp_id
                        AND a.expires_at <= clock_timestamp()) THEN
                    RETURN NULL;
                END IF;
                v_sequence_number := {p}_lock(p_pdp_id) + 1;
                WITH ended AS (
                    DELETE FROM {p}_values a WHERE a.pdp_id = p_pdp_id AND a.expires_at <= clock_timestamp()
                    RETURNING a.address)
                SELECT jsonb_agg(jsonb_build_object('address', e.address, 'value', NULL, 'expiresAt', NULL))
                INTO v_changes FROM ended e;
                IF v_changes IS NULL THEN
                    RETURN NULL;
                END IF;
                PERFORM {p}_record(p_pdp_id, v_sequence_number, v_changes);
                RETURN v_sequence_number;
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_end_due_everywhere() RETURNS void
            LANGUAGE plpgsql AS $f$
            DECLARE
                v_pdp_id text;
            BEGIN
                FOR v_pdp_id IN SELECT DISTINCT a.pdp_id FROM {p}_values a
                        WHERE a.expires_at <= clock_timestamp() LOOP
                    PERFORM {p}_end_due(v_pdp_id);
                END LOOP;
            END
            $f$;

            CREATE OR REPLACE FUNCTION {p}_trim(p_records interval, p_receipts interval) RETURNS void
            LANGUAGE sql AS $f$
                DELETE FROM {p}_transactions WHERE (pdp_id, sequence_number) IN (
                    SELECT t.pdp_id, t.sequence_number FROM {p}_transactions t
                    WHERE t.recorded_at < clock_timestamp() - p_records FOR UPDATE SKIP LOCKED);
                DELETE FROM {p}_receipts WHERE transaction_id IN (
                    SELECT r.transaction_id FROM {p}_receipts r
                    WHERE r.committed_at < clock_timestamp() - p_receipts FOR UPDATE SKIP LOCKED);
            $f$;
            """;

    /** The version of the tables and functions. Raised whenever they change. */
    static final int VERSION = 2;

    /** Whether every table and function exists, without taking a lock. */
    static final String COMPLETE = """
            SELECT to_regclass('{p}_values') IS NOT NULL AND to_regclass('{p}_sequence_numbers') IS NOT NULL
               AND to_regclass('{p}_transactions') IS NOT NULL AND to_regclass('{p}_receipts') IS NOT NULL
               AND to_regprocedure('{p}_schema_version()') IS NOT NULL
               AND to_regprocedure('{p}_address_hash(text)') IS NOT NULL
               AND to_regprocedure('{p}_address_parts(text)') IS NOT NULL
               AND to_regprocedure('{p}_lock(text)') IS NOT NULL
               AND to_regprocedure('{p}_record(text, bigint, jsonb)') IS NOT NULL
               AND to_regprocedure('{p}_commit(text, uuid, jsonb)') IS NOT NULL
               AND to_regprocedure('{p}_end_due(text)') IS NOT NULL
               AND to_regprocedure('{p}_end_due_everywhere()') IS NOT NULL
               AND to_regprocedure('{p}_trim(interval, interval)') IS NOT NULL
            """;

    /** Whether the function that tells the version exists. */
    static final String HAS_VERSION = "SELECT to_regprocedure('{p}_schema_version()') IS NOT NULL";

    /** The version of the tables and functions. */
    static final String VERSION_OF = "SELECT {p}_schema_version()";

    /** Holds the lock of the schema shared until the end of the transaction, as checking it does. */
    static final String SHARED_LOCK = "SELECT pg_advisory_xact_lock_shared(hashtext('sapl-attribute-repository:{p}'))";

    /** Holds the lock of the schema alone for the session until {@link #UNLOCK_ALONE}, as changing it does. */
    static final String LOCK_ALONE = "SELECT pg_advisory_lock(hashtext('sapl-attribute-repository:{p}'))";

    /** Gives the lock of {@link #LOCK_ALONE} back. */
    static final String UNLOCK_ALONE = "SELECT pg_advisory_unlock(hashtext('sapl-attribute-repository:{p}'))";

    /** The SQL state of a schema of a newer version. */
    static final String NEWER_VERSION_STATE = "55000";

    static final String COMMIT = "SELECT {p}_commit(?, ?, ?::jsonb)";

    static final String END_DUE = "SELECT {p}_end_due(?)";

    static final String TRIM = """
            SELECT {p}_trim(? * interval '1 millisecond', ? * interval '1 millisecond')
            """;

    static final String POINT = """
            SELECT coalesce((SELECT s.sequence_number FROM {p}_sequence_numbers s WHERE s.pdp_id = ?), 0),
                   (extract(epoch FROM clock_timestamp()) * 1000000)::bigint
            """;

    static final String TRANSACTIONS_AFTER = """
            SELECT t.sequence_number, t.changes::text FROM {p}_transactions t
            WHERE t.pdp_id = ? AND t.sequence_number > ? AND t.sequence_number <= ?
            ORDER BY t.sequence_number LIMIT ?
            """;

    static final String VALUES = """
            SELECT r.ord, a.value, (extract(epoch FROM a.expires_at) * 1000000)::bigint
            FROM unnest(?::text[]) WITH ORDINALITY AS r(address, ord)
            JOIN {p}_values a ON a.pdp_id = ? AND a.address_hash = {p}_address_hash(r.address)
                              AND a.address = r.address
            """;

    /** The placeholder for the conditions of a filter in {@link #LIST} and {@link #COUNT}. */
    static final String CONDITIONS = "{conditions}";

    static final String LIST = """
            SELECT a.address, a.value FROM {p}_values a WHERE a.pdp_id = ?{conditions}
            ORDER BY a.address_hash, a.address OFFSET ? LIMIT ?
            """;

    static final String COUNT = "SELECT count(*) FROM {p}_values a WHERE a.pdp_id = ?{conditions}";

    /** A filter condition: the name of the address is the parameter. */
    static final String NAME_IS = " AND (a.address_parts->>'name') COLLATE \"C\" = ?";

    /** A filter condition: the name of the address lies from the first parameter to before the second. */
    static final String NAME_FROM_TO = " AND (a.address_parts->>'name') COLLATE \"C\" >= ? AND (a.address_parts->>'name') COLLATE \"C\" < ?";

    /** A filter condition: the address has no entity. */
    static final String NO_ENTITY = " AND a.address_parts IS NOT NULL AND a.address_parts->'entity' IS NULL";

    /** A filter condition: the entity of the address is the parameter, as the text of a part of an address. */
    static final String ENTITY_IS = " AND a.address_parts->'entity' = ?::jsonb";

    /** A filter condition: the argument at the first parameter is the second, as the text of a part of an address. */
    static final String ARGUMENT_IS = " AND a.address_parts->'arguments'->(?::integer) = ?::jsonb";

    /** A filter condition: the address has as many arguments as the parameter. */
    static final String ARGUMENT_COUNT_IS = " AND jsonb_array_length(a.address_parts->'arguments') = ?";

    static final String CHANNEL = "{p}_transactions";

    /**
     * @param statement a statement with the placeholder
     * @param prefix the prefix
     * @return the statement for the prefix
     */
    static String withPrefix(String statement, String prefix) {
        return statement.replace(PREFIX, prefix).replace("{version}", Integer.toString(VERSION))
                .replace("{max_ttl_micros}", Long.toString(TimeToLive.Limited.MAX.toNanos() / 1000));
    }
}
