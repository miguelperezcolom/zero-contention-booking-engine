package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.StyleConstants;
import io.mateu.uidl.annotations.Button;
import io.mateu.uidl.annotations.Help;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.KPI;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.Multiline;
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
import io.mateu.zcbe.backoffice.contract.ContractV3Service;
import io.mateu.zcbe.backoffice.persistence.ContractRepository;
import io.mateu.zcbe.backoffice.simulator.PriceSimulation;
import io.mateu.zcbe.projection.ContractV3;
import org.springframework.context.annotation.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;

/**
 * The model v3 terms of a hotel's contract (route {@code /terms/:id}): who can buy each tariff,
 * contract allotments, derived tariffs, offers with their conditions and benefits, extras, money
 * and penalties — read as sentences, not as codes — and the document they are kept in, validated
 * against the engine before it is published. The price simulator is one click away.
 */
@Service
@Scope("prototype")
@Style(StyleConstants.CONTAINER)
public class ContractTerms implements PostHydrationHandler, TitleSupplier {

    @Hidden
    String id;

    @Hidden
    boolean loaded;

    @Hidden
    String hotelName;

    @Section("Contract terms (model v3)")
    @KPI
    @Label("Published version")
    long version;

    @KPI
    @Label("Offers")
    int offers;

    @KPI
    @Label("Allotment pools")
    int pools;

    @KPI
    @Label("Derived tariffs")
    int derived;

    @KPI
    @Label("Extras")
    int extras;

    @Hidden
    transient ContractV3 terms;

    @Section("Who can buy")
    @Label("")
    Callable<Component> audienceGrid = this::audienceGrid;

    @Section("Offers")
    @Label("")
    Callable<Component> offerGrid = this::offerGrid;

    @Section("Allotments, derived tariffs, extras, money and penalties")
    @Label("")
    Callable<Component> otherGrid = this::otherGrid;

    @Section("Document (expert)")
    @Multiline
    @Label("Terms")
    @Help("Every v3 term of the contract. Validate checks it against the engine; Publish makes it the new contract version.")
    String document;

    @Override
    public void onHydrated(HttpRequest httpRequest) {
        if (loaded || id == null) {
            return;
        }
        reload();
        loaded = true;
    }

    private void reload() {
        long hotel = Long.parseLong(id);
        JdbcTemplate jdbc = MateuBeanProvider.getBean(JdbcTemplate.class);
        hotelName = jdbc.queryForObject("select name from hotel where id = ?", String.class, hotel);
        version = jdbc.queryForObject("select contract_version from hotel where id = ?", Long.class, hotel);
        terms = MateuBeanProvider.getBean(ContractV3Service.class).load(hotel);
        document = ContractRepository.toJson(terms);
        counts();
    }

    private void counts() {
        offers = terms.offers().size();
        pools = terms.pools().size();
        derived = terms.derivedPlans().size();
        extras = terms.extras().size();
    }

    @Override
    public String title() {
        return "Contract terms · " + (hotelName == null ? "hotel " + id : hotelName);
    }

    // ------------------------------------------------------------------ actions

    @Button
    @Label("Validate")
    public Object validate() {
        ContractV3Service.Report r = MateuBeanProvider.getBean(ContractV3Service.class).validate(Long.parseLong(id), document);
        if (!r.ok()) {
            return List.of(this, Message.error(String.join(" ", r.errors())));
        }
        terms = ContractRepository.fromJson(document);
        counts();
        return List.of(this, Message.success("The engine accepts it: " + r.summary() + " (snapshot "
                + r.snapshotBytes() / 1024 + " KiB). Nothing published yet."));
    }

    @Button
    @Label("Publish")
    public Object publish() {
        ContractV3Service.Report r = MateuBeanProvider.getBean(ContractV3Service.class).publish(Long.parseLong(id), document);
        if (!r.ok()) {
            return List.of(this, Message.error(String.join(" ", r.errors())));
        }
        reload();
        return List.of(this, Message.success("Published as contract version " + r.version() + ": " + r.summary()
                + ". The search nodes get it now."));
    }

    @Toolbar(order = 1)
    @Label("Price simulator")
    public Object simulator(HttpRequest httpRequest) {
        return UICommand.navigateTo("/simulator/" + id);
    }

    @Toolbar(order = 2)
    @Label("Back to the hotel")
    public Object back(HttpRequest httpRequest) {
        return UICommand.navigateTo("/contracts/" + id);
    }

    // ------------------------------------------------------------------ grids, in words

