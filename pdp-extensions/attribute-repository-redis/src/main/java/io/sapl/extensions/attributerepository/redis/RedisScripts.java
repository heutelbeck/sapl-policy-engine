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
package io.sapl.extensions.attributerepository.redis;

import lombok.experimental.UtilityClass;

/**
 * The Lua scripts of the attribute repository in Redis. Redis runs each
 * script as a whole without anything in between, so a script sees and leaves
 * one consistent state.
 * <p>
 * Every key of a PDP id starts with the hash tag {@code {<prefix>:<pdpId>}},
 * so that all of them lie in one slot of a cluster:
 * {@code ...:values} is a hash from the text of an address to the text of its
 * value, {@code ...:addresses} a sorted set with a member for every address
 * that holds a value: its attribute name, a zero byte and its text, all with
 * the score zero, so that they are listed in the order of their name and text
 * and the addresses of a name or a library lie together, {@code ...:expires} a sorted set of the addresses with a
 * limited time
 * to live by its end in microseconds of the Redis clock, {@code ...:sequence}
 * the last sequence number and {@code ...:transactions} a stream with the
 * record of every transaction under the id {@code <sequence number>-0}.
 * {@code ...:receipt:<transaction id>} holds the sequence number of a
 * committed transaction id and expires by itself.
 * <p>
 * The text of addresses and values is as {@code AttributeEncoding} writes it,
 * the record lists its changes as {@code RecordEncoding} does. A script writes
 * every number of a record with {@code %d}, so that it is an exact integer
 * whatever precision the JSON library of Redis uses for Lua numbers. A Lua
 * number holds the sequence number exactly up to 2^53, which a PDP id reaches
 * after about 285 years at a million transactions per second.
 *
 * @since 5.0.0
 */
@UtilityClass
class RedisScripts {

    /**
     * Shared by every writing script: the time of Redis, the check that every
     * write is allowed and the trimming of old records. The first line tells
     * Redis that the script writes, so that Redis refuses it as a whole when
     * it is out of memory instead of failing it after a first write.
     */
    private static final String COMMON = """
            #!lua
            local function now_micros()
                local time = redis.call('TIME')
                return tonumber(time[1]) * 1000000 + tonumber(time[2])
            end

            -- Redis does not undo the writes of a script that fails, so a script
            -- checks every write it may make before its first write. Returns
            -- the first command the user may not run, or nil.
            local function denied(commands)
                for _, command in ipairs(commands) do
                    if not redis.acl_check_cmd(unpack(command)) then return command[1] end
                end
                return nil
            end

            local function change(address, value, expires_at)
                local text = '{"address":' .. cjson.encode(address) .. ',"value":'
                if value then text = text .. cjson.encode(value) else text = text .. 'null' end
                text = text .. ',"expiresAt":'
                if expires_at then text = text .. string.format('%d', expires_at) else text = text .. 'null' end
                return text .. '}'
            end

            -- The member of an address in the set of addresses.
            local function member(address)
                local name = string.match(address, ',"name":"([^"]*)"}$') or ''
                return name .. '\0' .. address
            end

            local function record(transactions, sequence_number, changes, now)
                redis.call('XADD', transactions, string.format('%d', sequence_number) .. '-0',
                    'changes', '[' .. table.concat(changes, ',') .. ']', 'at', string.format('%d', now))
            end

            -- Runs after every write that decides the outcome and never fails,
            -- so that it cannot turn a commit into a failure. Trims at most the
            -- oldest 100 records, and only those whose retention has passed.
            local function announce(transactions, now, retention, channel, pdp_id)
                redis.pcall('PUBLISH', channel, pdp_id)
                local oldest = redis.pcall('XRANGE', transactions, '-', '+', 'COUNT', 100)
                if type(oldest) ~= 'table' or oldest.err then return end
                local first_kept = nil
                local last_old = nil
                for _, entry in ipairs(oldest) do
                    if tonumber(entry[2][4]) >= now - retention then first_kept = entry[1] break end
                    last_old = entry[1]
                end
                if first_kept then
                    redis.pcall('XTRIM', transactions, 'MINID', first_kept)
                elseif last_old then
                    local number = string.match(last_old, '^(%d+)')
                    redis.pcall('XTRIM', transactions, 'MINID', number .. '-1')
                end
            end
            """;

