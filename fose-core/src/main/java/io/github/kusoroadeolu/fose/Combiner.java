package io.github.kusoroadeolu.fose;


import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.locks.AbstractOwnableSynchronizer;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.github.kusoroadeolu.fose.Node.*;

class CombinerPad0 extends AbstractOwnableSynchronizer {
    long a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16;
}

class CombinerStateField extends CombinerPad0 {
    volatile int state = FREE;
    static final int FREE = 0;
    static final int HELD = 1;
}

class CombinerPad1 extends CombinerStateField {
    byte b0, b1, b2, b3;
    long a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16;
}

class CombinerWaiterField extends CombinerPad1 {
    volatile Node tail;
}

class CombinerPad2 extends CombinerWaiterField {
    byte b0, b1, b2, b3;
    long a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16;
}

class CombinerFields extends CombinerPad2 {
    Node head;
    long combiningPasses;
    long passes;
    long totalCombinedOperations;
}

class CombinerPad3 extends CombinerFields {
    byte b0, b1, b2, b3;
    long a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16;
}

class CombinerMiscFields<E> extends CombinerPad3 {
    final int spins;
    final int postSpins;
    final boolean exposeMetrics;
    final int maxOperationsPerPass;
    final E item;

    CombinerMiscFields(E item, int spins, int postSpins, boolean exposeMetrics, int maxOperationsPerPass) {
        this.item = item;
        this.spins = spins;
        this.postSpins = postSpins;
        this.exposeMetrics = exposeMetrics;
        if (maxOperationsPerPass < 1) throw new IllegalArgumentException("maxOperationsPerPass must be >= 1, got " + maxOperationsPerPass);
        this.maxOperationsPerPass = maxOperationsPerPass;
    }
}

class CombinerPad4<E> extends CombinerMiscFields<E> {
    byte b0, b1, b2, b3;
    long a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14, a15, a16;

    CombinerPad4(E item, int spins, int postParkSpins, boolean exposeMetrics, int maxOperationsPerPass) {

        super(item, spins, postParkSpins, exposeMetrics, maxOperationsPerPass);
    }
}



/**
 * A synchronization primitive that lets threads apply operations to a
 * shared object on each other's behalf.
 *
 * <p>In the uncontended case, this primitive behaves no differently from
 * a standard lock. When contention is detected, however, threads can ask
 * the current lock holder to apply their operations for them, then wait
 * for the result, periodically trying to become the lock holder if their
 * operations have not been applied yet.
 *
 * <p>An example usage of this class might look like this:
 * <pre> {@code
 * class ThreadSafePriorityQueue<E> {
 *     private final Combiner<PriorityQueue<E>> combiner =
 *         new Combiner<>(new PriorityQueue<>());
 *
 *     public void push(E e) {
 *         combiner.accept(queue -> queue.offer(e));
 *     }
 *
 *     public E popMin() {
 *         return combiner.apply(queue -> queue.poll());
 *     }
 * }}</pre>
 *
 * <p>An operation may run on a different thread than the one that
 * submitted it, so it should not depend on thread-local state. It should
 * also be short, since a combiner runs other threads' operations back to
 * back and a slow one delays everyone queued behind it.
 *
 * <p>This class is not reentrant: calling a combining operation from
 * within another combining operation can deadlock. It also makes no
 * strict fairness guarantees, as threads may barge in and acquire the
 * lock ahead of queued waiters.
 *
 * <p>Waiting for an operation to be applied is uninterruptible. If a
 * thread is interrupted while waiting, the interrupt is deferred and its
 * status is restored on return.
 *
 * <p>Exceptions thrown by an operation are rethrown in the submitting
 * thread as {@link CombiningException}.
 *
 * @param <E> the type of the shared object
 * @author kusoroadeolu
 */
@SuppressWarnings("unchecked")
public final class Combiner<E> extends CombinerPad4<E> {


