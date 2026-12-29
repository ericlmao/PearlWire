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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.pearlwire.proxy.server.ServerCapacity;

/**
 * What every {@link QueueStore} has to do.
 */
abstract class QueueStoreContract {

  static final Duration NONE = Duration.ZERO;
  static final Duration SHORT = Duration.ofMillis(150);
  static final Duration LONG = Duration.ofMinutes(1);
  static final List<ServerCapacity> ONLINE = List.of(new ServerCapacity("game", 0, 100, 0));

  final UUID alice = UUID.randomUUID();
  final UUID bob = UUID.randomUUID();
  final UUID carol = UUID.randomUUID();

  abstract QueueStore store();

  /** Lets some time pass. */
  abstract void advance(Duration duration) throws InterruptedException;

  static QueueMember member(UUID id, int priority) {
    return new QueueMember(id, "Player-" + id, "session", "game", priority, false);
  }

  final QueueEntry join(UUID id, int priority) {
    return store().join(member(id, priority), OptionalLong.empty());
  }

  final Optional<UUID> dispatch(Duration interval) {
    return store().dispatch("game", ONLINE, interval, LONG).map(Dispatch::player);
  }

  final QueueEntry entry(UUID id) {
    return store().sync(LONG).entries().stream().filter(entry -> entry.id().equals(id)).findAny()
        .orElseThrow();
  }

  @Test
  void ordersPlayersByPriorityAndTime() {
    assertEquals(1, join(this.alice, 0).position());
    assertEquals(2, join(this.bob, 0).position());
    QueueEntry first = join(this.carol, 5);

    assertEquals(1, first.position());
    assertEquals(3, first.size());
    assertEquals(3, entry(this.bob).position());
    assertEquals(Optional.of(this.carol), dispatch(NONE));
    assertEquals(Optional.of(this.alice), dispatch(NONE));
    assertEquals(Optional.of(this.bob), dispatch(NONE));
    assertEquals(Optional.empty(), dispatch(NONE));
  }

  @Test
  void keepsPlaceWhenJoiningTheSameQueueAgain() {
    join(this.alice, 0);
    join(this.bob, 0);

    assertEquals(1, join(this.alice, 0).position());
    assertEquals(1, join(this.bob, 1).position());
  }

  @Test
  void movesPlayerToAnotherQueue() {
    join(this.alice, 0);
    store().join(new QueueMember(this.alice, "Alice", "session", "other", 0, false),
        OptionalLong.empty());

    assertEquals(0, store().list("game", 10).size());
    assertEquals(List.of("Alice"), store().list("other", 10).names());
  }

  @Test
  void waitsBetweenPlayers() throws InterruptedException {
    join(this.alice, 0);
    join(this.bob, 0);

    assertEquals(Optional.of(this.alice), dispatch(SHORT));
    assertEquals(Optional.empty(), dispatch(SHORT));
    advance(SHORT);
    assertEquals(Optional.of(this.bob), dispatch(SHORT));
  }

  @Test
  void countsReservedSlots() {
    List<ServerCapacity> almostFull = List.of(new ServerCapacity("game", 9, 10, 10_000));
    join(this.alice, 0);
    join(this.bob, 0);

    assertTrue(store().dispatch("game", almostFull, NONE, LONG).isPresent());
    assertTrue(store().dispatch("game", almostFull, NONE, LONG).isEmpty());
    store().arrive(this.alice, "session");
    assertTrue(store().dispatch("game", almostFull, NONE, LONG).isEmpty());
  }

  @Test
  void freesSlotAfterFailure() {
    List<ServerCapacity> almostFull = List.of(new ServerCapacity("game", 9, 10, 0));
    join(this.alice, 0);
    join(this.bob, 0);

    assertTrue(store().dispatch("game", almostFull, NONE, LONG).isPresent());
    store().fail(this.alice, "session", LONG, true);
    assertEquals(this.bob,
        store().dispatch("game", almostFull, NONE, LONG).orElseThrow().player());
  }

  @Test
  void countsArrivedPlayersUntilTheServerDoes() throws InterruptedException {
    join(this.alice, 0);
    join(this.bob, 0);
    assertEquals(Optional.of(this.alice), dispatch(NONE));
    store().arrive(this.alice, "session");
    advance(SHORT);

    List<ServerCapacity> countedBefore = List.of(new ServerCapacity("game", 9, 10, 10_000));
    assertTrue(store().dispatch("game", countedBefore, NONE, LONG).isEmpty());
    List<ServerCapacity> countedAfter = List.of(new ServerCapacity("game", 9, 10, 10));
    assertTrue(store().dispatch("game", countedAfter, NONE, LONG).isPresent());
  }

  @Test
  void sendsOnlySomePlayersToFullServers() {
    List<ServerCapacity> full = List.of(new ServerCapacity("game", 10, 10, 0));
    join(this.alice, 0);
    store().join(new QueueMember(this.bob, "Bob", "session", "game", 0, true),
        OptionalLong.empty());

    assertEquals(Optional.of(new Dispatch(this.bob, "game")),
        store().dispatch("game", full, NONE, LONG));
    assertEquals(Optional.empty(), store().dispatch("game", full, NONE, LONG));
  }