    /**
     * Commits a transaction unless its id was committed before. Keys: values,
     * expires, sequence, transactions, addresses, receipt. Arguments: PDP id, channel,
     * operations as JSON, receipt lifetime in milliseconds, record retention
     * in microseconds. Returns the sequence number as text.
     */
    static final String COMMIT = COMMON
            + """
                    local known = redis.call('GET', KEYS[6])
                    if known then return known end
                    local operations = cjson.decode(ARGV[3])
                    local refused = denied({{'HSET', KEYS[1], 'a', 'v'}, {'HDEL', KEYS[1], 'a'}, {'ZADD', KEYS[2], '0', 'a'},
                        {'ZREM', KEYS[2], 'a'}, {'INCR', KEYS[3]}, {'XADD', KEYS[4], '1-0', 'changes', '[]', 'at', '0'},
                        {'ZADD', KEYS[5], '0', 'a'}, {'ZREM', KEYS[5], 'a'}, {'SET', KEYS[6], '1', 'PX', ARGV[4]}})
                    if refused then return redis.error_reply('NOPERM The attribute repository may not run ' .. refused .. '.') end
                    local now = now_micros()
                    local sequence_number = redis.call('INCR', KEYS[3])
                    local changes = {}
                    for _, operation in ipairs(operations) do
                        local address = operation['address']
                        local value = operation['value']
                        local expires_at = nil
                        if value == nil or value == cjson.null then
                            value = nil
                            redis.call('HDEL', KEYS[1], address)
                            redis.call('ZREM', KEYS[2], address)
                            redis.call('ZREM', KEYS[5], member(address))
                        else
                            redis.call('HSET', KEYS[1], address, value)
                            redis.call('ZADD', KEYS[5], 0, member(address))
                            local time_to_live = operation['timeToLive']
                            if time_to_live == nil or time_to_live == cjson.null then
                                redis.call('ZREM', KEYS[2], address)
                            else
                                expires_at = now + time_to_live
                                redis.call('ZADD', KEYS[2], expires_at, address)
                            end
                        end
                        changes[#changes + 1] = change(address, value, expires_at)
                    end
                    record(KEYS[4], sequence_number, changes, now)
                    redis.call('SET', KEYS[6], sequence_number, 'PX', ARGV[4])
                    announce(KEYS[4], now, tonumber(ARGV[5]), ARGV[2], ARGV[1])
                    return string.format('%d', sequence_number)
                    """;

    /**
     * Ends at most a number of the values whose time to live has passed, as
     * one recorded transaction. Keys: values, expires, sequence, transactions,
     * addresses. Arguments: PDP id, channel, record retention in microseconds,
     * the most values. Returns how many values ended.
     */
    static final String END_DUE = COMMON
            + """
                    local now = now_micros()
                    local due = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', string.format('%d', now), 'LIMIT', 0, ARGV[4])
                    if #due == 0 then return 0 end
                    local refused = denied({{'HDEL', KEYS[1], 'a'}, {'ZREM', KEYS[2], 'a'}, {'INCR', KEYS[3]},
                        {'XADD', KEYS[4], '1-0', 'changes', '[]', 'at', '0'}, {'ZREM', KEYS[5], 'a'}})
                    if refused then return redis.error_reply('NOPERM The attribute repository may not run ' .. refused .. '.') end
                    local sequence_number = redis.call('INCR', KEYS[3])
                    local changes = {}
                    for _, address in ipairs(due) do
                        redis.call('HDEL', KEYS[1], address)
                        redis.call('ZREM', KEYS[2], address)
                        redis.call('ZREM', KEYS[5], member(address))
                        changes[#changes + 1] = change(address, nil, nil)
                    end
                    record(KEYS[4], sequence_number, changes, now)
                    announce(KEYS[4], now, tonumber(ARGV[3]), ARGV[2], ARGV[1])
                    return #due
                    """;

    /**
     * Reads at one point: the last sequence number, the time, the records
     * after a sequence number up to the point, at most a number of them, and
     * the values of addresses. Keys: values, expires, sequence, transactions.
     * Arguments: the sequence number after which to read records or an empty
     * text for none, the most records, then the addresses. Returns the point,
     * the time, the records as pairs of id and changes, and per address its
     * value and the end of its time to live, each or {@code false}.
     */
    static final String READ = """
            #!lua flags=no-writes
            local time = redis.call('TIME')
            local now = tonumber(time[1]) * 1000000 + tonumber(time[2])
            local point = redis.call('GET', KEYS[3]) or '0'
            local records = {}
            if ARGV[1] ~= '' and tonumber(ARGV[1]) < tonumber(point) then
                local entries = redis.call('XRANGE', KEYS[4], '(' .. ARGV[1] .. '-0', point .. '-0',
                    'COUNT', ARGV[2])
                for _, entry in ipairs(entries) do
                    records[#records + 1] = entry[1]
                    records[#records + 1] = entry[2][2]
                end
            end
            local values = {}
            for index = 3, #ARGV do
                values[#values + 1] = redis.call('HGET', KEYS[1], ARGV[index])
                local expires_at = redis.call('ZSCORE', KEYS[2], ARGV[index])
                if expires_at then expires_at = string.format('%d', tonumber(expires_at)) end
                values[#values + 1] = expires_at
            end
            return {point, string.format('%d', now), records, values}
            """;

    /**
     * Lists the values of the members of the set of addresses in a range of
     * their order. Keys: values, expires, sequence, transactions, addresses.
     * Arguments: the first and the last member of the range as
     * {@code ZRANGEBYLEX} takes them, offset, limit. Returns how many members
     * it looked at, then pairs of address and value.
     */
    static final String LIST = """
            #!lua flags=no-writes
            local members = redis.call('ZRANGEBYLEX', KEYS[5], ARGV[1], ARGV[2], 'LIMIT', ARGV[3], ARGV[4])
            local page = {#members}
            for _, member in ipairs(members) do
                local address = string.sub(member, string.find(member, '\0', 1, true) + 1)
                local value = redis.call('HGET', KEYS[1], address)
                if value then
                    page[#page + 1] = address
                    page[#page + 1] = value
                end
            end
            return page
            """;

    /**
     * Counts the members of the set of addresses in a range of their order.
     * Keys: values, expires, sequence, transactions, addresses. Arguments: the
     * first and the last member of the range as {@code ZLEXCOUNT} takes them.
     * Returns their number.
     */
    static final String COUNT = """
            #!lua flags=no-writes
            return redis.call('ZLEXCOUNT', KEYS[5], ARGV[1], ARGV[2])
            """;
}