    /*
     * The idea of flat combining was introduced in the 2010 SPAA paper "Flat
     * Combining and the Synchronization-Parallelism Tradeoff" (Hendler, Incze,
     * Shavit, Tzafrir) [1]. This design is mainly inspired by [2].
     *
     * Flat combining is an alternative to fine-grained locking for making a
     * sequential structure thread-safe. It minimizes the synchronization
     * overhead and cache coherence traffic incurred when acquiring a lock.
     *
     * The basic idea is that when a thread finds the lock contended, it can
     * ask the current combiner to apply its operation instead of waiting to
     * apply it itself.
     *
     * A thread that wants to be combined enqueues onto a shared request queue.
     * Enqueueing involves three steps:
     * 1. The thread allocates a new node (succ) for the next thread to use.
     * 2. The thread installs its allocated node as the tail and gets the
     *    previous tail back, claiming the previous tail as its node.
     * 3. The thread declares its intent to be combined by writing its operation
     *    to its claimed node.
     *
     * After enqueuing, a thread only ever writes to and spins on its claimed
     * node, which no other thread (except the combiner) interacts with. This
     * improves per-thread locality and reduces memory traffic.
     *
     * These steps are not atomic, so there is a brief window in which the
     * queue seen by a traversing combiner may be inconsistent. Therefore, a
     * combining pass ends when the combiner sees a null operation. A pass is
     * also capped so that one combiner cannot get stuck serving others forever.
     *
     * After declaring its intent to be combined, a thread waits on the signal
     * flag in its claimed node. The thread is notified that its operation has
     * been combined when the lower bit of its signal flag is 1. It is notified
     * that it may contend to be the combiner when its signal flag equals
     * IS_COMBINER.
     *
     * The right to contend does not guarantee that the thread becomes the
     * combiner, because a later-arriving, un-enqueued thread can barge in and
     * take the role. If a waiting thread is not virtual and the machine is not
     * a uniprocessor, the thread parks after a bounded number of
     * spins, otherwise it parks immediately after enqueuing.
     *
     * Signaling parked threads uses a Dekker-like scheme similar to the one
     * in AQS (AbstractQueuedSynchronizer). A thread about to park first
     * publishes its reference. It then rechecks whether its request has
     * been applied or its node is first in the queue, and only then parks.
     * After releasing the lock, the combiner atomically nulls out the reference
     * of the next waiter and unparks it if its ref was present. The combiner does the
     * same for any served waiter whose ref was present during its combining pass.
     *
     * The fields are spread across a chain of padded superclasses to avoid
     * false sharing between state, tail, head, and certain read-only fields.
     *
     * Interrupts are deferred while waiting and restored on exit. Otherwise,
     * park would return immediately, and a node cannot be abandoned once it
     * is published. Exceptions thrown by a combined operation are rethrown
     * in the owning thread as CombiningException.
     *
     * References:
     * [1] Flat Combining and the Synchronization-Parallelism Tradeoff
     *     (Hendler, Incze, Shavit, Tzafrir)
     * [2] Revisiting the combining synchronization technique
     *     (Fatourou, Kallimanis)
     */

    /**
     * Default maximum number of operations a combiner can serve in one pass
     * */
    static final int DEFAULT_MAX_OPERATIONS_PER_PASS = 25;

    /**
     * Is a uniprocessor system
     * */
    static final boolean IS_UNIPROCESSOR = Runtime.getRuntime().availableProcessors() == 1;

    /**
     * Max number of spins a spinning waiter can exhaust before parking
     * */
    static final int SPINS = 1 << 5;

    /**
     * Max number of spins a previously parked waiter can exhaust before reparking
     * */
    static final int POST_SPINS = 1 << 3;

    /**
     * Initial length of the allocated waiter array
     * */
    static final int INITIAL_WAITER_ARRAY_LENGTH = Math.min(Runtime.getRuntime().availableProcessors(), 4);


    //Public constructors
    /**
     * Creates a combiner guarding the given shared object, using the default
     * limit of 25 operations per combining pass.
     *
     * <p>After construction, the object should only be accessed through this
     * combiner. Accessing it directly from other threads bypasses the mutual
     * exclusion this class provides.
     *
     * @param item the shared object that operations are applied to
     * @throws NullPointerException if {@code item} is null
     */
    public Combiner(E item) {
        this(item, DEFAULT_MAX_OPERATIONS_PER_PASS, false);
    }

