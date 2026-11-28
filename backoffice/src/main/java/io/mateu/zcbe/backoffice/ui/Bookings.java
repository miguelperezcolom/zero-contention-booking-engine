package io.mateu.zcbe.backoffice.ui;

import io.mateu.core.infra.declarative.orchestrators.crud.AutoCrud;
import io.mateu.uidl.annotations.NotCreatable;
import io.mateu.uidl.annotations.NotDeletable;
import io.mateu.uidl.annotations.RowRoute;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;
import io.mateu.uidl.data.ListingData;
import io.mateu.uidl.data.Pageable;
import io.mateu.uidl.interfaces.CrudStore;
import io.mateu.uidl.interfaces.HttpRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * TEST bookings (phase 5), newest first; a row opens the booking's page (status, saga, hotel decision).
 * Search by reference, status or hotel name.
 */
@Service
@UI("/bookings")
@Title("TEST bookings (demo: nothing is reserved or charged)")
@RowRoute("/bookings/${row.id}")
@NotCreatable
@NotDeletable
public class Bookings extends AutoCrud<BookingRow> {

    private static final int PAGE = 50;

    private static JdbcTemplate jdbc() {
        return io.mateu.uidl.di.MateuBeanProvider.getBean(JdbcTemplate.class);
    }

    @Override
    public CrudStore<BookingRow> store() {
        return new CrudStore<>() {
            @Override
            public Optional<BookingRow> findById(String id) {
                List<BookingRow> rows = query(" where id = ?", List.of(Long.valueOf(id)), 1, 0);
                return rows.stream().findFirst();
            }

            @Override
            public String save(BookingRow entity) {
                throw new UnsupportedOperationException("bookings are made through the booking API");
            }

            @Override
            public List<BookingRow> findAll() {
                return List.of();
            }

            @Override
            public void deleteAllById(List<String> selectedIds) {
                throw new UnsupportedOperationException("bookings are not deleted");
            }
        };
    }

    @Override
    public ListingData<BookingRow> fetchRows(String searchText, BookingRow filters, Pageable pageable, HttpRequest httpRequest) {
        int size = pageable != null && pageable.size() > 0 ? pageable.size() : PAGE;
        int page = pageable != null ? pageable.page() : 0;
        String where = "";
        List<Object> args = new ArrayList<>();
        if (searchText != null && !searchText.isBlank()) {
            String like = "%" + searchText.trim().toUpperCase() + "%";
            where = " where upper(reference) like ? or upper(status) like ? or upper(hotel_name) like ?";
            args.addAll(List.of(like, like, like));
        }
        Long total = jdbc().queryForObject("select count(*) from booking" + where, Long.class, args.toArray());
        List<BookingRow> rows = query(where, args, size, page * size);
        return new ListingData<>(new io.mateu.uidl.data.Page<>(searchText == null ? "" : searchText, size, page,
                total == null ? 0 : total, rows));
    }

    private List<BookingRow> query(String where, List<Object> args, int limit, int offset) {
        List<Object> all = new ArrayList<>(args);
        all.add(limit);
        all.add(offset);
        return jdbc().query("select id, reference, status, hotel_name, room_name, board, check_in, nights, holder_name,"
                + " total_cents, saga_state, created_at from booking" + where + " order by id desc limit ? offset ?", (rs, i) -> {
            BookingRow r = new BookingRow();
            r.id = String.valueOf(rs.getLong("id"));
            r.reference = rs.getString("reference");
            r.status = rs.getString("status");
            r.hotel = rs.getString("hotel_name");
            r.room = rs.getString("room_name") + " · " + rs.getString("board");
            r.stay = rs.getDate("check_in") + " · " + rs.getInt("nights") + " nights";
            r.holder = rs.getString("holder_name") == null ? "—" : rs.getString("holder_name");
            r.total = java.math.BigDecimal.valueOf(rs.getLong("total_cents"), 2).toPlainString() + " EUR";
            r.saga = rs.getString("saga_state") == null ? "—" : rs.getString("saga_state");
            Timestamp t = rs.getTimestamp("created_at");
            r.created = t == null ? "" : t.toInstant().toString().substring(0, 19).replace('T', ' ');
            return r;
        }, all.toArray());
    }
}
