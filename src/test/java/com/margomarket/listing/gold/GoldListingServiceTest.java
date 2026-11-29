package com.margomarket.listing.gold;

import com.margomarket.catalog.Currency;
import com.margomarket.catalog.Catalog;
import com.margomarket.catalog.Server;
import com.margomarket.listing.Listing;
import com.margomarket.listing.internal.ListingRepository;
import com.margomarket.listing.ListingStatus;
import com.margomarket.listing.internal.ListingStatusRepository;
import com.margomarket.moderation.UserModerationService;
import com.margomarket.user.User;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class GoldListingServiceTest {

    ListingRepository listings = mock(ListingRepository.class);
    Catalog catalog = mock(Catalog.class);
    ListingStatusRepository statuses = mock(ListingStatusRepository.class);
    GoldListingService service = new GoldListingService(
        mock(UserModerationService.class),
        listings,
        catalog,
        statuses
    );

    @Test
    void createsGoldWithoutCatalogItem() {
        User owner = new User();
        owner.setId(1L);
        when(catalog.server(2L)).thenReturn(Optional.of(new Server()));
        when(catalog.currencyNamed("PLN")).thenReturn(Optional.of(new Currency()));
        ListingStatus status = new ListingStatus();
        status.setName("active");
        when(statuses.findByName("active")).thenReturn(Optional.of(status));
        when(listings.save(any())).thenAnswer(i -> i.getArgument(0));
        Listing result = service.create(
            new GoldListingRequest(2L, 1500000000L, "PLN_PER_G", 1000000000L, 2300L, null),
            owner
        );
        assertThat(result.getListingKind()).isEqualTo("GOLD");
        assertThat(result.getGoldAmount()).isEqualTo(1500000000L);
        assertThat(result.getItem()).isNull();
        assertThat(result.getItemType()).isNull();
        assertThat(result.getLevel()).isNull();
        assertThat(result.getPrice()).isNull();
        assertThat(result.getPriceMinor()).isEqualTo(3450);
    }

    @Test
    void rejectsUnknownSorting() {
        GoldListingFilter f = new GoldListingFilter();
        f.setSort("unsafe");
        assertThatThrownBy(() -> service.search(f)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(listings);
    }
}
