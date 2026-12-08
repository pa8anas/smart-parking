package dev.smartparking.parking;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class NearbyControllerTest {
    private static final String CENTER = "\"center\":{\"latitude\":37.97349,\"longitude\":23.73333}";
    private final StreetOccupancy occupancy = mock(StreetOccupancy.class);
    private final ParkingCatalog catalog = new ParkingCatalog();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ParkingController(catalog),
            new NearbyController(catalog, new StreetCatalog(), occupancy)).build();

    @Test
    void nearbyUsesRadiusLimitAndDeterministicDistanceOrder() throws Exception {
        mvc.perform(nearby(CENTER + ",\"radiusMeters\":1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].distanceMeters").value(0))
                .andExpect(jsonPath("$[1].id").value(2));
        mvc.perform(nearby(CENTER + ",\"radiusMeters\":1000,\"limit\":1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(nearby(CENTER + ",\"radiusMeters\":100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void rejectsOutOfRangeOrMissingCoordinatesAndOptions() throws Exception {
        for (String json : new String[]{"\"center\":{\"latitude\":91,\"longitude\":0}",
                "\"center\":{\"latitude\":0,\"longitude\":181}",
                "\"center\":{\"latitude\":0}", "\"center\":{\"latitude\":1e309,\"longitude\":0}",
                CENTER + ",\"radiusMeters\":0", CENTER + ",\"limit\":21"}) {
            mvc.perform(nearby(json)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isString());
        }
    }

    @Test
    void streetUsesAthensScheduleAndShowsSimulatedAndUnknownSpots() throws Exception {
        var timestamp = Instant.parse("2030-06-03T09:00:00Z");
        when(occupancy.current(1001)).thenReturn(new StreetOccupancy.Reading(1001, "FREE", timestamp, "simulator"));
        when(occupancy.current(1002)).thenReturn(StreetOccupancy.Reading.unknown(1002));
        mvc.perform(street("2030-06-03T05:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(101))
                .andExpect(jsonPath("$[0].permitted").value(true))
                .andExpect(jsonPath("$[0].demo").value(true))
                .andExpect(jsonPath("$[0].geometry", hasSize(3)))
                .andExpect(jsonPath("$[0].schedule.opensAt").value("08:00"))
                .andExpect(jsonPath("$[0].schedule.timeZone").value("Europe/Athens"))
                .andExpect(jsonPath("$[0].spaces[0].state").value("FREE"))
                .andExpect(jsonPath("$[0].spaces[0].source").value("simulator"))
                .andExpect(jsonPath("$[0].spaces[0].simulated").value(true))
                .andExpect(jsonPath("$[0].spaces[1].state").value("UNKNOWN"))
                .andExpect(jsonPath("$[0].spaces[1].simulated").value(false));
        for (String closed : new String[]{"2030-06-03T17:00:00Z", "2030-06-02T12:00:00+03:00"}) {
            mvc.perform(street(closed)).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].permitted").value(false));
        }
        mvc.perform(street("2030-06-03T08:00")).andExpect(status().isBadRequest());
    }

    @Test
    void streetIdsAreAvailableForTelemetryOnly() throws Exception {
        mvc.perform(get("/api/street-spaces/1001")).andExpect(status().isOk())
                .andExpect(jsonPath("$.parkingId").value(101));
        mvc.perform(get("/api/spaces/1001")).andExpect(status().isNotFound());
        mvc.perform(get("/api/street-spaces/1")).andExpect(status().isNotFound());
    }

    private static RequestBuilder nearby(String contents) {
        return post("/api/parkings/nearby").contentType(MediaType.APPLICATION_JSON).content("{" + contents + "}");
    }

    private static RequestBuilder street(String at) {
        return post("/api/street-zones/nearby").contentType(MediaType.APPLICATION_JSON)
                .content("{" + CENTER + ",\"radiusMeters\":100,\"at\":\"" + at + "\"}");
    }
}
