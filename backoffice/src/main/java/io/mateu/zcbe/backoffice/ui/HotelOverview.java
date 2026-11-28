package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.StyleConstants;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.KPI;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.ReadOnly;
import io.mateu.uidl.annotations.Section;
import io.mateu.uidl.annotations.Style;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.Toolbar;
import io.mateu.uidl.data.MatrixCell;
import io.mateu.uidl.data.MatrixColumn;
import io.mateu.uidl.data.MatrixGrid;
import io.mateu.uidl.data.MatrixRow;
import io.mateu.uidl.data.MatrixSection;
import io.mateu.uidl.data.UICommand;
import io.mateu.uidl.di.MateuBeanProvider;
import io.mateu.uidl.fluent.Component;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.PostHydrationHandler;
import org.springframework.context.annotation.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * The hotel's page (route {@code /contracts/:id}): what the hotel is, how its contract stands, and
 * the way into the task screens — each tariff opens the tariff editor, the inventory opens the
 * calendar. Replaces a page of tabs of CRUDs: the raw period tables stay in the menu for experts.
 */
@Service
@Scope("prototype")
@Style(StyleConstants.CONTAINER)
@Title("Ficha del hotel")
public class HotelOverview implements PostHydrationHandler {

    @Hidden
    String id;

    @Hidden
    boolean loaded;

    @Section("Hotel")
    @ReadOnly
    @Label("Hotel")
    String name;

    @ReadOnly
    @Label("Destino")
    String destination;

    @ReadOnly
    @Label("Categoría")
    String stars;

    @ReadOnly
    @Label("Moneda")
    String currency;

    @ReadOnly
    @Label("Tasa turística")
    String touristTax;

    @ReadOnly
    @Label("Versión del contrato publicada")
    long contractVersion;

    @Section("Contrato")
    @KPI
    @Label("Habitaciones")
    int rooms;

    @KPI
    @Label("Tarifas")
    int tariffs;

    @KPI
    @Label("Ofertas")
    int offers;

    @KPI
    @Label("Borradores pendientes")
    int drafts;

    @KPI
    @Label("Días de paro de hotel")
    int stopDays;

    /** One row per tariff: code, name, mode, commercial model, seasons, price from, status. */
    @Hidden
    List<Map<String, String>> tariffRows = new ArrayList<>();

    @Hidden
    List<Map<String, String>> roomRows = new ArrayList<>();

    @Hidden
    List<Map<String, String>> offerRows = new ArrayList<>();

    @Section("Tarifas (pulsa una para editarla)")
    @Label("")
    Callable<Component> tariffGrid = this::tariffGrid;

    @Section("Habitaciones")
    @Label("")
    Callable<Component> roomGrid = this::roomGrid;

    @Section("Ofertas")
    @Label("")
    Callable<Component> offerGrid = this::offerGrid;

    @Override
    public void onHydrated(HttpRequest httpRequest) {
        if (loaded || id == null) {
            return;
        }
        JdbcTemplate jdbc = MateuBeanProvider.getBean(JdbcTemplate.class);
        long hotel = Long.parseLong(id);
        Map<String, Object> h = jdbc.queryForMap("select h.name, h.stars, h.currency, h.tax_cents, h.tax_min_age,"
                + " h.tax_max_nights, h.contract_version, d.name as destination from hotel h"
                + " join destination d on d.id = h.destination_id where h.id = ?", hotel);
        name = (String) h.get("name");
        destination = (String) h.get("destination");
        stars = "★".repeat(((Number) h.get("stars")).intValue());
        currency = (String) h.get("currency");
        int tax = ((Number) h.get("tax_cents")).intValue();
        touristTax = tax == 0 ? "sin tasa" : TariffEditor.euros(tax) + " " + currency + " por persona y noche, desde "
                + h.get("tax_min_age") + " años, máximo " + h.get("tax_max_nights") + " noches";
        contractVersion = ((Number) h.get("contract_version")).longValue();

        jdbc.query("select code, name, max_adults, max_children, included_adults from room_type where hotel_id = ? order by idx",
                rs -> {
                    roomRows.add(Map.of("id", rs.getString(1), "name", rs.getString(2),
                            "capacity", rs.getInt(3) + " adultos, " + rs.getInt(4) + " niños",
                            "included", String.valueOf(rs.getInt(5))));
                }, hotel);
        jdbc.query("select r.id, r.code, r.name, r.pricing_mode, r.commercial, r.channels,"
                + " (select count(distinct (date_from, date_to)) from price_period p where p.hotel_id = r.hotel_id and p.plan_code = r.code),"
                + " (select min(cast(split_part(slots, ',', 1) as int)) from price_period p where p.hotel_id = r.hotel_id and p.plan_code = r.code),"
                + " (select count(*) from tariff_draft t where t.rate_plan_id = r.id)"
                + " from rate_plan r where r.hotel_id = ? order by r.idx", rs -> {
            int from = rs.getInt(8);
            tariffRows.add(Map.of("id", rs.getString(1), "code", rs.getString(2), "name", rs.getString(3),
                    "mode", mode(rs.getString(4)), "commercial", rs.getString(5).equals("NET") ? "neta" : "comisionable",
                    "channels", rs.getString(6), "seasons", String.valueOf(rs.getInt(7)),
                    "from", from > 0 ? TariffEditor.euros(from) : "—", "status", rs.getInt(9) > 0 ? "borrador pendiente" : "publicada"));
        }, hotel);
        jdbc.query("select type, effect, offer_value, plans, book_from, book_to, travel_from, travel_to from offer"
                + " where hotel_id = ? order by priority, id", rs -> {
            offerRows.add(Map.of("type", rs.getString(1), "effect", rs.getString(2) + " " + rs.getInt(3),
                    "plans", rs.getString(4), "booking", range(rs.getObject(5), rs.getObject(6)),
                    "travel", range(rs.getObject(7), rs.getObject(8))));
        }, hotel);

        rooms = roomRows.size();
        tariffs = tariffRows.size();
        offers = offerRows.size();
        drafts = (int) tariffRows.stream().filter(r -> r.get("status").startsWith("borrador")).count();
        Integer days = jdbc.queryForObject("select coalesce(sum(date_to - date_from + 1), 0) from stop_sales where hotel_id = ?",
                Integer.class, hotel);
        stopDays = days == null ? 0 : days;
        loaded = true;
    }

