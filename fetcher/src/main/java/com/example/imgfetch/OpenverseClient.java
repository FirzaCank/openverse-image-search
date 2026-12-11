package com.example.imgfetch;

import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class OpenverseClient {

    private static final String USER_AGENT = "image-search-fetcher/0.1";
    private static final Map<String, String> EXTENSIONS = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/webp", "webp",
            "image/gif", "gif");

    private final RestClient client;
    private final HttpRetry retry;

    public OpenverseClient(RestClient.Builder builder, FetcherProperties properties, HttpRetry retry) {
        this.client = builder
                .baseUrl(properties.baseUrl())
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .build();
        this.retry = retry;
    }

    public SearchPage search(String imageClass, int page) {
        SearchPage result = retry.call(() -> client.get()
                .uri("/v1/images/?q={q}&page={page}&page_size=20&mature=false", imageClass, page)
                .retrieve()
                .body(SearchPage.class));
        return result == null ? new SearchPage(0, null) : result;
    }

    public Thumbnail downloadThumbnail(String id) {
        ResponseEntity<byte[]> response;
        try {
            response = retry.call(() -> client.get()
                    .uri("/v1/images/{id}/thumb/", id)
                    .retrieve()
                    .toEntity(byte[].class));
        } catch (InvalidMediaTypeException e) {
            // The client throws this while it reads a malformed Content-Type header.
            throw new UnsupportedImageTypeException("Malformed content type");
        }
        MediaType type = response.getHeaders().getContentType();
        String extension = type == null ? null : EXTENSIONS.get(type.getType() + "/" + type.getSubtype());
        if (extension == null) {
            throw new UnsupportedImageTypeException("Unsupported content type: " + type);
        }
        byte[] bytes = response.getBody();
        if (bytes == null || bytes.length == 0) {
            throw new UnsupportedImageTypeException("Empty thumbnail body");
        }
        return new Thumbnail(bytes, extension);
    }
}
