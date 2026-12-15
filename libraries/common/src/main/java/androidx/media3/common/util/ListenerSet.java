/*
 * Copyright (C) 2020 The Android Open Source Project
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
package androidx.media3.common.util;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import android.os.Looper;
import android.os.Message;
import androidx.annotation.CheckResult;
import androidx.annotation.GuardedBy;
import androidx.media3.common.C;
import androidx.media3.common.FlagSet;
import androidx.media3.common.Flags;
import java.util.ArrayDeque;
import java.util.concurrent.CopyOnWriteArraySet;
import org.jspecify.annotations.Nullable;

/**
 * A set of listeners.
 *
 * <p>Events are guaranteed to arrive in the order in which they happened even if a new event is
 * triggered recursively from another listener.
 *
 * <p>Events are also guaranteed to be only sent to the listeners registered at the time the event
 * was enqueued and haven't been removed since.
 *
 * <p>All methods must be called on the thread passed to the constructor unless indicated otherwise.
 *
 * @param <T> The listener type.
 */
@UnstableApi
public final class ListenerSet<T> {

  /**
   * An event sent to a listener.
   *
   * @param <T> The listener type.
   */
  public interface Event<T> {

    /** Invokes the event notification on the given listener. */
    void invoke(T listener);
  }

  /**
   * An event sent to a listener when all other events sent during one {@link Looper} message queue
   * iteration were handled by the listener.
   *
   * @param <T> The listener type.
   */
  public interface IterationFinishedEvent<T> {

    /**
     * Invokes the iteration finished event.
     *
     * @param listener The listener to invoke the event on.
     * @param eventFlags The combined event {@link FlagSet flags} of all events sent in this
     *     iteration.
     */
    void invoke(T listener, FlagSet eventFlags);
  }

  private static final int MSG_ITERATION_FINISHED = 1;

  private final @Nullable Clock clock;
  private final Thread thread;
  private final @Nullable HandlerWrapper iterationFinishedHandler;
  private final @Nullable IterationFinishedEvent<T> iterationFinishedEvent;
  private final CopyOnWriteArraySet<ListenerHolder<T>> listeners;
  private final ArrayDeque<Runnable> flushingEvents;
  private final ArrayDeque<Runnable> queuedEvents;
  private final Object releasedLock;

  @GuardedBy("releasedLock")
  private boolean released;

  private boolean throwsWhenUsingWrongThread;

  /**
   * Creates a new listener set.
   *
   * <p>This listener set will not send an {@link IterationFinishedEvent} when all other events sent
   * during one {@link Looper} message queue iteration were handled by the listeners.
   *
   * @param looper A {@link Looper} used to call listeners on. The same {@link Looper} must be used
   *     to call all other methods of this class unless indicated otherwise.
   */
  public ListenerSet(Looper looper) {
    this(looper.getThread());
  }

  /**
   * Creates a new listener set.
   *
   * <p>This listener set will not send an {@link IterationFinishedEvent}.
   *
   * @param thread A {@link Thread} used to call listeners on. The same {@link Thread} must be used
   *     to call all other methods of this class unless indicated otherwise.
   */
  public ListenerSet(Thread thread) {
    this(
        /* listeners= */ new CopyOnWriteArraySet<>(),
        /* looper= */ null,
        /* thread= */ thread,
        /* clock= */ null,
        /* iterationFinishedEvent= */ null,
        /* throwsWhenUsingWrongThread= */ true);
  }

  /**
   * Creates a new listener set.
   *
   * @param looper A {@link Looper} used to call listeners on. The same {@link Looper} must be used
   *     to call all other methods of this class unless indicated otherwise.
   * @param clock A {@link Clock}.
   * @param iterationFinishedEvent An {@link IterationFinishedEvent} sent when all other events sent
   *     during one {@link Looper} message queue iteration were handled by the listeners, or null if
   *     no such event is needed.
   */
  public ListenerSet(
      Looper looper, Clock clock, @Nullable IterationFinishedEvent<T> iterationFinishedEvent) {
    this(
        /* listeners= */ new CopyOnWriteArraySet<>(),
        looper,
        /* thread= */ looper.getThread(),
        clock,
        iterationFinishedEvent,
        /* throwsWhenUsingWrongThread= */ true);
  }