    Component audienceGrid() {
        List<MatrixRow> rows = new ArrayList<>();
        int i = 0;
        for (ContractV3.PlanAudience a : terms == null ? List.<ContractV3.PlanAudience>of() : terms.audiences()) {
            rows.add(row("a" + i++, a.plan(), who(a.client(), a.clientGroup(), a.agentTypes(), a.saleScopes()),
                    list(a.markets(), "every market", "markets "),
                    (a.sellFrom() == null ? "always" : "from " + a.sellFrom()) + (a.sellTo() == null ? "" : " until " + a.sellTo())));
        }
        return grid("audiences", "Tariff", List.of("Buyer", "Markets", "Sold"), rows, "Every tariff is sold to anyone");
    }

    Component offerGrid() {
        List<MatrixRow> rows = new ArrayList<>();
        int i = 0;
        for (ContractV3.Offer o : terms == null ? List.<ContractV3.Offer>of() : terms.offers()) {
            List<String> when = new ArrayList<>();
            if (o.minAdvance() > 0) {
                when.add("booked " + o.minAdvance() + "+ days ahead");
            }
            if (o.minNights() > 0) {
                when.add(o.minNights() + "+ nights");
            }
            if (o.promo() != 0) {
                when.add("promo code " + o.promo());
            }
            if (o.loyaltyTiers() != null && !"*".equals(o.loyaltyTiers())) {
                when.add("loyalty tiers " + o.loyaltyTiers());
            }
            if (o.minRooms() > 0) {
                when.add(o.minRooms() + "+ rooms");
            }
            if (o.guestType() == 1) {
                when.add("with children");
            } else if (o.guestType() == 2) {
                when.add("adults only");
            }
            String buyer = who(o.client(), o.clientGroup(), o.agentTypes(), o.saleScopes());
            if (!"anyone".equals(buyer)) {
                when.add(buyer);
            }
            List<String> gives = new ArrayList<>();
            for (ContractV3.Benefit b : o.benefits()) {
                gives.add(benefit(b));
            }
            rows.add(row("o" + i++, o.code(), list(o.plans(), "every tariff", ""),
                    when.isEmpty() ? "always" : String.join(", ", when), String.join(" + ", gives),
                    o.combinable() ? "combinable" : "best of its kind"));
        }
        return grid("offers", "Offer", List.of("Tariffs", "When", "Gives", "Combination"), rows, "No v3 offers");
    }

    Component otherGrid() {
        List<MatrixRow> rows = new ArrayList<>();
        if (terms != null) {
            int i = 0;
            for (ContractV3.Pool p : terms.pools()) {
                long dist = terms.distributions().stream().filter(d -> d.pool().equals(p.code())).count();
                String plans = String.join(", ", terms.planPools().stream().filter(x -> x.pool().equals(p.code()))
                        .map(x -> x.plan() + (x.shareBp() < 10_000 ? " (" + x.shareBp() / 100 + " %)" : "")).toList());
                rows.add(row("p" + i++, "Allotment " + p.code(), dist + (dist == 1 ? " distribution" : " distributions")
                        + (p.boundToHouse() ? ", bound to the hotel's own inventory" : ""), plans.isEmpty() ? "no tariff" : "sold by " + plans));
            }
            for (ContractV3.DerivedPlan d : terms.derivedPlans()) {
                rows.add(row("d" + i++, "Tariff " + d.plan(), "= " + d.parent() + " " + op(d),
                        (d.floorCents() > 0 ? "at least " + PriceSimulation.money(d.floorCents()) + " " : "")
                                + (d.ceilingCents() > 0 ? "at most " + PriceSimulation.money(d.ceilingCents()) + " " : "")
                                + (d.inheritInventory() ? "its allotment " : "") + (d.inheritRestrictions() ? "its restrictions" : "")));
            }
            for (ContractV3.Extra e : terms.extras()) {
                rows.add(row("e" + i++, e.extraCode() == 0 ? "Supplement" : "Extra " + e.extraCode() + " " + nz(e.name()),
                        amounts(e), e.extraCode() == 0 ? "always charged" : "charged when asked for"));
            }
            for (ContractV3.PlanMoney m : terms.planMoney()) {
                rows.add(row("m" + i++, "Tariff " + m.plan(), (m.ratePpm() > 0 ? "priced in " + m.currency() + " at "
                                + m.ratePpm() / 1_000_000.0 + " " : "") + (m.vatBp() > 0 ? "VAT " + m.vatBp() / 100.0 + " % on top" : "taxes included"),
                        (m.markupMinCents() > 0 ? "markup ≥ " + PriceSimulation.money(m.markupMinCents()) + " " : "")
                                + (m.markupMaxCents() > 0 ? "markup ≤ " + PriceSimulation.money(m.markupMaxCents()) : "")));
            }
            for (ContractV3.Penalty p : terms.penalties()) {
                rows.add(row("x" + i++, "Tariff " + p.plan(), p.type().name().replace('_', ' ').toLowerCase() + ", "
                        + p.from().name().toLowerCase() + " " + p.days() + " days: " + p.basis().name().toLowerCase() + " " + p.value(),
                        list(p.paymentMethods(), "any payment", "payment methods ")));
            }
        }
        return grid("other", "Term", List.of("What", "Detail"), rows, "None");
    }

