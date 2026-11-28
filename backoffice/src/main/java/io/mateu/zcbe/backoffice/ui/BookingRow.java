package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.interfaces.Named;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One row of the bookings list (read from the booking table; every booking is a TEST booking). */
@Getter
@Setter
@NoArgsConstructor
public class BookingRow implements Named {

    @Hidden
    String id;

    @Label("Test")
    String test = "TEST";

    @Label("Reference")
    String reference;

    @Label("Status")
    String status;

    @Label("Hotel (fictional)")
    String hotel;

    @Label("Room")
    String room;

    @Label("Stay")
    String stay;

    @Label("Guest (fictional)")
    String holder;

    @Label("Total (simulated)")
    String total;

    @Label("Saga")
    String saga;

    @Label("Created")
    String created;

    @Override
    public String id() {
        return id;
    }

    @Override
    public String name() {
        return reference;
    }
}
