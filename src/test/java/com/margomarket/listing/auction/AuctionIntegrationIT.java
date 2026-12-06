package com.margomarket.listing.auction;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.margomarket.catalog.internal.ItemCatalogImporter;
import com.margomarket.conversation.internal.AuctionFulfillmentService;
import com.margomarket.conversation.internal.ConversationExchangeService;
import com.margomarket.conversation.internal.ConversationService;
import com.margomarket.conversation.internal.ExchangeConfirmationService;
import com.margomarket.listing.ListingService;
import com.margomarket.moderation.ModerationScope;
import com.margomarket.moderation.UserModerationService;
import com.margomarket.profile.internal.PublicProfileService;
import com.margomarket.shared.ForbiddenOperationException;
import com.margomarket.shared.NotFoundException;
import com.margomarket.user.User;
import com.margomarket.user.internal.UserRepository;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@ActiveProfiles("auction-test")
@AutoConfigureMockMvc
@Testcontainers
class AuctionIntegrationIT {
    @Container
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:17-alpine")
            .withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw"))
            .withStartupTimeout(java.time.Duration.ofMinutes(3))
            .withDatabaseName("auction_test")
            .withUsername("auction_test")
            .withPassword("auction_test");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired
    AuctionService auctions;

    @Autowired
    AuctionClosingService closing;

    @Autowired
    AuctionFulfillmentService fulfillment;

    @Autowired
    AuctionModerationService moderation;

    @Autowired
    UserModerationService userModeration;

    @Autowired
    AuctionBidRateLimiter limiter;

    @Autowired
    ListingService listings;

    @Autowired
    ConversationService conversations;

    @Autowired
    ConversationExchangeService exchanges;

    @Autowired
    ExchangeConfirmationService confirmations;

    @Autowired
    PublicProfileService profiles;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    javax.sql.DataSource dataSource;

    @Autowired
    MockMvc mvc;

    @MockBean
    ItemCatalogImporter importer;

    @MockBean
    AuctionScheduler scheduler;

    private User seller, buyer, other, admin;
    private long item, world;

    @BeforeEach
    void setup() {
        ReflectionTestUtils.setField(limiter, "spacing", 0);
        ReflectionTestUtils.setField(limiter, "maximum", 100000);
        seller = account("user");
        buyer = account("user");
        other = account("user");
        admin = account("admin");
        world = jdbc.queryForObject("SELECT id FROM servers ORDER BY id LIMIT 1", Long.class);
        item = jdbc.queryForObject(
                "INSERT INTO items(external_id,name,icon_url,level,item_type_id,rarity_id) VALUES (?,'Miecz testowy','',100,(SELECT id FROM item_types WHERE name='Jednoręczne'),(SELECT id FROM rarities WHERE name='Heroiczny')) RETURNING id",
                Long.class,
                Math.abs(UUID.randomUUID().getMostSignificantBits()));
    }

    private User account(String role) {
        String name = "t" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        Long id = jdbc.queryForObject(
                "INSERT INTO users(email,username,display_name,password,role_id,email_verified,created_at) VALUES (?,?,?,'unused',(SELECT id FROM roles WHERE name=?),true,localtimestamp-interval '2 days') RETURNING id",
                Long.class,
                name + "@example.invalid",
                name,
                name,
                role);
        return users.findById(id).orElseThrow();
    }

    private AuctionRequest request(String currency, long amount) {
        return new AuctionRequest(
                item, world, 0, false, currency, amount, Instant.now().plusSeconds(86400), "Opis testu", "");
    }

    private long create() {
        return auctions.create(request("PLN", 1000), seller).id();
    }

    private PlaceBidRequest bid(long amount) {
        return new PlaceBidRequest(amount, "PLN", UUID.randomUUID());
    }

    private void expire(long id) {
        jdbc.update(
                "UPDATE auctions SET created_at=clock_timestamp()-interval '2 hours',original_ends_at=clock_timestamp()-interval '1 second',ends_at=clock_timestamp()-interval '1 second' WHERE id=?",
                id);
    }

