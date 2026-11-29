package com.margomarket.conversation.internal;

import com.margomarket.listing.auction.AuctionWonEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** Opens the seller–winner chat after an auction with a winner is closed and committed. */
@Component
@RequiredArgsConstructor
class AuctionWonConversationListener {
    private final AuctionFulfillmentService fulfillment;

    @ApplicationModuleListener
    void auctionWon(AuctionWonEvent event) {
        fulfillment.openAfterWin(event);
    }
}
