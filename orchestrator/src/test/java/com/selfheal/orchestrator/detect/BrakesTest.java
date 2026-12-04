package com.selfheal.orchestrator.detect;

import com.selfheal.orchestrator.config.SelfHealProperties;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The three brakes of architecture Part 6.3 and the trend alerts. */
class BrakesTest {

    private static final Instant T0 = Instant.parse("2026-12-03T20:00:00Z");
    private final SelfHealProperties settings = new SelfHealProperties();

    @Test
    void sharedBrakeEngagesAboveOneThirdWithinTenSeconds() {
        SharedFailureBrake brake = new SharedFailureBrake(settings.getBrakes());
        assertFalse(brake.onBroken("a", T0, 8), "one of eight");
        assertFalse(brake.onBroken("b", T0.plusSeconds(2), 8), "two of eight is below a third");
        assertTrue(brake.onBroken("c", T0.plusSeconds(4), 8), "three of eight is above a third");
        assertTrue(brake.engaged());
        assertTrue(brake.reason().contains("3 of 8"));
    }

    @Test
    void failuresFarApartDoNotEngage() {
        SharedFailureBrake brake = new SharedFailureBrake(settings.getBrakes());
        brake.onBroken("a", T0, 6);
        brake.onBroken("b", T0.plusSeconds(20), 6);
        assertFalse(brake.onBroken("c", T0.plusSeconds(40), 6));
    }

    @Test
    void aSingleReplicaIsNeverASharedCause() {
        SharedFailureBrake brake = new SharedFailureBrake(settings.getBrakes());
        assertFalse(brake.onBroken("a", T0, 2), "one of two is half, but one replica alone is not shared");
    }

    @Test
    void sharedBrakeReleasesAfterSixtySecondsBelowLimit() {
        SharedFailureBrake brake = new SharedFailureBrake(settings.getBrakes());
        brake.onBroken("a", T0, 6);
        brake.onBroken("b", T0, 6);
        brake.onBroken("c", T0, 6);
        assertFalse(brake.tick(T0.plusSeconds(5), 3, 6), "still half broken");
        assertFalse(brake.tick(T0.plusSeconds(10), 1, 6));
        assertFalse(brake.tick(T0.plusSeconds(69), 1, 6));
        assertTrue(brake.tick(T0.plusSeconds(70), 1, 6), "60 s below the limit");
        assertFalse(brake.engaged());
    }

    @Test
    void manualResume() {
        SharedFailureBrake brake = new SharedFailureBrake(settings.getBrakes());
        brake.onBroken("a", T0, 3);
        brake.onBroken("b", T0, 3);
        brake.resume();
        assertFalse(brake.engaged());
    }

    @Test
    void crashLoopAfterThreeRestartsInFiveMinutes() {
        CrashLoopGuard guard = new CrashLoopGuard(settings.getBrakes());
        guard.record("p-1", T0);
        guard.record("p-1", T0.plusSeconds(60));
        assertFalse(guard.looping("p-1", T0.plusSeconds(61)));
        guard.record("p-1", T0.plusSeconds(120));
        assertTrue(guard.looping("p-1", T0.plusSeconds(121)));
        assertFalse(guard.looping("p-1", T0.plusSeconds(301)), "the first restart is now older than 5 minutes");
        guard.reset("p-1");
        assertEquals(0, guard.countSince("p-1", T0));
    }

    @Test
    void restartTrendAlertsOncePerDay() {
        CrashLoopGuard guard = new CrashLoopGuard(settings.getBrakes());
        TrendWatcher trends = new TrendWatcher(settings.getBrakes(), 0.9, guard);
        for (int i = 0; i < 4; i++) {
            guard.record("p-1", T0.plusSeconds(3600L * i));
        }
        Optional<String> first = trends.restartTrend("p-1", T0.plusSeconds(3 * 3600 + 1));
        assertTrue(first.isPresent());
        assertFalse(trends.restartTrend("p-1", T0.plusSeconds(4 * 3600)).isPresent(), "not repeated within 24 h");
    }

    @Test
    void memoryTrendNeedsThreeHighReadings() {
        TrendWatcher trends = new TrendWatcher(settings.getBrakes(), 0.9, new CrashLoopGuard(settings.getBrakes()));
        long limit = 256L * 1024 * 1024;
        assertTrue(trends.isMemoryHigh(240, limit));
        assertFalse(trends.isMemoryHigh(100, limit));
        assertFalse(trends.memoryTrend("p-1", 240, limit, 2, T0).isPresent());
        assertTrue(trends.memoryTrend("p-1", 240, limit, 3, T0).isPresent());
    }
}
