package com.samabcde.youtubestudiocli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.UserCredentials;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class YouTubeApiTest {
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

    private static void respond(HttpExchange exchange, String json) throws IOException {
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (var body = exchange.getResponseBody()) {
            body.write(response);
        }
    }
}
