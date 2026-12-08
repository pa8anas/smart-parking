package dev.smartparking.parking;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ParkingControllerTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ParkingController(new ParkingCatalog())).build();

    @Test
    void searchesNameAddressAndCityCaseInsensitively() throws Exception {
        for (String query : new String[]{"SYNT", " FilelliNON ", "Athens"}) {
            mvc.perform(get("/api/parkings").param("q", query))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(1));
        }
        mvc.perform(get("/api/parkings").param("q", "unlisted"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void omittedAndBlankQueriesListTheCatalog() throws Exception {
        mvc.perform(get("/api/parkings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)));
        mvc.perform(get("/api/parkings").param("q", " "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)));
    }

    @Test
    void listsSpacesForOneLotAndLooksThemUpById() throws Exception {
        mvc.perform(get("/api/parkings/2/spaces"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(4))
                .andExpect(jsonPath("$[1].parkingId").value(2));
        mvc.perform(get("/api/spaces/4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parkingId").value(2))
                .andExpect(jsonPath("$.label").value("B-01"));
    }

    @Test
    void returnsJsonErrorsForMissingResourcesAndInvalidIds() throws Exception {
        for (String route : new String[]{"/api/spaces/9999", "/api/parkings/9999/spaces"}) {
            mvc.perform(get(route))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.message").isString());
        }
        for (String route : new String[]{"/api/spaces/0", "/api/parkings/invalid/spaces"}) {
            mvc.perform(get(route))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isString());
        }
    }
}