    // ------------------------------------------------------------------ helpers

    private static String who(int client, int group, String agentTypes, String scopes) {
        List<String> w = new ArrayList<>();
        if (client != 0) {
            w.add("client " + client);
        }
        if (group != 0) {
            w.add("group " + group);
        }
        if (agentTypes != null && !"*".equals(agentTypes)) {
            w.add("agent types " + agentTypes);
        }
        if (scopes != null && !"*".equals(scopes)) {
            w.add("sale scopes " + scopes);
        }
        return w.isEmpty() ? "anyone" : String.join(", ", w);
    }

    private static String benefit(ContractV3.Benefit b) {
        String what = switch (b.effect()) {
            case PERCENT -> b.value() / 100.0 + " % off";
            case FREE_NIGHTS -> "stay " + b.stayNights() + " pay " + b.payNights();
            case FIXED_PER_NIGHT -> PriceSimulation.money(b.value()) + " off per night";
            case FIXED_PER_STAY -> PriceSimulation.money(b.value()) + " off the stay";
            case ROOM_UPGRADE -> "upgrade to " + b.target();
            case BOARD_UPGRADE -> "upgrade to " + b.target() + " board";
            case POINTS -> b.value() + " points a night";
        };
        if (b.rooms() != null && !"*".equals(b.rooms())) {
            what += " (rooms " + b.rooms() + ")";
        }
        if (b.boards() != null && !"*".equals(b.boards())) {
            what += " (boards " + b.boards() + ")";
        }
        if (b.travelFrom() != null || b.travelTo() != null) {
            what += " staying " + (b.travelFrom() == null ? "…" : b.travelFrom()) + "–" + (b.travelTo() == null ? "…" : b.travelTo());
        }
        return what;
    }

    private static String op(ContractV3.DerivedPlan d) {
        return switch (d.op()) {
            case '+' -> "+ " + PriceSimulation.money(d.value());
            case '-' -> "− " + PriceSimulation.money(d.value());
            case '/' -> "÷ " + d.value() / 10_000.0;
            default -> "× " + d.value() / 10_000.0;
        };
    }

    private static String amounts(ContractV3.Extra e) {
        List<String> a = new ArrayList<>();
        Function<Integer, String> m = c -> PriceSimulation.money(c);
        if (e.perRoom() != 0) {
            a.add(m.apply(e.perRoom()) + " per room");
        }
        if (e.perAdult() != 0) {
            a.add(m.apply(e.perAdult()) + " per adult");
        }
        if (e.perChild() != 0) {
            a.add(m.apply(e.perChild()) + " per child");
        }
        if (e.perInfant() != 0) {
            a.add(m.apply(e.perInfant()) + " per infant");
        }
        if (e.perGuestAndStay() != 0) {
            a.add(m.apply(e.perGuestAndStay()) + " per guest, once");
        }
        if (e.flat() != 0) {
            a.add(m.apply(e.flat()) + " once");
        }
        return a.isEmpty() ? "free" : String.join(", ", a);
    }

    private static String list(String list, String all, String prefix) {
        return list == null || list.isBlank() || "*".equals(list.trim()) ? all : prefix + list;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static MatrixRow row(String key, String header, String... cells) {
        List<MatrixCell> c = new ArrayList<>();
        for (String s : cells) {
            c.add(MatrixCell.of(s));
        }
        return new MatrixRow(key, header, c, false, false);
    }

    private static Component grid(String gridId, String header, List<String> columns, List<MatrixRow> rows, String empty) {
        List<MatrixColumn> cols = new ArrayList<>();
        for (int k = 0; k < columns.size(); k++) {
            cols.add(new MatrixColumn("c" + k, columns.get(k)));
        }
        List<MatrixRow> shown = rows.isEmpty()
                ? List.of(new MatrixRow("none", empty, columns.stream().map(x -> MatrixCell.of("")).toList(), false, false))
                : rows;
        // one group: an untitled section puts the rows at the top level (a titled one only adds a click)
        return MatrixGrid.builder().id(gridId).rowHeaderLabel(header).columns(cols)
                .sections(List.of(new MatrixSection("all", "", false, shown))).build();
    }
}
