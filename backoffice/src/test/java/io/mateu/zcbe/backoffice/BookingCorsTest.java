package io.mateu.zcbe.backoffice;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** CORS of the booking API: the demo site (and its previews, and localhost) are accepted, other origins get 403. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class BookingCorsTest {

    @Autowired
    WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    private MvcResult prebook(String origin) throws Exception {
        return mvc.perform(post("/v2/hotel/prebook").header("Origin", origin).contentType("application/json")
                .content("{\"rateId\":\"not-a-rate\"}")).andReturn();
    }

    @Test
    void theDemoSiteItsPreviewsAndLocalhostAreAccepted() throws Exception {
        for (String origin : new String[]{"https://zcbe-demo.netlify.app", "https://64f1a2b3c4--zcbe-demo.netlify.app",
                "http://localhost:5173", "http://127.0.0.1:8080"}) {
            MvcResult r = prebook(origin);
            assertNotEquals(403, r.getResponse().getStatus(), origin + ": " + r.getResponse().getContentAsString());
            assertEquals(origin, r.getResponse().getHeader("Access-Control-Allow-Origin"), origin);
        }
        MvcResult pre = mvc.perform(options("/v2/hotel/prebook").header("Origin", "https://zcbe-demo.netlify.app")
                .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "content-type")).andReturn();
        assertEquals(200, pre.getResponse().getStatus());
        assertEquals("https://zcbe-demo.netlify.app", pre.getResponse().getHeader("Access-Control-Allow-Origin"));
        MvcResult read = mvc.perform(get("/v2/hotel/booking").param("bookingId", "TEST-NOPE")
                .header("Origin", "https://zcbe-demo.netlify.app")).andReturn();
        assertNotEquals(403, read.getResponse().getStatus());
    }

    @Test
    void foreignOriginsAreRejected() throws Exception {
        for (String origin : new String[]{"https://evil.example.com", "https://zcbe-demo.netlify.app.evil.example.com",
                "https://other-site.netlify.app", "http://zcbe-demo.netlify.app"}) {
            MvcResult r = prebook(origin);
            assertEquals(403, r.getResponse().getStatus(), origin);
            assertNull(r.getResponse().getHeader("Access-Control-Allow-Origin"), origin);
        }
    }
}
