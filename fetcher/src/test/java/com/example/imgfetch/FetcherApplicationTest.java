package com.example.imgfetch;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.client.RestClient;

@SpringBootTest
class FetcherApplicationTest {

    @Autowired
    FetcherProperties properties;

    @Autowired
    OpenverseClient client;

    @Autowired
    RestClient.Builder builder;

    @Test
    void contextStartsAndBindsDefaults() {
        assertThat(client).isNotNull();
        assertThat(builder).isNotNull();
        assertThat(properties.baseUrl()).isEqualTo("https://api.openverse.org");
        assertThat(properties.perClass()).isEqualTo(25);
        assertThat(properties.maxPages()).isEqualTo(5);
        assertThat(properties.pacing()).isEqualTo(Duration.ofSeconds(1));
        assertThat(properties.dataDir()).isEqualTo("../data");
        assertThat(properties.classes()).hasSize(21).doesNotHaveDuplicates().doesNotContain("banana")
                .startsWith("dog", "cat", "horse").endsWith("lighthouse", "tractor");
    }
}
