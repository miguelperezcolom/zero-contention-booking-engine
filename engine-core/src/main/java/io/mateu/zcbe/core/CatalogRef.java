package io.mateu.zcbe.core;

import java.util.concurrent.atomic.AtomicReference;

/** The single mutable point of the read model: readers do one volatile read, writers swap atomically. */
public final class CatalogRef {

    private final AtomicReference<Catalog> ref;

    public CatalogRef(Catalog initial) {
        this.ref = new AtomicReference<>(initial);
    }

    public Catalog get() {
        return ref.get();
    }

    public void swap(Catalog next) {
        ref.set(next);
    }
}
