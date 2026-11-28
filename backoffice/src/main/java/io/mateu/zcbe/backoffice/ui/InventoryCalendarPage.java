package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.Action;
import io.mateu.uidl.annotations.Button;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.Section;
import io.mateu.uidl.annotations.Toolbar;
import io.mateu.uidl.data.ButtonStyle;
import io.mateu.uidl.data.MatrixCell;
import io.mateu.uidl.data.MatrixColumn;
import io.mateu.uidl.data.MatrixGrid;
import io.mateu.uidl.data.MatrixRow;
import io.mateu.uidl.data.MatrixSection;
import io.mateu.uidl.data.Message;
import io.mateu.uidl.data.Option;
import io.mateu.uidl.fluent.Component;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.OptionsSupplier;
import io.mateu.uidl.interfaces.PostHydrationHandler;
import io.mateu.uidl.interfaces.TitleSupplier;
import io.mateu.zcbe.backoffice.inventory.InventoryCalendar;
import io.mateu.zcbe.backoffice.persistence.HotelStores.HotelRepository;
import io.mateu.zcbe.core.InventoryMode;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Inventory calendar of one hotel (route {@code /inventory/:id}): a month of days by room type, with
 * the allotment edited in place, the inventory mode and the stop sales toggled from their cells, and
 * a form to change a whole date range at once. Every change goes straight to the write model.
 */
@Service
@Scope("prototype")
public class InventoryCalendarPage implements PostHydrationHandler, TitleSupplier, OptionsSupplier {

    private static final Locale ES = Locale.forLanguageTag("es");
    private static final String NO_CHANGE = "-";

    final InventoryCalendar calendar;
    final HotelRepository hotels;

    @Hidden
    String id;

    @Hidden
    boolean loaded;

    @Hidden
    String hotelName;

    /** Month shown, {@code yyyy-MM}. */
    @Hidden
    String month;

    @Section("Calendario")
    @Label("")
    Callable<Component> grid = this::grid;

    @Section("Cambio por rango")
    @Label("Habitación")
    String bulkRoom = "*";

    @Label("Desde")
    LocalDate bulkFrom;

    @Label("Hasta (incluido)")
    LocalDate bulkTo;

    @Label("Nuevo cupo")
    Integer bulkUnits;

    @Label("Modo de venta")
    String bulkMode = NO_CHANGE;

    @Label("Paro de ventas")
    String bulkStop = NO_CHANGE;

    public InventoryCalendarPage(InventoryCalendar calendar, HotelRepository hotels) {
        this.calendar = calendar;
        this.hotels = hotels;
    }

    @Override
    public void onHydrated(HttpRequest httpRequest) {
        if (loaded || id == null) {
            return;
        }
        long hotelId = Long.parseLong(id);
        hotelName = hotels.findById(hotelId).map(h -> h.getName()).orElse("Hotel " + id);
        month = initialMonth(hotelId).toString();
        bulkFrom = YearMonth.parse(month).atDay(1);
        bulkTo = YearMonth.parse(month).atEndOfMonth();
        loaded = true;
    }

    @Override
    public String title() {
        return "Inventario · " + (hotelName == null ? "hotel " + id : hotelName);
    }

    // ================================================================ toolbar

    @Toolbar(order = 1)
    @Label("‹ Mes anterior")
    public Object previousMonth() {
        month = month().minusMonths(1).toString();
        return this;
    }

    @Toolbar(order = 2)
    @Label("Mes siguiente ›")
    public Object nextMonth() {
        month = month().plusMonths(1).toString();
        return this;
    }

    @Toolbar(order = 3)
    @Label("Contrato")
    public URI contract() {
        return URI.create("/contracts/" + id);
    }

    // ================================================================ grid

