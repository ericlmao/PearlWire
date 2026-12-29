-- The operations of RedisQueueStore. Redis runs a script without interruption, so no other proxy can
-- change the queues in between. LocalQueueStore does the same for a single proxy, keep both in sync.
--
-- KEYS[1]: the prefix of all keys
-- ARGV[1]: the operation
-- ARGV[2]: the ID of the proxy
-- ARGV[3...]: the arguments of the operation
--
-- All times are in milliseconds and come from the clock of Redis, not from the proxies.

local PRIORITY_LIMIT = 1000
-- Sequences stay below this, so that a score is a whole number that a double can represent
local SEQUENCE_LIMIT = 4398046511104
local PROXY_TIMEOUT = 10000
-- How many players at the front of a queue to check, and how many to load at once
local SCAN_LIMIT = 2000
local SCAN_BATCH = 50
-- If a proxy doesn't send its player who is next after this time, pass over all its players in the
-- queue for a while. It may not be able to reach the server.
local CLAIM_TIMEOUT = 3000
local CLAIM_RETRY = 30000
-- The counts of players on a server are never older than this
local MAX_COUNT_AGE = 60000

local prefix = KEYS[1]
local proxy = ARGV[2]

local ENTRIES = prefix .. 'entries' -- hash: player -> entry as JSON
local AWAY = prefix .. 'away' -- sorted set: player -> when they lose their place
local SENDING = prefix .. 'sending' -- sorted set: player -> when they wait again
local PROXIES = prefix .. 'proxies' -- sorted set: proxy -> last sync
local PAUSED = prefix .. 'paused' -- set: queue
local LAST_SENT = prefix .. 'last-sent' -- hash: queue -> time
local SEQUENCE = prefix .. 'sequence'
local EPOCH = prefix .. 'epoch' -- changes when all data is lost
-- How often the proxy has synced. This goes back when Redis restores an old backup.
local REVISION = prefix .. 'revision:' .. proxy
local REVISION_EXPIRY = 24 * 60 * 60 * 1000

-- sorted set: player -> score
local function waiting_key(queue)
  return prefix .. 'waiting:' .. queue
end

-- sorted set: player who is sent to full servers -> score
local function full_key(queue)
  return prefix .. 'full:' .. queue
end

-- hash: proxy -> since when and until when its player has blocked the queue
local function blocked_key(queue)
  return prefix .. 'blocked:' .. queue
end

-- sorted set: proxy -> until when to pass over its players
local function skipped_key(queue)
  return prefix .. 'skipped:' .. queue
end

-- sorted set: player who is being sent -> when the slot is free again
local function slots_key(server)
  return prefix .. 'slots:' .. server
end

-- sorted set: player -> when they reached the server
local function arrivals_key(server)
  return prefix .. 'arrivals:' .. server
end

-- set: player
local function players_key(owner)
  return prefix .. 'players:' .. owner
end

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local function load(id)
  local json = redis.call('HGET', ENTRIES, id)
  return json and cjson.decode(json) or nil
end

local function save(id, entry)
  redis.call('HSET', ENTRIES, id, cjson.encode(entry))
end

-- Removes everything that depends on the state of an entry
local function detach(id, entry)
  redis.call('ZREM', waiting_key(entry.queue), id)
  redis.call('ZREM', full_key(entry.queue), id)
  redis.call('ZREM', AWAY, id)
  redis.call('ZREM', SENDING, id)
  if entry.server then
    redis.call('ZREM', slots_key(entry.server), id)
    entry.server = nil
  end
  if entry.proxy then
    redis.call('SREM', players_key(entry.proxy), id)
    entry.proxy = nil
  end
end

local function delete(id, entry)
  detach(id, entry)
  redis.call('HDEL', ENTRIES, id)
end

local function set_waiting(id, entry, owner)
  detach(id, entry)
  entry.state = 'waiting'
  entry.proxy = owner
  redis.call('SADD', players_key(owner), id)
  local score = (PRIORITY_LIMIT - entry.priority) * SEQUENCE_LIMIT + entry.sequence
  score = string.format('%.0f', score)
  redis.call('ZADD', waiting_key(entry.queue), score, id)
  if entry.ignores_full then
    redis.call('ZADD', full_key(entry.queue), score, id)
  end
  save(id, entry)
end

local function set_away(id, entry, grace)
  if grace <= 0 then
    delete(id, entry)
    return
  end
  detach(id, entry)
  entry.state = 'away'
  entry.retry_at = nil
  redis.call('ZADD', AWAY, now + grace, id)
  save(id, entry)
end

local function release_players(owner, grace)
  for _, id in ipairs(redis.call('SMEMBERS', players_key(owner))) do
    local entry = load(id)
    if entry and entry.proxy == owner then
      set_away(id, entry, grace)
    end
  end
  redis.call('DEL', players_key(owner))
  redis.call('ZREM', PROXIES, owner)
