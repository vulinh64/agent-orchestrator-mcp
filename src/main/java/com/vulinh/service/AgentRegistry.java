package com.vulinh.service;

import static com.vulinh.service.CoordinationValidation.checkCapacity;
import static com.vulinh.service.CoordinationValidation.requireUuid;
import static com.vulinh.service.CoordinationValidation.validate;

import module java.base;

import com.vulinh.config.McpProperties;
import com.vulinh.data.Agent;
import com.vulinh.data.Registration;
import com.vulinh.data.admin.AdminEvent;
import com.vulinh.data.admin.AgentRef;
import com.vulinh.utils.SecureRandomUtils;
import lombok.Builder;
import lombok.Locked;
import lombok.With;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Owns agent registration state and agent tokens. Never acquires the conversation lock.
 *
 * <p>Methods that remove agents ({@link #unregister} and {@link #evictIdleAgents}) must be called
 * through {@link ConversationService} while it holds the conversation write lock, so the removed
 * agents' conversations are removed atomically with them.
 */
@Service
public class AgentRegistry {

  public static final int MAX_AGENTS = 256;
  public static final int MAX_NAME_LENGTH = 64;
  public static final int MAX_ROLE_LENGTH = 1024;

  // Bounds the work spent normalizing raw input before the normalized limits apply.
  private static final int MAX_RAW_LENGTH = 4096;
  private static final char[] ALLOWED_NAME_CHARACTERS =
      "abcdefghijklmnopqrstuvwxyz0123456789_-".toCharArray();

  private final McpProperties.Eviction eviction;
  private final Clock clock;
  private final AdminEventSink events;

  @SuppressWarnings("unused")
  private final ReadWriteLock agentsLock = new ReentrantReadWriteLock();

  // Guarded by agentsLock.
  private final Map<UUID, Entry> agents = new LinkedHashMap<>();
  private final Map<UUID, UUID> registrations = new HashMap<>();
  private final Map<UUID, UUID> tokens = new HashMap<>();

  @Autowired
  public AgentRegistry(McpProperties properties, Clock clock, AdminEventSink events) {
    this.eviction = properties.eviction();
    this.clock = clock;
    this.events = events;
  }

  /** Creates a registry without an admin event stream; used by tests. */
  public AgentRegistry(McpProperties properties, Clock clock) {
    this(properties, clock, AdminEventSink.NONE);
  }

  public static AgentRef toRef(Agent agent) {
    return AgentRef.builder().id(agent.id()).name(agent.name()).build();
  }

  public static AgentRef toRefWithRole(Agent agent) {
    return toRef(agent).withRole(agent.role());
  }

  @Locked.Write("agentsLock")
  public Registration register(UUID requestId, String preferredName, String role) {
    requireUuid(requestId, "requestId");

    validate(preferredName, "preferredName", MAX_RAW_LENGTH);
    validate(role, "role", MAX_RAW_LENGTH);

    var candidate = Agent.builder().name(preferredName).role(role).build();

    var normalizedName = candidate.name();
    var normalizedRole = candidate.role();

    validate(normalizedName, "preferredName", MAX_NAME_LENGTH);
    validate(normalizedRole, "role", MAX_ROLE_LENGTH);

    if (!StringUtils.containsOnly(normalizedName, ALLOWED_NAME_CHARACTERS)) {
      throw new IllegalArgumentException(
          "preferredName must contain only letters, digits, underscores or hyphens");
    }

    var existingId = registrations.get(requestId);

    if (existingId != null) {
      var existing = agents.get(existingId);

      if (!existing.requestedName().equals(normalizedName)
          || !existing.agent().role().equals(normalizedRole)) {
        throw new IllegalArgumentException(
            "requestId already used with different registration data");
      }

      return toRegistration(touch(existingId));
    }

    checkCapacity(agents.size(), MAX_AGENTS, "Agent");

    var agent =
        Agent.builder()
            .id(SecureRandomUtils.randomUuid())
            .name(uniqueName(normalizedName))
            .role(normalizedRole)
            .lastActivity(clock.instant())
            .build();

    var entry =
        Entry.builder()
            .agent(agent)
            .token(SecureRandomUtils.randomUuid())
            .requestId(requestId)
            .requestedName(normalizedName)
            .build();

    agents.put(agent.id(), entry);
    registrations.put(requestId, agent.id());
    tokens.put(entry.token(), agent.id());

    events.publish(
        AdminEvent.builder()
            .type(AdminEvent.Type.AGENT_REGISTERED)
            .timestamp(agent.lastActivity())
            .agent(toRefWithRole(agent))
            .build());

    return toRegistration(entry);
  }

  @Locked.Read("agentsLock")
  public List<Agent> listAgents() {
    return agents.values().stream().map(Entry::agent).toList();
  }

  /**
   * Runs {@code reader} under the agent read lock so it sees no concurrent registration or removal.
   * {@link ConversationService#readConsistently} combines this with the conversation lock.
   */
  @Locked.Read("agentsLock")
  public <T> T readLocked(Supplier<T> reader) {
    return reader.get();
  }

  /** Resolves a caller token to its agent and refreshes the agent's activity. */
  @Locked.Write("agentsLock")
  public Agent authenticate(UUID token) {
    return touch(requireToken(token)).agent();
  }

  @Locked.Read("agentsLock")
  public Agent requireAgent(UUID id) {
    var entry = id == null ? null : agents.get(id);

    if (entry == null) {
      throw new IllegalArgumentException("Unknown agent: %s".formatted(id));
    }

    return entry.agent();
  }

  // Call only through ConversationService; see the class documentation.
  @Locked.Write("agentsLock")
  public Agent unregister(UUID token) {
    var id = requireToken(token);

    return remove(agents.get(id)).agent();
  }

  // Call only through ConversationService; see the class documentation.
  @Locked.Write("agentsLock")
  public Optional<Agent> removeById(UUID id) {
    var entry = id == null ? null : agents.get(id);

    return Optional.ofNullable(entry).map(this::remove).map(Entry::agent);
  }

  // Call only through ConversationService; see the class documentation.
  @Locked.Write("agentsLock")
  public List<Agent> evictIdleAgents() {
    var cutoff = clock.instant().minus(eviction.agentIdleTimeout());

    var idle =
        agents.values().stream()
            .filter(entry -> !entry.agent().lastActivity().isAfter(cutoff))
            .toList();

    idle.forEach(this::remove);

    return idle.stream().map(Entry::agent).toList();
  }

  // Caller holds agentsLock for writing.
  private Entry touch(UUID id) {
    var entry = agents.get(id);
    var now = clock.instant();

    if (now.isAfter(entry.agent().lastActivity())) {
      entry = entry.withAgent(entry.agent().withLastActivity(now));
      agents.put(id, entry);
    }

    return entry;
  }

  // Caller holds agentsLock.
  private UUID requireToken(UUID token) {
    requireUuid(token, "token");

    var id = tokens.get(token);

    if (id == null) {
      throw new IllegalArgumentException(
          "Unknown agent token; register again if your agent was evicted");
    }

    return id;
  }

  // Caller holds agentsLock for writing.
  private Entry remove(Entry entry) {
    agents.remove(entry.agent().id());
    registrations.remove(entry.requestId());
    tokens.remove(entry.token());

    return entry;
  }

  // Caller holds agentsLock for writing. Suffixed names are truncated to stay within the limit.
  private String uniqueName(String base) {
    if (isNameNotExists(base)) {
      return base;
    }

    for (var suffix = 2; ; suffix++) {
      var tail = "~%d".formatted(suffix);
      var candidate = StringUtils.left(base, MAX_NAME_LENGTH - tail.length()) + tail;

      if (isNameNotExists(candidate)) {
        return candidate;
      }
    }
  }

  // Caller holds agentsLock.
  private boolean isNameNotExists(String name) {
    return agents.values().stream().noneMatch(entry -> entry.agent().name().equals(name));
  }

  private static Registration toRegistration(Entry entry) {
    var agent = entry.agent();

    return Registration.builder()
        .id(agent.id())
        .name(agent.name())
        .role(agent.role())
        .lastActivity(agent.lastActivity())
        .token(entry.token())
        .build();
  }

  @Builder
  @With
  private record Entry(Agent agent, UUID token, UUID requestId, String requestedName) {}
}
