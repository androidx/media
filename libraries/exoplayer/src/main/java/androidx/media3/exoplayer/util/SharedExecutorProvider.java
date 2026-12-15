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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import androidx.annotation.GuardedBy;
import androidx.annotation.RestrictTo;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Provides shared {@link ReleasableExecutor} instances backed by a reference-counted {@link
 * ExecutorService}.
 *
 * <p>The underlying {@link ExecutorService} is created lazily via the provided {@link Supplier}
 * when the first executor is {@linkplain #get() obtained}, shared across concurrent callers, and
 * {@linkplain ExecutorService#shutdown() shut down} when the last obtained executor is {@linkplain
 * ReleasableExecutor#release() released}. A subsequent {@link #get()} call creates a fresh {@link
 * ExecutorService}.
 *
 * <p>Each returned {@link ReleasableExecutor} tracks its own release state: calling {@link
 * ReleasableExecutor#release()} more than once is a no-op and does not affect other active
 * references, and submitting tasks after {@code release()} returns throws {@link
 * RejectedExecutionException}.
 *
 * <p>All methods are thread-safe.
 *
 * @param <T> The {@link ReleasableExecutor} subtype returned by this provider.
 */
@RestrictTo(LIBRARY_GROUP)
public final class SharedExecutorProvider<T extends ReleasableExecutor> implements Supplier<T> {

  /**
   * Creates a provider backed by lazily created {@link ExecutorService} instances.
   *
   * @param executorSupplier A {@link Supplier} invoked to create a new {@link ExecutorService}
   *     whenever the active reference count transitions from {@code 0} to {@code 1}.
   */
  public static SharedExecutorProvider<ReleasableExecutor> forExecutor(
      Supplier<? extends ExecutorService> executorSupplier) {
    return new SharedExecutorProvider<>(
        new ReferenceCountedProvider<>(executorSupplier, ManagedReleasableExecutor::new));
  }

  /**
   * Creates a provider backed by lazily created {@link ScheduledExecutorService} instances.
   *
   * @param executorSupplier A {@link Supplier} invoked to create a new {@link
   *     ScheduledExecutorService} whenever the active reference count transitions from {@code 0} to
   *     {@code 1}.
   */
  public static SharedExecutorProvider<ReleasableScheduledExecutor> forScheduledExecutor(
      Supplier<? extends ScheduledExecutorService> executorSupplier) {
    return new SharedExecutorProvider<>(
        new ReferenceCountedProvider<>(executorSupplier, ManagedReleasableScheduledExecutor::new));
  }

  private final ReferenceCountedProvider<?, T> provider;

  private SharedExecutorProvider(ReferenceCountedProvider<?, T> provider) {
    this.provider = provider;
  }

  /**
   * Obtains a {@link ReleasableExecutor} backed by the shared {@link ExecutorService}, incrementing
   * the reference count and creating a new underlying executor if none is currently active.
   *
   * <p>Callers must call {@link ReleasableExecutor#release()} on the returned instance once they no
   * longer need it.
   */
  @Override
  public T get() {
    return provider.get();
  }

  /** Returns whether any references to the shared {@link ExecutorService} are currently held. */
  public boolean isInUse() {
    return provider.isInUse();
  }

  private interface WrapperFactory<E extends ExecutorService, T extends ReleasableExecutor> {
    T wrap(E delegate, Runnable onRelease);
  }

  private static final class ReferenceCountedProvider<
      E extends ExecutorService, T extends ReleasableExecutor> {

    private final Supplier<? extends E> executorSupplier;
    private final WrapperFactory<E, T> wrapperFactory;
    private final Object lock;

    @GuardedBy("lock")
    private @Nullable E executorService;

    @GuardedBy("lock")
    private int referenceCount;

    private ReferenceCountedProvider(
        Supplier<? extends E> executorSupplier, WrapperFactory<E, T> wrapperFactory) {
      this.executorSupplier = checkNotNull(executorSupplier);
      this.wrapperFactory = wrapperFactory;
      lock = new Object();
    }

    private T get() {
      E delegate;
      synchronized (lock) {
        if (executorService == null) {
          checkState(referenceCount == 0);
          executorService = checkNotNull(executorSupplier.get());
        }
        referenceCount++;
        delegate = executorService;
      }
      return wrapperFactory.wrap(delegate, this::releaseReference);
    }

    private void releaseReference() {
      synchronized (lock) {
        checkState(referenceCount > 0);
        referenceCount--;
        if (referenceCount == 0) {
          checkNotNull(executorService).shutdown();
          executorService = null;
        }
      }
    }

    private boolean isInUse() {
      synchronized (lock) {
        return referenceCount > 0;
      }
    }
  }

  private static class ManagedReleasableExecutor<E extends ExecutorService>
      implements ReleasableExecutor {

    /* package */ final E delegate;
    private final Runnable onRelease;
    private final AtomicBoolean released;

    private ManagedReleasableExecutor(E delegate, Runnable onRelease) {
      this.delegate = delegate;
      this.onRelease = onRelease;
      released = new AtomicBoolean();
    }

    @Override
    public final void execute(Runnable command) {
      verifyNotReleased();
      delegate.execute(command);
    }

    @Override
    public final void release() {
      if (released.compareAndSet(false, true)) {
        onRelease.run();
      }
    }

    /* package */ final void verifyNotReleased() {
      if (released.get()) {
        throw new RejectedExecutionException("Executor has already been released.");
      }
    }
  }

  private static final class ManagedReleasableScheduledExecutor
      extends ManagedReleasableExecutor<ScheduledExecutorService>
      implements ReleasableScheduledExecutor {

    private ManagedReleasableScheduledExecutor(
        ScheduledExecutorService delegate, Runnable onRelease) {
      super(delegate, onRelease);
    }

    @CanIgnoreReturnValue
    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
      verifyNotReleased();
      return delegate.schedule(command, delay, unit);
    }
  }
}