    /**
     * Creates a combiner guarding the given shared object, with a custom limit
     * on how many operations one thread may apply on behalf of others in a
     * single combining pass.
     *
     * <p>The limit bounds how long a single thread can be stuck serving other
     * threads. A higher value allows more operations to be batched per lock
     * acquisition, which can improve throughput under heavy contention, but a
     * thread that becomes the combiner may run for longer before returning. A
     * lower value spreads the work more evenly across threads. Once the limit is
     * reached, the combiner hands off to the next waiting thread.
     *
     * <p>After construction, the object should only be accessed through this
     * combiner. Accessing it directly from other threads bypasses the mutual
     * exclusion this class provides.
     *
     * @param item the shared object that operations are applied to
     * @param maxOperationsPerPass the maximum number of queued operations a
     *        combiner will apply for other threads in one pass; must be at
     *        least 1
     * @throws NullPointerException if {@code item} is null
     * @throws IllegalArgumentException if {@code maxOperationsPerPass} is less
     *         than 1
     */
    public Combiner(E item, int maxOperationsPerPass) {
        this(item, maxOperationsPerPass, false);
    }

    //For benchmarks
    Combiner(E item, int maxOperationsPerPass, boolean exposeMetrics) {
        this(item, maxOperationsPerPass, exposeMetrics, SPINS, POST_SPINS);
    }


    // For tests
    Combiner(E item, int maxOperationsPerPass, boolean exposeMetrics, int spins, int postParkSpins) {
        super(Objects.requireNonNull(item), spins, postParkSpins, exposeMetrics, maxOperationsPerPass);
        head = tail = new Node(IS_COMBINER);
    }

    // Public APIs

    /**
     * Applies the given operation to the shared object while holding exclusive
     * access, either on the calling thread or, under contention, on another
     * thread, and returns its result.
     *
     * @param operation the operation to apply; may run on a different thread
     * @param <R> the result type
     * @return the value returned by the operation
     * @throws CombiningException if the operation throws
     * @throws NullPointerException if operation is null
     */
    public <R> R apply(Function<? super E, ? extends R> operation) {
        return submit(FN, operation, null);
    }

    /**
     * Similar to {@link #apply(Function)} for operations with no result.
     * Same threading and exception behavior.
     */
    public void accept(Consumer<? super E> operation) {
        submit(CONSUMER, operation, null);
    }

    /**
     * Applies the given operation to the shared object and the given argument
     * while holding exclusive access, either on the calling thread or, under
     * contention, on another thread, and returns its result.
     *
     * @param <A> the argument type
     * @param <R> the result type
     * @param arg the second argument passed to the operation
     * @param operation the operation to apply; may run on a different thread
     * @return the value returned by the operation
     * @throws CombiningException if the operation throws; the original
     *         exception is the cause
     * @throws NullPointerException if operation is null
     */
    public <A, R> R apply(A arg, BiFunction<? super E, ? super A, ? extends R> operation) {
        return submit(BI_FN, operation, arg);
    }
    /**
     * Similar to {@link #apply(Object, BiFunction)} for operations with no result.
     * Same threading and exception behavior.
     */
    public <A> void accept(A arg, BiConsumer<? super E, ? super A> operation) {
        submit(BI_CONSUMER, operation, arg);
    }

    //Internals & Helpers
    private <R> R submit(byte kind, Object op, Object arg) {
        Objects.requireNonNull(op);
        if (tryAcquireOpaque()) return combine(kind, op, arg); //unordered test before cas
        return enqueueAndAwait(kind, op, arg);
    }

    private  <R> R combine(byte kind, Object op, Object arg) {
        final E item = this.item;
        Object result;

        try {
            result = execute(kind, op, arg, item);
        }catch (Throwable t) {
            throw new CombiningException(t);
        } finally {
            combineAndNotifyQueuedThreads();
        }

        return (R) result;
    }

    @SuppressWarnings("unchecked")
    private static <E> Object execute(byte kind, Object op, Object arg, E item) {
        return switch (kind) {
            case FN -> ((Function<E, ?>) op).apply(item);
            case BI_FN -> ((BiFunction<E, Object, ?>) op).apply(item, arg);

            case CONSUMER -> {
                ((Consumer<E>) op).accept(item);
                yield null;
            }

            case BI_CONSUMER -> {
                ((BiConsumer<E, Object>) op).accept(item, arg);
                yield null;
            }

            default -> throw new AssertionError(); //can't happen
        };
    }

    //Tries to run its own op, if it is not at the head
    //of the queue, its op has been applied, and we notify the next waiter
    //otherwise do a combine pass
    private  <R> R combine(Node node) {
        Node h = head;
        if (h == node) {
            combineAndNotifyQueuedThreads();
        } else {
            release();
            notifyNextWaiter(h);
        }

        return result(node);
    }

