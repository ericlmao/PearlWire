/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.pearlwire.proxy.queue.store;

import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.pearlwire.proxy.server.ServerCapacity;

/**
 * Keeps the queues of a single proxy in memory. Does the same as {@code queue.lua}.
 */
public final class LocalQueueStore implements QueueStore {

  // The counts of players on a server are never older than this
  private static final long MAX_COUNT_AGE = 60_000;

  private final LongSupplier clock;
  private final Map<UUID, Entry> entries = new HashMap<>();
  private final Map<String, TreeSet<Entry>> queues = new HashMap<>();
  // When the slots of players who are being sent are free again, by server
  private final Map<String, Map<UUID, Long>> slots = new HashMap<>();
  // When players have reached a server
  private final Map<String, Map<UUID, Long>> arrivals = new HashMap<>();
  private final Map<String, Long> lastSent = new HashMap<>();
  private final Set<String> paused = new HashSet<>();
  private long lastSequence;

  /**
   * Creates a store.
   *
   * @param clock returns the time in milliseconds
   */
  public LocalQueueStore(LongSupplier clock) {
    this.clock = clock;
  }

  @Override
  public QueueEntry join(QueueMember member, OptionalLong sequence) {
    Entry entry = this.entries.get(member.id());
    if (entry != null) {
      detach(entry);
    }
    if (entry == null || !entry.member.queue().equals(member.queue())) {
      long newSequence = sequence.orElse(this.lastSequence + 1);
      this.lastSequence = Math.max(this.lastSequence, newSequence);
      entry = new Entry(member, newSequence);
      this.entries.put(member.id(), entry);
    }
    entry.member = member;
    setWaiting(entry);
    return describe(entry);
  }

  @Override
  public Optional<String> resume(UUID player, String session, boolean takeover) {
    Entry entry = this.entries.get(player);
    if (entry == null || (!takeover && !entry.member.session().equals(session))) {
      return Optional.empty();
    }
    detach(entry);
    QueueMember old = entry.member;
    entry.member = new QueueMember(player, old.name(), session, old.queue(), old.priority(),
        old.ignoresFull());
    entry.retryAt = 0;
    setWaiting(entry);
    return Optional.of(old.queue());
  }

  @Override
  public void leave(UUID player, String session) {
    Entry entry = find(player, session);
    if (entry != null) {
      delete(entry);
    }
  }

  @Override
  public void disconnect(UUID player, String session, Duration grace) {
    Entry entry = find(player, session);
    if (entry != null) {
      setAway(entry, grace);
    }
  }

  @Override
  public Optional<Dispatch> dispatch(String queue, List<ServerCapacity> servers, Duration interval,
      Duration timeout) {
    long now = this.clock.getAsLong();
    Long last = this.lastSent.get(queue);
    if (this.paused.contains(queue)
        || (last != null && last <= now && now - last < interval.toMillis())) {
      return Optional.empty();
    }

    Comparator<ServerCapacity> byPlayers = Comparator.comparingLong(this::countPlayers);
    String emptiest = servers.stream().min(byPlayers).map(ServerCapacity::name).orElse(null);
    String free = servers.stream()
        .filter(server -> countPlayers(server) < server.maxPlayers())
        .min(byPlayers).map(ServerCapacity::name).orElse(null);

    for (Entry entry : this.queues.getOrDefault(queue, new TreeSet<>())) {
      String server = free == null && entry.member.ignoresFull() ? emptiest : free;
      if (server != null && entry.retryAt <= now) {
        detach(entry);
        entry.state = State.SENDING;
        entry.server = server;
        entry.expiry = now + timeout.toMillis();
        slotsOf(server).put(entry.member.id(), entry.expiry);
        this.lastSent.put(queue, now);
        return Optional.of(new Dispatch(entry.member.id(), server));
      }
    }
    return Optional.empty();
  }

  @Override
  public void arrive(UUID player, String session) {
    Entry entry = find(player, session);
    if (entry != null) {
      String server = entry.server;
      delete(entry);
      if (server != null) {
        this.arrivals.computeIfAbsent(server, name -> new HashMap<>())
            .put(player, this.clock.getAsLong());
      }
    }
  }

  @Override
  public OptionalInt fail(UUID player, String session, Duration delay, boolean counts) {
    Entry entry = find(player, session);
    if (entry == null || entry.state == State.AWAY) {
      return OptionalInt.empty();
    }
    if (counts) {
      entry.attempts++;
    }
    long retryAt = this.clock.getAsLong() + delay.toMillis();
    entry.retryAt = counts ? retryAt : Math.max(retryAt, entry.retryAt);
    setWaiting(entry);
    return OptionalInt.of(entry.attempts);
  }

