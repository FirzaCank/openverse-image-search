package com.example.imgfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

class OpenverseClientTest {

    private static final String BASE = "https://api.test";
    private static final String ID = "a3565050-50dc-4a57-8986-dc6bc3d8af48";

    private MockRestServiceServer server;
    private OpenverseClient client;
    private final RecordingSleeper sleeper = new RecordingSleeper();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        FetcherProperties props = new FetcherProperties(BASE, List.of("dog"), 25, 5, Duration.ZERO, "unused");
        client = new OpenverseClient(builder, props, new HttpRetry(sleeper, () -> 0));
    }

    private static final String SEARCH_JSON = """
            {"result_count": 240, "page_count": 12, "page_size": 20, "page": 1,
             "results": [
               {"id": "a3565050-50dc-4a57-8986-dc6bc3d8af48", "title": "A cute Dog 4", "creator": "Chen Vision",
                "license": "by-nc", "license_url": "https://creativecommons.org/licenses/by-nc/2.0/",
                "foreign_landing_url": "https://www.flickr.com/photos/1/2", "url": "https://x/y.jpg",
                "filetype": null, "mature": false,
                "tags": [{"name": "dog", "accuracy": null, "unstable__provider": "flickr"}, {"name": "pet"}]},
               {"id": "b0000000-0000-0000-0000-000000000000", "title": null, "creator": null, "license": "cc0",
                "license_url": null, "foreign_landing_url": null, "tags": null}
             ]}
            """;

    @Test
    void searchBuildsExpectedUrlAndMapsJson() {
        server.expect(requestTo(BASE + "/v1/images/?q=dog&page=2&page_size=20&mature=false"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("User-Agent", "image-search-fetcher/0.1"))
                .andRespond(withSuccess(SEARCH_JSON, MediaType.APPLICATION_JSON));

        SearchPage page = client.search("dog", 2);

        assertThat(page.pageCount()).isEqualTo(12);
        assertThat(page.results()).hasSize(2);
        ImageHit first = page.results().get(0);
        assertThat(first.id()).isEqualTo(ID);
        assertThat(first.title()).isEqualTo("A cute Dog 4");
        assertThat(first.creator()).isEqualTo("Chen Vision");
        assertThat(first.license()).isEqualTo("by-nc");
        assertThat(first.licenseUrl()).isEqualTo("https://creativecommons.org/licenses/by-nc/2.0/");
        assertThat(first.landingUrl()).isEqualTo("https://www.flickr.com/photos/1/2");
        assertThat(first.tags()).extracting(ImageHit.Tag::name).containsExactly("dog", "pet");
        ImageHit second = page.results().get(1);
        assertThat(second.title()).isNull();
        assertThat(second.tags()).isNull();
        server.verify();
    }

    @Test
    void searchEncodesSpacesInClassName() {
        server.expect(requestTo(BASE + "/v1/images/?q=polar%20bear&page=1&page_size=20&mature=false"))
                .andRespond(withSuccess("{\"page_count\": 0, \"results\": []}", MediaType.APPLICATION_JSON));
        assertThat(client.search("polar bear", 1).results()).isEmpty();
        server.verify();
    }

    @Test
    void searchWithMissingResultsGivesEmptyList() {
        server.expect(requestTo(BASE + "/v1/images/?q=dog&page=1&page_size=20&mature=false"))
                .andRespond(withSuccess("{\"page_count\": 0}", MediaType.APPLICATION_JSON));
        assertThat(client.search("dog", 1).results()).isEmpty();
    }

    @Test
    void searchRetriesOn429() {
        String url = BASE + "/v1/images/?q=dog&page=1&page_size=20&mature=false";
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "1"));
        server.expect(requestTo(url)).andRespond(withSuccess(SEARCH_JSON, MediaType.APPLICATION_JSON));
        assertThat(client.search("dog", 1).results()).hasSize(2);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofSeconds(1));
        server.verify();
    }

    private void expectThumbnail(MediaType type, byte[] body) {
        server.expect(requestTo(BASE + "/v1/images/" + ID + "/thumb/"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(body, type));
    }

    @Test
    void thumbnailExtensionComesFromContentType() {
        byte[] bytes = {1, 2, 3};
        String[][] cases = {{"image/jpeg", "jpg"}, {"image/png", "png"}, {"image/webp", "webp"},
                {"image/gif", "gif"}};
        for (String[] c : cases) {
            server.reset();
            expectThumbnail(MediaType.parseMediaType(c[0]), bytes);
            Thumbnail thumbnail = client.downloadThumbnail(ID);
            assertThat(thumbnail.extension()).as(c[0]).isEqualTo(c[1]);
            assertThat(thumbnail.bytes()).isEqualTo(bytes);
        }
    }

    @Test
    void thumbnailContentTypeParametersAreIgnored() {
        expectThumbnail(MediaType.parseMediaType("image/jpeg; charset=utf-8"), new byte[] {1});
        assertThat(client.downloadThumbnail(ID).extension()).isEqualTo("jpg");
    }

    @Test
    void thumbnailRejectsSvgHtmlAndMissingType() {
        for (String type : List.of("image/svg+xml", "text/html", "application/octet-stream")) {
            server.reset();
            expectThumbnail(MediaType.parseMediaType(type), new byte[] {1});
            assertThatThrownBy(() -> client.downloadThumbnail(ID))
                    .as(type)
                    .isInstanceOf(UnsupportedImageTypeException.class);
        }
        server.reset();
        server.expect(requestTo(BASE + "/v1/images/" + ID + "/thumb/")).andRespond(withSuccess(new byte[] {1}, null));
        assertThatThrownBy(() -> client.downloadThumbnail(ID)).isInstanceOf(UnsupportedImageTypeException.class);
    }

    @Test
    void thumbnailRejectsMalformedContentType() {
        server.expect(requestTo(BASE + "/v1/images/" + ID + "/thumb/"))
                .andRespond(withStatus(HttpStatus.OK).header("Content-Type", "not a type").body(new byte[] {1}));
        assertThatThrownBy(() -> client.downloadThumbnail(ID)).isInstanceOf(UnsupportedImageTypeException.class);
    }

    @Test
    void thumbnailRejectsEmptyBody() {
        expectThumbnail(MediaType.IMAGE_JPEG, new byte[0]);
        assertThatThrownBy(() -> client.downloadThumbnail(ID)).isInstanceOf(UnsupportedImageTypeException.class);
    }

    @Test
    void thumbnail424IsNotRetried() {
        server.expect(requestTo(BASE + "/v1/images/" + ID + "/thumb/"))
                .andRespond(withStatus(HttpStatus.FAILED_DEPENDENCY));
        assertThatThrownBy(() -> client.downloadThumbnail(ID)).isInstanceOf(HttpClientErrorException.class);
        assertThat(sleeper.sleeps).isEmpty();
        server.verify();
    }
}