    private void notifyNextWaiter(Node node) {
        Object op = node.operation;
        Thread w = (op != null) ? node.waiter : null;
        //volatile read to node.status ties the ordering
        LockSupport.unpark(w);
    }

    // walks the queue applying operations on the behalf of other
    // thread until we reach a null node or reach the max combining limit
    // if we come across a parked waiter we store their node in a waiter array
    // after combining we hand off to the next eligible thread
    // while also handling the issue of a lost wakeup (see below)
    // and unpark parked threads we came across during our pass
    private void combineAndNotifyQueuedThreads() {
        //assert Thread.currentThread() == getOwner();
        Node node = head;
        final E item = this.item;
        Node[] waiters = null;
        int ops = 0;
        int waiting = 0;
        int m = maxOperationsPerPass;
        Object op;

        try {
            while (ops < m && (op = node.operationAcquire()) != null) {

                Node n = node.next; //made visible by acquire read of node.op

                try {
                    node.result = execute(node.kind, op, node.arg, item);
                    node.signal = SERVED; //make result visible to waiter
                } catch (Throwable t) {
                    node.result = t;
                    node.signal = ERR_OCCURRED; //make result visible to waiter
                }

                Thread w;
                if ((w = node.waiter) != null) {
                    try {
                        if (waiters == null) {
                            waiters = new Node[Math.min(INITIAL_WAITER_ARRAY_LENGTH, m)];
                        } else if (waiting == waiters.length) {
                            waiters = Arrays.copyOf(waiters, Math.min(waiters.length << 1, m));
                        }
                    } catch (OutOfMemoryError e) {
                        node = n; //shift node to n to avoid double execs
                        ops++;
                        LockSupport.unpark(w);
                        //rare scenario of oome so we have to unpark under lock
                        //could do something smarter here, but this is fine
                        break;
                    }

                    waiters[waiting++] = node;
                }

                ops++;
                node = n;
            }

            recordMetrics(ops);
        }finally {

            if (node.signalPlain() != IS_COMBINER) node.signal = IS_COMBINER; //avoid a volatile write
            //if the thread waiting on this node has been signaled before
            //however, still attempt to unpark the thread after releasing the lock

            head = node;
            release();

            //recheck after release to handle the issue of a missed handoff signal
            //if the waiter has not declared combining intent after setting head = prev,
            // the handoff signal cannot be lost
            notifyNextWaiter(node);

            // a possible optimization we can make before notifying the next waiter (if parked)
            // is the scan the queue for threads that haven't declared intent to park
            // and have declared intent for combining and instead make them the combiner instead
            // to avoid stalling threads deeper in the queue, and mark the waiter's node as skipped
            // includes extra work though and might not be worth it

            if (waiters != null) {
                for (int i = 0; i < waiting; ++i) {
                    Node w = waiters[i];
                    Thread waiter = w.waiter;
                     //if still waiting, then unpark
                    LockSupport.unpark(waiter);
                }
            }
        }
    }

    private  <R> R enqueueAndAwait(byte kind, Object op, Object arg) {
        boolean wasInterrupted = false;
        Node node = null, succ = null;
        Thread w = Thread.currentThread();


        try {
            boolean canCombine = false;
            int spins = this.spins;
            boolean spinning = false;
            int signal = 0;

            for (;;) {
                if (node != null && ((signal = node.signal) & 1) == 1) break; //we've been served if the lower bit of our signal is 1

                if (canCombine || succ == null || (canCombine = (signal == IS_COMBINER))) {
                    if (tryAcquire()) { // strong test before cas to ensure ordering
                        if (canCombine) return combine(node);
                        else return combine(kind, op, arg);
                    }
                }

                if (succ == null) {

                    try {
                        succ = new Node(); //we don't write to this node once published,
                        // instead we claim the previous node and instead write
                        //and spin on it. This improves locality while spinning,
                        // since only the combiner might ever invalidate our cache line
                    }catch (OutOfMemoryError e) {
                        for (;;) { //spin wait on oome
                            if (tryAcquireOpaque())
                                return combine(kind, op, arg);
                        }
                    }


                } else if (node == null) {
                    node = swapTail(succ); // swap the node we created and claim the previous node we will write to and spin on

                    node.kind = kind;
                    node.arg = arg;
                    node.next = succ;

                    node.operation = op; //declare intent to be combined, also make earlier writes visible

                } else if (spinning && spins > 0) {
                    --spins;
                    Thread.onSpinWait();
                } else if (node.waiterPlain() == null) {

                    if (spins > 0 && !w.isVirtual() && !IS_UNIPROCESSOR) {
                        spinning = true;
                    } else if (canCombine && !spinning && spins <= 0) {
                        spinning = true;
                        spins = postSpins; //spin briefly if spuriously woken up and we're at the head of the queue
                        //since we might get served soon
                    } else { //otherwise park
                        node.waiter = w; //enable signal before rechecking
                        spinning = false;
                    }

                } else {
                    LockSupport.park(this);
                    if (Thread.interrupted()) wasInterrupted = true;
                    node.clearWaiter();                    // clear status & loop top to recheck prev.signal first
                }

            }
        } finally {
            if (wasInterrupted) w.interrupt();
        }

        return result(node);
    }

