package ma.rdvsante.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.DriverManager;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import ma.rdvsante.rendezvous.service.ServiceCatalogue;

/**
 * Rejoue la panne : une démonstration mise en ligne il y a longtemps, dont
 * tous les créneaux sont passés, et qui se réveille.
 *
 * <p>L'initialisation paresseuse est activée comme dans l'image : c'est elle
 * qui pourrait empêcher la tâche d'être planifiée, sans le moindre message.
 */
@SpringBootTest(properties = "spring.main.lazy-initialization=true")
class RenouvellementAgendaIT {

    private static final UUID DR_BENALI = UUID.fromString("aaaaaaaa-0001-4000-8000-000000000001");
    private static final ZoneId MAROC = ZoneId.of("Africa/Casablanca");

    private static final PostgreSQLContainer BASE =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void baseDontLesCreneauxSontPasses(DynamicPropertyRegistry proprietes) throws Exception {
        BASE.start();
        Migrations.appliquer(BASE.getJdbcUrl(), BASE.getUsername(), BASE.getPassword());
        try (var connexion = DriverManager.getConnection(
                BASE.getJdbcUrl(), BASE.getUsername(), BASE.getPassword());
             var requete = connexion.createStatement()) {
            requete.executeUpdate("UPDATE creneau SET debut = debut - INTERVAL '90 days', "
                    + "fin = fin - INTERVAL '90 days'");
        }
        proprietes.add("spring.datasource.url", BASE::getJdbcUrl);
        proprietes.add("spring.datasource.username", BASE::getUsername);
        proprietes.add("spring.datasource.password", BASE::getPassword);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ServiceCatalogue catalogue;

    @Autowired
    private RenouvellementAgenda renouvellement;

    @Test
    @DisplayName("Au réveil, les sept jours suivants redeviennent réservables, sans doublon")
    void rouvreLAgenda() {
        // Rien n'est appelé ici : c'est la tâche planifiée qui doit agir.
        LocalDate aujourdhui = LocalDate.now(MAROC);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            for (int jour = 1; jour <= 7; jour++) {
                assertThat(catalogue.creneauxLibres(DR_BENALI, aujourdhui.plusDays(jour)))
                        .as("jour J+%d", jour).hasSize(12);
            }
        });

        long creneaux = compter("creneau");
        long rendezVous = compter("rendez_vous");

        renouvellement.renouveler();

        assertThat(compter("creneau")).isEqualTo(creneaux);
        assertThat(compter("rendez_vous")).isEqualTo(rendezVous);
    }

    private long compter(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }
}