end

local function position_of(id, entry)
  local rank = redis.call('ZRANK', waiting_key(entry.queue), id)
  return rank and rank + 1 or 0
end

local function describe(id, entry)
  return {
    id, entry.session, entry.queue, entry.state, position_of(id, entry),
    redis.call('ZCARD', waiting_key(entry.queue)), entry.sequence
  }
end

local function raise_sequence(sequence)
  if tonumber(sequence) > tonumber(redis.call('GET', SEQUENCE) or '0') then
    redis.call('SET', SEQUENCE, sequence)
  end
end

local operations = {}

-- known_sequence is the last one the proxy knows, which is higher if Redis has lost data
function operations.join(
    id, name, session, queue, priority, ignores_full, sequence, known_sequence)
  raise_sequence(known_sequence)
  local entry = load(id)
  if entry and entry.queue ~= queue then
    delete(id, entry)
    entry = nil
  end
  if not entry then
    entry = { queue = queue, attempts = 0 }
    if sequence ~= '' then
      entry.sequence = tonumber(sequence)
      raise_sequence(sequence)
    else
      entry.sequence = redis.call('INCR', SEQUENCE)
    end
  end
  entry.name = name
  entry.session = session
  entry.priority = tonumber(priority)
  entry.ignores_full = ignores_full == 'true'
  set_waiting(id, entry, proxy)
  return describe(id, entry)
end

function operations.resume(id, session, takeover)
  local entry = load(id)
  if not entry or (takeover ~= 'true' and entry.session ~= session) then
    return false
  end
  entry.session = session
  entry.retry_at = nil
  set_waiting(id, entry, proxy)
  return entry.queue
end

function operations.leave(id, session)
  local entry = load(id)
  if entry and entry.session == session then
    delete(id, entry)
  end
  return false
end

function operations.disconnect(id, session, grace)
  local entry = load(id)
  if entry and entry.session == session then
    set_away(id, entry, tonumber(grace))
  end
  return false
end

function operations.arrive(id, session)
  local entry = load(id)
  if entry and entry.session == session then
    local server = entry.server
    delete(id, entry)
    if server then
      redis.call('ZADD', arrivals_key(server), now, id)
    end
  end
  return false
end

function operations.fail(id, session, delay, counts)
  local entry = load(id)
  if not entry or entry.session ~= session or entry.state == 'away' then
    return -1
  end
  if counts == 'true' then
    entry.attempts = entry.attempts + 1
  end
  local retry_at = now + tonumber(delay)
  if counts ~= 'true' then
    retry_at = math.max(retry_at, entry.retry_at or 0)
  end
  entry.retry_at = retry_at
  set_waiting(id, entry, proxy)
  return entry.attempts
end

-- Picks the server with the fewest players, and the one with the fewest that has a free slot
local function pick_servers(servers)
  local emptiest, emptiest_load, free, free_load
  for i = 1, #servers, 4 do
    local server = servers[i]
    local counted_at = now - tonumber(servers[i + 3])
    redis.call('ZREMRANGEBYSCORE', slots_key(server), '-inf', now)
    redis.call('ZREMRANGEBYSCORE', arrivals_key(server), '-inf', now - MAX_COUNT_AGE)
    local players = tonumber(servers[i + 1]) + redis.call('ZCARD', slots_key(server))
        + redis.call('ZCOUNT', arrivals_key(server), string.format('%.0f', counted_at), '+inf')
    if not emptiest or players < emptiest_load then
      emptiest, emptiest_load = server, players
    end
    if players < tonumber(servers[i + 2]) and (not free or players < free_load) then
      free, free_load = server, players
    end
  end
  return emptiest, free
end

-- Checks if a proxy has had enough time to send its player who is next
local function is_unclaimed(queue, owner)
  local blocked = redis.call('HGET', blocked_key(queue), owner)
  local since, seen = now, now
  if blocked then
    since, seen = string.match(blocked, '(%d+) (%d+)')
    since, seen = tonumber(since), tonumber(seen)
    if now - seen > 1000 then
      -- Something else has kept the queue from sending players in the meantime
      since = now
    end
  end
  if now - since > CLAIM_TIMEOUT then
    redis.call('HDEL', blocked_key(queue), owner)
    redis.call('ZADD', skipped_key(queue), now + CLAIM_RETRY, owner)
    return true
  end
  redis.call('HSET', blocked_key(queue), owner, string.format('%.0f %.0f', since, now))
  return false
end

