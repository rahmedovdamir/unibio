package com.unibio.biometric.adapter.out.events;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.unibio.biometric.application.port.BiometricLifecycleEvents.Type;

import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record LifecycleEvent(UUID eventId, Type eventType, int schemaVersion, String source,
                      UUID aggregateId, long aggregateVersion, Instant occurredAt, UUID jobId) {}
