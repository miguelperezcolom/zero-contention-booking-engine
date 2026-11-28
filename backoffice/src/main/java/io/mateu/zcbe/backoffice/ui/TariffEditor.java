package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.StyleConstants;
import io.mateu.uidl.annotations.Hidden;
import io.mateu.uidl.annotations.InlineEditing;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.ReadOnly;
import io.mateu.uidl.annotations.Stereotype;
import io.mateu.uidl.annotations.Style;
import io.mateu.uidl.annotations.Tab;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.Toolbar;
import io.mateu.uidl.data.FieldStereotype;
import io.mateu.uidl.data.MatrixCell;
import io.mateu.uidl.data.MatrixColumn;
import io.mateu.uidl.data.MatrixGrid;
import io.mateu.uidl.data.MatrixRow;
import io.mateu.uidl.data.MatrixSection;
import io.mateu.uidl.data.Message;
import io.mateu.uidl.fluent.Component;
import io.mateu.uidl.di.MateuBeanProvider;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.uidl.interfaces.PostHydrationHandler;
import io.mateu.zcbe.backoffice.tariff.Tariff;
import io.mateu.zcbe.backoffice.tariff.Tariff.AdultFactor;
import io.mateu.zcbe.backoffice.tariff.Tariff.ChildSupplement;
import io.mateu.zcbe.backoffice.tariff.Tariff.Inherited;
import io.mateu.zcbe.backoffice.tariff.Tariff.Markup;
import io.mateu.zcbe.backoffice.tariff.Tariff.Restriction;
import io.mateu.zcbe.backoffice.tariff.Tariff.Season;
import io.mateu.zcbe.backoffice.tariff.Tariff.Supplement;
import io.mateu.zcbe.backoffice.tariff.Tariff.Tier;
import io.mateu.zcbe.backoffice.tariff.TariffService;
import io.mateu.zcbe.backoffice.tariff.TariffService.Report;
import io.mateu.zcbe.core.CommercialModel;
import io.mateu.zcbe.core.PricingMode;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * A tariff edited as one thing (route {@code /tariffs/:id}, id of the rate plan): header, seasons,
 * the price matrix (room × board × price slot by season), occupancy and mandatory supplements,
 * restrictions, cancellation and markups. Changes live in the page until they are saved as a draft;
 * publishing validates the whole tariff against the engine and replaces it at once.
 */
@Service
@Scope("prototype")
@Style(StyleConstants.CONTAINER)
@Title("Tariff")
public class TariffEditor implements PostHydrationHandler {

    @Hidden
    String id;

    @Hidden
    boolean loaded;

    @Hidden
    long hotelId;

    @Hidden
    String currency;

    @Hidden
    List<String> roomCodes = new ArrayList<>();

    @Hidden
    List<String> roomNames = new ArrayList<>();

    @Hidden
    List<String> bandLabels = new ArrayList<>();

    /** Price in cents by {@link Tariff#key}. */
    @Hidden
    Map<String, Integer> prices = new LinkedHashMap<>();

    // ------------------------------------------------------------------ general

    @Tab("General")
    @ReadOnly
    @Label("Hotel")
    String hotel;

    @Tab("General")
    @ReadOnly
    @Label("Status")
    String status;

    @Tab("General")
    @ReadOnly
    @Label("Code")
    String code;

    @Tab("General")
    @Label("Name")
    String name;

    @Tab("General")
    @ReadOnly
    @Label("Pricing mode")
    PricingMode pricingMode;

    @Tab("General")
    @Label("Commercial model")
    CommercialModel commercial;

    @Tab("General")
    @Label("Commission %")
    double commissionPct;

    @Tab("General")
    @Label("Channels (\"*\" or \"0,1,2\")")
    String channels;

    @Tab("General")
    @Label("Markets (\"*\" or \"0,1\")")
    String markets;

    @Tab("General")
    @Label("Sell from")
    LocalDate sellFrom;

    @Tab("General")
    @Label("Sell to (inclusive)")
    LocalDate sellTo;

    // ------------------------------------------------------------------ seasons and prices

    @Tab("Seasons")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Label("Seasons (prices are edited in the Prices tab)")
    List<Season> seasons = new ArrayList<>();

    @Tab("Prices")
    @Label("")
    Callable<Component> priceMatrix = this::priceMatrix;

    // ------------------------------------------------------------------ supplements

    @Tab("Occupancy")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Label("Children by age band")
    List<ChildSupplement> children = new ArrayList<>();

    @Tab("Occupancy")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Hidden("state.pricingMode != 'PER_PERSON'")
    @Label("Adults (per-person tariffs)")
    List<AdultFactor> adultFactors = new ArrayList<>();

    @Tab("Occupancy")
    @Hidden("state.pricingMode != 'PER_ROOM'")
    @Label("Infant: % of the extra adult (per room)")
    double infantPct;

