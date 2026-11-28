package io.mateu.zcbe.backoffice.persistence;

import io.mateu.zcbe.backoffice.model.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

/** Spring Data repositories of the contract tables. */
public final class Repositories {

    private Repositories() {
    }

    @NoRepositoryBean
    public interface ChildRepository<E extends Child> extends JpaRepository<E, Long> {
        Page<E> findByHotelId(Long hotelId, Pageable pageable);
    }

    public interface ChildBandRepository extends ChildRepository<ChildBand> {
    }

    public interface RoomTypeRepository extends ChildRepository<RoomType> {
    }

    public interface RatePlanRepository extends ChildRepository<RatePlan> {
    }

    public interface PlanMarkupRepository extends ChildRepository<PlanMarkup> {
    }

    public interface CancellationTierRepository extends ChildRepository<CancellationTier> {
    }

    public interface PricePeriodRepository extends ChildRepository<PricePeriod> {
    }

    public interface AllotmentPeriodRepository extends ChildRepository<AllotmentPeriod> {
    }

    public interface InventoryModePeriodRepository extends ChildRepository<InventoryModePeriod> {
    }

    public interface StopSalesRepository extends ChildRepository<StopSales> {
    }

    public interface RoomStopSalesRepository extends ChildRepository<RoomStopSales> {
    }

    public interface RestrictionPeriodRepository extends ChildRepository<RestrictionPeriod> {
    }

    public interface HotelPackageRepository extends ChildRepository<HotelPackage> {
    }

    public interface OfferRepository extends ChildRepository<Offer> {
    }

}