    private <R> R result(Node node) {
        if (node.signalPlain() == ERR_OCCURRED) {
            Throwable t = (Throwable) node.result;
            cleanNode(node);
            throw new CombiningException(t);
        } else {
            Object o = node.result;
            cleanNode(node);
            return (R) o;
        }
    }

    private void cleanNode(Node node) {
        node.clearOperation();
        node.result = null;
        node.arg = null;
        node.next = null;
    }

    boolean tryAcquire() {
        if (state == FREE && STATE.compareAndSet(this, FREE, HELD)) {
            setExclusiveOwnerThread(Thread.currentThread());
            return true;
        }

        return false;
    }

    boolean tryAcquireOpaque() {
        if ((int) STATE.getOpaque(this) == FREE &&  STATE.compareAndSet(this, FREE, HELD)) {
            setExclusiveOwnerThread(Thread.currentThread());
            return true;
        }

        return false;
    }

    void release() {
        setExclusiveOwnerThread(null);
        state = 0;
    }

    private Node swapTail(Node node) {
        return (Node) TAIL.getAndSet(this, node);
    }

    // Inspection & Debuggability
    /**
     * Queries whether this combiner's lock is currently held by any thread.
     *
     * <p>This method is designed for monitoring system state, not for
     * synchronization control. The result may be stale by the time it
     * returns.
     *
     * @return {@code true} if some thread currently holds the lock
     */
    public boolean isLocked() {
        return state != FREE;
    }

    /**
     * Queries whether the calling thread currently holds the lock.
     *
     * <p>Note that an operation submitted by one thread may be run by another,
     * so this reports whether the <em>calling thread</em> is the active
     * combiner, not whether its own operation is running. Inside an operation,
     * it returns {@code true} on whichever thread is executing it, and
     * {@code false} on the submitting thread if that thread is just waiting.
     * It is mainly useful for assertions, for example to check that a
     * combining operation is not being called from within another one, since
     * this class is not reentrant.
     *
     * @return {@code true} if the calling thread holds the lock
     */
    public boolean isHeldByCurrentThread() {
        return getExclusiveOwnerThread() == Thread.currentThread();
    }

    /**
     * Returns the thread that currently holds the lock, or {@code null} if
     * it is not held.
     *
     * <p>The owner is the thread currently combining, which may be running
     * operations submitted by other threads. This method is best-effort and
     * intended for debugging and monitoring: the lock state and owner are read
     * separately, so it may briefly return {@code null} just after the lock is
     * acquired or a stale thread just after it is released.
     *
     * @return the owner, or {@code null} if the lock is not held
     */
    public Thread getOwner() {
        return state == FREE ? null : getExclusiveOwnerThread();
    }


    @Override
    public String toString() {
        Thread o = getOwner();
        return super.toString() + (o == null
                ? "[Unlocked]"
                : "[Locked by thread " + o.getName() + "]");
    }

    private void recordMetrics(int ops) {
        if (exposeMetrics) {
            ++this.passes;
            if (ops > 0) {
                ++this.combiningPasses;
                totalCombinedOperations += ops;
            }
        }
    }

    static final VarHandle TAIL;
    static final VarHandle STATE;



    static {
        var lookup = MethodHandles.lookup();
        try {
            STATE = lookup.findVarHandle(Combiner.class, "state", int.class);
            TAIL = lookup.findVarHandle(Combiner.class, "tail", Node.class);
        }catch (NoSuchFieldException | IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}