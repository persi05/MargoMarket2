package com.margomarket.listing.auction;

import org.springframework.modulith.NamedInterface;

/**
 * Published when an auction ends with a winner; the conversation module opens the seller–winner chat
 * after the commit, through the outbox. Amount is in the auction currency's minor units
 * (grosze for {@code PLN}, gold units otherwise).
 */
@NamedInterface("auction")
public record AuctionWonEvent(long auctionId, String itemName, long amount, String currency) {}
