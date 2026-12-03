package com.bit_rhythm.notification_service.inbox.realtime;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class SseEmitterRegistryTest {

    private final SseEmitterRegistry registry = new SseEmitterRegistry();

    @SuppressWarnings("unchecked")
    private Map<Long, List<SseEmitter>> emitters() {
        return (Map<Long, List<SseEmitter>>) ReflectionTestUtils.getField(registry, "emitters");
    }

    // ------------------------------------------------------------------ register

    @Test
    void registerCreatesAnEmitterWithA30MinuteTimeout() {
        SseEmitter emitter = registry.register(1L);

        assertThat(emitter).isNotNull();
        assertThat(emitter.getTimeout()).isEqualTo(30 * 60 * 1000L);
        assertThat(emitters().get(1L)).containsExactly(emitter);
    }

    @Test
    void sameUserMayHoldSeveralConnections() {
        SseEmitter first = registry.register(1L);
        SseEmitter second = registry.register(1L);

        assertThat(first).isNotSameAs(second);
        assertThat(emitters().get(1L)).containsExactly(first, second);
    }

    @Test
    void differentUsersAreKeptApart() {
        SseEmitter a = registry.register(1L);
        SseEmitter b = registry.register(2L);

        assertThat(emitters().get(1L)).containsExactly(a);
        assertThat(emitters().get(2L)).containsExactly(b);
    }

    // ------------------------------------------------------------------ send

    @Test
    void sendToAUserWithoutConnectionsIsANoOp() {
        assertThatCode(() -> registry.send(99L, "{}")).doesNotThrowAnyException();
        assertThat(emitters()).isEmpty();
    }

    @Test
    void sendKeepsHealthyConnections() {
        SseEmitter emitter = registry.register(1L);

        registry.send(1L, "{\"id\":1}");

        assertThat(emitters().get(1L)).containsExactly(emitter);
    }

    @Test
    void sendDropsAConnectionThatCannotBeWrittenTo() {
        SseEmitter dead = registry.register(1L);
        dead.complete();   // sending to a completed emitter throws IllegalStateException

        registry.send(1L, "{\"id\":1}");

        assertThat(emitters()).doesNotContainKey(1L);   // last one removed -> the user key is removed too
    }

    @Test
    void sendDropsOnlyTheBrokenConnectionOfAUser() {
        SseEmitter dead = registry.register(1L);
        SseEmitter alive = registry.register(1L);
        dead.complete();

        registry.send(1L, "{}");

        assertThat(emitters().get(1L)).containsExactly(alive);
    }

    @Test
    void aBrokenConnectionOfOneUserDoesNotAffectAnotherUser() {
        SseEmitter dead = registry.register(1L);
        SseEmitter other = registry.register(2L);
        dead.complete();

        registry.send(1L, "{}");
        registry.send(2L, "{}");

        assertThat(emitters()).doesNotContainKey(1L);
        assertThat(emitters().get(2L)).containsExactly(other);
    }

    @Test
    void sendOnlyReachesTheTargetUser() {
        SseEmitter target = registry.register(1L);
        SseEmitter bystander = registry.register(2L);
        bystander.complete();   // would be removed if it was written to

        registry.send(1L, "{}");

        assertThat(emitters().get(1L)).containsExactly(target);
        assertThat(emitters().get(2L)).containsExactly(bystander);   // untouched
    }

    // ------------------------------------------------------------------ heartbeat

    @Test
    void heartbeatWithoutConnectionsDoesNothing() {
        assertThatCode(registry::heartbeat).doesNotThrowAnyException();
    }

    @Test
    void heartbeatKeepsHealthyConnections() {
        SseEmitter emitter = registry.register(1L);

        registry.heartbeat();

        assertThat(emitters().get(1L)).containsExactly(emitter);
    }

    @Test
    void heartbeatRemovesConnectionsThatAreNoLongerOpen() {
        SseEmitter dead = registry.register(1L);
        SseEmitter alive = registry.register(1L);
        SseEmitter onlyDead = registry.register(2L);
        dead.complete();
        onlyDead.complete();

        registry.heartbeat();

        assertThat(emitters().get(1L)).containsExactly(alive);
        assertThat(emitters()).doesNotContainKey(2L);
    }

    @Test
    void heartbeatIsScheduledWithTheConfiguredInterval() throws NoSuchMethodException {
        Scheduled scheduled = SseEmitterRegistry.class.getMethod("heartbeat").getAnnotation(Scheduled.class);

        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelayString()).isEqualTo("${notification.inbox.heartbeat:10s}");
    }
}
