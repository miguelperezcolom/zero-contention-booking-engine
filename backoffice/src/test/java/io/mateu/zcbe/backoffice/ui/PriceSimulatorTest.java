package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.data.MatrixGrid;
import io.mateu.uidl.data.MatrixRow;
import io.mateu.uidl.data.MatrixSection;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Night;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Option;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Result;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.RoomPart;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** What the simulator screen shows for an answer (the browser review of 2026-12-05). */
class PriceSimulatorTest {

    static final LocalDate D = LocalDate.of(2027, 1, 31);

    static Option answer(String room, String board, long net, long tax) {
        return new Option("NRF", room, board, true, "", room, board, net, 0, net, tax, 0, net + tax, 0, false, false, 0, true);
    }

    static Result single() {
        Option a = answer("DBL", "SA", 53_340, 2_100);
        return new Result(a, List.of(a), List.of(new Night(D, 6_900, 0, 720, 0, 0, 7_620)), 0, 0, List.of(),
                List.of("free cancellation"), null);
    }

    static Result mixed() {
        Option a = answer("DBL", "SA", 139_160, 4_200);
        return new Result(a, List.of(), List.of(), 0, 0, List.of(
                new RoomPart("2 adults", "DBL", "DBL", "SA", 48_300, List.of(new Night(D, 6_900, 0, 0, 0, 0, 6_900)), 0, 0),
                new RoomPart("2 adults + ages 5, 9", "FAM", "FAM", "SA", 90_860,
                        List.of(new Night(D, 11_000, 0, 1_980, 0, 0, 12_980)), 0, 0)),
                List.of("free cancellation"), null);
    }

    static PriceSimulator screen(Result r) {
        PriceSimulator s = new PriceSimulator();
        s.result = r;
        return s;
    }

    @Test
    void theHeaderShowsEveryRoomOfAMixedAnswer() {
        assertEquals("DBL SA", PriceSimulator.roomAndBoard(single()));
        assertEquals("DBL SA + FAM SA", PriceSimulator.roomAndBoard(mixed()));
    }

    @Test
    void oneGroupIsNotAGroup() {
        for (Result r : List.of(single(), mixed())) {
            MatrixGrid options = (MatrixGrid) screen(r).optionGrid();
            assertEquals(1, options.sections().size());
            assertTrue(options.sections().get(0).title().isEmpty(), "rows at the top level, nothing to expand");
        }
        MatrixGrid nights = (MatrixGrid) screen(single()).nightGrid();
        assertEquals(1, nights.sections().size());
        assertTrue(nights.sections().get(0).title().isEmpty());
    }

    @Test
    void aMixedAnswerIsShownRoomByRoomAndSaysWhyThereIsNoOptionList() {
        MatrixGrid options = (MatrixGrid) screen(mixed()).optionGrid();
        List<MatrixRow> rows = options.sections().get(0).rows();
        assertEquals("483.00", rows.get(0).cells().get(3).value());
        assertEquals("908.60", rows.get(1).cells().get(3).value());
        assertEquals("1,391.60", rows.get(2).cells().get(3).value(), "the booking's net");
        assertEquals("42.00", rows.get(2).cells().get(5).value());
        assertEquals("1,433.60", rows.get(2).cells().get(6).value());
        assertEquals(3, rows.size(), "the rooms and the booking");
        assertTrue(rows.get(1).cells().get(7).value().contains("2 adults + ages 5, 9"));

        MatrixGrid nights = (MatrixGrid) screen(mixed()).nightGrid();
        assertEquals(2, nights.sections().size(), "one group per room");
        MatrixSection family = nights.sections().get(1);
        assertEquals("Room 2 · FAM SA", family.title());
        assertFalse(family.collapsed());
        assertEquals("129.80", family.rows().get(0).cells().get(5).value());
    }
}
