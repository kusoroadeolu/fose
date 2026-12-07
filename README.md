# fose

A flat combining primitive for Java. 

**Why use this?**
In short, flat combining allows threads to apply operations to a shared object on each other's behalf, when contention on a lock is detected. 
This technique can help alleviate scheduling bottlenecks and reduce memory traffic encountered by locks.

***

To use it, you can simply wrap a sequential object and then submit operations against it:

```java
class ThreadSafePriorityQueue<E> {
    private final Combiner<PriorityQueue<E>> combiner =
            new Combiner<>(
                    new PriorityQueue<>(), //structure to make thread safe 
                    10   // 10 max operations per combining pass
            );
            

    public void push(E e) {
        combiner.accept(queue -> queue.offer(e));
    }

    public E popMin() {
        return combiner.apply(queue -> queue.poll());
    }
}
```

# Features #
* `apply(fn)` and `accept(consumer)`, plus `BiFunction` / `BiConsumer` variants that take an argument.
* Configurable max number of operations a thread can perform per combining pass.
* Exceptions thrown by an operation are rethrown in the submitting thread as `CombiningException`.
* Waiting is uninterruptible. Interrupts are deferred and the status is restored on return.

If you run into any correctness issues or have more stress tests to contribute. Feel free to open a PR

## Maven ##

```
<dependency>
  <groupId>io.github.kusoroadeolu</groupId>
  <artifactId>fose-core</artifactId>
  <version>0.2.2</version>
</dependency>
```

# Performance #
The benchmarks are written with JMH and compare `Combiner` against a non-fair `ReentrantLock` guarding the same data. 
Also, each operation is followed by a fixed amount of busy work outside the lock simulated using `Blackhole.consumeCpu()`.

There are two workloads fose is benchmarked against:
* **Cache line:** each operation writes to 5 counters, each on its own cache line. This is the best case for combining, since a plain lock drags all five lines across cores on every handoff.
* **Heap hold:** a 65,536-element binary min-heap (512 KB). Each operation pops the min and reinserts `min + random delta`. A larger working set, and operations that return a value.


These results are mean latency per operation in nanoseconds (lower is better).

### Intel i7 (14 cores, 20 logical CPUs, 2.40 GHz, Windows)

`MaxCombOps = 25` and `Work = 100` for both workloads.

#### Cache Line

| Threads | ReentrantLock (ns/op) | Combiner (ns/op) |
|---------|-----------------------|------------------|
| 1 | 147.25 ± 2.53 | 148.98 ± 4.59 |
| 2 | 317.40 ± 4.29 | 309.22 ± 3.45 |
| 4 | 575.16 ± 12.27 | 443.81 ± 1.45 |
| 6 | 868.45 ± 44.02 | 477.03 ± 1.44 |
| 8 | 1,328.0 ± 61.0 | 550.53 ± 3.45 |
| 12 | 1,943.5 ± 40.1 | 750.67 ± 4.83 |
| 14 | 1,961.6 ± 71.9 | 862.57 ± 4.06 |
| 16 | 2,917.3 ± 123.8 | 927.51 ± 4.32 |
| 20 | 3,664.5 ± 121.6 | 1,228.0 ± 23.5 |
| 24 | 4,313.7 ± 123.4 | 1,788.5 ± 42.7 |
| 32 | 5,915.1 ± 117.8 | 2,477.8 ± 33.4 |
| 40 | 7,073.9 ± 56.6 | 3,211.1 ± 44.6 |

#### Heap Hold

| Threads | ReentrantLock (ns/op) | Combiner (ns/op) |
|---------|-----------------------|------------------|
| 1 | 230.26 ± 10.27 | 230.18 ± 6.63 |
| 2 | 1,052.1 ± 120.6 | 530.69 ± 3.87 |
| 4 | 2,115.9 ± 130.0 | 815.08 ± 9.81 |
| 6 | 2,780.0 ± 57.8 | 928.72 ± 8.74 |
| 8 | 3,599.4 ± 69.8 | 1,346.9 ± 6.6 |
| 12 | 5,276.6 ± 102.3 | 2,357.0 ± 9.0 |
| 14 | 6,363.2 ± 116.4 | 3,029.8 ± 12.2 |
| 16 | 7,475.5 ± 43.6 | 3,501.4 ± 9.2 |
| 20 | 9,032.4 ± 37.7 | 4,722.4 ± 15.4 |
| 24 | 11,126.1 ± 40.6 | 5,941.5 ± 14.9 |
| 32 | 14,872.6 ± 56.5 | 7,904.3 ± 13.4 |
| 40 | 17,715.4 ± 47.8 | 9,963.8 ± 18.0 |

### Intel i5 (4 physical cores, 8 logical CPUs, Windows)

#### Cache Line

| Threads | ReentrantLock (ns/op) | Combiner (ns/op) |
|---------|-----------------------|------------------|
| 1       | 261.4                 | 267.8            |
| 2       | 313.5                 | 336.0            |
| 4       | 955.6                 | 566.6            |
| 6       | 1,343.9               | 644.1            |
| 8       | 1,952.8               | 838.6            |
| 16      | 3,552.8               | 3,277.4          |

#### Heap Hold

| Threads | ReentrantLock (ns/op) | Combiner (ns/op) |
|---------|-----------------------|------------------|
| 1       | 294.0                 | 318.4            | 
| 2       | 890.7                 | 586.7            |
| 4       | 2,310.7               | 961.3            |
| 6       | 3,416.1               | 1,226.6          |
| 8       | 4,137.8               | 1,950.2          |
| 16      | 8,386.7               | 5,858.3          |

## Building and running ##

```
mvn clean package
java -jar fose-jmh/target/benchmark.jar
```

This runs the benchmarks across the thread sweep and writes `jmh-threads-<n>.json` for each.

Tests live in `fose-core`:

```
mvn test
```

## Modules ##

| Module | Contents |
|---|---|
| `fose-core` | `Combiner` and its internals |
| `fose-jmh` | JMH benchmarks |

# References #
* Hendler, Incze, Shavit, Tzafrir. [Flat Combining and the Synchronization-Parallelism Tradeoff](https://doi.org/10.1145/1810479.1810540). SPAA 2010.
* Fatourou, Kallimanis. Revisiting the combining synchronization technique. PPoPP 2012.
* Meta. [`FlatCombining.h`](https://github.com/meta/folly/blob/main/folly/synchronization/FlatCombining.h). Folly's C++ flat combining implementation.
* Meta. [`FlatCombiningBenchmark.cpp`](https://github.com/meta/folly/blob/main/folly/synchronization/test/FlatCombiningBenchmark.cpp). Folly's flat combining benchmarks.

# License #
MIT