package io.mateu.zcbe.datagen;

/** Occupancies of the benchmark scenarios. */
public enum Occupancy {
    /** 2 adults. */
    A2(2, 0),
    /** 2 adults and 2 children (ages drawn in 2..11). */
    A2C2(2, 2),
    /** 3 adults. */
    A3(3, 0);

    public final int adults;
    public final int children;

    Occupancy(int adults, int children) {
        this.adults = adults;
        this.children = children;
    }
}
