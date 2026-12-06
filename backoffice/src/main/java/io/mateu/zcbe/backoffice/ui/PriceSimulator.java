package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.StyleConstants;
import io.mateu.uidl.annotations.Button;
import io.mateu.uidl.annotations.Help;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.KPI;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.ReadOnly;
import io.mateu.uidl.annotations.Section;
import io.mateu.uidl.annotations.Style;
import io.mateu.uidl.annotations.Toolbar;
import io.mateu.uidl.data.MatrixCell;
import io.mateu.uidl.data.MatrixColumn;
import io.mateu.uidl.data.MatrixGrid;
import io.mateu.uidl.data.MatrixRow;
import io.mateu.uidl.data.MatrixSection;
import io.mateu.uidl.data.Message;
import io.mateu.uidl.data.UICommand;
import io.mateu.uidl.di.MateuBeanProvider;
import io.mateu.uidl.fluent.Component;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.PostHydrationHandler;
import io.mateu.uidl.interfaces.TitleSupplier;
import io.mateu.zcbe.backoffice.persistence.SnapshotCache;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation.Option;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;

/**
 * Price simulator of one hotel (route {@code /simulator/:id}): a request (dates, rooms and ages,
 * buyer, market, promo code, extras) and the engine's answer on the hotel's current projection —
 * the option a search would return, every other option with its price or the reason it is not
 * sold, and the night-by-night breakdown. The bench for every tariff change.
 */
@Service
@Scope("prototype")
@Style(StyleConstants.CONTAINER)
public class PriceSimulator implements PostHydrationHandler, TitleSupplier {

    @Hidden
    String id;

    @Hidden
    boolean loaded;

    @Hidden
    String hotelName;

    @Hidden
    String currency = "EUR";

    @Section("Request")
    @Label("Arrival")
    LocalDate checkIn;

    @Label("Nights")
    int nights = 7;

    @Label("Booked on")
    LocalDate bookingDay = LocalDate.now();

    @Label("Rooms")
    @Help("One room per ';': adults, then '+' and the children's ages. E.g. 2; 2+5,9; 1")
    String rooms = "2";

    @Label("Channel")
    int channel;

    @Label("Market")
    int market;

    @Label("Client")
    @Help("0 = any client")
    int client;

    @Label("Client group")
    int clientGroup;

    @Label("Agent type")
    int agentType;

    @Label("Sale scope")
    int saleScope;

    @Label("Promo code")
    @Help("0 = none")
    int promo;

    @Label("Loyalty tier")
    @Help("0 = not a member")
    int loyalty;

    @Label("Extras")
    @Help("Extra code and quantity, e.g. 3:1, 5:2")
    String extras = "";

    @Section("Answer")
    @KPI
    @Label("Total")
    String total = "—";

    @KPI
    @Label("Tariff")
    String answerPlan = "—";

    @KPI
    @Label("Room and board")
    String answerRoom = "—";

    @KPI
    @Label("Available options")
    String availableCount = "—";

    @ReadOnly
    @Label("Amounts")
    String amounts = "";

    @ReadOnly
    @Label("Penalties")
    String penalties = "";

    @Hidden
    transient PriceSimulation.Result result;

    @Section("Every option")
    @Label("")
    Callable<Component> optionGrid = this::optionGrid;

    @Section("Night by night (the answer)")
    @Label("")
    Callable<Component> nightGrid = this::nightGrid;

    @Override
    public void onHydrated(HttpRequest httpRequest) {
        if (loaded || id == null) {
            return;
        }
        SnapshotCache cache = MateuBeanProvider.getBean(SnapshotCache.class);
        SnapshotCache.Base base = cache.get(Long.parseLong(id));
        hotelName = base.hotelName();
        currency = base.snapshot().currency();
        if (checkIn == null) {
            LocalDate first = LocalDate.ofEpochDay(cache.firstDay());
            checkIn = first.isAfter(LocalDate.now()) ? first.plusDays(30) : LocalDate.now().plusDays(30);
        }
        loaded = true;
    }

    @Override
    public String title() {
        return "Price simulator · " + (hotelName == null ? "hotel " + id : hotelName);
    }

    // ------------------------------------------------------------------ actions

    @Button
    @Label("Simulate")
    public Object simulate() {
        SnapshotCache.Base base = MateuBeanProvider.getBean(SnapshotCache.class).get(Long.parseLong(id));
        try {
            result = PriceSimulation.simulate(base.snapshot(), base.planCodes(), base.roomCodes(),
                    new PriceSimulation.Input(checkIn, nights, bookingDay, rooms, channel, market, client, clientGroup,
                            agentType, saleScope, promo, loyalty, extras));
        } catch (RuntimeException e) {
            result = null;
            return List.of(this, Message.error(e.getMessage() == null ? e.toString() : e.getMessage()));
        }
        Option c = result.cheapest();
        long available = result.options().stream().filter(Option::available).count();
        availableCount = String.valueOf(available);
        penalties = String.join(" · ", result.penalties());
        if (c == null) {
            total = "not available";
            answerPlan = answerRoom = "—";
            amounts = result.hotelReason() == null || result.hotelReason().isEmpty() ? "" : "Hotel: " + result.hotelReason();
            return List.of(this, Message.warning("No option for this request"
                    + (amounts.isEmpty() ? "" : " (" + result.hotelReason() + ")")));
        }
        total = PriceSimulation.money(c.totalCents()) + " " + currency;
        answerPlan = c.plan();
        answerRoom = sold(c);
        amounts = "net " + PriceSimulation.money(c.netCents()) + " + markup " + PriceSimulation.money(c.markupCents())
                + " = selling " + PriceSimulation.money(c.sellingCents()) + "; taxes " + PriceSimulation.money(c.taxCents())
                + (c.vatCents() > 0 ? " (VAT " + PriceSimulation.money(c.vatCents()) + ")" : "")
                + (c.offers() > 0 ? "; " + c.offers() + (c.offers() == 1 ? " offer" : " offers") + " applied" : "")
                + (c.points() > 0 ? "; " + c.points() + " points" : "")
                + (c.onRequest() ? "; ON REQUEST" : "")
                + (result.rooms().isEmpty() ? "" : "; rooms: " + roomsText());
        return this;
    }

