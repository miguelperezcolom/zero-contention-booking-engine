package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.App;
import io.mateu.uidl.annotations.Label;
import io.mateu.uidl.annotations.Menu;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;

/** Backoffice shell: the write side of the zero-contention engine (fictional hotel chain). */
@UI("")
@Title("ZCBE Hotels · backoffice (demo)")
@App(themeToggle = true)
public class BackofficeHome {

    @Menu
    @Label("Catalog")
    Catalogo catalogo;

    @Menu
    @Label("Contracting")
    Contratacion contratacion;

    @Menu
    @Label("Inventory")
    Inventario inventario;

    @Menu
    @Label("Commercial")
    Comercial comercial;

    /** Phase 5: TEST bookings (nothing is reserved or charged). */
    @Menu
    Bookings bookings;

    public static class Catalogo {
        @Menu
        @Label("Destinations")
        Destinations destinos;
        @Menu
        @Label("Hotels")
        Hotels hoteles;
        @Menu
        @Label("Room types")
        RoomTypes tiposDeHabitacion;
        @Menu
        @Label("Child age bands")
        ChildBands franjasDeEdad;
    }

    public static class Contratacion {
        @Menu
        @Label("Contracts")
        Contracts contratos;
        @Menu
        @Label("Rate plans")
        RatePlans tarifas;
        @Menu
        @Label("Prices")
        PricePeriods precios;
        @Menu
        @Label("Supplements")
        HotelPackages suplementos;
        @Menu
        @Label("Offers")
        Offers ofertas;
        @Menu
        @Label("Cancellation")
        CancellationTiers cancelacion;
    }

    public static class Inventario {
        @Menu
        @Label("Calendar")
        InventoryCalendars calendario;
        @Menu
        @Label("Allotments")
        AllotmentPeriods cupos;
        @Menu
        @Label("Hotel stop sales")
        StopSalesCrud parosDeHotel;
        @Menu
        @Label("Room stop sales")
        RoomStopSalesCrud parosPorHabitacion;
        @Menu
        @Label("Free sale and on request")
        InventoryModePeriods freeSaleYBajoPeticion;
        @Menu
        @Label("Restrictions")
        RestrictionPeriods restricciones;
    }

    public static class Comercial {
        @Menu
        @Label("Markups")
        PlanMarkups markups;
    }
}
