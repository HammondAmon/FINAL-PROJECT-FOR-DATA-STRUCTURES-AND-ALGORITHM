package ug.dispatch.audit;

/**
 * A generic, array-backed LIFO stack implemented completely from scratch.
 *
 * STRICT CONSTRAINT: this class deliberately avoids java.util.* entirely —
 * no java.util.Stack, ArrayList, LinkedList, Vector, ArrayDeque, or any
 * other Collections Framework type is used anywhere below. Storage is a
 * raw Object[] array that grows/shrinks manually, and all exceptions are
 * hand-rolled (see the nested classes at the bottom of this file).
 *
 * Growth strategy: doubling (amortized O(1) push).
 * Shrink strategy: halving once usage drops to 25% of capacity, so a stack
 * that briefly grows large does not permanently hold onto memory.
 *
 * @param <T> the type of element held by this stack
 */
public class CustomStack<T> {

    private static final int DEFAULT_CAPACITY = 8;
    // Kept comfortably below Integer.MAX_VALUE so that capacity * 2 never
    // silently overflows into a negative array size.
    private static final int MAX_CAPACITY = Integer.MAX_VALUE - 8;

    private Object[] elements;
    private int top; // number of elements currently stored; also the index of the next free slot

    private long pushCount; // lifetime counter, useful for trace/defense output
    private long popCount;

    public CustomStack() {
        this(DEFAULT_CAPACITY);
    }

    public CustomStack(int initialCapacity) {
        if (initialCapacity <= 0) {
            throw new IllegalArgumentException("Initial capacity must be positive.");
        }
        this.elements = new Object[initialCapacity];
        this.top = 0;
        this.pushCount = 0;
        this.popCount = 0;
    }

    /**
     * Pushes an item onto the top of the stack, growing the backing array
     * first if it is already full.
     *
     * @throws IllegalArgumentException if item is null (null inputs are
     *                                   rejected rather than silently stored)
     * @throws StackOverflowCapacityException in the practically-unreachable
     *                                   case that the stack has hit the
     *                                   maximum array size the JVM can address
     */
    public void push(T item) {
        if (item == null) {
            throw new IllegalArgumentException("Cannot push a null item onto the audit stack.");
        }
        ensureCapacityForPush();
        elements[top] = item;
        top++;
        pushCount++;
    }

    /**
     * Removes and returns the item at the top of the stack.
     *
     * @throws StackUnderflowException if the stack is empty
     */
    @SuppressWarnings("unchecked")
    public T pop() {
        if (isEmpty()) {
            throw new StackUnderflowException("Cannot pop: audit stack is empty (underflow).");
        }
        top--;
        T item = (T) elements[top];
        elements[top] = null; // release reference so the popped object is eligible for GC
        popCount++;
        shrinkIfSparse();
        return item;
    }

    /**
     * Returns the item at the top of the stack without removing it.
     *
     * @throws StackUnderflowException if the stack is empty
     */
    @SuppressWarnings("unchecked")
    public T peek() {
        if (isEmpty()) {
            throw new StackUnderflowException("Cannot peek: audit stack is empty.");
        }
        return (T) elements[top - 1];
    }

    public boolean isEmpty() {
        return top == 0;
    }

    /** Number of elements currently on the stack (i.e. the stack depth). */
    public int size() {
        return top;
    }

    /** Removes all elements, resetting the stack to an empty state. */
    public void clear() {
        for (int i = 0; i < top; i++) {
            elements[i] = null;
        }
        top = 0;
    }

    /** Index of the current top element, or -1 when the stack is empty. */
    public int getTopIndex() {
        return top - 1;
    }

    /** Current backing-array capacity (not the same as size()). */
    public int getCapacity() {
        return elements.length;
    }

    public long getPushCount() {
        return pushCount;
    }

    public long getPopCount() {
        return popCount;
    }

    /**
     * Returns a defensive copy of the stack contents, ordered bottom -> top.
     * Does not mutate the stack. Backed by a plain array (no Collections).
     *
     * Returns {@code Object[]} rather than {@code T[]} on purpose: due to
     * generic type erasure, a raw {@code new Object[]} cast to {@code T[]}
     * is not actually a {@code T[]} at runtime, and assigning it to a
     * concretely-typed array variable at the call site throws
     * ClassCastException. Callers should cast individual elements back to
     * {@code T} (which is always safe, since only {@code T} instances are
     * ever pushed).
     */
    public Object[] toArraySnapshot() {
        Object[] snapshot = new Object[top];
        System.arraycopy(elements, 0, snapshot, 0, top);
        return snapshot;
    }

    /**
     * Builds a human-readable, multi-line rendering of the stack's internal
     * state: pointer position, depth, capacity, and every element from top
     * to bottom with an explicit "<-- TOP" marker. Intended for submission /
     * defense traceability, not for production logging.
     */
    public String traceState() {
        StringBuilder sb = new StringBuilder();
        sb.append("  topIndex=").append(top - 1)
          .append(", size=").append(top)
          .append(", capacity=").append(elements.length)
          .append(", totalPushes=").append(pushCount)
          .append(", totalPops=").append(popCount)
          .append('\n');

        if (top == 0) {
            sb.append("  [ EMPTY STACK ]\n");
            return sb.toString();
        }

        for (int i = top - 1; i >= 0; i--) {
            sb.append(i == top - 1 ? "  -> [" : "     [")
              .append(i)
              .append("] ")
              .append(elements[i]);
            if (i == top - 1) {
                sb.append("   <-- TOP");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** Convenience wrapper that prints {@link #traceState()} to stdout. */
    public void printTrace() {
        System.out.println(traceState());
    }

    // ------------------------------------------------------------------
    // Internal resizing helpers
    // ------------------------------------------------------------------

    private void ensureCapacityForPush() {
        if (top == elements.length) {
            if (elements.length >= MAX_CAPACITY) {
                throw new StackOverflowCapacityException(
                        "Audit stack has reached the maximum supported capacity (" + MAX_CAPACITY + ").");
            }
            int newCapacity = (int) Math.min((long) elements.length * 2L, MAX_CAPACITY);
            resize(newCapacity);
        }
    }

    private void shrinkIfSparse() {
        if (elements.length > DEFAULT_CAPACITY && top > 0 && top <= elements.length / 4) {
            int newCapacity = Math.max(DEFAULT_CAPACITY, elements.length / 2);
            resize(newCapacity);
        }
    }

    private void resize(int newCapacity) {
        Object[] newElements = new Object[newCapacity];
        System.arraycopy(elements, 0, newElements, 0, top);
        elements = newElements;
    }

    // ------------------------------------------------------------------
    // Custom exceptions (no java.util.EmptyStackException / NoSuchElementException used)
    // ------------------------------------------------------------------

    /** Thrown when pop()/peek() is attempted on an empty stack. */
    public static class StackUnderflowException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public StackUnderflowException(String message) {
            super(message);
        }
    }

    /** Thrown in the extreme edge case where the stack cannot grow any further. */
    public static class StackOverflowCapacityException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public StackOverflowCapacityException(String message) {
            super(message);
        }
    }
}
