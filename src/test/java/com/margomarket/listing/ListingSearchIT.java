package com.margomarket.listing;

import com.margomarket.catalog.internal.ItemCatalogImporter;
import com.margomarket.listing.auction.AuctionScheduler;
import com.margomarket.listing.gold.GoldListingRequest;
import com.margomarket.listing.gold.GoldListingService;
import com.margomarket.user.User;
import com.margomarket.user.internal.UserRepository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.*;
import java.util.function.Consumer;

/** The public search builds its conditions from the filters given, so each filter is checked against a real database. */
@SpringBootTest
@ActiveProfiles("auction-test")
@Testcontainers
class ListingSearchIT {
    @Container
    static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:17-alpine")
            .withTmpFs(Map.of("/var/lib/postgresql/data", "rw")).withStartupTimeout(java.time.Duration.ofMinutes(3));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
    }

    @MockBean ItemCatalogImporter importer;
    @MockBean AuctionScheduler scheduler;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired ListingService listings;
    @Autowired GoldListingService gold;

    long server1, server2, type1, type2, rarity1, rarity2, pln, other;
    long sword, axe, boundBow, sold, gold1;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM listings");
        List<Long> servers = jdbc.queryForList("SELECT id FROM servers ORDER BY id LIMIT 2", Long.class);
        List<Long> types = jdbc.queryForList("SELECT id FROM item_types ORDER BY id LIMIT 2", Long.class);
        List<Long> rarities = jdbc.queryForList("SELECT id FROM rarities ORDER BY id LIMIT 2", Long.class);
        server1 = servers.get(0); server2 = servers.get(1);
        type1 = types.get(0); type2 = types.get(1);
        rarity1 = rarities.get(0); rarity2 = rarities.get(1);
        pln = jdbc.queryForObject("SELECT id FROM currencies WHERE lower(name)='pln'", Long.class);
        other = jdbc.queryForObject("SELECT id FROM currencies WHERE lower(name)<>'pln' ORDER BY id LIMIT 1", Long.class);
        User owner = account();
        sword = listing(owner, "Miecz Ognia", server1, type1, rarity1, 10, false, pln, "active");
        axe = listing(owner, "Topór lodu", server2, type2, rarity2, 150, false, other, "active");
        boundBow = listing(owner, "Łuk MIECZNIKA", server1, type2, rarity1, 300, true, pln, "active");
        sold = listing(owner, "Miecz sprzedany", server1, type1, rarity1, 10, false, pln, "sold");
        gold1 = gold.create(new GoldListingRequest(server1, 1_000_000L, "M_PER_PLN", 1_000_000L, 100L, null), owner).getId();
    }

    @Test
    void withoutFiltersListsActiveFixedPriceItemsNewestFirst() {
        assertThat(search(f -> {})).containsExactly(boundBow, axe, sword);
    }

    @Test
    void searchTextIsACaseInsensitiveSubstring() {
        assertThat(search(f -> f.setSearch("  miecz "))).containsExactly(boundBow, sword);
    }

    @Test
    void wildcardCharactersAreSearchedLiterally() {
        assertThat(search(f -> f.setSearch("%"))).isEmpty();
        assertThat(search(f -> f.setSearch("_"))).isEmpty();
        long percent = listing(account(), "Pierścień 100% mocy", server1, type1, rarity1, 10, false, pln, "active");
        assertThat(search(f -> f.setSearch("100%"))).containsExactly(percent);
    }

    @Test
    void eachFilterNarrowsTheResults() {
        assertThat(search(f -> f.setServerId(server2))).containsExactly(axe);
        assertThat(search(f -> f.setItemTypeId(type1))).containsExactly(sword);
        assertThat(search(f -> f.setRarityId(rarity2))).containsExactly(axe);
        assertThat(search(f -> f.setBound(false))).containsExactly(axe, sword);
        assertThat(search(f -> f.setBound(true))).containsExactly(boundBow);
        assertThat(search(f -> f.setCurrencyId(other))).containsExactly(axe);
        assertThat(search(f -> f.setMinLevel(100))).containsExactly(boundBow, axe);
        assertThat(search(f -> f.setMaxLevel(150))).containsExactly(axe, sword);
        assertThat(search(f -> { f.setMinLevel(100); f.setMaxLevel(200); })).containsExactly(axe);
    }

    @Test
    void filtersCombine() {
        assertThat(search(f -> { f.setSearch("miecz"); f.setServerId(server1); f.setBound(false); }))
                .containsExactly(sword);
        assertThat(search(f -> { f.setServerId(server2); f.setCurrencyId(pln); })).isEmpty();
    }

    @Test
    void goldAndSoldListingsAreNeverShown() {
        assertThat(search(f -> f.setServerId(server1))).doesNotContain(gold1, sold);
        assertThat(search(f -> f.setCurrencyId(pln))).doesNotContain(gold1, sold);
    }

    List<Long> search(Consumer<ListingFilter> setup) {
        var f = new ListingFilter();
        setup.accept(f);
        return listings.searchActiveListings(f).map(Listing::getId).getContent();
    }

    long listing(User owner, String name, long server, long type, long rarity, int level, boolean bound, long currency, String status) {
        return jdbc.queryForObject("""
                INSERT INTO listings(user_id,item_name,item_type_id,level,rarity_id,is_bound,price,currency_id,server_id,contact,status_id,created_at)
                VALUES (?,?,?,?,?,?,100,?,?,'',(SELECT id FROM listing_statuses WHERE name=?),
                    localtimestamp + (SELECT count(*) FROM listings) * interval '1 minute')
                RETURNING id
                """, Long.class, owner.getId(), name, type, level, rarity, bound, currency, server, status);
    }

    User account() {
        String name = "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        long id = jdbc.queryForObject("""
                INSERT INTO users(email,username,display_name,password,role_id,email_verified,created_at)
                VALUES (?,?,?,'unused',(SELECT id FROM roles WHERE name='user'),true,localtimestamp-interval '2 days') RETURNING id
                """, Long.class, name + "@example.invalid", name, name);
        return users.findById(id).orElseThrow();
    }
}