    Component grid() {
        YearMonth ym = month();
        var view = calendar.view(hotelId(), ym.atDay(1), ym.atEndOfMonth());
        String group = ym.getMonth().getDisplayName(TextStyle.FULL_STANDALONE, ES) + " " + ym.getYear();
        List<MatrixColumn> columns = new ArrayList<>();
        for (int d = 0; d < view.days(); d++) {
            LocalDate day = ym.atDay(d + 1);
            boolean weekend = day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY;
            String label = day.getDayOfWeek().getDisplayName(TextStyle.SHORT, ES).substring(0, 2) + " " + day.getDayOfMonth();
            columns.add(new MatrixColumn(day.toString(), label, group, weekend ? "neutral" : null));
        }
        List<MatrixSection> sections = new ArrayList<>();
        List<MatrixCell> hotelStop = new ArrayList<>();
        for (int d = 0; d < view.days(); d++) {
            hotelStop.add(stopCell(view.hotelStop()[d]));
        }
        sections.add(new MatrixSection("hotel", "Hotel", false,
                List.of(new MatrixRow("hotelstop", "Paro de hotel", hotelStop, false, false))));
        for (int r = 0; r < view.roomCodes().size(); r++) {
            String code = view.roomCodes().get(r);
            List<MatrixCell> units = new ArrayList<>();
            List<MatrixCell> modes = new ArrayList<>();
            List<MatrixCell> stops = new ArrayList<>();
            for (int d = 0; d < view.days(); d++) {
                InventoryMode mode = view.mode()[r][d];
                boolean stopped = view.roomStop()[r][d] || view.hotelStop()[d];
                int u = view.allotment()[r][d];
                String tone = stopped ? "danger" : mode == InventoryMode.ALLOTMENT && u == 0 ? "warning" : null;
                units.add(new MatrixCell(String.valueOf(u), tone, false));
                modes.add(new MatrixCell(modeLabel(mode), modeTone(mode), true));
                stops.add(stopCell(view.roomStop()[r][d]));
            }
            sections.add(new MatrixSection("room:" + code, code + " · " + view.roomNames().get(r), false, List.of(
                    new MatrixRow("allot:" + code, "Cupo", units, true, true),
                    new MatrixRow("mode:" + code, "Modo", modes, false, false),
                    new MatrixRow("stop:" + code, "Paro", stops, false, false))));
        }
        sections.add(bookingsSection(view, ym));
        return MatrixGrid.builder()
                .id("inventory")
                .rowHeaderLabel("Habitación")
                .columns(columns)
                .sections(sections)
                .editActionId("cellEdited")
                .cellActionId("cellClicked")
                .build();
    }

    /** Phase 5: units sold and held by (TEST) bookings per room and day; available = allotment − sold − held. */
    private MatrixSection bookingsSection(InventoryCalendar.View view, YearMonth ym) {
        int[][][] used = calendar.usage(hotelId(), ym.atDay(1), ym.atEndOfMonth());
        List<MatrixRow> rows = new ArrayList<>();
        for (int r = 0; r < view.roomCodes().size(); r++) {
            String code = view.roomCodes().get(r);
            List<MatrixCell> sold = new ArrayList<>();
            List<MatrixCell> held = new ArrayList<>();
            List<MatrixCell> free = new ArrayList<>();
            for (int d = 0; d < view.days(); d++) {
                int s = used[0][r][d];
                int h = used[1][r][d];
                int left = view.allotment()[r][d] - s - h;
                sold.add(new MatrixCell(s == 0 ? "·" : String.valueOf(s), s == 0 ? null : "info", false));
                held.add(new MatrixCell(h == 0 ? "·" : String.valueOf(h), h == 0 ? null : "warning", false));
                free.add(new MatrixCell(view.mode()[r][d] == InventoryMode.ALLOTMENT ? String.valueOf(Math.max(0, left)) : "∞",
                        view.mode()[r][d] == InventoryMode.ALLOTMENT && left <= 0 ? "danger" : null, false));
            }
            rows.add(new MatrixRow("sold:" + code, code + " sold", sold, false, false));
            rows.add(new MatrixRow("held:" + code, code + " held (15 min holds)", held, false, false));
            rows.add(new MatrixRow("free:" + code, code + " available", free, false, false));
        }
        return new MatrixSection("bookings", "TEST bookings: sold / held / available", false, rows);
    }

