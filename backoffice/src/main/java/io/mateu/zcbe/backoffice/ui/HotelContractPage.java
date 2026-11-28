package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.StyleConstants;
import io.mateu.uidl.annotations.ReadOnly;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.Style;
import io.mateu.uidl.annotations.Tab;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.di.MateuBeanProvider;
import io.mateu.uidl.interfaces.HttpRequest;
import io.mateu.zcbe.backoffice.persistence.HotelStores.HotelRepository;
import org.springframework.stereotype.Service;

import java.util.concurrent.Callable;

/**
 * The whole contract of one hotel (route {@code /contracts/:id}): one tab per part, each an
 * embedded CRUD scoped to the hotel.
 */
@Service
@Style(StyleConstants.CONTAINER)
@Title("Contrato del hotel")
public class HotelContractPage {

    final HotelRepository hotels;

    String id;

    @ReadOnly
    @Label("Hotel")
    String name;

    @ReadOnly
    @Label("Estrellas")
    int stars;

    public HotelContractPage(HotelRepository hotels) {
        this.hotels = hotels;
    }

    public void onHydrated(HttpRequest httpRequest) {
        hotels.findById(Long.valueOf(id)).ifPresent(h -> {
            name = h.getName();
            stars = h.getStars();
        });
    }

    @io.mateu.uidl.annotations.Toolbar
    @Label("Calendario de inventario")
    java.net.URI inventoryCalendar() {
        return java.net.URI.create("/inventory/" + id);
    }

    @Tab("Habitaciones")
    Callable<?> rooms = () -> MateuBeanProvider.getBean(RoomTypes.class).withHotelId(id);

    @Tab("Niños")
    Callable<?> childBands = () -> MateuBeanProvider.getBean(ChildBands.class).withHotelId(id);

    @Tab("Tarifas")
    Callable<?> ratePlans = () -> MateuBeanProvider.getBean(RatePlans.class).withHotelId(id);

    @Tab("Markups")
    Callable<?> markups = () -> MateuBeanProvider.getBean(PlanMarkups.class).withHotelId(id);

    @Tab("Cancelación")
    Callable<?> cancellation = () -> MateuBeanProvider.getBean(CancellationTiers.class).withHotelId(id);

    @Tab("Precios")
    Callable<?> prices = () -> MateuBeanProvider.getBean(PricePeriods.class).withHotelId(id);

    @Tab("Cupos")
    Callable<?> allotments = () -> MateuBeanProvider.getBean(AllotmentPeriods.class).withHotelId(id);

    @Tab("Free sale / bajo petición")
    Callable<?> inventoryModes = () -> MateuBeanProvider.getBean(InventoryModePeriods.class).withHotelId(id);

    @Tab("Restricciones")
    Callable<?> restrictions = () -> MateuBeanProvider.getBean(RestrictionPeriods.class).withHotelId(id);

    @Tab("Paros")
    Callable<?> stopSales = () -> MateuBeanProvider.getBean(StopSalesCrud.class).withHotelId(id);

    @Tab("Paros por habitación")
    Callable<?> roomStopSales = () -> MateuBeanProvider.getBean(RoomStopSalesCrud.class).withHotelId(id);

    @Tab("Suplementos")
    Callable<?> packages = () -> MateuBeanProvider.getBean(HotelPackages.class).withHotelId(id);

    @Tab("Ofertas")
    Callable<?> offers = () -> MateuBeanProvider.getBean(Offers.class).withHotelId(id);

}