    @Tab("Occupancy")
    @Hidden("state.pricingMode != 'PER_PERSON'")
    @Label("Infant: % of the per-person price")
    double infantFactorPct;

    @Tab("Supplements")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Label("Mandatory supplements of this tariff")
    List<Supplement> supplements = new ArrayList<>();

    // ------------------------------------------------------------------ conditions

    @Tab("Restrictions")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Label("Restrictions of this tariff")
    List<Restriction> restrictions = new ArrayList<>();

    @Tab("Cancellation")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Label("Cancellation fees")
    List<Tier> cancellation = new ArrayList<>();

    @Tab("Markups")
    @InlineEditing
    @Stereotype(FieldStereotype.grid)
    @Label("Markup by channel (net tariffs)")
    List<Markup> markups = new ArrayList<>();

    @Tab("From the hotel")
    @ReadOnly
    @Stereotype(FieldStereotype.grid)
    @Label("Hotel rules that also apply to this tariff")
    List<Inherited> inherited = new ArrayList<>();

    /**
     * Looked up, not injected into a field: Mateu walks the types of a page's fields, and the
     * service's dependencies include self-referencing generics its type walker cannot handle yet.
     */
    private static TariffService service() {
        return MateuBeanProvider.getBean(TariffService.class);
    }

    @Override
    public void onHydrated(HttpRequest httpRequest) {
        if (!loaded && id != null) {
            fill(service().load(Long.parseLong(id)));
            LocalDateTime draft = service().draftSavedAt(Long.parseLong(id));
            status = draft == null ? "Published" : "Draft saved " + draft;
            loaded = true;
        }
        // seasons added in the grid get an id, so their prices can be keyed
        int max = 0;
        for (Season s : seasons) {
            if (s.getId() != null && s.getId().matches("S\\d+")) {
                max = Math.max(max, Integer.parseInt(s.getId().substring(1)));
            }
        }
        for (Season s : seasons) {
            if (s.getId() == null || s.getId().isBlank()) {
                s.setId("S" + (++max));
            }
        }
    }

    // ------------------------------------------------------------------ actions

    @Toolbar(order = 1)
    @Label("Save draft")
    public Object saveDraft(HttpRequest httpRequest) {
        status = "Draft saved " + service().saveDraft(toTariff());
        return List.of(this, Message.success("Draft saved. The engine keeps the published tariff."));
    }

    @Toolbar(order = 2)
    @Label("Validate")
    public Object validate(HttpRequest httpRequest) {
        return List.of(this, message(service().validate(toTariff()), false));
    }

    @Toolbar(order = 3)
    @Label("Publish")
    public Object publish(HttpRequest httpRequest) {
        Report report = service().publish(toTariff());
        if (report.ok()) {
            status = "Published · version " + report.version();
        }
        return List.of(this, message(report, true));
    }

    @Toolbar(order = 4)
    @Label("Discard draft")
    public Object discard(HttpRequest httpRequest) {
        service().discardDraft(Long.parseLong(id));
        loaded = false;
        prices = new LinkedHashMap<>();
        onHydrated(httpRequest);
        return List.of(this, Message.success("Draft discarded: back to the published tariff."));
    }

    /** A price typed in the matrix: row {@code room|board|slot}, column = season id. */
    public Object priceEdited(HttpRequest httpRequest) {
        var p = httpRequest.runActionRq().parameters();
        String key = p.get("_rowId") + "|" + p.get("_columnId");
        String value = String.valueOf(p.get("_value")).trim().replace(',', '.');
        if (value.isEmpty() || value.equals("null") || value.equals("-")) {
            prices.remove(key);
            return this;
        }
        try {
            int cents = new BigDecimal(value).movePointRight(2).setScale(0, RoundingMode.HALF_UP).intValueExact();
            if (cents <= 0) {
                prices.remove(key);
            } else {
                prices.put(key, cents);
            }
            return this;
        } catch (RuntimeException e) {
            return List.of(this, Message.error("\"" + value + "\" is not an amount."));
        }
    }

    // ------------------------------------------------------------------ the price matrix

