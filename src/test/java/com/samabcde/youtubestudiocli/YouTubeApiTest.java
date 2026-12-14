package com.samabcde.youtubestudiocli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.UserCredentials;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class YouTubeApiTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void listsUploadsAcrossPlaylistPagesAndHonorsLimit() throws Exception {
        AtomicInteger playlistRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/youtube/v3/channels", exchange -> respond(exchange, """
                {"items":[{"snippet":{"title":"My channel"},
                "contentDetails":{"relatedPlaylists":{"uploads":"uploads-list"}}}]}
                """));
        server.createContext("/youtube/v3/playlistItems", exchange -> {
            int requestNumber = playlistRequests.incrementAndGet();
            if (requestNumber == 1) {
                respond(exchange, """
                        {"items":[{"snippet":{"publishedAt":"2026-01-01T00:00:00Z",
                        "title":"First video","resourceId":{"videoId":"video-1"}}}],
                        "nextPageToken":"next+page"}
                        """);
            } else {
                assertEquals("pageToken=next%2Bpage",
                        exchange.getRequestURI().getRawQuery().substring(
                                exchange.getRequestURI().getRawQuery().indexOf("pageToken=")));
                respond(exchange, """
                        {"items":[{"snippet":{"publishedAt":"2026-01-02T00:00:00Z",
                        "title":"Second video","resourceId":{"videoId":"video-2"}}}]}
                        """);
            }
        });
        server.start();
        try {
            URI apiBase = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/youtube/v3");
            var videos = new YouTubeApi(credentials(), apiBase).listMyUploads(2);

            assertEquals(2, videos.size());
            assertEquals("video-1", videos.get(0).id());
            assertEquals("First video", videos.get(0).title());
            assertEquals("My channel", videos.get(1).channelTitle());
            assertEquals("video-2", videos.get(1).id());
            assertEquals(2, playlistRequests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void uploadUsesPrivateResumableUploadAndReturnsVideoId() throws Exception {
        AtomicReference<String> uploadBytes = new AtomicReference<>();
        AtomicReference<JsonNode> uploadMetadata = new AtomicReference<>();
        HttpServer server = server();
        server.createContext("/upload/youtube/v3/videos", exchange -> {
            assertEquals("Bearer test-token", exchange.getRequestHeaders().getFirst("Authorization"));
            uploadMetadata.set(JSON.readTree(exchange.getRequestBody()));
            assertEquals("private", uploadMetadata.get().path("status").path("privacyStatus").asText());
            assertEquals("application/octet-stream",
                    exchange.getRequestHeaders().getFirst("X-Upload-Content-Type"));
            exchange.getResponseHeaders().set("Location",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/upload/session");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/upload/session", exchange -> {
            assertEquals("PUT", exchange.getRequestMethod());
            assertEquals("Bearer test-token", exchange.getRequestHeaders().getFirst("Authorization"));
            uploadBytes.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, """
                    {"id":"uploaded-video","snippet":{"title":"Test upload"}}
                    """);
        });
        server.start();
        Path file = Files.createTempFile("yts-upload-test", ".bin");
        try {
            Files.writeString(file, "video bytes");
            URI apiBase = apiBase(server);

            var video = new YouTubeApi(credentials(), apiBase)
                    .uploadVideo(file, "Test upload", "description", "22", "private",
                            java.util.List.of("test", "video"), false);

            assertEquals("uploaded-video", video.id());
            assertEquals("Test upload", video.title());
            assertEquals("video bytes", uploadBytes.get());
            assertEquals("description",
                    uploadMetadata.get().path("snippet").path("description").asText());
            assertEquals(2, uploadMetadata.get().path("snippet").path("tags").size());
        } finally {
            Files.deleteIfExists(file);
            server.stop(0);
        }
    }

    @Test
    void updatePreservesUneditedSnippetAndStatusFields() throws Exception {
        AtomicReference<JsonNode> updateBody = new AtomicReference<>();
        HttpServer server = server();
        server.createContext("/youtube/v3/videos", exchange -> {
            assertEquals("Bearer test-token", exchange.getRequestHeaders().getFirst("Authorization"));
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(exchange, """
                        {"items":[{"id":"video-id",
                        "snippet":{"title":"Old title","categoryId":"24",
                        "description":"Keep this","tags":["keep","these"],
                        "defaultAudioLanguage":"fr"},
                        "status":{"privacyStatus":"private","license":"creativeCommon",
                        "embeddable":true,"publicStatsViewable":true,
                        "selfDeclaredMadeForKids":false}}]}
                        """);
            } else {
                updateBody.set(JSON.readTree(exchange.getRequestBody()));
                respond(exchange, """
                        {"id":"video-id","snippet":{"title":"New title"}}
                        """);
            }
        });
        server.start();
        try {
            var video = new YouTubeApi(credentials(), apiBase(server))
                    .updateVideo("video-id", "New title", null, null, false, "unlisted");

            assertEquals("New title", video.title());
            JsonNode snippet = updateBody.get().path("snippet");
            assertEquals("24", snippet.path("categoryId").asText());
            assertEquals("Keep this", snippet.path("description").asText());
            assertEquals("fr", snippet.path("defaultAudioLanguage").asText());
            assertEquals(2, snippet.path("tags").size());
            JsonNode status = updateBody.get().path("status");
            assertEquals("unlisted", status.path("privacyStatus").asText());
            assertEquals("creativeCommon", status.path("license").asText());
            assertTrue(status.path("embeddable").asBoolean());
            assertTrue(status.path("publicStatsViewable").asBoolean());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void deleteUsesVideoIdAndAcceptsNoContent() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        HttpServer server = server();
        server.createContext("/youtube/v3/videos", exchange -> {
            assertEquals("DELETE", exchange.getRequestMethod());
            assertEquals("Bearer test-token", exchange.getRequestHeaders().getFirst("Authorization"));
            query.set(exchange.getRequestURI().getRawQuery());
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            new YouTubeApi(credentials(), apiBase(server)).deleteVideo("video id");
            assertEquals("id=video+id", query.get());
        } finally {
            server.stop(0);
        }
    }

    private static UserCredentials credentials() {
        AccessToken token = AccessToken.newBuilder()
                .setTokenValue("test-token")
                .setExpirationTime(Date.from(Instant.now().plusSeconds(3600)))
                .build();
        return UserCredentials.newBuilder()
                .setClientId("test-client")
                .setClientSecret("test-secret")
                .setAccessToken(token)
                .build();
    }

    private static HttpServer server() throws IOException {
        return HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
    }

    private static URI apiBase(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/youtube/v3");
    }

    private static void respond(HttpExchange exchange, String json) throws IOException {
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (var body = exchange.getResponseBody()) {
            body.write(response);
        }
    }
}
