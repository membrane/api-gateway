/* Copyright 2026 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */

package com.predic8.membrane.core.exchangestore;

import com.predic8.membrane.core.router.*;
import com.predic8.membrane.core.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class FileExchangeStoreTest {

    @TempDir
    Path dir;

    @Test
    void initSchedulesDailyCleanupOnRouterTimer() throws Exception {
        final var timerManager = new RecordingTimerManager();
        final var store = createStore(2);

        store.init(routerWith(timerManager));

        assertEquals(List.of(Duration.ofDays(1).toMillis()), timerManager.periods);

        final var old = Files.createDirectories(dir.resolve("2020/01/01"));
        final var today = LocalDate.now();
        final var recent = Files.createDirectories(dir.resolve("%d/%d/%d".formatted(today.getYear(), today.getMonthValue(), today.getDayOfMonth())));

        timerManager.tasks.getFirst().run();

        assertFalse(Files.exists(old));
        assertTrue(Files.exists(recent));
    }

    @Test
    void cleanupFailureDoesNotEscapeSharedTimerTask() throws Exception {
        final var timerManager = new RecordingTimerManager();
        createStore(2).init(routerWith(timerManager));

        Files.createDirectories(dir.resolve("2020/01/not-a-day"));

        assertDoesNotThrow(() -> timerManager.tasks.getFirst().run());
    }

    @Test
    void firstCleanupRunsWithinOneDay() {
        final var timerManager = new RecordingTimerManager();

        createStore(2).init(routerWith(timerManager));

        final long delay = timerManager.delays.getFirst();
        assertTrue(delay >= 0 && delay <= Duration.ofDays(1).toMillis(), "delay " + delay);
    }

    @Test
    void noCleanupWithoutMaxDays() {
        final var timerManager = new RecordingTimerManager();
        final var store = new FileExchangeStore();
        store.setDir(dir.toString());

        store.init(routerWith(timerManager));

        assertTrue(timerManager.tasks.isEmpty());
    }

    @Test
    void sharedStoreSchedulesCleanupOnce() {
        final var timerManager = new RecordingTimerManager();
        final var store = createStore(2);
        final var router = routerWith(timerManager);

        store.init(router);
        store.init(router);

        assertEquals(1, timerManager.tasks.size());
    }

    private FileExchangeStore createStore(int maxDays) {
        final var store = new FileExchangeStore();
        store.setDir(dir.toString());
        store.setMaxDays(maxDays);
        return store;
    }

    private static Router routerWith(TimerManager timerManager) {
        return new DummyTestRouter() {
            @Override
            public TimerManager getTimerManager() {
                return timerManager;
            }
        };
    }

    /**
     * Records the scheduled tasks instead of scheduling them.
     */
    private static class RecordingTimerManager extends TimerManager {

        final List<TimerTask> tasks = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        final List<Long> periods = new ArrayList<>();

        @Override
        public void schedulePeriodicTask(TimerTask task, long delay, long period, String title) {
            tasks.add(task);
            delays.add(delay);
            periods.add(period);
        }
    }
}