    Component priceMatrix() {
        List<Season> ordered = new ArrayList<>(seasons);
        ordered.sort(Comparator.comparing(Season::getDateFrom, Comparator.nullsLast(Comparator.naturalOrder())));
        List<MatrixColumn> columns = new ArrayList<>();
        for (Season s : ordered) {
            columns.add(new MatrixColumn(s.getId(), s.getName() == null ? s.getId() : s.getName(),
                    s.getDateFrom() == null ? "no dates" : s.getDateFrom() + " · " + s.getDateTo(), null));
        }
        Tariff shape = shape();
        List<MatrixSection> sections = new ArrayList<>();
        for (int r = 0; r < roomCodes.size(); r++) {
            String room = roomCodes.get(r);
            List<MatrixRow> rows = new ArrayList<>();
            for (String board : TariffService.boardCodes()) {
                for (int slot = 0; slot < shape.slots(); slot++) {
                    List<MatrixCell> cells = new ArrayList<>();
                    for (Season s : ordered) {
                        Integer cents = prices.get(Tariff.key(room, board, slot, s.getId()));
                        cells.add(new MatrixCell(cents == null ? "" : euros(cents), cents == null ? "neutral" : null, false));
                    }
                    rows.add(new MatrixRow(room + "|" + board + "|" + slot, boardName(board) + " · " + shape.slotLabel(slot), cells,
                            true, slot == 0));
                }
            }
            sections.add(new MatrixSection(room, room + " · " + roomNames.get(r), r > 1, rows));
        }
        return MatrixGrid.builder()
                .id("prices")
                .rowHeaderLabel("Prices in " + currency + " (empty = not for sale)")
                .columns(columns)
                .sections(sections)
                .editActionId("priceEdited")
                .build();
    }

    static String euros(int cents) {
        return cents % 100 == 0 ? String.valueOf(cents / 100) : BigDecimal.valueOf(cents, 2).toPlainString();
    }

    // ------------------------------------------------------------------ page ↔ tariff

    private Tariff shape() {
        Tariff t = new Tariff();
        t.setPricingMode(pricingMode);
        t.setBandLabels(bandLabels);
        return t;
    }

    void fill(Tariff t) {
        hotelId = t.getHotelId();
        hotel = t.getHotelName();
        currency = t.getCurrency();
        roomCodes = t.getRoomCodes();
        roomNames = t.getRoomNames();
        bandLabels = t.getBandLabels();
        code = t.getCode();
        name = t.getName();
        pricingMode = t.getPricingMode();
        commercial = t.getCommercial();
        commissionPct = t.getCommissionBp() / 100.0;
        channels = t.getChannels();
        markets = t.getMarkets();
        sellFrom = t.getSellFrom();
        sellTo = t.getSellTo();
        infantPct = t.getInfantPct() / 100.0;
        infantFactorPct = t.getInfantFactor() / 100.0;
        seasons = t.getSeasons();
        prices = t.getPrices();
        children = t.getChildren();
        adultFactors = t.getAdultFactors();
        supplements = t.getSupplements();
        restrictions = t.getRestrictions();
        cancellation = t.getCancellation();
        markups = t.getMarkups();
        inherited = t.getInherited();
    }

    Tariff toTariff() {
        Tariff t = new Tariff();
        t.setRatePlanId(Long.parseLong(id));
        t.setHotelId(hotelId);
        t.setHotelName(hotel);
        t.setCurrency(currency);
        t.setRoomCodes(roomCodes);
        t.setRoomNames(roomNames);
        t.setBandLabels(bandLabels);
        t.setCode(code);
        t.setName(name);
        t.setPricingMode(pricingMode);
        t.setCommercial(commercial);
        t.setCommissionBp((int) Math.round(commissionPct * 100));
        t.setChannels(channels);
        t.setMarkets(markets);
        t.setSellFrom(sellFrom);
        t.setSellTo(sellTo);
        t.setInfantPct((int) Math.round(infantPct * 100));
        t.setInfantFactor((int) Math.round(infantFactorPct * 100));
        t.setSeasons(seasons);
        // prices of seasons that were removed in the grid go with them
        Map<String, Integer> kept = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : prices.entrySet()) {
            String season = e.getKey().substring(e.getKey().lastIndexOf('|') + 1);
            if (seasons.stream().anyMatch(s -> season.equals(s.getId()))) {
                kept.put(e.getKey(), e.getValue());
            }
        }
        t.setPrices(kept);
        t.setChildren(children);
        t.setAdultFactors(adultFactors);
        t.setSupplements(supplements);
        t.setRestrictions(restrictions);
        t.setCancellation(cancellation);
        t.setMarkups(markups);
        t.setInherited(inherited);
        return t;
    }

    private static Message message(Report r, boolean publish) {
        if (!r.ok()) {
            return Message.error(String.join(" ", r.errors()));
        }
        String done = publish
                ? "Published as version " + r.version() + "."
                : "The tariff is valid.";
        String text = done + " " + r.priceRows() + " price rows; hotel snapshot " + (r.snapshotBytes() / 1024) + " KB."
                + (r.warnings().isEmpty() ? "" : " Warnings: " + String.join(" ", r.warnings()));
        return r.warnings().isEmpty() ? Message.success(text) : Message.warning(text);
    }

    /** Display name of a board code (the codes themselves are data and stay as they are). */
    static String boardName(String code) {
        switch (code) {
            case "SA":
                return "Room only";
            case "AD":
                return "B&B";
            case "MP":
                return "Half board";
            case "PC":
                return "Full board";
            default:
                return code;
        }
    }
}
