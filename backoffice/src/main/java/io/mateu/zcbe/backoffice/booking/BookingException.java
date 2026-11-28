package io.mateu.zcbe.backoffice.booking;

/** A booking request that cannot be served; {@code status} is the HTTP status the API answers with. */
public class BookingException extends RuntimeException {

    private final int status;

    public BookingException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
