package com.vulinh.service;

import com.vulinh.data.admin.AdminEvent;

/**
 * Receives admin events. Callers publish while holding the lock that guards the reported change, so
 * the event sequence matches snapshots taken under the corresponding read locks. Implementations
 * must not block or throw: the change is already applied when the event is published, and a failure
 * would reach the agent that made it.
 */
@FunctionalInterface
public interface AdminEventSink {

  /** Discards events; used where no admin event stream exists, such as unit tests. */
  AdminEventSink NONE = _ -> {};

  void publish(AdminEvent event);
}
