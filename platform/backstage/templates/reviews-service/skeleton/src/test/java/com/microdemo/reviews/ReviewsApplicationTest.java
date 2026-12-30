package com.microdemo.reviews;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "management.tracing.export.enabled=false",
        "management.otlp.tracing.export.enabled=false",
        "management.otlp.metrics.export.enabled=false"
})
@AutoConfigureMockMvc
class ReviewsApplicationTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ObjectMapper objectMapper;

    @Test
    void healthEndpointIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    @Test
    void openApiDocumentIsExposed() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").exists());
    }

    @Test
    void postRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/reviews")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":\"book-1\",\"rating\":5,\"reviewer\":\"Asha\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void createsListsAndFetchesReviews() throws Exception {
        String body = mockMvc.perform(post("/reviews")
                        .with(SecurityMockMvcRequestPostProcessors.jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":\"book-1\",\"rating\":5,\"reviewer\":\"Asha\",\"comment\":\"Great read\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bookId").value("book-1"))
                .andExpect(jsonPath("$.rating").value(5))
                .andReturn().getResponse().getContentAsString();
        JsonNode created = objectMapper.readTree(body);
        String id = created.path("id").asText();

        mockMvc.perform(get("/reviews").param("bookId", "book-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id));
        mockMvc.perform(get("/reviews/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewer").value("Asha"));
    }

    @Test
    void rejectsInvalidReviewAndUnknownId() throws Exception {
        mockMvc.perform(post("/reviews")
                        .with(SecurityMockMvcRequestPostProcessors.jwt())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":\"book-1\",\"rating\":9,\"reviewer\":\"Asha\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/reviews/{id}", "00000000-0000-0000-0000-000000000001"))
                .andExpect(status().isNotFound());
    }
}
