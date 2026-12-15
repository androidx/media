/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.exoplayer.util;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.newDirectExecutorService;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link SharedExecutorProvider}. */
@RunWith(AndroidJUnit4.class)
public final class SharedExecutorProviderTest {

  @Test
  public void get_firstCall_createsExecutorLazily() {
    List<ExecutorService> createdExecutors = new ArrayList<>();
    SharedExecutorProvider<ReleasableExecutor> provider =
        SharedExecutorProvider.forExecutor(() -> {
          ExecutorService executor = newDirectExecutorService();
          createdExecutors.add(executor);
          return executor;
        });
    boolean inUseBeforeGet = provider.isInUse();
    int createCountBeforeGet = createdExecutors.size();

    ReleasableExecutor executor = provider.get();

    assertThat(inUseBeforeGet).isFalse();
    assertThat(createCountBeforeGet).isEqualTo(0);
    assertThat(createdExecutors).hasSize(1);
    assertThat(provider.isInUse()).isTrue();
    assertThat(createdExecutors.get(0).isShutdown()).isFalse();
    executor.release();
  }

  @Test
  public void get_multipleCalls_sharesExecutorUntilAllReleased() {
    List<ExecutorService> createdExecutors = new ArrayList<>();
    SharedExecutorProvider<ReleasableExecutor> provider =
        SharedExecutorProvider.forExecutor(() -> {
          ExecutorService executor = newDirectExecutorService();
          createdExecutors.add(executor);
          return executor;
        });

    ReleasableExecutor first = provider.get();
    ReleasableExecutor second = provider.get();
    first.release();
    boolean inUseAfterFirstRelease = provider.isInUse();
    boolean shutdownAfterFirstRelease = createdExecutors.get(0).isShutdown();
    second.release();

    assertThat(createdExecutors).hasSize(1);
    assertThat(inUseAfterFirstRelease).isTrue();
    assertThat(shutdownAfterFirstRelease).isFalse();
    assertThat(provider.isInUse()).isFalse();
    assertThat(createdExecutors.get(0).isShutdown()).isTrue();
  }

  @Test
  public void get_afterAllReleased_createsNewExecutor() {
    List<ExecutorService> createdExecutors = new ArrayList<>();
    SharedExecutorProvider<ReleasableExecutor> provider =
        SharedExecutorProvider.forExecutor(() -> {
          ExecutorService executor = newDirectExecutorService();
          createdExecutors.add(executor);
          return executor;
        });
    ReleasableExecutor first = provider.get();
    first.release();

    ReleasableExecutor second = provider.get();

    assertThat(createdExecutors).hasSize(2);
    assertThat(createdExecutors.get(0).isShutdown()).isTrue();
    assertThat(createdExecutors.get(1).isShutdown()).isFalse();
    assertThat(provider.isInUse()).isTrue();
    second.release();
  }

  @Test
  public void release_twiceOnSameInstance_isNoOpAndPreservesOtherReferences() {
    List<ExecutorService> createdExecutors = new ArrayList<>();
    SharedExecutorProvider<ReleasableExecutor> provider =
        SharedExecutorProvider.forExecutor(() -> {
          ExecutorService executor = newDirectExecutorService();
          createdExecutors.add(executor);
          return executor;
        });
    ReleasableExecutor first = provider.get();
    ReleasableExecutor second = provider.get();
    first.release();
    AtomicBoolean secondTaskRan = new AtomicBoolean();

    first.release();
    second.execute(() -> secondTaskRan.set(true));

    assertThat(secondTaskRan.get()).isTrue();
    assertThat(provider.isInUse()).isTrue();
    assertThat(createdExecutors.get(0).isShutdown()).isFalse();
    second.release();
    assertThat(provider.isInUse()).isFalse();
    assertThat(createdExecutors.get(0).isShutdown()).isTrue();
  }

  @Test
  public void execute_afterReleaseWhileStillShared_throwsRejectedExecutionException() {
    SharedExecutorProvider<ReleasableExecutor> provider =
        SharedExecutorProvider.forExecutor(() -> newDirectExecutorService());
    ReleasableExecutor first = provider.get();
    ReleasableExecutor second = provider.get();
    first.release();

    assertThrows(RejectedExecutionException.class, () -> first.execute(() -> {}));
    second.release();
  }

  @Test
  public void get_afterSupplierThrows_retriesCreation() {
    AtomicBoolean shouldFail = new AtomicBoolean(true);
    SharedExecutorProvider<ReleasableExecutor> provider =
        SharedExecutorProvider.forExecutor(() -> {
          if (shouldFail.getAndSet(false)) {
            throw new IllegalStateException("supplier failed");
          }
          return newDirectExecutorService();
        });

    assertThrows(IllegalStateException.class, provider::get);
    boolean inUseAfterFailure = provider.isInUse();
    ReleasableExecutor executor = provider.get();

    assertThat(inUseAfterFailure).isFalse();
    assertThat(provider.isInUse()).isTrue();
    executor.release();
  }

  @Test
  public void forScheduledExecutor_schedulesAndReleasesUnderlyingExecutor() throws Exception {
    List<ScheduledExecutorService> createdExecutors = new ArrayList<>();
    SharedExecutorProvider<ReleasableScheduledExecutor> provider =
        SharedExecutorProvider.forScheduledExecutor(() -> {
          ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
          createdExecutors.add(executor);
          return executor;
        });
    AtomicInteger executedCount = new AtomicInteger();

    ReleasableScheduledExecutor executor = provider.get();
    try {
      ScheduledFuture<?> scheduled =
          executor.schedule(executedCount::incrementAndGet, /* delay= */ 0, MILLISECONDS);
      scheduled.get(/* timeout= */ 5, SECONDS);
    } finally {
      executor.release();
    }

    assertThat(executedCount.get()).isEqualTo(1);
    assertThat(provider.isInUse()).isFalse();
    assertThat(createdExecutors).hasSize(1);
    assertThat(createdExecutors.get(0).isShutdown()).isTrue();
  }

  @Test
  public void schedule_afterReleaseWhileStillShared_throwsRejectedExecutionException() {
    SharedExecutorProvider<ReleasableScheduledExecutor> provider =
        SharedExecutorProvider.forScheduledExecutor(Executors::newSingleThreadScheduledExecutor);
    ReleasableScheduledExecutor first = provider.get();
    ReleasableScheduledExecutor second = provider.get();
    first.release();

    try {
      assertThrows(
          RejectedExecutionException.class,
          () -> first.schedule(() -> {}, /* delay= */ 0, MILLISECONDS));
    } finally {
      second.release();
    }
  }
}
