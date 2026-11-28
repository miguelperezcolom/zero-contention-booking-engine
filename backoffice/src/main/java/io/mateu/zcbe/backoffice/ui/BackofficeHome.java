package io.mateu.zcbe.backoffice.ui;

import io.mateu.uidl.annotations.App;
import io.mateu.uidl.annotations.Menu;
import io.mateu.uidl.annotations.Title;
import io.mateu.uidl.annotations.UI;

/** Backoffice shell: the write side of the zero-contention engine (fictional hotel chain). */
@UI("")
@Title("ZCBE Hotels · backoffice (demo)")
@App(themeToggle = true)
public class BackofficeHome {

    @Menu
    Catalogo catalogo;

    @Menu
    Contratacion contratacion;

    @Menu
    Inventario inventario;

    @Menu
    Comercial comercial;

    /** Phase 5: TEST bookings (nothing is reserved or charged). */
    @Menu
    Bookings bookings;

    public static class Catalogo {
        @Menu
        Destinations destinos;
        @Menu
        Hotels hoteles;
        @Menu
        RoomTypes tiposDeHabitacion;
        @Menu
        ChildBands franjasDeEdad;
    }

    public static class Contratacion {
        @Menu
        Contracts contratos;
        @Menu
        RatePlans tarifas;
        @Menu
        PricePeriods precios;
        @Menu
        HotelPackages suplementos;
        @Menu
        Offers ofertas;
        @Menu
        CancellationTiers cancelacion;
    }

    public static class Inventario {
        @Menu
        InventoryCalendars calendario;
        @Menu
        AllotmentPeriods cupos;
        @Menu
        StopSalesCrud parosDeHotel;
        @Menu
        RoomStopSalesCrud parosPorHabitacion;
        @Menu
        InventoryModePeriods freeSaleYBajoPeticion;
        @Menu
        RestrictionPeriods restricciones;
    }

    public static class Comercial {
        @Menu
        PlanMarkups markups;
    }
}
