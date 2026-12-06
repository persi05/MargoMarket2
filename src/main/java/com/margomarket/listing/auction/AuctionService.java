package com.margomarket.listing.auction;

import com.margomarket.catalog.Catalog;
import com.margomarket.catalog.Currency;
import com.margomarket.listing.Listing;
import com.margomarket.listing.ListingService;
import com.margomarket.listing.auction.AuctionRepository.State;
import com.margomarket.listing.internal.ListingMapper;
import com.margomarket.listing.internal.ListingRepository;
import com.margomarket.listing.internal.ListingRequest;
import com.margomarket.moderation.ModerationScope;
import com.margomarket.moderation.UserModerationService;
import com.margomarket.notification.NotificationService;
import com.margomarket.shared.ForbiddenOperationException;
import com.margomarket.shared.Inputs;
import com.margomarket.shared.NotFoundException;
import com.margomarket.shared.PageResponse;
import com.margomarket.textmoderation.TextModerationService;
import com.margomarket.user.User;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuctionService {
    private final UserModerationService userModeration;
    private final AuctionRepository auctions;
    private final JdbcTemplate jdbc;
    private final ListingService listings;
    private final ListingRepository listingRepository;
    private final Catalog catalog;
    private final ListingMapper mapper;
    private final AuctionBidRateLimiter limiter;
    private final AuctionRealtimePublisher realtime;
    private final NotificationService notifications;
    private final TextModerationService textModeration;
    private final TransactionTemplate transactions;

    public Map<String, Object> config() {
        return Map.of(
                "minimumHours",
                1,
                "maximumDays",
                7,
                "attemptsPerMinute",
                limiter.maximum(),
                "attemptSpacingSeconds",
                limiter.spacing());
    }

    @Transactional
    public AuctionResponse create(AuctionRequest r, User user) {
        requireDescriptionAllowed(r.description());
        if (!user.isEmailVerified()) throw new ForbiddenOperationException("Zweryfikuj e-mail");
        var now = auctions.now();
        AuctionRules.amount(r.currency(), r.startingAmount());
        AuctionRules.duration(now, r.endsAt());
        Listing l = listings.createAuctionListing(listingRequest(r), user);
        l.setSaleMode("AUCTION");
        l.setDescription(r.description());
        listingRepository.saveAndFlush(l);
        jdbc.update(
                "INSERT INTO auctions(id,currency,starting_amount,original_ends_at,ends_at,created_at) VALUES (?,?,?,?,?,?)",
                l.getId(),
                r.currency(),
                r.startingAmount(),
                time(r.endsAt()),
                time(r.endsAt()),
                time(now));
        audit(l.getId(), user.getId(), "CREATED", null);
        return get(l.getId(), user);
    }

    @Transactional
    public AuctionResponse update(long id, AuctionRequest r, User user) {
        userModeration.requireAllowed(user, ModerationScope.AUCTION_LISTINGS);
        requireDescriptionAllowed(r.description());
        State a = auctions.lock(id);
        Listing l = listings.getListing(id);
        owner(l, user);
        if (!"ACTIVE".equals(a.status()) || !auctions.now().isBefore(a.endsAt()) || a.bidCount() > 0)
            throw new IllegalArgumentException("Można edytować tylko aktywną aukcję bez ofert");
        AuctionRules.amount(r.currency(), r.startingAmount());
        AuctionRules.duration(auctions.now(), r.endsAt());
        listings.applyRequest(l, listingRequest(r));
        l.setDescription(r.description());
        listingRepository.flush();
        jdbc.update(
                "UPDATE auctions SET currency=?,starting_amount=?,original_ends_at=?,ends_at=?,version=version+1 WHERE id=?",
                r.currency(),
                r.startingAmount(),
                time(r.endsAt()),
                time(r.endsAt()),
                id);
        audit(id, user.getId(), "EDITED", null);
        realtime.changed(id, a.version() + 1);
        return get(id, user);
    }

    public AuctionResponse get(long id, User viewer) {
        State a = auctions.get(id);
        Listing l = listings.getListing(id);
        requireVisible(a, viewer);
        var fulfillments = fulfillments(List.of(id));
        return response(a, l, viewer, fulfillments.getOrDefault(id, Map.of()), auctions.now());
    }

    private AuctionResponse response(State a, Listing l, User viewer, Map<String, Object> f, Instant now) {
        long id = a.id();
        Long uid = viewer == null ? null : viewer.getId();
        boolean own = l.getUser().getId().equals(uid);
        boolean admin = viewer != null && viewer.isAdmin();
        Long winnerId = f.isEmpty() ? null : ((Number) f.get("winner_id")).longValue();
        boolean winner = Objects.equals(uid, winnerId) && uid != null;
        String fulfillment = (String) f.get("status");
        Long conversation = own || winner || admin ? (Long) f.get("conversation_id") : null;
        String winnerName = winnerId != null && (own || winner || admin) ? (String) f.get("winner_display_name") : null;
        Long next = a.highestAmount() == null ? a.startingAmount() : AuctionRules.next(a.currency(), a.highestAmount());
        return new AuctionResponse(
                id,
                mapper.toResponse(l, viewer != null),
                a.currency(),
                viewer == null ? null : a.startingAmount(),
                viewer == null ? null : a.highestAmount(),
                viewer == null ? null : next,
                a.originalEndsAt(),
                a.endsAt(),
                now,
                a.status(),
                a.version(),
                a.bidCount(),
                uid != null && uid.equals(a.leaderId()),
                own,
                winner,
                own || winner || admin ? fulfillment : null,
                conversation,
                "PENDING_CONTACT".equals(fulfillment) && now.isAfter(a.endsAt().plusSeconds(48 * 3600)),
                own || winner || admin ? winnerId : null,
                winnerName,
                biddingRestriction(viewer, now));
    }

    private Map<Long, Map<String, Object>> fulfillments(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        var rows = jdbc.queryForList(
                "SELECT f.*, CASE WHEN u.display_name LIKE '%@%' THEN 'Gracz '||u.id ELSE u.display_name END winner_display_name FROM auction_fulfillments f JOIN users u ON u.id=f.winner_id WHERE f.auction_id IN ("
                        + placeholders + ")",
                ids.toArray());
        Map<Long, Map<String, Object>> result = new HashMap<>();
        rows.forEach(row -> result.put(((Number) row.get("auction_id")).longValue(), row));
        return result;
    }

    public PageResponse<AuctionResponse> search(
            Long serverId, String currency, String search, int page, String scope, User viewer) {
        return search(serverId, currency, search, page, scope, viewer, null, null, null, null);
    }

    public PageResponse<AuctionResponse> search(
            Long serverId,
            String currency,
            String search,
            int page,
            String scope,
            User viewer,
            Long itemTypeId,
            Boolean bound,
            Integer minLevel,
            Integer maxLevel) {
        if (currency != null && !currency.isBlank()) AuctionRules.limit(currency);
        if (!Set.of("ACTIVE", "ENDED", "SELLING", "BIDDING", "ADMIN").contains(scope))
            throw new IllegalArgumentException("Nieznany widok");
        if (Set.of("SELLING", "BIDDING", "ADMIN").contains(scope) && viewer == null)
            throw new ForbiddenOperationException("Zaloguj się");
        if ("ADMIN".equals(scope) && !viewer.isAdmin()) throw new ForbiddenOperationException("Brak uprawnień");
        String condition = switch (scope) {
            case "SELLING" -> "l.user_id=" + viewer.getId();
            case "BIDDING" ->
                "EXISTS(SELECT 1 FROM auction_bids b WHERE b.auction_id=a.id AND b.user_id=" + viewer.getId() + ")";
            case "ENDED" -> "a.status<>'ACTIVE'";
            case "ADMIN" -> "true";
            default -> "a.status='ACTIVE' AND a.ends_at>clock_timestamp()";
        };
        String visibility = viewer != null && viewer.isAdmin()
                ? ""
                : " AND (a.status='ACTIVE' OR (CASE WHEN a.status='CANCELLED' THEN COALESCE((SELECT min(h.created_at) FROM auction_audit h WHERE h.auction_id=a.id AND h.action='CANCELLED'),a.ends_at) ELSE a.ends_at END) >= clock_timestamp()-interval '1 day')";
        // Only the filters actually given become conditions: "(? IS NULL OR col=?)" for each of them got a generic
        // plan from PostgreSQL that walked every listing through the trigram index, even for an empty search.
        var where = new StringBuilder(" FROM auctions a JOIN listings l ON l.id=a.id WHERE " + condition + visibility);
        var args = new ArrayList<Object>();
        if (serverId != null) { where.append(" AND l.server_id=?"); args.add(serverId); }
        if (currency != null && !currency.isBlank()) { where.append(" AND a.currency=?"); args.add(currency); }
        if (search != null && !search.isBlank()) {
            where.append(" AND lower(l.item_name) LIKE ? ESCAPE '!'");
            args.add("%" + search.trim().toLowerCase(Locale.ROOT)
                    .replace("!", "!!")
                    .replace("%", "!%")
                    .replace("_", "!_") + "%");
        }
        if (itemTypeId != null) { where.append(" AND l.item_type_id=?"); args.add(itemTypeId); }
        if (bound != null) { where.append(" AND l.is_bound=?"); args.add(bound); }
        if (minLevel != null) { where.append(" AND l.level>=?"); args.add(minLevel); }
        if (maxLevel != null) { where.append(" AND l.level<=?"); args.add(maxLevel); }
        String from = where.toString();
        long total = jdbc.queryForObject("SELECT count(*)" + from, Long.class, args.toArray());
        int current = Math.clamp(page, 1, 1_000_000);
        args.add((current - 1) * 20);
        var ids = jdbc.queryForList(
                "SELECT a.id" + from + " ORDER BY a.ends_at,a.id LIMIT 20 OFFSET ?", Long.class, args.toArray());
        List<AuctionResponse> content = List.of();
        if (!ids.isEmpty()) {
            var states = auctions.getAll(ids).stream().collect(java.util.stream.Collectors.toMap(State::id, a -> a));
            var offers = listingRepository.findDetailedByIds(ids).stream()
                    .collect(java.util.stream.Collectors.toMap(Listing::getId, l -> l));
            var fulfillments = fulfillments(ids);
            var now = auctions.now();
            content = ids.stream()
                    .map(id -> response(
                            states.get(id), offers.get(id), viewer, fulfillments.getOrDefault(id, Map.of()), now))
                    .toList();
        }
        return new PageResponse<>(
                content, current, 20, total, (int) ((total + 19) / 20), current == 1, current * 20L >= total);
    }

    public record Receipt(long id, long auctionId, long amount, String currency, Instant acceptedAt) {}

    private List<Receipt> receipt(long id, User user, UUID key) {
        return jdbc.query(
                "SELECT * FROM auction_bids WHERE auction_id=? AND user_id=? AND idempotency_key=?",
                (r, n) -> new Receipt(
                        r.getLong("id"),
                        id,
                        r.getLong("amount"),
                        r.getString("currency"),
                        r.getObject("accepted_at", OffsetDateTime.class).toInstant()),
                id,
                user.getId(),
                key);
    }

    // No surrounding transaction: the rate limiter commits in its own one, and calling it while this method
    // held a connection made every bid need two at once, which deadlocked the pool under a burst of bids.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Receipt bid(long id, PlaceBidRequest r, User user) {
        userModeration.requireAllowed(user, ModerationScope.BIDDING);
        var prior = receipt(id, user, r.idempotencyKey());
        if (!prior.isEmpty()) return replay(prior.getFirst(), r);
        long wait = limiter.attempt(user.getId(), id);
        if (wait > 0) throw new AuctionRateLimitException(wait);
        return transactions.execute(status -> placeBid(id, r, user));
    }

    private Receipt placeBid(long id, PlaceBidRequest r, User user) {
        State a = auctions.lock(id);
        var prior = receipt(id, user, r.idempotencyKey());
        if (!prior.isEmpty()) return replay(prior.getFirst(), r);
        var now = auctions.now();
        if (!user.isEmailVerified()
                || user.getCreatedAt() == null
                || user.getCreatedAt()
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .plusSeconds(24 * 3600)
                        .isAfter(now))
            throw new ForbiddenOperationException(
                    "Licytowanie wymaga zweryfikowanego e-maila i konta starszego niż 24 godziny");
        Listing l = listings.getListing(id);
        if (l.getUser().getId().equals(user.getId()))
            throw new ForbiddenOperationException("Nie możesz licytować własnego przedmiotu");
        if (!"ACTIVE".equals(a.status()) || !now.isBefore(a.endsAt()))
            throw new IllegalArgumentException("Aukcja jest zakończona");
        if (!a.currency().equals(r.currency()))
            throw new IllegalArgumentException("Waluta oferty nie odpowiada aukcji");
        if (user.getId().equals(a.leaderId())) throw new IllegalArgumentException("Twoja oferta już prowadzi");
        AuctionRules.amount(r.currency(), r.amount());
        Long minimum =
                a.highestAmount() == null ? a.startingAmount() : AuctionRules.next(a.currency(), a.highestAmount());
        if (minimum == null || r.amount() < minimum)
            throw new IllegalArgumentException("Oferta jest niższa od minimalnej kolejnej kwoty");
        Long bidId = jdbc.queryForObject(
                "INSERT INTO auction_bids(auction_id,user_id,amount,currency,accepted_at,idempotency_key) VALUES (?,?,?,?,?,?) RETURNING id",
                Long.class,
                id,
                user.getId(),
                r.amount(),
                r.currency(),
                time(now),
                r.idempotencyKey());
        jdbc.update(
                "UPDATE auctions SET highest_bid_id=?,ends_at=?,version=version+1 WHERE id=?",
                bidId,
                time(AuctionRules.extendedEnd(now, a.endsAt())),
                id);
        if (a.leaderId() != null)
            notifications.auction(
                    a.leaderId(),
                    id,
                    "AUCTION_OUTBID",
                    "Twoja oferta została przebita: " + l.getItemName(),
                    "bid:" + bidId);
        realtime.changed(id, a.version() + 1);
        return new Receipt(bidId, id, r.amount(), r.currency(), now);
    }

    public PageResponse<Map<String, Object>> bids(long id, int page, User viewer) {
        requireVisible(auctions.get(id), viewer);
        int current = Math.clamp(page, 1, 1_000_000);
        long total = jdbc.queryForObject("SELECT count(*) FROM auction_bids WHERE auction_id=?", Long.class, id);
        boolean reveal = viewer != null
                && (viewer.isAdmin()
                        || listings.getListing(id).getUser().getId().equals(viewer.getId()));
        // Alias is the ordinal of a participant's first bid, scoped to this auction only.
        var rows = jdbc.query(
                """
            WITH participants AS (SELECT user_id,dense_rank() OVER(ORDER BY min(id)) alias FROM auction_bids WHERE auction_id=? GROUP BY user_id)
            SELECT b.*,p.alias,i.reason invalidation,
                CASE WHEN u.display_name LIKE '%@%' THEN 'Gracz '||u.id ELSE u.display_name END display_name
            FROM auction_bids b JOIN participants p ON p.user_id=b.user_id JOIN users u ON u.id=b.user_id
            LEFT JOIN auction_bid_invalidations i ON i.bid_id=b.id WHERE b.auction_id=? ORDER BY b.id DESC LIMIT 30 OFFSET ?
            """,
                (r, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", r.getLong("id"));
                    row.put("bidder", reveal ? r.getString("display_name") : "Licytujący " + r.getLong("alias"));
                    row.put("own", viewer != null && viewer.getId().equals(r.getLong("user_id")));
                    row.put("amount", viewer == null ? null : r.getLong("amount"));
                    row.put("currency", r.getString("currency"));
                    row.put(
                            "acceptedAt",
                            r.getObject("accepted_at", OffsetDateTime.class).toInstant());
                    row.put("invalidated", r.getString("invalidation") != null);
                    if (reveal) row.put("userId", r.getLong("user_id"));
                    if (viewer != null && viewer.isAdmin()) row.put("reason", r.getString("invalidation"));
                    return row;
                },
                id,
                id,
                (current - 1) * 30);
        return new PageResponse<>(
                rows, current, 30, total, (int) ((total + 29) / 30), current == 1, current * 30L >= total);
    }

    @Transactional
    public void cancel(long id, User user, String reason) {
        State a = auctions.lock(id);
        Listing l = listings.getListing(id);
        if (!user.isAdmin()) {
            owner(l, user);
            if (a.bidCount() > 0)
                throw new ForbiddenOperationException("Aukcję z ofertami może unieważnić administrator");
        }
        reason = reason(reason);
        if (!"ACTIVE".equals(a.status())) throw new IllegalArgumentException("Aukcja nie jest aktywna");
        jdbc.update("UPDATE auctions SET status='CANCELLED',version=version+1 WHERE id=?", id);
        endListing(id);
        audit(id, user.getId(), "CANCELLED", reason);
        for (long uid : jdbc.queryForList(
                "SELECT DISTINCT user_id FROM auction_bids WHERE auction_id=? UNION SELECT user_id FROM listings WHERE id=?",
                Long.class,
                id,
                id))
            notifications.auction(
                    uid, id, "AUCTION_CANCELLED", "Aukcja została anulowana: " + l.getItemName(), "cancel:" + id);
        realtime.changed(id, a.version() + 1);
    }

    @Transactional
    public void report(long id, User user, String reason) {
        auctions.get(id);
        jdbc.update(
                "INSERT INTO auction_reports(auction_id,user_id,reason) VALUES (?,?,?) ON CONFLICT DO NOTHING",
                id,
                user.getId(),
                reason(reason));
    }

    @Transactional
    public void reportBid(long id, long bidId, User user, String reason) {
        requireVisible(auctions.get(id), user);
        Listing listing = listings.getListing(id);
        if (!user.isAdmin() && !listing.getUser().getId().equals(user.getId()))
            throw new ForbiddenOperationException("Ofertę może zgłosić sprzedający lub administrator");
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM auction_bids WHERE auction_id=? AND id=?)", Boolean.class, id, bidId)))
            throw new NotFoundException("Oferta nie istnieje w tej licytacji");
        jdbc.update(
                "INSERT INTO auction_reports(auction_id,bid_id,user_id,reason) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
                id,
                bidId,
                user.getId(),
                reason(reason));
    }

    void endListing(long id) {
        jdbc.update(
                "UPDATE listings SET status_id=(SELECT id FROM listing_statuses WHERE name='auction_ended'),version=version+1 WHERE id=?",
                id);
    }

    void audit(long id, Long actor, String action, String reason) {
        jdbc.update(
                "INSERT INTO auction_audit(auction_id,actor_id,action,reason) VALUES (?,?,?,?)",
                id,
                actor,
                action,
                reason);
    }

    static String reason(String value) {
        return Inputs.reason(value);
    }

    static OffsetDateTime time(Instant value) {
        return Inputs.utc(value);
    }

    private void owner(Listing l, User user) {
        if (!l.getUser().getId().equals(user.getId()))
            throw new ForbiddenOperationException("Tylko sprzedający może edytować aukcję");
    }

    private void requireDescriptionAllowed(String description) {
        if (description != null && textModeration.containsBlockedWord(description))
            throw new IllegalArgumentException("Opis aukcji zawiera niedozwolone słowa.");
    }

    private String biddingRestriction(User user, Instant now) {
        if (user == null) return "Zaloguj się, aby licytować.";
        if (!user.isEmailVerified())
            return "Nie możesz licytować bez weryfikacji adresu e-mail. Zweryfikuj e-mail w swoim profilu.";
        if (user.getCreatedAt() == null
                || user.getCreatedAt()
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .plusSeconds(86400)
                        .isAfter(now)) return "Możesz licytować po upływie 24 godzin od rejestracji konta.";
        return null;
    }

    // Anyone sees an ended auction for 24 hours; the seller, the winner and admins keep it for good.
    private void requireVisible(State auction, User viewer) {
        if ((viewer != null && viewer.isAdmin()) || "ACTIVE".equals(auction.status())) return;
        if (viewer != null && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM listings l LEFT JOIN auction_fulfillments f ON f.auction_id=l.id
                  WHERE l.id=? AND (l.user_id=? OR f.winner_id=?))
                """, Boolean.class, auction.id(), viewer.getId(), viewer.getId()))) return;
        Instant endedAt = auction.endsAt();
        if ("CANCELLED".equals(auction.status())) {
            endedAt = jdbc.queryForObject(
                            "SELECT COALESCE(min(created_at),?::timestamptz) FROM auction_audit WHERE auction_id=? AND action='CANCELLED'",
                            OffsetDateTime.class,
                            time(auction.endsAt()),
                            auction.id())
                    .toInstant();
        }
        if (endedAt.plusSeconds(86400).isBefore(auctions.now()))
            throw new NotFoundException("Zakończona licytacja jest dostępna przez 24 godziny od zakończenia.");
    }

    private Receipt replay(Receipt previous, PlaceBidRequest r) {
        if (previous.amount() != r.amount() || !previous.currency().equals(r.currency()))
            throw new IllegalArgumentException("Klucz ponowienia został już użyty z inną ofertą");
        return previous;
    }

    private ListingRequest listingRequest(AuctionRequest r) {
        Currency c = catalog.currencyNamed("PLN".equals(r.currency()) ? "PLN" : "w grze")
                .orElseThrow(() -> new NotFoundException("Brak waluty"));
        return new ListingRequest(
                r.itemId(),
                "Przedmiot",
                1L,
                1,
                r.enhancementLevel(),
                r.bound(),
                1L,
                1L,
                c.getId(),
                r.serverId(),
                r.contact() == null ? "" : r.contact());
    }
}