  private ListenerSet(
      CopyOnWriteArraySet<ListenerHolder<T>> listeners,
      @Nullable Looper looper,
      Thread thread,
      @Nullable Clock clock,
      @Nullable IterationFinishedEvent<T> iterationFinishedEvent,
      boolean throwsWhenUsingWrongThread) {
    this.clock = clock;
    this.thread = thread;
    this.listeners = listeners;
    this.iterationFinishedEvent = iterationFinishedEvent;
    releasedLock = new Object();
    flushingEvents = new ArrayDeque<>();
    queuedEvents = new ArrayDeque<>();
    if (looper != null && clock != null && iterationFinishedEvent != null) {
      // It's safe to use "this" because we don't send a message before exiting the constructor.
      @SuppressWarnings("nullness:methodref.receiver.bound")
      HandlerWrapper handler = clock.createHandler(looper, this::handleMessage);
      this.iterationFinishedHandler = handler;
    } else {
      this.iterationFinishedHandler = null;
    }
    this.throwsWhenUsingWrongThread = throwsWhenUsingWrongThread;
  }

  /**
   * Copies the listener set.
   *
   * <p>This method can be called from any thread.
   *
   * @param looper The new {@link Looper} for the copied listener set.
   * @param iterationFinishedEvent The new {@link IterationFinishedEvent} sent when all other events
   *     sent during one {@link Looper} message queue iteration were handled by the listeners, or
   *     null if no such event is needed. Can only be non-null if the listener set was created with
   *     a {@link Clock}.
   * @return The copied listener set.
   */
  @CheckResult
  public ListenerSet<T> copy(
      Looper looper, @Nullable IterationFinishedEvent<T> iterationFinishedEvent) {
    return copy(looper, clock, iterationFinishedEvent);
  }

  /**
   * Copies the listener set.
   *
   * <p>This method can be called from any thread.
   *
   * @param looper The new {@link Looper} for the copied listener set.
   * @return The copied listener set.
   */
  @CheckResult
  public ListenerSet<T> copy(Looper looper) {
    return copy(looper, clock, iterationFinishedEvent);
  }

  /**
   * Copies the listener set.
   *
   * <p>This method can be called from any thread.
   *
   * @param clock The new {@link Clock} for the copied listener set.
   * @return The copied listener set.
   */
  @CheckResult
  public ListenerSet<T> copy(Clock clock) {
    if (iterationFinishedHandler != null) {
      return copy(iterationFinishedHandler.getLooper(), clock, iterationFinishedEvent);
    }
    return new ListenerSet<>(
        listeners,
        /* looper= */ null,
        thread,
        clock,
        /* iterationFinishedEvent= */ null,
        throwsWhenUsingWrongThread);
  }

  /**
   * Copies the listener set.
   *
   * <p>This method can be called from any thread.
   *
   * @param looper The new {@link Looper} for the copied listener set.
   * @param clock The new {@link Clock} for the copied listener set.
   * @param iterationFinishedEvent The new {@link IterationFinishedEvent} sent when all other events
   *     sent during one {@link Looper} message queue iteration were handled by the listeners, or
   *     null if no such event is needed. Can only be non-null if the {@code clock} is non-null.
   * @return The copied listener set.
   */
  @CheckResult
  public ListenerSet<T> copy(
      Looper looper,
      @Nullable Clock clock,
      @Nullable IterationFinishedEvent<T> iterationFinishedEvent) {
    checkState(clock != null || iterationFinishedEvent == null);
    return new ListenerSet<>(
        listeners,
        looper,
        looper.getThread(),
        clock,
        iterationFinishedEvent,
        throwsWhenUsingWrongThread);
  }

  /**
   * Returns whether the current thread is the one expected by most methods of this class (unless
   * documented otherwise).
   */
  public boolean isRunningOnCorrectThread() {
    return Thread.currentThread() == thread;
  }