    @Test
    void publicResponsesHideAmountsAndPrivateIdentityAndApiRequiresAuthentication() throws Exception {
        String uniqueName = "Miecz testowy " + UUID.randomUUID();
        jdbc.update("UPDATE items SET name=? WHERE id=?", uniqueName, item);
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        var publicView = auctions.get(id, null);
        assertThat(publicView.startingAmount()).isNull();
        assertThat(publicView.highestAmount()).isNull();
        assertThat(publicView.listing().price()).isNull();
        var history = auctions.bids(id, 1, null).content().getFirst();
        assertThat(history.get("amount")).isNull();
        assertThat(history).doesNotContainKey("userId");
        mvc.perform(get("/api/auctions/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("highestAmount").doesNotExist());
        mvc.perform(post("/api/auctions/" + id + "/bids")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/auctions/register/audit").with(user(buyer))).andExpect(status().isForbidden());
        assertThat(auctions.search(null, null, uniqueName, 1, "ACTIVE", null).content())
                .extracting(AuctionResponse::id)
                .contains(id);
    }

    @Test
    void listFiltersNarrowTheResultsOnlyByTheFiltersGiven() {
        String name = "Topór filtrowany " + UUID.randomUUID();
        jdbc.update("UPDATE items SET name=? WHERE id=?", name, item);
        long id = create();
        jdbc.update("UPDATE listings SET level=120, is_bound=true WHERE id=?", id);
        var listing = jdbc.queryForMap("SELECT server_id, item_type_id FROM listings WHERE id=?", id);
        long server = ((Number) listing.get("server_id")).longValue();
        long type = ((Number) listing.get("item_type_id")).longValue();
        long otherServer = jdbc.queryForObject("SELECT id FROM servers WHERE id<>? ORDER BY id LIMIT 1", Long.class, server);
        long otherType = jdbc.queryForObject("SELECT id FROM item_types WHERE id<>? ORDER BY id LIMIT 1", Long.class, type);
        String search = name.toUpperCase(java.util.Locale.ROOT);

        assertThat(found(null, null, search, null, null, null, null)).containsExactly(id);
        assertThat(found(server, "PLN", search, type, true, 100, 150)).containsExactly(id);
        assertThat(found(otherServer, null, search, null, null, null, null)).isEmpty();
        assertThat(found(null, "GOLD", search, null, null, null, null)).isEmpty();
        assertThat(found(null, null, search, otherType, null, null, null)).isEmpty();
        assertThat(found(null, null, search, null, false, null, null)).isEmpty();
        assertThat(found(null, null, search, null, null, 121, null)).isEmpty();
        assertThat(found(null, null, search, null, null, null, 119)).isEmpty();
        assertThat(found(null, null, "%", null, null, null, null)).doesNotContain(id);
        assertThat(auctions.search(null, null, "", 1, "ACTIVE", null).totalElements()).isPositive();
    }

    private List<Long> found(Long server, String currency, String search, Long type, Boolean bound, Integer min, Integer max) {
        return auctions.search(server, currency, search, 1, "ACTIVE", null, type, bound, min, max).content().stream()
                .map(AuctionResponse::id)
                .toList();
    }

    @Test
    void validatesCurrencyAgeOwnerMinimumAndLeadingBidder() {
        long id = create();
        assertThatThrownBy(() -> auctions.bid(id, bid(1000), seller)).isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> auctions.bid(id, bid(999), buyer)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> auctions.bid(id, new PlaceBidRequest(1000L, "GOLD", UUID.randomUUID()), buyer))
                .isInstanceOf(IllegalArgumentException.class);
        User young = account("user");
        young.setCreatedAt(LocalDateTime.now());
        assertThatThrownBy(() -> auctions.bid(id, bid(1000), young)).isInstanceOf(ForbiddenOperationException.class);
        young.setCreatedAt(LocalDateTime.now().minusDays(2));
        young.setEmailVerified(false);
        assertThatThrownBy(() -> auctions.bid(id, bid(1000), young)).isInstanceOf(ForbiddenOperationException.class);
        auctions.bid(id, bid(1000), buyer);
        assertThatThrownBy(() -> auctions.bid(id, bid(1100), buyer)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> auctions.bid(id, bid(1099), other)).isInstanceOf(IllegalArgumentException.class);
        auctions.bid(id, bid(1100), other);
        assertThat(auctions.get(id, other).highestAmount()).isEqualTo(1100);
    }

    @Test
    void replayHasOneBidAndOneNotificationAndRejectsChangedPayload() {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        var r = bid(1100);
        var first = auctions.bid(id, r, other);
        var retry = auctions.bid(id, r, other);
        assertThat(retry).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auction_bids WHERE auction_id=?", Long.class, id))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM notifications WHERE auction_id=? AND type='AUCTION_OUTBID'",
                        Long.class,
                        id))
                .isEqualTo(1);
        assertThatThrownBy(() -> auctions.bid(id, new PlaceBidRequest(1200L, "PLN", r.idempotencyKey()), other))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void moreSimultaneousBidsThanPooledConnectionsDoNotExhaustThePool() throws Exception {
        long id = create();
        // Twice the default Hikari pool (10): a bid that holds one connection while waiting for another deadlocks.
        var bidders = new ArrayList<User>();
        for (int i = 0; i < 20; i++) bidders.add(account("user"));
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = bidders.stream()
                    .map(u -> pool.submit(() -> {
                        start.await();
                        try {
                            auctions.bid(id, bid(1000), u);
                            return true;
                        } catch (IllegalArgumentException ex) {
                            return false;
                        }
                    }))
                    .toList();
            start.countDown();
            int successes = 0;
            for (var f : futures) if (f.get(20, TimeUnit.SECONDS)) successes++;
            assertThat(successes).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auction_bids WHERE auction_id=?", Long.class, id))
                .isEqualTo(1);
    }

    @Test
    void concurrentEqualBidsAcceptExactlyOne() throws Exception {
        long id = create();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = List.of(buyer, other).stream()
                    .map(u -> pool.submit(() -> {
                        start.await();
                        try {
                            auctions.bid(id, bid(1000), u);
                            return true;
                        } catch (IllegalArgumentException ex) {
                            return false;
                        }
                    }))
                    .toList();
            start.countDown();
            int successes = 0;
            for (var f : futures) if (f.get(15, TimeUnit.SECONDS)) successes++;
            assertThat(successes).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auction_bids WHERE auction_id=?", Long.class, id))
                .isEqualTo(1);
    }

    @Test
    void timeIsCheckedAfterWaitingForListingLock() throws Exception {
        long id = create();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
                var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.executeQuery("SELECT id FROM listings WHERE id=" + id + " FOR UPDATE");
            }
            var future = pool.submit(() -> {
                try {
                    auctions.bid(id, bid(1000), buyer);
                    return false;
                } catch (IllegalArgumentException ex) {
                    return true;
                }
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean blocked = false;
            while (System.nanoTime() < deadline) {
                blocked = Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE 'SELECT id FROM listings WHERE id=%FOR UPDATE')",
                        Boolean.class));
                if (blocked) break;
                Thread.sleep(20);
            }
            assertThat(blocked).isTrue();
            try (var statement = connection.createStatement()) {
                statement.executeUpdate(
                        "UPDATE auctions SET created_at=clock_timestamp()-interval '2 hours',original_ends_at=clock_timestamp()-interval '1 second',ends_at=clock_timestamp()-interval '1 second' WHERE id="
                                + id);
            }
            connection.commit();
            assertThat(future.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(auctions.get(id, buyer).bidCount()).isZero();
    }

