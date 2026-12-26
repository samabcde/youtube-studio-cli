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
                    .uploadVideo(new YouTubeApi.VideoUploadOptions(
                            file, "Test upload", "description", "22", "en", null,
                            "private", null, false, null, null, null, null, null,
                            false, null, java.util.List.of(" test ", "", "   ", "video "), false));

            assertEquals("uploaded-video", video.id());
            assertEquals("Test upload", video.title());
            assertEquals("video bytes", uploadBytes.get());
            assertEquals("description",
                    uploadMetadata.get().path("snippet").path("description").asText());
            assertEquals("en",
                    uploadMetadata.get().path("snippet").path("defaultLanguage").asText());
            assertEquals(false,
                    uploadMetadata.get().path("status").path("selfDeclaredMadeForKids").asBoolean());
            assertEquals(false,
                    uploadMetadata.get().path("paidProductPlacementDetails").path("hasPaidProductPlacement").asBoolean());
            assertEquals(2, uploadMetadata.get().path("snippet").path("tags").size());
            assertEquals("test", uploadMetadata.get().path("snippet").path("tags").get(0).asText());
            assertEquals("video", uploadMetadata.get().path("snippet").path("tags").get(1).asText());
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
                    .updateVideo("video-id", new YouTubeApi.VideoUpdateOptions(
                            "New title", null, null, null, null, null, false, "unlisted",
                            null, null, null, null, null, null, null, null, null));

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

    @Test
    void getsVideoWithRequestedParts() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        HttpServer server = server();
        server.createContext("/youtube/v3/videos", exchange -> {
            assertEquals("GET", exchange.getRequestMethod());
            assertEquals("Bearer test-token", exchange.getRequestHeaders().getFirst("Authorization"));
            query.set(exchange.getRequestURI().getRawQuery());
            respond(exchange, """
                    {"items":[{"id":"vid-1","snippet":{"title":"Hello"},"statistics":{"viewCount":"42"}}]}
                    """);
        });
        server.start();
        try {
            JsonNode video = new YouTubeApi(credentials(), apiBase(server))
                    .getVideo("vid-1", java.util.List.of("snippet", "statistics"));

            assertEquals("part=snippet%2Cstatistics&id=vid-1", query.get());
            assertEquals("vid-1", video.path("id").asText());
            assertEquals("Hello", video.path("snippet").path("title").asText());
            assertEquals("42", video.path("statistics").path("viewCount").asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void listsPlaylistsAcrossPagesAndHonorsLimit() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = server();
        server.createContext("/youtube/v3/playlists", exchange -> {
            int n = requests.incrementAndGet();
            if (n == 1) {
                respond(exchange, """
                        {"items":[{"id":"pl-1","snippet":{"title":"Tutorials"},
                        "contentDetails":{"itemCount":5}}],
                        "nextPageToken":"page2"}
                        """);
            } else {
                respond(exchange, """
                        {"items":[{"id":"pl-2","snippet":{"title":"Demos"},
                        "contentDetails":{"itemCount":2}},
                        {"id":"pl-3","snippet":{"title":"Ignored"},
                        "contentDetails":{"itemCount":1}}]}
                        """);
            }
        });
        server.start();
        try {
            var playlists = new YouTubeApi(credentials(), apiBase(server)).listMyPlaylists(2);
            assertEquals(2, playlists.size());
            assertEquals("pl-1", playlists.get(0).id());
            assertEquals(5, playlists.get(0).itemCount());
            assertEquals("Tutorials", playlists.get(0).title());
            assertEquals("pl-2", playlists.get(1).id());
            assertEquals(2, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void uploadIncludesOptionalMetadataPartsWhenSpecified() throws Exception {
        AtomicReference<String> query = new AtomicReference<>();
        AtomicReference<JsonNode> uploadMetadata = new AtomicReference<>();
        HttpServer server = server();
        server.createContext("/upload/youtube/v3/videos", exchange -> {
            query.set(exchange.getRequestURI().getRawQuery());
            uploadMetadata.set(JSON.readTree(exchange.getRequestBody()));
            exchange.getResponseHeaders().set("Location",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/upload/session");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/upload/session", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, """
                    {"id":"uploaded-video","snippet":{"title":"Rich upload"}}
                    """);
        });
        server.start();
        Path file = Files.createTempFile("yts-rich-upload", ".bin");
        try {
            Files.writeString(file, "video bytes");
            JsonNode localizations = JSON.readTree("""
                    {"es":{"title":"Titulo","description":"Descripcion"}}
                    """);
            new YouTubeApi(credentials(), apiBase(server)).uploadVideo(
                    new YouTubeApi.VideoUploadOptions(
                            file, "Rich upload", "desc", "28", "en", "en-US",
                            "private", "2027-01-01T12:00:00Z", true, true,
                            "creativeCommon", false, false, "2026-12-01T00:00:00Z",
                            true, localizations, java.util.List.of("a"), true));

            assertTrue(query.get().contains(
                    "part=snippet,status,recordingDetails,paidProductPlacementDetails,localizations"));
            JsonNode meta = uploadMetadata.get();
            assertEquals("en-US", meta.path("snippet").path("defaultAudioLanguage").asText());
            assertEquals("2027-01-01T12:00:00Z", meta.path("status").path("publishAt").asText());
            assertTrue(meta.path("status").path("selfDeclaredMadeForKids").asBoolean());
            assertTrue(meta.path("status").path("containsSyntheticMedia").asBoolean());
            assertEquals("creativeCommon", meta.path("status").path("license").asText());
            assertEquals(false, meta.path("status").path("embeddable").asBoolean());
            assertEquals(false, meta.path("status").path("publicStatsViewable").asBoolean());
            assertEquals("2026-12-01T00:00:00Z", meta.path("recordingDetails").path("recordingDate").asText());
            assertTrue(meta.path("paidProductPlacementDetails").path("hasPaidProductPlacement").asBoolean());
            assertEquals("Titulo", meta.path("localizations").path("es").path("title").asText());
        } finally {
            Files.deleteIfExists(file);
            server.stop(0);
        }
    }

    @Test
    void setsThumbnailAddsToPlaylistAndUploadsCaption() throws Exception {
        AtomicReference<String> thumbnailQuery = new AtomicReference<>();
        AtomicReference<byte[]> thumbnailBytes = new AtomicReference<>();
        AtomicReference<JsonNode> playlistBody = new AtomicReference<>();
        AtomicReference<JsonNode> captionMeta = new AtomicReference<>();
        AtomicReference<String> captionBytes = new AtomicReference<>();

        HttpServer server = server();
        server.createContext("/upload/youtube/v3/thumbnails/set", exchange -> {
            assertEquals("POST", exchange.getRequestMethod());
            thumbnailQuery.set(exchange.getRequestURI().getRawQuery());
            thumbnailBytes.set(exchange.getRequestBody().readAllBytes());
            respond(exchange, "{\"items\":[]}");
        });
        server.createContext("/youtube/v3/playlistItems", exchange -> {
            assertEquals("POST", exchange.getRequestMethod());
            playlistBody.set(JSON.readTree(exchange.getRequestBody()));
            respond(exchange, "{\"id\":\"pi-1\"}");
        });
        server.createContext("/upload/youtube/v3/captions", exchange -> {
            captionMeta.set(JSON.readTree(exchange.getRequestBody()));
            exchange.getResponseHeaders().set("Location",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/upload/caption-session");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/upload/caption-session", exchange -> {
            captionBytes.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, "{\"id\":\"cap-1\"}");
        });
        server.start();

        Path thumb = Files.createTempFile("yts-thumb", ".png");
        Path caption = Files.createTempFile("yts-caption", ".srt");
        try {
            Files.writeString(thumb, "png-data");
            Files.writeString(caption, "1\n00:00:00,000 --> 00:00:02,000\nHello\n");

            var api = new YouTubeApi(credentials(), apiBase(server));
            api.setThumbnail("vid-1", thumb);
            api.addVideoToPlaylist("pl-1", "vid-1");
            api.uploadCaption("vid-1", caption, "en", "English");

            assertEquals("videoId=vid-1", thumbnailQuery.get());
            assertEquals("png-data", new String(thumbnailBytes.get(), StandardCharsets.UTF_8));
            assertEquals("pl-1", playlistBody.get().path("snippet").path("playlistId").asText());
            assertEquals("vid-1", playlistBody.get().path("snippet").path("resourceId").path("videoId").asText());
            assertEquals("youtube#video", playlistBody.get().path("snippet").path("resourceId").path("kind").asText());
            assertEquals("vid-1", captionMeta.get().path("snippet").path("videoId").asText());
            assertEquals("en", captionMeta.get().path("snippet").path("language").asText());
            assertEquals("English", captionMeta.get().path("snippet").path("name").asText());
            assertTrue(captionBytes.get().contains("Hello"));
        } finally {
            Files.deleteIfExists(thumb);
            Files.deleteIfExists(caption);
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