  /**
   * Adds a listener to the set.
   *
   * <p>If a listener is already present, it will not be added again.
   *
   * <p>This method can be called from any thread.
   *
   * @param listener The listener to be added.
   */
  public void add(T listener) {
    checkNotNull(listener);
    synchronized (releasedLock) {
      if (released) {
        return;
      }
      listeners.add(new ListenerHolder<>(listener));
    }
  }

  /**
   * Removes a listener from the set.
   *
   * <p>If the listener is not present, nothing happens.
   *
   * @param listener The listener to be removed.
   */
  public void remove(T listener) {
    verifyCurrentThread();
    for (ListenerHolder<T> listenerHolder : listeners) {
      if (listenerHolder.listener.equals(listener)) {
        listenerHolder.release(iterationFinishedEvent);
        listeners.remove(listenerHolder);
      }
    }
  }

  /** Removes all listeners from the set. */
  public void clear() {
    verifyCurrentThread();
    for (ListenerHolder<T> listenerHolder : listeners) {
      listenerHolder.release(iterationFinishedEvent);
    }
    listeners.clear();
  }

  /** Returns the number of added listeners. */
  public int size() {
    verifyCurrentThread();
    return listeners.size();
  }

  /**
   * Returns whether there are queued or flushing events, or listeners with pending {@link
   * IterationFinishedEvent} notifications.
   */
  public boolean hasPendingEvents() {
    verifyCurrentThread();
    if (listeners.isEmpty()) {
      return false;
    }
    if (!queuedEvents.isEmpty() || !flushingEvents.isEmpty()) {
      return true;
    }
    for (ListenerHolder<T> holder : listeners) {
      if (holder.needsIterationFinishedEvent && !holder.released) {
        return true;
      }
    }
    return false;
  }

  /**
   * Adds an event that is sent to the listeners when {@link #flushEvents} is called.
   *
   * <p>This call does not set an integer flag for this event to be reported in the {@link
   * IterationFinishedEvent}. Use {@link #queueEvent(int, Event)} instead if this is required.
   *
   * @param event The event.
   */
  public void queueEvent(Event<T> event) {
    queueEvent(/* eventFlag= */ C.INDEX_UNSET, event);
  }

  /**
   * Adds an event that is sent to the listeners when {@link #flushEvents} is called.
   *
   * @param eventFlag An integer indicating the type of the event to be reported in the {@link
   *     IterationFinishedEvent}, or {@link C#INDEX_UNSET} to report this event without flag.
   * @param event The event.
   */
  public void queueEvent(int eventFlag, Event<T> event) {
    verifyCurrentThread();
    CopyOnWriteArraySet<ListenerHolder<T>> listenerSnapshot = new CopyOnWriteArraySet<>(listeners);
    boolean hasIterationFinishedEvent = iterationFinishedEvent != null;
    queuedEvents.add(() -> {
      for (ListenerHolder<T> holder : listenerSnapshot) {
        holder.invoke(eventFlag, event, hasIterationFinishedEvent);
      }
    });
  }

  /** Notifies listeners of events previously enqueued with {@link #queueEvent(int, Event)}. */
  public void flushEvents() {
    verifyCurrentThread();
    if (queuedEvents.isEmpty()) {
      return;
    }
    if (iterationFinishedEvent != null
        && !checkNotNull(iterationFinishedHandler).hasMessages(MSG_ITERATION_FINISHED)) {
      iterationFinishedHandler.sendMessageAtFrontOfQueue(
          iterationFinishedHandler.obtainMessage(MSG_ITERATION_FINISHED));
    }
    boolean recursiveFlushInProgress = !flushingEvents.isEmpty();
    flushingEvents.addAll(queuedEvents);
    queuedEvents.clear();
    if (recursiveFlushInProgress) {
      // Recursive call to flush. Let the outer call handle the flush queue.
      return;
    }
    while (!flushingEvents.isEmpty()) {
      flushingEvents.peekFirst().run();
      flushingEvents.removeFirst();
    }
  }

  /**
   * {@link #queueEvent(Event) Queues} a single event and immediately {@link #flushEvents() flushes}
   * the event queue to notify all listeners.
   *
   * <p>This call does not set an integer flag for this event to be reported in the {@link
   * IterationFinishedEvent}. Use {@link #sendEvent(int, Event)} instead if this is required.
   *
   * @param event The event.
   */
  public void sendEvent(Event<T> event) {
    sendEvent(/* eventFlag= */ C.INDEX_UNSET, event);
  }