  @Override
  public QueueSnapshot sync(Duration grace) {
    long now = this.clock.getAsLong();
    for (Entry entry : List.copyOf(this.entries.values())) {
      if (entry.state != State.WAITING && entry.expiry <= now) {
        if (entry.state == State.SENDING) {
          setWaiting(entry);
        } else {
          delete(entry);
        }
      }
    }
    Map<UUID, Integer> positions = new HashMap<>();
    for (TreeSet<Entry> queue : this.queues.values()) {
      int position = 0;
      for (Entry entry : queue) {
        positions.put(entry.member.id(), ++position);
      }
    }
    return new QueueSnapshot(false, Set.copyOf(this.paused), this.entries.values().stream()
        .filter(entry -> entry.state != State.AWAY)
        .map(entry -> describe(entry, positions.getOrDefault(entry.member.id(), 0)))
        .toList());
  }

  @Override
  public void setPaused(String queue, boolean paused) {
    if (paused) {
      this.paused.add(queue);
    } else {
      this.paused.remove(queue);
    }
  }

  @Override
  public QueueListing list(String queue, int limit) {
    Set<Entry> waiting = this.queues.getOrDefault(queue, new TreeSet<>());
    return new QueueListing(waiting.size(),
        waiting.stream().limit(limit).map(entry -> entry.member.name()).toList());
  }

  @Override
  public Optional<String> kick(String name) {
    Optional<Entry> found = this.entries.values().stream()
        .filter(entry -> entry.member.name().equalsIgnoreCase(name))
        .findAny();
    found.ifPresent(this::delete);
    return found.map(entry -> entry.member.queue());
  }

  @Override
  public void shutdown(Duration grace) {
    close();
  }

  @Override
  public void close() {
    this.entries.clear();
    this.queues.clear();
  }

  private @Nullable Entry find(UUID player, String session) {
    Entry entry = this.entries.get(player);
    return entry != null && entry.member.session().equals(session) ? entry : null;
  }

  private long countPlayers(ServerCapacity server) {
    long now = this.clock.getAsLong();
    Map<UUID, Long> arrived = this.arrivals.getOrDefault(server.name(), new HashMap<>());
    arrived.values().removeIf(time -> time <= now - MAX_COUNT_AGE);
    return server.players() + slotsOf(server.name()).size()
        + arrived.values().stream().filter(time -> time >= now - server.age()).count();
  }

  private Map<UUID, Long> slotsOf(String server) {
    Map<UUID, Long> serverSlots = this.slots.computeIfAbsent(server, name -> new HashMap<>());
    serverSlots.values().removeIf(expiry -> expiry <= this.clock.getAsLong());
    return serverSlots;
  }

  private void detach(Entry entry) {
    TreeSet<Entry> queue = this.queues.get(entry.member.queue());
    if (queue != null && queue.remove(entry) && queue.isEmpty()) {
      this.queues.remove(entry.member.queue());
    }
    if (entry.server != null) {
      slotsOf(entry.server).remove(entry.member.id());
      entry.server = null;
    }
  }

  private void delete(Entry entry) {
    detach(entry);
    this.entries.remove(entry.member.id());
  }

  private void setWaiting(Entry entry) {
    detach(entry);
    entry.state = State.WAITING;
    this.queues.computeIfAbsent(entry.member.queue(), name -> new TreeSet<>()).add(entry);
  }

  private void setAway(Entry entry, Duration grace) {
    if (grace.isZero()) {
      delete(entry);
      return;
    }
    detach(entry);
    entry.state = State.AWAY;
    entry.expiry = this.clock.getAsLong() + grace.toMillis();
  }

  private QueueEntry describe(Entry entry) {
    TreeSet<Entry> queue = this.queues.getOrDefault(entry.member.queue(), new TreeSet<>());
    return describe(entry, queue.contains(entry) ? queue.headSet(entry).size() + 1 : 0);
  }

  private QueueEntry describe(Entry entry, int position) {
    QueueMember member = entry.member;
    TreeSet<Entry> queue = this.queues.getOrDefault(member.queue(), new TreeSet<>());
    return new QueueEntry(member.id(), member.session(), member.queue(),
        entry.state == State.SENDING, position, queue.size(), entry.sequence);
  }

  private enum State {
    WAITING, SENDING, AWAY
  }

  private static final class Entry implements Comparable<Entry> {

    private static final Comparator<Entry> ORDER = Comparator
        .<Entry>comparingInt(entry -> -entry.member.priority())
        .thenComparingLong(entry -> entry.sequence)
        .thenComparing(entry -> entry.member.id());

    private final long sequence;
    // Part of the order, so it only changes while the entry is not in a queue
    private QueueMember member;
    private State state = State.WAITING;
    private int attempts;
    private long retryAt;
    // When the state ends
    private long expiry;
    private @Nullable String server;

    private Entry(QueueMember member, long sequence) {
      this.member = member;
      this.sequence = sequence;
    }

    @Override
    public int compareTo(Entry other) {
      return ORDER.compare(this, other);
    }
  }
}
