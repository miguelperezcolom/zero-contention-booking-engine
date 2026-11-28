package io.mateu.zcbe.backoffice;

import io.mateu.zcbe.backoffice.inventory.InventoryCalendar;
import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.seed.SyntheticSeed;
import io.mateu.zcbe.core.HotelSnapshot;
import io.mateu.zcbe.core.InventoryMode;
import io.mateu.zcbe.datagen.DatasetSpec;
import io.mateu.zcbe.projection.HotelProjector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The inventory calendar says what the projection says: after edits through the calendar, the
 * hotel's snapshot (projected from the write model like the search nodes do) has, day by day, the
 * allotment, inventory mode and stop sales the calendar shows. Edits roll back after each test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class InventoryCalendarTest {

    static final long HOTEL = 3;

    @Autowired
    InventoryCalendar calendar;

    @Autowired
    ContractRepository contracts;

    @Autowired
    JdbcTemplate jdbc;

    DatasetSpec spec;
    LocalDate first;
    LocalDate last;
    List<String> rooms;

    @BeforeEach
    void setUp() {
        spec = SyntheticSeed.spec("10");
        first = LocalDate.ofEpochDay(spec.firstDay());
        last = first.plusDays(spec.days() - 1);
        rooms = calendar.roomCodes(HOTEL);
        assertTrue(rooms.size() >= 2);
    }

    @Test
    void seededCalendarMatchesTheProjection() {
        assertMatchesProjection();
    }

    @Test
    void editsMatchTheProjection() {
        String a = rooms.get(0);
        String b = rooms.get(1);
        LocalDate d = first.plusDays(40);

        // single-day edits split periods; a range overrides; '*' applies to every room
        calendar.setAllotment(HOTEL, a, d, d, 7);
        calendar.setAllotment(HOTEL, a, d.plusDays(3), d.plusDays(20), 2);
        calendar.setAllotment(HOTEL, "*", d.plusDays(100), d.plusDays(110), 0);
        calendar.setMode(HOTEL, b, d, d.plusDays(5), InventoryMode.FREE_SALE);
        calendar.setMode(HOTEL, b, d.plusDays(2), d.plusDays(2), InventoryMode.ON_REQUEST);
        // stop sales: stop, then reopen a hole in the middle
        calendar.setRoomStop(HOTEL, a, d, d.plusDays(10), true);
        calendar.setRoomStop(HOTEL, a, d.plusDays(4), d.plusDays(5), false);
        calendar.setHotelStop(HOTEL, d.plusDays(60), d.plusDays(70), true);
        calendar.setHotelStop(HOTEL, d.plusDays(65), d.plusDays(65), false);
        // edits reaching beyond the projection horizon are fine
        calendar.setAllotment(HOTEL, b, last.minusDays(2), last.plusDays(30), 9);
        assertMatchesProjection();

        var view = calendar.view(HOTEL, d, d.plusDays(110));
        int ra = view.room(a);
        int rb = view.room(b);
        assertEquals(7, view.allotment()[ra][0]);
        assertEquals(2, view.allotment()[ra][3]);
        assertEquals(0, view.allotment()[rb][100]);
        assertEquals(InventoryMode.FREE_SALE, view.mode()[rb][1]);
        assertEquals(InventoryMode.ON_REQUEST, view.mode()[rb][2]);
        assertTrue(view.roomStop()[ra][3]);
        assertFalse(view.roomStop()[ra][4]);
        assertFalse(view.roomStop()[ra][5]);
        assertTrue(view.roomStop()[ra][6]);
        assertTrue(view.hotelStop()[64]);
        assertFalse(view.hotelStop()[65]);
        assertTrue(view.hotelStop()[66]);
    }

    @Test
    void wildcardRowsAreRespected() {
        String a = rooms.get(0);
        LocalDate d = first.plusDays(30);
        // a later '*' row overrides every room; a later room edit wins again for that room only
        jdbc.update("insert into allotment_period (hotel_id, room_code, date_from, date_to, units) values (?, '*', ?, ?, 4)",
                HOTEL, d, d.plusDays(30));
        jdbc.update("insert into room_stop_sales (hotel_id, room_code, date_from, date_to) values (?, '*', ?, ?)",
                HOTEL, d, d.plusDays(30));
        jdbc.update("insert into inventory_mode_period (hotel_id, room_code, date_from, date_to, mode) values (?, '*', ?, ?, 'ON_REQUEST')",
                HOTEL, d.plusDays(5), d.plusDays(8));
        assertMatchesProjection();

        calendar.setAllotment(HOTEL, a, d.plusDays(10), d.plusDays(12), 11);
        calendar.setRoomStop(HOTEL, a, d.plusDays(10), d.plusDays(12), false);
        calendar.setMode(HOTEL, a, d.plusDays(6), d.plusDays(6), InventoryMode.ALLOTMENT);
        assertMatchesProjection();

        var view = calendar.view(HOTEL, d, d.plusDays(30));
        int ra = view.room(a);
        int rb = view.room(rooms.get(1));
        assertEquals(4, view.allotment()[ra][9]);
        assertEquals(11, view.allotment()[ra][10]);
        assertEquals(4, view.allotment()[rb][10]);
        assertFalse(view.roomStop()[ra][11]);
        assertTrue(view.roomStop()[rb][11]);
        assertTrue(view.roomStop()[ra][13]);
        assertEquals(InventoryMode.ALLOTMENT, view.mode()[ra][6]);
        assertEquals(InventoryMode.ON_REQUEST, view.mode()[rb][6]);
    }

    @Test
    void repeatedEditsDoNotGrowTheTables() {
        String a = rooms.get(0);
        LocalDate d = first.plusDays(50);
        calendar.setAllotment(HOTEL, a, d, d, 5);
        int rows = count("allotment_period", a);
        for (int i = 0; i < 20; i++) {
            calendar.setAllotment(HOTEL, a, d, d, 5 + i % 2);
        }
        calendar.setAllotment(HOTEL, a, d, d, 5);
        assertEquals(rows, count("allotment_period", a));

        calendar.setRoomStop(HOTEL, a, d, d.plusDays(3), true);
        calendar.setRoomStop(HOTEL, a, d.plusDays(4), d.plusDays(6), true);   // adjacent: merged into one run
        calendar.setRoomStop(HOTEL, a, d, d.plusDays(6), true);
        int stops = count("room_stop_sales", a);
        calendar.setRoomStop(HOTEL, a, d, d.plusDays(6), false);
        assertTrue(count("room_stop_sales", a) <= stops);
        assertMatchesProjection();
    }

    private int count(String table, String room) {
        return jdbc.queryForObject("select count(*) from " + table + " where hotel_id = ? and room_code = ?", Integer.class,
                HOTEL, room);
    }

    private void assertMatchesProjection() {
        HotelSnapshot s = HotelProjector.project(contracts.load(HOTEL), spec.firstDay(), spec.days());
        var view = calendar.view(HOTEL, first, last);
        assertEquals(rooms, view.roomCodes());
        for (int day = 0; day < spec.days(); day++) {
            assertEquals(s.stopSales(day), view.hotelStop()[day], "hotel stop, day " + day);
            for (int r = 0; r < rooms.size(); r++) {
                String at = rooms.get(r) + ", day " + day;
                assertEquals(s.allotment(r, day), view.allotment()[r][day], "allotment " + at);
                assertEquals(s.inventoryMode(r, day), view.mode()[r][day], "mode " + at);
                assertEquals(s.roomStopSales(r, day), view.roomStop()[r][day], "room stop " + at);
            }
        }
    }
}