    @Toolbar(order = 1)
    @Label("Back to the hotel")
    public Object back() {
        return UICommand.navigateTo("/contracts/" + id);
    }

    // ------------------------------------------------------------------ grids

    Component optionGrid() {
        List<MatrixColumn> columns = List.of(new MatrixColumn("room", "Room"), new MatrixColumn("board", "Board"),
                new MatrixColumn("sold", "Sold as"), new MatrixColumn("net", "Net"), new MatrixColumn("selling", "Selling"),
                new MatrixColumn("tax", "Taxes"), new MatrixColumn("total", "Total (" + currency + ")"),
                new MatrixColumn("notes", "Notes"));
        List<MatrixRow> rows = new ArrayList<>();
        if (result != null) {
            int i = 0;
            for (Option o : result.options()) {
                String key = "o" + (i++);
                if (!o.available()) {
                    rows.add(new MatrixRow(key, o.plan(), List.of(MatrixCell.of(o.room()), MatrixCell.of(""), MatrixCell.of(""),
                            MatrixCell.of(""), MatrixCell.of(""), MatrixCell.of(""), MatrixCell.of("—"),
                            new MatrixCell(o.reason(), "error", false)), false, false));
                    continue;
                }
                String notes = (o.cheapest() ? "the answer · " : "") + (o.offers() > 0 ? o.offers() + " offer(s) · " : "")
                        + (o.onRequest() ? "on request · " : "") + (o.refundable() ? "refundable" : "non-refundable");
                rows.add(new MatrixRow(key, o.plan(), List.of(MatrixCell.of(o.room()), MatrixCell.of(o.board()),
                        MatrixCell.of(o.soldRoom().equals(o.room()) && o.soldBoard().equals(o.board()) ? "" : sold(o)),
                        MatrixCell.of(PriceSimulation.money(o.netCents())), MatrixCell.of(PriceSimulation.money(o.sellingCents())),
                        MatrixCell.of(PriceSimulation.money(o.taxCents())),
                        new MatrixCell(PriceSimulation.money(o.totalCents()), o.cheapest() ? "success" : null, o.cheapest()),
                        MatrixCell.of(notes)), false, false));
            }
        }
        return MatrixGrid.builder().id("options").rowHeaderLabel("Tariff").columns(columns)
                .sections(List.of(new MatrixSection("all", "Options", false, rows))).build();
    }

    Component nightGrid() {
        List<MatrixColumn> columns = List.of(new MatrixColumn("base", "Room / adults"), new MatrixColumn("extra", "Extra adults"),
                new MatrixColumn("children", "Children"), new MatrixColumn("packages", "Supplements"),
                new MatrixColumn("offers", "Offers"), new MatrixColumn("total", "Night net"));
        List<MatrixRow> rows = new ArrayList<>();
        if (result != null) {
            for (PriceSimulation.Night n : result.nights()) {
                rows.add(new MatrixRow(n.date().toString(), n.date() + " " + n.date().getDayOfWeek().toString().substring(0, 3),
                        List.of(MatrixCell.of(amount(n.base())), MatrixCell.of(amount(n.extraAdults())),
                                MatrixCell.of(amount(n.children())), MatrixCell.of(amount(n.packages())),
                                MatrixCell.of(amount(n.offers())), MatrixCell.of(amount(n.total()))), false, false));
            }
            if (result.stayPackages() != 0 || result.stayOffers() != 0) {
                rows.add(new MatrixRow("stay", "Whole stay", List.of(MatrixCell.of(""), MatrixCell.of(""), MatrixCell.of(""),
                        MatrixCell.of(amount(result.stayPackages())), MatrixCell.of(amount(result.stayOffers())),
                        MatrixCell.of(amount(result.stayPackages() + result.stayOffers()))), false, false));
            }
        }
        return MatrixGrid.builder().id("nights").rowHeaderLabel("Night").columns(columns)
                .sections(List.of(new MatrixSection("all", "Nights", false, rows))).build();
    }

    private String roomsText() {
        StringBuilder s = new StringBuilder();
        for (PriceSimulation.RoomPart p : result.rooms()) {
            s.append(s.isEmpty() ? "" : " | ").append(p.guests()).append(" → ").append(p.room())
                    .append(p.room().equals(p.pricedRoom()) ? "" : " (priced as " + p.pricedRoom() + ")")
                    .append(" ").append(p.board()).append(" ").append(PriceSimulation.money(p.netCents()));
        }
        return s.toString();
    }

    private static String sold(Option o) {
        String s = o.soldRoom() + " " + o.soldBoard();
        return o.soldRoom().equals(o.room()) && o.soldBoard().equals(o.board()) ? s
                : s + " (upgrade, priced as " + o.room() + " " + o.board() + ")";
    }

    private static String amount(double cents) {
        return cents == 0 ? "" : String.format(Locale.ROOT, "%,.2f", cents / 100.0);
    }
}