    /** An allotment cell was typed: the room's units for that day. */
    @Action
    public Object cellEdited(HttpRequest httpRequest) {
        Map<String, Object> p = httpRequest.runActionRq().parameters();
        String row = String.valueOf(p.get("_rowId"));
        LocalDate day = LocalDate.parse(String.valueOf(p.get("_columnId")));
        if (!row.startsWith("allot:")) {
            return List.of(this, Message.warning("Esta fila no se edita escribiendo"));
        }
        String room = row.substring("allot:".length());
        int units;
        try {
            units = Integer.parseInt(String.valueOf(p.get("_value")).trim());
        } catch (NumberFormatException e) {
            return List.of(this, Message.error("El cupo debe ser un número entero"));
        }
        try {
            calendar.setAllotment(hotelId(), room, day, day, units);
        } catch (IllegalArgumentException e) {
            return List.of(this, Message.error(e.getMessage()));
        }
        return List.of(this, Message.success("Cupo de " + room + " el " + day + ": " + units));
    }

    /** A mode or stop cell was clicked: cycle the mode, toggle the stop. */
    @Action
    public Object cellClicked(HttpRequest httpRequest) {
        Map<String, Object> p = httpRequest.runActionRq().parameters();
        String row = String.valueOf(p.get("_rowId"));
        LocalDate day = LocalDate.parse(String.valueOf(p.get("_columnId")));
        long hotelId = hotelId();
        var view = calendar.view(hotelId, day, day);
        if (row.equals("hotelstop")) {
            boolean stop = !view.hotelStop()[0];
            calendar.setHotelStop(hotelId, day, day, stop);
            return List.of(this, Message.success((stop ? "Hotel parado" : "Hotel abierto") + " el " + day));
        }
        if (row.startsWith("mode:")) {
            String room = row.substring("mode:".length());
            InventoryMode current = view.mode()[view.room(room)][0];
            InventoryMode next = InventoryMode.values()[(current.ordinal() + 1) % InventoryMode.values().length];
            calendar.setMode(hotelId, room, day, day, next);
            return List.of(this, Message.success(room + " el " + day + ": " + modeName(next)));
        }
        if (row.startsWith("stop:")) {
            String room = row.substring("stop:".length());
            boolean stop = !view.roomStop()[view.room(room)][0];
            calendar.setRoomStop(hotelId, room, day, day, stop);
            return List.of(this, Message.success(room + (stop ? " parada" : " abierta") + " el " + day));
        }
        return this;
    }

    // ================================================================ range form

    @Button
    @Label("Aplicar al rango")
    public Object applyRange() {
        if (bulkFrom == null || bulkTo == null || bulkTo.isBefore(bulkFrom)) {
            return List.of(this, Message.error("Indica un rango de fechas válido"));
        }
        boolean units = bulkUnits != null;
        boolean mode = bulkMode != null && !NO_CHANGE.equals(bulkMode);
        boolean stop = bulkStop != null && !NO_CHANGE.equals(bulkStop);
        if (!units && !mode && !stop) {
            return List.of(this, Message.warning("No hay nada que cambiar: indica cupo, modo o paro"));
        }
        long hotelId = hotelId();
        String room = bulkRoom == null || bulkRoom.isBlank() ? "*" : bulkRoom;
        try {
            if (units) {
                calendar.setAllotment(hotelId, room, bulkFrom, bulkTo, bulkUnits);
            }
            if (mode) {
                calendar.setMode(hotelId, room, bulkFrom, bulkTo, InventoryMode.valueOf(bulkMode));
            }
            if (stop) {
                switch (bulkStop) {
                    case "STOP" -> calendar.setRoomStop(hotelId, room, bulkFrom, bulkTo, true);
                    case "OPEN" -> calendar.setRoomStop(hotelId, room, bulkFrom, bulkTo, false);
                    case "HOTEL_STOP" -> calendar.setHotelStop(hotelId, bulkFrom, bulkTo, true);
                    case "HOTEL_OPEN" -> calendar.setHotelStop(hotelId, bulkFrom, bulkTo, false);
                    default -> throw new IllegalArgumentException("paro desconocido: " + bulkStop);
                }
            }
        } catch (IllegalArgumentException e) {
            return List.of(this, Message.error(e.getMessage()));
        }
        month = YearMonth.from(bulkFrom).toString();
        String who = stop && bulkStop.startsWith("HOTEL") && !units && !mode ? "el hotel"
                : "*".equals(room) ? "todas las habitaciones" : room;
        return List.of(this, Message.success("Aplicado a " + who + " del " + bulkFrom + " al " + bulkTo));
    }