function operations.dispatch(queue, interval, timeout, ...)
  if redis.call('SISMEMBER', PAUSED, queue) == 1 then
    return false
  end
  local emptiest, free = pick_servers({...})
  if free then
    -- The proxy is able to send players
    redis.call('HDEL', blocked_key(queue), proxy)
    redis.call('ZREM', skipped_key(queue), proxy)
  end
  local last_sent = tonumber(redis.call('HGET', LAST_SENT, queue) or '0')
  -- The clock may have been set back
  if last_sent <= now and now - last_sent < tonumber(interval) then
    return false
  end

  local server = free or emptiest
  local candidates = free and waiting_key(queue) or full_key(queue)
  local skipped = {}
  redis.call('ZREMRANGEBYSCORE', skipped_key(queue), '-inf', now)
  for _, owner in ipairs(redis.call('ZRANGE', skipped_key(queue), 0, -1)) do
    skipped[owner] = true
  end
  skipped[proxy] = nil

  -- Goes on after a player of another proxy, so that the time of all proxies in front runs at once
  local is_blocked = false
  for start = 0, SCAN_LIMIT - 1, SCAN_BATCH do
    local ids = redis.call('ZRANGE', candidates, start, start + SCAN_BATCH - 1)
    for _, id in ipairs(ids) do
      local entry = load(id)
      if entry and (entry.retry_at or 0) <= now and not skipped[entry.proxy] then
        if entry.proxy == proxy then
          if is_blocked then
            return false
          end
          local expiry = now + tonumber(timeout)
          redis.call('ZREM', waiting_key(queue), id)
          redis.call('ZREM', full_key(queue), id)
          redis.call('ZADD', SENDING, expiry, id)
          redis.call('ZADD', slots_key(server), expiry, id)
          redis.call('HSET', LAST_SENT, queue, now)
          -- The queue moves, so the proxies behind this player have only waited for their turn
          redis.call('DEL', blocked_key(queue))
          entry.state = 'sending'
          entry.server = server
          save(id, entry)
          return { id, server }
        end
        is_blocked = not is_unclaimed(queue, entry.proxy) or is_blocked
        skipped[entry.proxy] = true
      end
    end
    if #ids < SCAN_BATCH then
      return false
    end
  end
  return false
end

function operations.sync(grace, epoch)
  redis.call('ZADD', PROXIES, now, proxy)
  -- After an outage of Redis all proxies seem to have stopped. Give them time to return.
  local stopped_grace = math.max(tonumber(grace), 3 * PROXY_TIMEOUT)
  for _, stopped in ipairs(
      redis.call('ZRANGEBYSCORE', PROXIES, '-inf', now - PROXY_TIMEOUT)) do
    release_players(stopped, stopped_grace)
  end
  for _, id in ipairs(redis.call('ZRANGEBYSCORE', SENDING, '-inf', now)) do
    local entry = load(id)
    if entry and entry.proxy then
      set_waiting(id, entry, entry.proxy)
    else
      redis.call('ZREM', SENDING, id)
    end
  end
  for _, id in ipairs(redis.call('ZRANGEBYSCORE', AWAY, '-inf', now)) do
    local entry = load(id)
    if entry then
      delete(id, entry)
    else
      redis.call('ZREM', AWAY, id)
    end
  end

  redis.call('SETNX', EPOCH, epoch)
  local entries = {}
  for _, id in ipairs(redis.call('SMEMBERS', players_key(proxy))) do
    local entry = load(id)
    if entry and entry.proxy == proxy then
      entries[#entries + 1] = describe(id, entry)
    else
      redis.call('SREM', players_key(proxy), id)
    end
  end
  local revision = redis.call('INCR', REVISION)
  redis.call('PEXPIRE', REVISION, REVISION_EXPIRY)
  return {
    redis.call('GET', EPOCH), revision,
    tonumber(redis.call('GET', SEQUENCE) or '0'), redis.call('SMEMBERS', PAUSED), entries
  }
end

function operations.pause(queue, paused)
  redis.call(paused == 'true' and 'SADD' or 'SREM', PAUSED, queue)
  return false
end

function operations.list(queue, limit)
  local names = {}
  if tonumber(limit) > 0 then
    for _, id in ipairs(redis.call('ZRANGE', waiting_key(queue), 0, tonumber(limit) - 1)) do
      local entry = load(id)
      names[#names + 1] = entry and entry.name or nil
    end
  end
  return { redis.call('ZCARD', waiting_key(queue)), names }
end

function operations.kick(name)
  local entries = redis.call('HGETALL', ENTRIES)
  for i = 1, #entries, 2 do
    local entry = cjson.decode(entries[i + 1])
    if string.lower(entry.name) == string.lower(name) then
      delete(entries[i], entry)
      return entry.queue
    end
  end
  return false
end

function operations.shutdown(grace)
  release_players(proxy, tonumber(grace))
  return false
end

return operations[ARGV[1]](unpack(ARGV, 3))
