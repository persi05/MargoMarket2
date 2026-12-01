package com.margomarket.user;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PublicNamesTest {

    @Test
    void hidesLegacyEmailAndMissingNames() {
        User user = new User();
        user.setId(5L);
        user.setDisplayName("mail@example.com");
        assertThat(PublicNames.name(user)).isEqualTo("Gracz 5");

        user.setDisplayName(null);
        assertThat(PublicNames.name(user)).isEqualTo("Gracz 5");
    }

    @Test
    void preservesPublicDisplayName() {
        User user = new User();
        user.setDisplayName("Wojownik");
        assertThat(PublicNames.name(user)).isEqualTo("Wojownik");
    }
}