    @Override
    public boolean supports(Class<?> fieldType, String fieldName, Class<?> formType) {
        return "bulkRoom".equals(fieldName) || "bulkMode".equals(fieldName) || "bulkStop".equals(fieldName);
    }

    @Override
    public List<Option> options(String fieldName, HttpRequest httpRequest) {
        return switch (fieldName) {
            case "bulkRoom" -> {
                List<Option> rooms = new ArrayList<>(List.of(new Option("*", "Todas las habitaciones")));
                if (id != null) {
                    calendar.rooms(hotelId()).forEach(r -> rooms.add(new Option(r.code(), r.code() + " · " + r.name())));
                }
                yield rooms;
            }
            case "bulkMode" -> List.of(new Option(NO_CHANGE, "Sin cambios"),
                    new Option(InventoryMode.ALLOTMENT.name(), modeName(InventoryMode.ALLOTMENT)),
                    new Option(InventoryMode.FREE_SALE.name(), modeName(InventoryMode.FREE_SALE)),
                    new Option(InventoryMode.ON_REQUEST.name(), modeName(InventoryMode.ON_REQUEST)));
            case "bulkStop" -> List.of(new Option(NO_CHANGE, "Sin cambios"),
                    new Option("STOP", "Parar la habitación"),
                    new Option("OPEN", "Abrir la habitación"),
                    new Option("HOTEL_STOP", "Parar el hotel"),
                    new Option("HOTEL_OPEN", "Abrir el hotel"));
            default -> List.of();
        };
    }

    // ================================================================ helpers

    private long hotelId() {
        return Long.parseLong(id);
    }

    private YearMonth month() {
        return month == null ? YearMonth.now() : YearMonth.parse(month);
    }

    /** This month, or the first month with allotment if the contract starts later. */
    private YearMonth initialMonth(long hotelId) {
        YearMonth now = YearMonth.now();
        LocalDate first = calendar.firstAllotmentDay(hotelId);
        return first != null && YearMonth.from(first).isAfter(now) ? YearMonth.from(first) : now;
    }

    private static MatrixCell stopCell(boolean stopped) {
        return new MatrixCell(stopped ? "PARO" : "–", stopped ? "danger" : null, true);
    }

    private static String modeLabel(InventoryMode mode) {
        return switch (mode) {
            case ALLOTMENT -> "Cupo";
            case FREE_SALE -> "FS";
            case ON_REQUEST -> "BP";
        };
    }

    private static String modeTone(InventoryMode mode) {
        return switch (mode) {
            case ALLOTMENT -> null;
            case FREE_SALE -> "success";
            case ON_REQUEST -> "info";
        };
    }

    private static String modeName(InventoryMode mode) {
        return switch (mode) {
            case ALLOTMENT -> "Cupo";
            case FREE_SALE -> "Free sale";
            case ON_REQUEST -> "Bajo petición";
        };
    }
}