    // ------------------------------------------------------------------ actions

    @Toolbar(order = 1)
    @Label("Calendario de inventario")
    public Object inventory(HttpRequest httpRequest) {
        return UICommand.navigateTo("/inventory/" + id);
    }

    /** A tariff row was clicked: open its editor. */
    public Object openTariff(HttpRequest httpRequest) {
        return UICommand.navigateTo("/tariffs/" + httpRequest.runActionRq().parameters().get("_rowId"));
    }

    // ------------------------------------------------------------------ grids

    Component tariffGrid() {
        List<MatrixColumn> columns = List.of(new MatrixColumn("name", "Nombre"), new MatrixColumn("mode", "Precio"),
                new MatrixColumn("commercial", "Modelo"), new MatrixColumn("channels", "Canales"),
                new MatrixColumn("seasons", "Temporadas"), new MatrixColumn("from", "Desde (" + currency + ")"), new MatrixColumn("status", "Estado"));
        List<MatrixRow> rows = new ArrayList<>();
        for (Map<String, String> t : tariffRows) {
            boolean draft = t.get("status").startsWith("borrador");
            rows.add(new MatrixRow(t.get("id"), t.get("code"), List.of(
                    new MatrixCell(t.get("name"), null, true), MatrixCell.of(t.get("mode")), MatrixCell.of(t.get("commercial")),
                    MatrixCell.of(t.get("channels")), MatrixCell.of(t.get("seasons")), MatrixCell.of(t.get("from")),
                    new MatrixCell(t.get("status"), draft ? "warning" : "success", false)), false, false));
        }
        return MatrixGrid.builder().id("tariffs").rowHeaderLabel("Tarifa").columns(columns)
                .sections(List.of(new MatrixSection("all", "Tarifas", false, rows)))
                .cellActionId("openTariff").build();
    }

    Component roomGrid() {
        List<MatrixColumn> columns = List.of(new MatrixColumn("name", "Nombre"), new MatrixColumn("capacity", "Capacidad"),
                new MatrixColumn("included", "Adultos incluidos"));
        List<MatrixRow> rows = new ArrayList<>();
        for (Map<String, String> r : roomRows) {
            rows.add(new MatrixRow(r.get("id"), r.get("id"), List.of(MatrixCell.of(r.get("name")),
                    MatrixCell.of(r.get("capacity")), MatrixCell.of(r.get("included"))), false, false));
        }
        return MatrixGrid.builder().id("rooms").rowHeaderLabel("Código").columns(columns)
                .sections(List.of(new MatrixSection("all", "Habitaciones", false, rows))).build();
    }

    Component offerGrid() {
        List<MatrixColumn> columns = List.of(new MatrixColumn("effect", "Efecto"), new MatrixColumn("plans", "Tarifas"),
                new MatrixColumn("booking", "Reserva"), new MatrixColumn("travel", "Estancia"));
        List<MatrixRow> rows = new ArrayList<>();
        int i = 0;
        for (Map<String, String> o : offerRows) {
            rows.add(new MatrixRow("o" + (i++), o.get("type"), List.of(MatrixCell.of(o.get("effect")),
                    MatrixCell.of(o.get("plans")), MatrixCell.of(o.get("booking")), MatrixCell.of(o.get("travel"))), false, false));
        }
        return MatrixGrid.builder().id("offers").rowHeaderLabel("Tipo").columns(columns)
                .sections(List.of(new MatrixSection("all", "Ofertas", false, rows))).build();
    }

    private static String mode(String mode) {
        switch (mode) {
            case "PER_ROOM":
                return "por habitación";
            case "PER_PERSON":
                return "por persona";
            default:
                return "tabla por ocupación";
        }
    }

    private static String range(Object from, Object to) {
        return (from == null ? "…" : from.toString()) + " – " + (to == null ? "…" : to.toString());
    }
}
