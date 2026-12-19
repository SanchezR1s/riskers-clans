package com.cobblegames.clans.mission;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 0.1.6.2: EXPLORADORES = distinct species/form captured per week, keyed from the POKEMON_CAPTURED Pokemon (reflective getters). */
class ExploradoresKeyTest {
    public static final class Id {
        private final String s;
        Id(String s) { this.s = s; }
        @Override public String toString() { return s; }
    }
    public static final class Species {
        private final Id id;
        Species(String id) { this.id = id == null ? null : new Id(id); }
        public Id getResourceIdentifier() { return id; }
    }
    public static final class Form {
        private final String name;
        Form(String name) { this.name = name; }
        public String getName() { return name; }
    }
    public static final class Pokemon {
        private final Species species;
        private final Form form;
        Pokemon(String species, String form) { this.species = new Species(species); this.form = form == null ? null : new Form(form); }
        public Species getSpecies() { return species; }
        public Form getForm() { return form; }
    }

    @Test
    void keyIsSpeciesPlusLowercaseForm() {
        assertEquals("cobblemon:vulpix#alola", CobblemonMissionHooks.speciesFormKey(new Pokemon("cobblemon:vulpix", "Alola")));
        assertEquals("cobblemon:pikachu#normal", CobblemonMissionHooks.speciesFormKey(new Pokemon("cobblemon:pikachu", "Normal")));
    }

    @Test
    void missingFormStillCountsTheSpecies() {
        assertEquals("cobblemon:eevee#", CobblemonMissionHooks.speciesFormKey(new Pokemon("cobblemon:eevee", null)));
    }

    @Test
    void noSpeciesIdMeansNoCredit() {
        assertNull(CobblemonMissionHooks.speciesFormKey(new Pokemon(null, "Normal")));
        assertNull(CobblemonMissionHooks.speciesFormKey(null));
    }

    @Test
    void sameSpeciesFormDedupsPerPlayerButFormsAndPlayersDiffer() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        String alola = CobblemonMissionHooks.speciesFormKey(new Pokemon("cobblemon:vulpix", "Alola"));
        String normal = CobblemonMissionHooks.speciesFormKey(new Pokemon("cobblemon:vulpix", "Normal"));
        assertEquals(DedupKeys.of(a, alola), DedupKeys.of(a, CobblemonMissionHooks.speciesFormKey(new Pokemon("cobblemon:vulpix", "alola"))));
        assertNotEquals(DedupKeys.of(a, alola), DedupKeys.of(a, normal));
        assertNotEquals(DedupKeys.of(a, alola), DedupKeys.of(b, alola));
    }
}
