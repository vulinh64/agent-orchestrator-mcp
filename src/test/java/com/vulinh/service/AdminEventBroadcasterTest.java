package com.vulinh.service;

import static org.junit.jupiter.api.Assertions.*;

import module java.base;

import com.vulinh.MutableClock;
import com.vulinh.data.admin.AdminEvent;
import com.vulinh.data.admin.AdminEvent.Type;
import com.vulinh.exception.AdminTooManyRequestsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class AdminEventBroadcasterTest {

  private final MutableClock clock = MutableClock.startingAt("2026-01-01T00:00:00Z");
  private final AdminEventBroadcaster broadcaster = new AdminEventBroadcaster(clock);

  @AfterEach
  void tearDown() {
    broadcaster.destroy();
  }

  @Test
  void newSubscriberGetsHelloFirstAndOnlyLaterEvents() throws Exception {
    broadcaster.publish(event(Type.AGENT_REGISTERED));

    var recorder = new RecordingEmitter();
    broadcaster.subscribe(recorder);

    broadcaster.publish(event(Type.QUESTION_ASKED));
    broadcaster.publish(event(Type.QUESTION_ANSWERED));

    var received = recorder.await(3);

    assertEquals(
        List.of(Type.HELLO, Type.QUESTION_ASKED, Type.QUESTION_ANSWERED),
        received.stream().map(AdminEvent::type).toList());
    assertEquals(List.of(1L, 2L, 3L), received.stream().map(AdminEvent::seq).toList());
  }

  @Test
  void stuckSubscriberIsDroppedWithoutDelayingOthers() throws Exception {
    var stuck = new StuckEmitter();
    var healthy = new RecordingEmitter();

    broadcaster.subscribe(stuck);
    broadcaster.subscribe(healthy);
    assertTrue(stuck.sending.await(5, TimeUnit.SECONDS));

    var events = AdminEventBroadcaster.SUBSCRIBER_QUEUE_CAPACITY + 10;

    for (var i = 0; i < events; i++) {
      broadcaster.publish(event(Type.QUESTION_ASKED));
    }

    // The healthy subscriber receives hello plus every event; the stuck one is dropped.
    assertEquals(events + 1, healthy.await(events + 1).size());
    assertEquals(1, broadcaster.subscriberCount());
    assertEquals(1, stuck.completed.getCount());

    // Once its blocked write returns, its stream ends so the client reconnects and resyncs.
    stuck.release.countDown();

    assertTrue(stuck.completed.await(5, TimeUnit.SECONDS));
    assertEquals(1, stuck.sends.get());
  }

  @Test
  void publishingNeverThrowsAfterShutdown() {
    broadcaster.subscribe(new RecordingEmitter());
    broadcaster.destroy();

    assertDoesNotThrow(() -> broadcaster.publish(event(Type.AGENT_EVICTED)));
    assertDoesNotThrow(broadcaster::heartbeat);
    assertEquals(1, broadcaster.currentSequence());
    assertEquals(0, broadcaster.subscriberCount());
  }

  @Test
  void unexpectedSendFailureEndsTheStream() throws Exception {
    var failing = new FailingEmitter();

    broadcaster.subscribe(failing);

    // The hello event fails to send; the subscriber is removed and its stream ended, not leaked.
    assertTrue(failing.completed.await(5, TimeUnit.SECONDS));
    assertEquals(0, broadcaster.subscriberCount());
  }

  @Test
  void rejectsSubscribersBeyondTheLimit() {
    for (var i = 0; i < AdminEventBroadcaster.MAX_SUBSCRIBERS; i++) {
      broadcaster.subscribe(new RecordingEmitter());
    }

    var extra = new RecordingEmitter();

    assertThrows(AdminTooManyRequestsException.class, () -> broadcaster.subscribe(extra));
    assertEquals(AdminEventBroadcaster.MAX_SUBSCRIBERS, broadcaster.subscriberCount());
  }

  private static AdminEvent event(Type type) {
    return AdminEvent.builder().type(type).build();
  }

  private static AdminEvent adminEvent(SseEmitter.SseEventBuilder builder) {
    return builder.build().stream()
        .map(DataWithMediaType::getData)
        .filter(AdminEvent.class::isInstance)
        .map(AdminEvent.class::cast)
        .findFirst()
        .orElseThrow();
  }

  /** Records delivered events without a servlet response. */
  private static final class RecordingEmitter extends SseEmitter {

    private final BlockingQueue<AdminEvent> received = new LinkedBlockingQueue<>();

    @Override
    public void send(SseEventBuilder builder) {
      received.add(adminEvent(builder));
    }

    private List<AdminEvent> await(int count) throws InterruptedException {
      var events = new ArrayList<AdminEvent>();

      while (events.size() < count) {
        var event = received.poll(5, TimeUnit.SECONDS);

        assertNotNull(event, "received only " + events.size() + " of " + count + " events");
        events.add(event);
      }

      return events;
    }
  }

  /** Blocks in its first send like a client that stopped reading, until released. */
  private static final class StuckEmitter extends SseEmitter {

    private final CountDownLatch sending = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch completed = new CountDownLatch(1);
    private final AtomicInteger sends = new AtomicInteger();

    @Override
    public void send(SseEventBuilder builder) throws IOException {
      sends.incrementAndGet();
      sending.countDown();

      try {
        release.await();
      } catch (InterruptedException exception) {
        Thread.currentThread().interrupt();
        throw new IOException("write interrupted", exception);
      }
    }

    @Override
    public void complete() {
      completed.countDown();
    }
  }

  /** Fails every send with an unchecked exception, like a serialization failure. */
  private static final class FailingEmitter extends SseEmitter {

    private final CountDownLatch completed = new CountDownLatch(1);

    @Override
    public void send(SseEventBuilder builder) {
      throw new IllegalArgumentException("cannot serialize");
    }

    @Override
    public void complete() {
      completed.countDown();
    }
  }
}