  @Test
  void findsPlayerForFullServerFarBehind() {
    List<ServerCapacity> full = List.of(new ServerCapacity("game", 10, 10, 0));
    for (int i = 0; i < 150; i++) {
      join(UUID.randomUUID(), 0);
    }
    store().join(new QueueMember(this.bob, "Bob", "session", "game", 0, true),
        OptionalLong.empty());

    assertEquals(Optional.of(new Dispatch(this.bob, "game")),
        store().dispatch("game", full, NONE, LONG));
  }

  @Test
  void picksServerWithFewestPlayers() {
    join(this.alice, 0);
    join(this.bob, 0);
    join(this.carol, 0);
    List<ServerCapacity> servers = List.of(new ServerCapacity("a", 5, 10, 0),
        new ServerCapacity("b", 4, 10, 0), new ServerCapacity("c", 0, 0, 0));

    assertEquals("b", store().dispatch("game", servers, NONE, LONG).orElseThrow().server());
    // Both have 5 players now
    assertEquals("a", store().dispatch("game", servers, NONE, LONG).orElseThrow().server());
    assertEquals("b", store().dispatch("game", servers, NONE, LONG).orElseThrow().server());
  }

  @Test
  void doesNotSendWhilePaused() {
    join(this.alice, 0);
    store().setPaused("game", true);

    assertEquals(Set.of("game"), store().sync(LONG).paused());
    assertEquals(Optional.empty(), dispatch(NONE));
    store().setPaused("game", false);
    assertEquals(Optional.of(this.alice), dispatch(NONE));
  }

  @Test
  void sendsOthersWhilePlayerWaitsForRetry() throws InterruptedException {
    join(this.alice, 0);
    join(this.bob, 0);

    assertEquals(Optional.of(this.alice), dispatch(NONE));
    assertTrue(entry(this.alice).sending());
    assertEquals(OptionalInt.of(1), store().fail(this.alice, "session", SHORT, true));
    assertEquals(1, entry(this.alice).position());
    assertEquals(Optional.of(this.bob), dispatch(NONE));
    assertEquals(Optional.empty(), dispatch(NONE));
    advance(SHORT);
    assertEquals(Optional.of(this.alice), dispatch(NONE));
    assertEquals(OptionalInt.of(1), store().fail(this.alice, "session", NONE, false));
  }

  @Test
  void keepsLongerDelay() throws InterruptedException {
    join(this.alice, 0);
    dispatch(NONE);
    store().fail(this.alice, "session", LONG, true);
    store().fail(this.alice, "session", NONE, false);
    advance(SHORT);

    assertEquals(Optional.empty(), dispatch(NONE));
  }

  @Test
  void waitsAgainAfterTimeout() throws InterruptedException {
    join(this.alice, 0);
    assertTrue(store().dispatch("game", ONLINE, NONE, SHORT).isPresent());

    advance(SHORT);
    assertFalse(entry(this.alice).sending());
    assertEquals(Optional.of(this.alice), dispatch(NONE));
  }

  @Test
  void keepsPlaceOfDisconnectedPlayer() {
    join(this.alice, 0);
    join(this.bob, 0);
    store().disconnect(this.alice, "session", LONG);

    assertEquals(1, entry(this.bob).position());
    assertEquals(1, store().sync(LONG).entries().size());
    assertEquals(OptionalInt.empty(), store().fail(this.alice, "session", NONE, true));
    assertEquals(Optional.empty(), store().resume(this.alice, "new", false));
    assertEquals(Optional.of("game"), store().resume(this.alice, "new", true));
    assertEquals(1, entry(this.alice).position());
    assertEquals("new", entry(this.alice).session());
    assertEquals(2, entry(this.bob).position());
  }

  @Test
  void forgetsPlayerAfterGrace() throws InterruptedException {
    join(this.alice, 0);
    store().disconnect(this.alice, "session", SHORT);
    advance(SHORT);
    store().sync(LONG);

    assertEquals(Optional.empty(), store().resume(this.alice, "new", true));

    join(this.bob, 0);
    store().disconnect(this.bob, "session", NONE);
    assertEquals(Optional.empty(), store().resume(this.bob, "new", true));
  }

  @Test
  void ignoresOldSession() {
    join(this.alice, 0);
    store().resume(this.alice, "new", true);
    store().leave(this.alice, "session");
    store().disconnect(this.alice, "session", NONE);
    store().arrive(this.alice, "session");

    assertEquals(OptionalInt.empty(), store().fail(this.alice, "session", NONE, true));
    assertEquals(1, entry(this.alice).position());
    store().leave(this.alice, "new");
    assertEquals(0, store().list("game", 10).size());
  }

  @Test
  void restoresSequence() {
    store().join(member(this.alice, 0), OptionalLong.of(1000));
    join(this.bob, 0);
    store().join(member(this.carol, 0), OptionalLong.of(999));

    assertEquals(1, entry(this.carol).position());
    assertEquals(2, entry(this.alice).position());
    assertEquals(3, entry(this.bob).position());
  }

  @Test
  void kicksPlayerByName() {
    join(this.alice, 0);
    join(this.bob, 0);

    assertEquals(Optional.of("game"), store().kick("PLAYER-" + this.alice));
    assertEquals(Optional.empty(), store().kick("Player-" + this.alice));
    assertEquals(new QueueListing(1, List.of("Player-" + this.bob)), store().list("game", 5));
    assertEquals(new QueueListing(1, List.of()), store().list("game", 0));
  }
}
