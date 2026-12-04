package io.github.kusoroadeolu.fose;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;


class Node {
    byte kind;
    Object arg;
    Object result;

    Node next;

    volatile Object operation;
    volatile byte signal;
    volatile Thread waiter;

    static final byte FN = 1, CONSUMER = 2, BI_FN = 3, BI_CONSUMER = 4; //kind
    static final byte SERVED = 1, IS_COMBINER = 2, ERR_OCCURRED = 3; //signal


    public Node() {}

    public Node(byte signal) {
        SIGNAL.set(this, signal);
    }

    void clearWaiter() {
        WAITER.setOpaque(this, null);
    }

    Thread waiterPlain() {
        return (Thread) WAITER.get(this);
    }

    public Object operationAcquire() {
        return OPERATION.getAcquire(this);
    }

    public void clearOperation() {
        OPERATION.set(this, null);
    }

    public byte signalPlain() {
        return (byte) SIGNAL.get(this);
    }

    static final VarHandle WAITER;
    static final VarHandle OPERATION;
    static final VarHandle SIGNAL;

    static {
        var lookup = MethodHandles.lookup();
        try {
            SIGNAL = lookup.findVarHandle(Node.class, "signal", byte.class);
            OPERATION = lookup.findVarHandle(Node.class, "operation", Object.class);
            WAITER = lookup.findVarHandle(Node.class, "waiter", Thread.class);
        }catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }
}