package ma.rdvsante.demo;

import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Garde l'agenda de la démonstration ouvert sur les sept jours à venir.
 *
 * <p>Le jeu de démonstration (V900) est une migration : il ne s'exécute
 * qu'UNE fois. Ses créneaux couvraient la semaine de la mise en ligne, puis
 * plus rien — le site répondait, mais personne ne pouvait plus réserver.
 *
 * <p>Le renouvellement passe au démarrage, donc à chaque réveil de
 * l'hébergement gratuit, puis toutes les heures. Il ne fait qu'ajouter :
 * aucun créneau ni rendez-vous existant n'est modifié ou supprimé. Rejoué, il
 * n'ajoute rien, grâce à la contrainte d'exclusion de la table.
 *
 * <p>{@code @Lazy(false)} est indispensable : l'image active l'initialisation
 * paresseuse, et aucun autre composant ne réclame celui-ci. Sans l'annotation,
 * il ne serait jamais construit, et sa tâche jamais planifiée.
 */
@Component
@Lazy(false)
class RenouvellementAgenda {

    private static final Logger log = LoggerFactory.getLogger(RenouvellementAgenda.class);

    /** Sept jours à venir, 9 h – 13 h heure du Maroc, par tranches de 20 minutes. */
    private static final String JOURS_SUIVANTS = """
            INSERT INTO creneau (id, praticien_id, debut, fin)
            SELECT gen_random_uuid(), p.id,
                   base + pas * INTERVAL '20 minutes',
                   base + (pas + 1) * INTERVAL '20 minutes'
            FROM praticien p
            CROSS JOIN generate_series(1, 7) AS jour
            CROSS JOIN generate_series(0, 11) AS pas
            CROSS JOIN LATERAL (
                SELECT (date_trunc('day', now() AT TIME ZONE 'Africa/Casablanca')
                        + jour * INTERVAL '1 day' + INTERVAL '9 hours')
                       AT TIME ZONE 'Africa/Casablanca'
            ) AS calcul(base)
            ON CONFLICT DO NOTHING
            """;

    /**
     * Le reste d'aujourd'hui, dès l'heure ronde suivante, pour les praticiens
     * qui n'ont plus aucun créneau à venir ce jour : un visiteur du soir doit
     * pouvoir suivre le parcours jusqu'à la salle d'attente.
     */
    private static final String AUJOURD_HUI = """
            WITH fenetre AS (
                SELECT date_trunc('hour', now()) + INTERVAL '1 hour' AS base,
                       (date_trunc('day', now() AT TIME ZONE 'Africa/Casablanca')
                        + INTERVAL '1 day') AT TIME ZONE 'Africa/Casablanca' AS minuit
            )
            INSERT INTO creneau (id, praticien_id, debut, fin)
            SELECT gen_random_uuid(), p.id,
                   f.base + pas * INTERVAL '20 minutes',
                   f.base + (pas + 1) * INTERVAL '20 minutes'
            FROM praticien p
            CROSS JOIN fenetre f
            CROSS JOIN generate_series(0, 11) AS pas
            WHERE f.base + pas * INTERVAL '20 minutes' < f.minuit
              AND NOT EXISTS (
                  SELECT 1 FROM creneau c
                  WHERE c.praticien_id = p.id AND c.debut >= now() AND c.debut < f.minuit
              )
            ON CONFLICT DO NOTHING
            """;

    /**
     * Quatre patients fictifs attendus aujourd'hui chez le Dr Benali, si son
     * agenda du jour est vide. Sans eux, le secrétariat n'a rien à pointer.
     */
    private static final String PATIENTS_ATTENDUS = """
            WITH jour AS (
                SELECT date_trunc('day', now() AT TIME ZONE 'Africa/Casablanca') AS debut
            ), bornes AS (
                SELECT debut AT TIME ZONE 'Africa/Casablanca' AS matin,
                       (debut + INTERVAL '1 day') AT TIME ZONE 'Africa/Casablanca' AS minuit
                FROM jour
            ), places AS (
                SELECT c.id, row_number() OVER (ORDER BY c.debut) AS rang
                FROM creneau c CROSS JOIN bornes b
                WHERE c.praticien_id = 'aaaaaaaa-0001-4000-8000-000000000001'
                  AND c.debut >= now() AND c.debut < b.minuit
            )
            INSERT INTO rendez_vous (id, creneau_id, patient_id, patient_nom, patient_telephone, statut)
            SELECT gen_random_uuid(), p.id, gen_random_uuid(), attendu.nom, attendu.tel, 'CONFIRME'
            FROM (VALUES
                ('Yassine Berrada',  '0661000011', 1),
                ('Meryem Haddad',    '0662000022', 2),
                ('Hicham Sbai',      '0663000033', 3),
                ('Loubna Cherkaoui', '0664000044', 4)
            ) AS attendu(nom, tel, rang)
            JOIN places p ON p.rang = attendu.rang
            WHERE NOT EXISTS (
                SELECT 1 FROM rendez_vous r
                JOIN creneau c ON c.id = r.creneau_id
                CROSS JOIN bornes b
                WHERE c.praticien_id = 'aaaaaaaa-0001-4000-8000-000000000001'
                  AND c.debut >= b.matin AND c.debut < b.minuit
            )
            ON CONFLICT DO NOTHING
            """;

    private final JdbcTemplate jdbc;

    RenouvellementAgenda(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    @Transactional
    public void renouveler() {
        int creneaux = jdbc.update(JOURS_SUIVANTS) + jdbc.update(AUJOURD_HUI);
        int patients = jdbc.update(PATIENTS_ATTENDUS);

        if (creneaux + patients > 0) {
            log.info("Agenda de démonstration renouvelé : {} créneau(x), {} rendez-vous",
                    creneaux, patients);
        }
    }
}