    @Test
    void descriptionsAreModeratedOnCreateAndUpdate() {
        jdbc.update("INSERT INTO blocked_words(term,match_mode,enabled) VALUES ('niedozwolonytest','EXACT',true)");
        try {
            var bad = new AuctionRequest(
                    item, world, 0, false, "PLN", 1000L, Instant.now().plusSeconds(86400), "niedozwolonytest", null);
            assertThatThrownBy(() -> auctions.create(bad, seller))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("niedozwolone");
            long id = create();
            assertThatThrownBy(() -> auctions.update(id, bad, seller))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("niedozwolone");
        } finally {
            jdbc.update("DELETE FROM blocked_words WHERE term='niedozwolonytest'");
        }
    }

    @Test
    void endedAuctionsDisappearAfterOneDayExceptForAdmins() {
        long id = create();
        expire(id);
        closing.closeDue();
        assertThat(auctions.get(id, null).id()).isEqualTo(id);
        jdbc.update(
                "UPDATE auctions SET created_at=clock_timestamp()-interval '3 days',original_ends_at=clock_timestamp()-interval '2 days',ends_at=clock_timestamp()-interval '2 days' WHERE id=?",
                id);
        assertThatThrownBy(() -> auctions.get(id, buyer)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> auctions.bids(id, 1, buyer)).isInstanceOf(NotFoundException.class);
        assertThat(auctions.get(id, admin).id()).isEqualTo(id);
        assertThat(auctions.search(null, null, "", 1, "ENDED", buyer).content()).noneMatch(a -> a.id() == id);
        long cancelled = create();
        jdbc.update("UPDATE auctions SET status='CANCELLED' WHERE id=?", cancelled);
        jdbc.update(
                "INSERT INTO auction_audit(auction_id,action,created_at) VALUES (?,'CANCELLED',clock_timestamp()-interval '2 days')",
                cancelled);
        assertThatThrownBy(() -> auctions.get(cancelled, buyer)).isInstanceOf(NotFoundException.class);
        assertThat(auctions.get(cancelled, admin).id()).isEqualTo(cancelled);
        assertThat(auctions.search(null, null, "", 1, "ENDED", buyer).content()).noneMatch(a -> a.id() == cancelled);
    }

