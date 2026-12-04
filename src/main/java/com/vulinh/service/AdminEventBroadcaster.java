package com.vulinh.service;

import module java.base;

import com.vulinh.data.admin.AdminEvent;
import com.vulinh.data.admin.AdminEvent.Type;
import com.vulinh.exception.AdminTooManyRequestsException;
import com.vulinh.utils.SecureRandomUtils;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Numbers admin events with a global sequence and fans them out to SSE subscribers.
 *
 * <p>Each subscriber has its own bounded queue drained by its own virtual thread, so a client that
 * stops reading (for example behind a stalled proxy) blocks only itself. When its queue overflows
 * it is dropped; its stream ends once its blocked write returns or times out, and the dashboard
 * reconnects and resyncs from the snapshots. Publishing only enqueues and never throws, so
 * publishers holding state locks are never blocked or failed by delivery.
 *
 * <p>At most {@link #MAX_SUBSCRIBERS} streams are open at once, and each ends after {@link
 * #STREAM_TIMEOUT}, so dashboards reconnect periodically and their token is checked again.
 */
@Slf4j
@Component
public class AdminEventBroadcaster implements AdminEventSink, DisposableBean {

  /** Events buffered per subscriber before it is considered stuck and dropped. */
  public static final int SUBSCRIBER_QUEUE_CAPACITY = 1024;

  /** Open event streams allowed at once; further subscriptions are rejected with 429. */
  public static final int MAX_SUBSCRIBERS = 32;

  /** How long a stream stays open before the client must reconnect (and authenticate again). */
  public static final Duration STREAM_TIMEOUT = Duration.ofMinutes(30);

  // Queued (by identity) to stop a subscriber's sender once it reaches the end of its queue.
  private static final AdminEvent STOP = AdminEvent.builder().build();

  @Getter private final UUID runId = SecureRandomUtils.randomUuid();
  @Getter private final Instant startedAt;

  private final Clock clock;
  private final Set<Subscriber> subscribers = ConcurrentHashMap.newKeySet();

  // Guarded by this. Numbering, subscribing and enqueueing happen atomically, so a subscriber
  // receives hello first and then exactly the events numbered after it.
  private long sequence;

  public AdminEventBroadcaster(Clock clock) {
    this.clock = clock;
    this.startedAt = clock.instant();
  }

  /** Numbers the event and enqueues it for every current subscriber; never blocks or throws. */
  @Override
  public synchronized void publish(AdminEvent event) {
    try {
      var numbered = event.withSeq(++sequence);

      subscribers.forEach(subscriber -> subscriber.offer(numbered));
    } catch (RuntimeException exception) {
      // The reported change is already applied; never fail the agent that caused it.
      log.warn("Failed to publish admin event {}", event.type(), exception);
    }
  }

  /** The sequence of the last published event; 0 before the first one. */
  public synchronized long currentSequence() {
    return sequence;
  }

  /**
   * Opens a stream whose first event is {@code hello} with the current sequence; it ends after
   * {@link #STREAM_TIMEOUT}.
   */
  public SseEmitter subscribe() {
    return subscribe(new SseEmitter(STREAM_TIMEOUT.toMillis()));
  }

  /**
   * Registers {@code emitter} as a subscriber and starts its sender; the first event it receives is
   * {@code hello}. Public so tests can supply their own emitters.
   *
   * @throws AdminTooManyRequestsException when {@link #MAX_SUBSCRIBERS} streams are already open
   */
  public synchronized SseEmitter subscribe(SseEmitter emitter) {
    if (subscribers.size() >= MAX_SUBSCRIBERS) {
      throw new AdminTooManyRequestsException(
          "Too many open event streams (at most %d)".formatted(MAX_SUBSCRIBERS));
    }

    var subscriber = new Subscriber(emitter);

    emitter.onCompletion(() -> close(subscriber));
    emitter.onTimeout(() -> close(subscriber));
    emitter.onError(_ -> close(subscriber));

    subscriber.offer(
        AdminEvent.builder()
            .type(Type.HELLO)
            .seq(sequence)
            .timestamp(clock.instant())
            .runId(runId)
            .build());
    subscribers.add(subscriber);
    subscriber.start();

    return emitter;
  }

  /** The number of open event streams. */
  public int subscriberCount() {
    return subscribers.size();
  }

  /**
   * Sends a {@code heartbeat} to every subscriber; scheduled by {@link AdminHeartbeatScheduler}.
   */
  public void heartbeat() {
    try {
      if (subscribers.isEmpty()) {
        return;
      }

      var heartbeat = AdminEvent.builder().type(Type.HEARTBEAT).timestamp(clock.instant()).build();

      subscribers.forEach(subscriber -> subscriber.offer(heartbeat));
    } catch (RuntimeException exception) {
      log.warn("Failed to send admin heartbeat", exception);
    }
  }

  @Override
  public void destroy() {
    subscribers.forEach(this::close);
  }

  // Never touches the emitter: completing it from here could block behind a stuck send, because
  // send and complete share the emitter's write lock. The subscriber's own thread completes it.
  private void close(Subscriber subscriber) {
    subscribers.remove(subscriber);
    subscriber.close();
  }

  private final class Subscriber {

    private final SseEmitter emitter;
    private final BlockingQueue<AdminEvent> queue =
        new ArrayBlockingQueue<>(SUBSCRIBER_QUEUE_CAPACITY);
    private volatile boolean closed;

    private Subscriber(SseEmitter emitter) {
      this.emitter = emitter;
    }

    private void start() {
      Thread.ofVirtual().name("admin-events-subscriber").start(this::run);
    }

    private void offer(AdminEvent event) {
      if (!closed && !queue.offer(event)) {
        log.info("Dropping admin event subscriber: {} events not yet delivered", queue.size());
        AdminEventBroadcaster.this.close(this);
      }
    }

    // Never interrupts the sender: an interrupted write leaves the stream in an undefined state.
    // A sender blocked on a stuck client finishes (or times out) its write, then finds STOP.
    private void close() {
      closed = true;
      queue.clear();

      // Fails only if concurrent offers refilled the queue meanwhile; the sender then wakes on
      // those events and stops on the closed flag instead.
      if (!queue.offer(STOP)) {
        log.debug("Admin event queue refilled while closing; sender stops on the closed flag");
      }
    }

    private void run() {
      try {
        for (var event = queue.take(); event != STOP && !closed; event = queue.take()) {
          send(event);
        }
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      } catch (IOException exception) {
        // The client disconnected.
        log.debug("Admin event subscriber gone: {}", exception.getMessage());
      } catch (RuntimeException exception) {
        // For example a serialization failure, or a stream that already ended.
        log.warn("Admin event subscriber failed", exception);
      } finally {
        // However the sender stops, unregister the subscriber and end its stream, so no
        // connection is left open without a reader; the client reconnects and resyncs.
        AdminEventBroadcaster.this.close(this);
        complete();
      }
    }

    private void complete() {
      try {
        emitter.complete();
      } catch (RuntimeException exception) {
        log.debug("Could not complete admin event stream: {}", exception.getMessage());
      }
    }

    private void send(AdminEvent event) throws IOException {
      var builder = SseEmitter.event().name(event.type().value());

      if (event.seq() != null) {
        builder.id(Long.toString(event.seq()));
      }

      emitter.send(builder.data(event, MediaType.APPLICATION_JSON));
    }
  }
}
