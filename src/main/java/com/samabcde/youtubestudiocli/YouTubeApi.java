package com.samabcde.youtubestudiocli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.UserCredentials;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

final class YouTubeApi {
    private static final String API_BASE = "https://youtube.googleapis.com/youtube/v3";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final UserCredentials credentials;
    private final URI apiBase;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    YouTubeApi(UserCredentials credentials) {
        this(credentials, URI.create(API_BASE));
    }

    YouTubeApi(UserCredentials credentials, URI apiBase) {
        this.credentials = credentials;
        this.apiBase = apiBase;
    }

    List<Video> listMyUploads(int limit) throws IOException, InterruptedException {
        List<Video> videos = new ArrayList<>();
        String channelPageToken = null;
        do {
            String channelUrl = apiBase + "/channels?part=contentDetails,snippet&mine=true&maxResults=50"
                    + optionalPageToken(channelPageToken);
            JsonNode channels = get(channelUrl);
            for (JsonNode channel : channels.path("items")) {
                if (videos.size() >= limit) {
                    return videos;
                }
                String uploadsPlaylist = channel.path("contentDetails")
                        .path("relatedPlaylists").path("uploads").asText("");
                if (uploadsPlaylist.isBlank()) {
                    continue;
                }

                String channelTitle = channel.path("snippet").path("title").asText("");
                String playlistPageToken = null;
                do {
                    int pageSize = Math.min(50, limit - videos.size());
                    String playlistUrl = apiBase + "/playlistItems?part=snippet&playlistId="
                            + encode(uploadsPlaylist) + "&maxResults=" + pageSize
                            + optionalPageToken(playlistPageToken);
                    JsonNode playlist = get(playlistUrl);
                    for (JsonNode item : playlist.path("items")) {
                        JsonNode snippet = item.path("snippet");
                        String videoId = snippet.path("resourceId").path("videoId").asText("");
                        if (!videoId.isBlank()) {
                            videos.add(new Video(
                                    channelTitle,
                                    snippet.path("publishedAt").asText(""),
                                    videoId,
                                    snippet.path("title").asText("")));
                            if (videos.size() >= limit) {
                                return videos;
                            }
                        }
                    }
                    playlistPageToken = playlist.path("nextPageToken").asText(null);
                } while (playlistPageToken != null);
            }
            channelPageToken = channels.path("nextPageToken").asText(null);
        } while (channelPageToken != null);
        return videos;
    }

    private JsonNode get(String url) throws IOException, InterruptedException {
        credentials.refreshIfExpired();
        String accessToken = credentials.getAccessToken().getTokenValue();
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String message = "Request failed.";
            try {
                JsonNode errorBody = JSON.readTree(response.body());
                if (errorBody != null) {
                    message = errorBody.path("error").path("message").asText(message);
                }
            } catch (IOException ignored) {
                // Preserve the HTTP status when the server does not return JSON.
            }
            throw new IOException("YouTube API error (HTTP " + response.statusCode() + "): " + message);
        }
        JsonNode body;
        try {
            body = JSON.readTree(response.body());
        } catch (IOException exception) {
            throw new IOException("YouTube API returned an unreadable response (HTTP "
                    + response.statusCode() + ").", exception);
        }
        if (body == null) {
            throw new IOException("YouTube API returned an empty response.");
        }
        return body;
    }

    private static String optionalPageToken(String token) {
        return token == null ? "" : "&pageToken=" + encode(token);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    record Video(String channelTitle, String publishedAt, String id, String title) {
    }
}