    @Test
    void antiSnipingExtendsAndExpiredBidsAreRejected() {
        long id = create();
        jdbc.update(
                "UPDATE auctions SET created_at=clock_timestamp()-interval '2 hours',original_ends_at=clock_timestamp()+interval '1 minute',ends_at=clock_timestamp()+interval '1 minute' WHERE id=?",
                id);
        var accepted = auctions.bid(id, bid(1000), buyer);
        var a = auctions.get(id, buyer);
        assertThat(a.endsAt()).isEqualTo(accepted.acceptedAt().plusSeconds(120));
        var second = auctions.bid(id, bid(1100), other);
        assertThat(auctions.get(id, buyer).endsAt())
                .isEqualTo(second.acceptedAt().plusSeconds(120))
                .isAfterOrEqualTo(a.endsAt());
        var third = auctions.bid(id, bid(1200), buyer);
        assertThat(auctions.get(id, buyer).endsAt())
                .isEqualTo(third.acceptedAt().plusSeconds(120));
        expire(id);
        assertThatThrownBy(() -> auctions.bid(id, bid(1100), other)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void editsFreezeAfterFirstBidAndOrdinaryCrudCannotBypassAuctions() {
        long id = create();
        auctions.update(id, request("GOLD", 1500000000), seller);
        auctions.bid(id, new PlaceBidRequest(1500000000L, "GOLD", UUID.randomUUID()), buyer);
        assertThatThrownBy(() -> auctions.update(id, request("PLN", 1000), seller))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> listings.deleteListing(id, admin)).isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> listings.markAsSold(id, seller)).isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> auctions.cancel(id, seller, "Rezygnacja"))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void closingIsIdempotentOpensTheWinnerChatAndDoesNotConfirmOrSell() {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        expire(id);
        closing.closeDue();
        closing.closeDue();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(auctions.get(id, seller).fulfillmentStatus()).isEqualTo("IN_PROGRESS"));
        var a = auctions.get(id, seller);
        assertThat(a.status()).isEqualTo("ENDED_WITH_WINNER");
        assertThat(a.conversationId()).isNotNull();
        assertThat(jdbc.queryForObject(
                        "SELECT body FROM conversation_messages WHERE conversation_id=? AND kind='SYSTEM'",
                        String.class, a.conversationId()))
                .contains("Wygrywająca oferta");
        assertThat(a.listing().status()).isEqualTo("auction_ended");
        assertThat(profiles.get(seller.getId()).confirmedSales()).isZero();
        assertThat(profiles.get(seller.getId()).endedAuctions()).isEqualTo(1);
        assertThatThrownBy(() -> fulfillment.start(id, other)).isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> conversations.start(id, "Obejście", other))
                .isInstanceOf(ForbiddenOperationException.class);
        long chat = fulfillment.start(id, buyer);
        assertThat(chat).isEqualTo(a.conversationId());
        assertThat(fulfillment.start(id, seller)).isEqualTo(chat);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM conversations WHERE listing_id=?", Long.class, id))
                .isEqualTo(1);
        fulfillment.action(id, seller, "DECLARE_COMPLETED", null);
        assertThat(profiles.get(seller.getId()).confirmedSales()).isZero();
        exchanges.requestIntermediary(chat, buyer);
        exchanges.joinAsIntermediary(chat, admin);
        confirmations.confirm(chat, admin);
        assertThat(profiles.get(seller.getId()).confirmedSales()).isEqualTo(1);
        assertThat(auctions.get(id, seller).fulfillmentStatus()).isEqualTo("ADMIN_CONFIRMED");
        long confirmation =
                jdbc.queryForObject("SELECT id FROM exchange_confirmations WHERE listing_id=?", Long.class, id);
        confirmations.revoke(confirmation, admin, "Uzasadnione ponowne rozpatrzenie");
        assertThat(profiles.get(seller.getId()).confirmedSales()).isZero();
        assertThat(auctions.get(id, seller).fulfillmentStatus()).isEqualTo("DISPUTED");
        assertThatThrownBy(() -> conversations.start(id, "Nowa rozmowa", other))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void noBidsEndWithoutFulfillmentAndBidHistoryCannotBeChanged() {
        long empty = create();
        expire(empty);
        closing.closeDue();
        assertThat(auctions.get(empty, seller).status()).isEqualTo("ENDED_NO_BIDS");
        long id = create();
        var receipt = auctions.bid(id, bid(1000), buyer);
        assertThatThrownBy(() -> jdbc.update("UPDATE auction_bids SET amount=1 WHERE id=?", receipt.id()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM auction_bids WHERE id=?", receipt.id()))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void invalidationIsAuditedAndDoesNotReassignAnEndedWinner() {
        long id = create();
        var first = auctions.bid(id, bid(1000), buyer);
        var top = auctions.bid(id, bid(1100), other);
        moderation.invalidate(id, top.id(), admin, "Udokumentowane nadużycie");
        assertThat(auctions.get(id, buyer).highestAmount()).isEqualTo(1000);
        expire(id);
        closing.closeDue();
        moderation.invalidate(id, first.id(), admin, "Potwierdzony problem");
        assertThat(auctions.get(id, seller).winnerId()).isEqualTo(buyer.getId());
        assertThat(auctions.get(id, seller).fulfillmentStatus()).isEqualTo("DISPUTED");
        assertThatThrownBy(() -> fulfillment.start(id, buyer)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectedAttemptsConsumePersistentRateLimitAndRestrictionsHaveAppeal() {
        long id = create();
        ReflectionTestUtils.setField(limiter, "maximum", 2);
        assertThatThrownBy(() -> auctions.bid(id, bid(1), buyer)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> auctions.bid(id, bid(1), buyer)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> auctions.bid(id, bid(1000), buyer)).isInstanceOf(AuctionRateLimitException.class);
        ReflectionTestUtils.setField(limiter, "maximum", 100000);
        ReflectionTestUtils.setField(limiter, "spacing", 2);
        assertThat(limiter.attempt(other.getId(), id)).isZero();
        assertThat(limiter.attempt(other.getId(), id)).isPositive();
        ReflectionTestUtils.setField(limiter, "spacing", 0);
        userModeration.restrict(
                other.getId(),
                Set.of(ModerationScope.BIDDING),
                "Udokumentowany spam. Odwołanie: kontakt z moderacją w serwisie",
                new UserModerationService.Term(null, Instant.now().plusSeconds(3600), false),
                admin);
        assertThatThrownBy(() -> auctions.bid(id, bid(1000), other))
                .isInstanceOf(ForbiddenOperationException.class)
                .hasMessageContaining("Odwołanie");
    }

    @Test
    void notificationFailureRollsBackBidAndLeaderAndFlagsBlockDirectApi() {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        jdbc.execute(
                "ALTER TABLE notifications ADD CONSTRAINT auction_test_failure CHECK(type<>'AUCTION_OUTBID') NOT VALID");
        try {
            assertThatThrownBy(() -> auctions.bid(id, bid(1100), other)).isInstanceOf(DataAccessException.class);
        } finally {
            jdbc.execute("ALTER TABLE notifications DROP CONSTRAINT auction_test_failure");
        }
        assertThat(auctions.get(id, buyer).highestAmount()).isEqualTo(1000);
        assertThat(auctions.get(id, buyer).bidCount()).isEqualTo(1);
    }

    @Test
    void ordinarySaleDeclarationUpdatesAuctionFulfillmentWithoutConfirmingReputation() {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        expire(id);
        closing.closeDue();
        fulfillment.start(id, buyer);
        listings.markAsSold(id, seller);
        assertThat(auctions.get(id, seller).fulfillmentStatus()).isEqualTo("DECLARED_COMPLETED");
        assertThat(profiles.get(seller.getId()).confirmedSales()).isZero();
    }

    @Test
    void multipleClosersAndReplayProduceOneResultAndOneSetOfNotifications() throws Exception {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        expire(id);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> closing.closeDue());
            var second = pool.submit(() -> closing.closeDue());
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        closing.closeDue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auction_fulfillments WHERE auction_id=?", Long.class, id))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM notifications WHERE auction_id=? AND type IN ('AUCTION_ENDED','AUCTION_WON')",
                        Long.class,
                        id))
                .isEqualTo(2);
    }

    @Test
    void apiRejectsFractionalUnitsAndMalformedKeys() throws Exception {
        long id = create();
        mvc.perform(post("/api/auctions/" + id + "/bids")
                        .with(user(buyer))
                        .contentType("application/json")
                        .content("{\"amount\":1000.5,\"currency\":\"PLN\",\"idempotencyKey\":\"" + UUID.randomUUID()
                                + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auctions/" + id + "/bids")
                        .with(user(buyer))
                        .contentType("application/json")
                        .content("{\"amount\":1000,\"currency\":\"PLN\",\"idempotencyKey\":\"bad-key\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlySellerAndAdminsSeeBidderIdentities() throws Exception {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        auctions.bid(id, bid(1100), other);
        for (User viewer : List.of(seller, admin)) {
            var rows = auctions.bids(id, 1, viewer).content();
            assertThat(rows.getFirst().get("userId")).isEqualTo(other.getId());
            assertThat(rows.getFirst().get("bidder")).isEqualTo(other.getDisplayName());
            assertThat(rows.getLast().get("bidder")).isEqualTo(buyer.getDisplayName());
        }
        for (User viewer : Arrays.asList(buyer, other, null)) {
            for (var row : auctions.bids(id, 1, viewer).content()) {
                assertThat(row).doesNotContainKey("userId");
                assertThat(row.get("bidder").toString()).startsWith("Licytujący ");
            }
        }
        mvc.perform(get("/api/auctions/" + id + "/bids"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].userId").doesNotExist());
    }

    @Test
    void bidReportsRequireSellerOrAdminAndBelongToTheAuction() throws Exception {
        long id = create();
        var first = auctions.bid(id, bid(1000), buyer);
        var second = auctions.bid(id, bid(1100), other);
        assertThatThrownBy(() -> auctions.reportBid(id, first.id(), buyer, "Problem"))
                .isInstanceOf(ForbiddenOperationException.class);
        mvc.perform(post("/api/auctions/" + id + "/bids/" + first.id() + "/reports")
                        .with(user(buyer))
                        .contentType("application/json")
                        .content("{\"reason\":\"Problem\"}"))
                .andExpect(status().isForbidden());
        long another = create();
        assertThatThrownBy(() -> auctions.reportBid(another, first.id(), seller, "Problem"))
                .isInstanceOf(NotFoundException.class);
        auctions.reportBid(id, first.id(), seller, "Podejrzana oferta");
        auctions.reportBid(id, first.id(), seller, "Duplikat");
        auctions.reportBid(id, second.id(), seller, "Kolejna oferta");
        auctions.reportBid(id, first.id(), admin, "Zgłoszenie administratora");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auction_reports WHERE auction_id=?", Long.class, id))
                .isEqualTo(3);
        auctions.report(id, buyer, "Problem z aukcją");
        auctions.report(id, buyer, "Ponowienie");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM auction_reports WHERE auction_id=? AND bid_id IS NULL", Long.class, id))
                .isEqualTo(1);
    }

    @Test
    void reviewingBidReportCanAtomicallyInvalidateAndResolve() {
        long id = create();
        auctions.bid(id, bid(1000), buyer);
        var top = auctions.bid(id, bid(1100), other);
        auctions.reportBid(id, top.id(), seller, "Podejrzenie manipulacji");
        long report = jdbc.queryForObject("SELECT id FROM auction_reports WHERE auction_id=?", Long.class, id);
        var row = moderation.page("reports", 1, "OPEN", admin).content().stream()
                .filter(r -> ((Number) r.get("id")).longValue() == report)
                .findFirst()
                .orElseThrow();
        assertThat(row.get("bid_id")).isEqualTo(top.id());
        assertThat(row.get("bidder_name")).isEqualTo(other.getDisplayName());
        assertThatThrownBy(() -> moderation.reviewReport(report, buyer, "Decyzja", true))
                .isInstanceOf(ForbiddenOperationException.class);
        moderation.reviewReport(report, admin, "Potwierdzone nadużycie", true);
        assertThat(auctions.get(id, seller).highestAmount()).isEqualTo(1000);
        assertThat(jdbc.queryForObject(
                        "SELECT resolved_at IS NOT NULL FROM auction_reports WHERE id=?", Boolean.class, report))
                .isTrue();
        assertThat(moderation.page("reports", 1, "OPEN", admin).content())
                .noneMatch(r -> ((Number) r.get("id")).longValue() == report);
        assertThatThrownBy(() -> moderation.reviewReport(report, admin, "Powtórka", true))
                .isInstanceOf(NotFoundException.class);
        auctions.report(id, buyer, "Cała aukcja");
        long general = jdbc.queryForObject(
                "SELECT id FROM auction_reports WHERE auction_id=? AND bid_id IS NULL", Long.class, id);
        assertThatThrownBy(() -> moderation.reviewReport(general, admin, "Decyzja", true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject(
                        "SELECT resolved_at IS NULL FROM auction_reports WHERE id=?", Boolean.class, general))
                .isTrue();
    }

    @Test
    void bidHistoryAndReportsHaveWorkingPageBoundaries() {
        long id = create();
        jdbc.update(
                "INSERT INTO auction_bids(auction_id,user_id,amount,currency,accepted_at,idempotency_key) SELECT ?,?,1000+n,'PLN',clock_timestamp(),gen_random_uuid() FROM generate_series(1,31) n",
                id,
                buyer.getId());
        assertThat(auctions.bids(id, 1, seller).content()).hasSize(30);
        var second = auctions.bids(id, 2, seller);
        assertThat(second.content()).hasSize(1);
        assertThat(second.last()).isTrue();
        List<Long> bids = jdbc.queryForList(
                "SELECT id FROM auction_bids WHERE auction_id=? ORDER BY id LIMIT 21", Long.class, id);
        for (long bid : bids) auctions.reportBid(id, bid, seller, "Test stronicowania");
        var page = moderation.page("reports", 1, "ALL", admin);
        assertThat(page.content()).hasSize(20);
        assertThat(page.last()).isFalse();
        var next = moderation.page("reports", 2, "ALL", admin);
        assertThat(next.content()).isNotEmpty();
        Set<Object> ids = new HashSet<>();
        page.content().forEach(r -> ids.add(r.get("id")));
        assertThat(next.content()).noneMatch(r -> ids.contains(r.get("id")));
    }

    @Test
    void adminSummaryReturnsOnlyCountsAndRejectsOtherUsers() throws Exception {
        mvc.perform(get("/api/admin/stats").with(user(buyer))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/stats").with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.listings")
                        .value(jdbc.queryForObject("SELECT count(*) FROM listings", Integer.class)))
                .andExpect(jsonPath("$.users").value(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)));
    }
}
