package com.example.imgfetch;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(FetchJobController.class)
class FetchJobControllerTest {

    @Autowired
    MockMvc mvc;

    @MockitoBean
    FetchJobService service;

    private static FetchJob job() {
        return new FetchJob("job-1", List.of("dog"), 25);
    }

    @Test
    void postWithoutBodyStartsJobWithDefaults() throws Exception {
        when(service.start(null, null)).thenReturn(job());

        mvc.perform(post("/api/fetch-jobs"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value("job-1"));
    }

    @Test
    void postWithBodyPassesClassesAndPerClass() throws Exception {
        when(service.start(List.of("dog", "cat"), 10)).thenReturn(job());

        mvc.perform(post("/api/fetch-jobs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"classes\":[\"dog\",\"cat\"],\"perClass\":10}"))
                .andExpect(status().isAccepted());
        verify(service).start(List.of("dog", "cat"), 10);
    }

    @Test
    void postWithEmptyObjectIsAccepted() throws Exception {
        when(service.start(null, null)).thenReturn(job());

        mvc.perform(post("/api/fetch-jobs").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isAccepted());
    }

    @Test
    void perClassOutOfRangeIsBadRequest() throws Exception {
        for (String bad : new String[] {"0", "-1", "101"}) {
            mvc.perform(post("/api/fetch-jobs").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"perClass\":" + bad + "}"))
                    .andExpect(status().isBadRequest());
        }
        verify(service, never()).start(any(), any());
    }

    @Test
    void perClassBoundsAreAccepted() throws Exception {
        when(service.start(any(), eq(1))).thenReturn(job());
        when(service.start(any(), eq(100))).thenReturn(job());

        for (String ok : new String[] {"1", "100"}) {
            mvc.perform(post("/api/fetch-jobs").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"perClass\":" + ok + "}"))
                    .andExpect(status().isAccepted());
        }
    }

    @Test
    void blankClassNameIsBadRequest() throws Exception {
        mvc.perform(post("/api/fetch-jobs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"classes\":[\"dog\",\" \"]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void malformedJsonIsBadRequest() throws Exception {
        mvc.perform(post("/api/fetch-jobs").contentType(MediaType.APPLICATION_JSON).content("{oops"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void secondJobIsConflict() throws Exception {
        when(service.start(null, null)).thenThrow(new JobAlreadyRunningException());

        mvc.perform(post("/api/fetch-jobs")).andExpect(status().isConflict());
    }

    @Test
    void getKnownJobReturnsStatusAndCounts() throws Exception {
        FetchJob job = job();
        job.update("dog", new ClassResult(5, 2, 1, null));
        when(service.find("job-1")).thenReturn(Optional.of(job));

        mvc.perform(get("/api/fetch-jobs/job-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobId").value("job-1"))
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.saved").value(5))
                .andExpect(jsonPath("$.existing").value(2))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.classes.dog.saved").value(5));
    }

    @Test
    void getUnknownJobIsNotFound() throws Exception {
        when(service.find("nope")).thenReturn(Optional.empty());

        mvc.perform(get("/api/fetch-jobs/nope")).andExpect(status().isNotFound());
    }
}
