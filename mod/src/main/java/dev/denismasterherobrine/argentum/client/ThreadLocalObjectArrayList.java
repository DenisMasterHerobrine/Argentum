package dev.denismasterherobrine.argentum.client;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

public final class ThreadLocalObjectArrayList<E> extends ObjectArrayList<E> {
    private final ThreadLocal<ObjectArrayList<E>> perThread = ThreadLocal.withInitial(ObjectArrayList::new);

    public ThreadLocalObjectArrayList() {
        super(0);
    }

    private ObjectArrayList<E> local() {
        return perThread.get();
    }

    @Override public boolean isEmpty() { return local().isEmpty(); }
    @Override public int size() { return local().size(); }
    @Override public boolean add(E e) { return local().add(e); }
    @Override public void push(E e) { local().push(e); }
    @Override public E pop() { return local().pop(); }
    @Override public E top() { return local().top(); }
    @Override public E peek(int i) { return local().peek(i); }
    @Override public E get(int index) { return local().get(index); }
    @Override public E remove(int index) { return local().remove(index); }
    @Override public void clear() { local().clear(); }
}
