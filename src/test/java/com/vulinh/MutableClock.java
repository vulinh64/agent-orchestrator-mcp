package com.vulinh;

import module java.base;

/** A thread-safe clock that tests advance explicitly. */
public class MutableClock extends Clock {

  private final AtomicReference<Instant> current;

  public MutableClock(Instant start) {
    current = new AtomicReference<>(start);
  }

  public static MutableClock startingAt(String instant) {
    return new MutableClock(Instant.parse(instant));
  }

  public void advance(Duration duration) {
    current.updateAndGet(instant -> instant.plus(duration));
  }

  @Override
  public Instant instant() {
    return current.get();
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }
}