  /**
   * {@link #queueEvent(int, Event) Queues} a single event and immediately {@link #flushEvents()
   * flushes} the event queue to notify all listeners.
   *
   * @param eventFlag An integer flag indicating the type of the event to be reported in the {@link
   *     IterationFinishedEvent}, or {@link C#INDEX_UNSET} to report this event without flag.
   * @param event The event.
   */
  public void sendEvent(int eventFlag, Event<T> event) {
    queueEvent(eventFlag, event);
    flushEvents();
  }

  /**
   * Releases the set of listeners immediately.
   *
   * <p>This will ensure no events are sent to any listener after this method has been called.
   */
  public void release() {
    verifyCurrentThread();
    synchronized (releasedLock) {
      released = true;
    }
    for (ListenerHolder<T> listenerHolder : listeners) {
      listenerHolder.release(iterationFinishedEvent);
    }
    listeners.clear();
  }

  /**
   * Sets whether methods throw when using the wrong thread.
   *
   * <p>Do not use this method unless to support legacy use cases.
   *
   * @param throwsWhenUsingWrongThread Whether to throw when using the wrong thread.
   * @deprecated Do not use this method and ensure all calls are made from the correct thread.
   */
  @Deprecated
  public void setThrowsWhenUsingWrongThread(boolean throwsWhenUsingWrongThread) {
    this.throwsWhenUsingWrongThread = throwsWhenUsingWrongThread;
  }

  private boolean handleMessage(Message message) {
    IterationFinishedEvent<T> event = checkNotNull(iterationFinishedEvent);
    for (ListenerHolder<T> holder : listeners) {
      holder.iterationFinished(event);
      if (checkNotNull(iterationFinishedHandler).hasMessages(MSG_ITERATION_FINISHED)) {
        // The invocation above triggered new events (and thus scheduled a new message). We need
        // to stop here because this new message will take care of informing every listener about
        // the new update (including the ones already called here).
        break;
      }
    }
    return true;
  }

  private void verifyCurrentThread() {
    if (!throwsWhenUsingWrongThread) {
      return;
    }
    checkState(isRunningOnCorrectThread());
  }

  private static final class ListenerHolder<T> {

    public final T listener;

    private FlagSet.Builder flagsBuilder;
    private boolean needsIterationFinishedEvent;
    private boolean released;

    public ListenerHolder(T listener) {
      this.listener = listener;
      this.flagsBuilder = new FlagSet.Builder();
    }

    private void release(@Nullable IterationFinishedEvent<T> event) {
      released = true;
      if (event != null && needsIterationFinishedEvent) {
        needsIterationFinishedEvent = false;
        event.invoke(listener, flagsBuilder.build());
      }
    }

    public void invoke(int eventFlag, Event<T> event, boolean hasIterationFinishedEvent) {
      if (!released) {
        if (hasIterationFinishedEvent
            || !Flags.isEnabled(Flags.FLAG_RELEASE_ANALYTICS_COLLECTOR_EVENT_TIMES)) {
          if (eventFlag != C.INDEX_UNSET) {
            flagsBuilder.add(eventFlag);
          }
          needsIterationFinishedEvent = true;
        }
        event.invoke(listener);
      }
    }

    public void iterationFinished(IterationFinishedEvent<T> event) {
      if (!released && needsIterationFinishedEvent) {
        // Reset flags before invoking the listener to ensure we keep all new flags that are set by
        // recursive events triggered from this callback.
        FlagSet flagsToNotify = flagsBuilder.build();
        flagsBuilder = new FlagSet.Builder();
        needsIterationFinishedEvent = false;
        event.invoke(listener, flagsToNotify);
      }
    }

    @Override
    public boolean equals(@Nullable Object other) {
      if (this == other) {
        return true;
      }
      if (other == null || getClass() != other.getClass()) {
        return false;
      }
      return listener.equals(((ListenerHolder<?>) other).listener);
    }

    @Override
    public int hashCode() {
      return listener.hashCode();
    }
  }
}
