package io.mateu.zcbe.backoffice.model;

import io.mateu.uidl.interfaces.Named;

/** A row that belongs to a hotel contract. */
public interface Child extends Named {

    Long getHotelId();

    void setHotelId(Long hotelId);
}
