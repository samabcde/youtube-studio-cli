package com.samabcde.youtubestudiocli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.auth.oauth2.UserCredentials;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    Video uploadVideo(
            Path file,
            String title,
            String description,
            String categoryId,
            String privacy,
            List<String> tags,
            boolean notifySubscribers) throws IOException, InterruptedException {
        ObjectNode snippet = JSON.createObjectNode()
                .put("title", title)
                .put("description", description)
                .put("categoryId", categoryId);
        if (!tags.isEmpty()) {
            ArrayNode tagArray = snippet.putArray("tags");
            tags.forEach(tagArray::add);
        }
        ObjectNode metadata = JSON.createObjectNode();
        metadata.set("snippet", snippet);
        metadata.set("status", JSON.createObjectNode().put("privacyStatus", privacy.toLowerCase(Locale.ROOT)));

        long contentLength = Files.size(file);
        String contentType = Files.probeContentType(file);
        if (contentType == null || !contentType.startsWith("video/")) {
            contentType = "application/octet-stream";
        }
        URI initiationUri = URI.create(apiBase.getScheme() + "://" + apiBase.getAuthority()
                + "/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status&notifySubscribers="
                + notifySubscribers);
        HttpRequest initiation = HttpRequest.newBuilder(initiationUri)
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + accessToken())
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", contentType)
                .header("X-Upload-Content-Length", Long.toString(contentLength))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(metadata)))
                .build();
        HttpResponse<String> initiationResponse = httpClient.send(
                initiation, HttpResponse.BodyHandlers.ofString());
        if (initiationResponse.statusCode() < 200 || initiationResponse.statusCode() >= 300) {
            throw apiError(initiationResponse.statusCode(), initiationResponse.body());
        }
        String location = initiationResponse.headers().firstValue("Location")
                .orElseThrow(() -> new IOException("YouTube upload response did not include an upload URL."));
        URI uploadUri = URI.create(location);
        if (!uploadUri.getScheme().equalsIgnoreCase(initiationUri.getScheme())
                || !uploadUri.getAuthority().equalsIgnoreCase(initiationUri.getAuthority())) {
            throw new IOException("YouTube returned an upload URL on an unexpected host.");
        }

        HttpRequest uploadRequest = HttpRequest.newBuilder(uploadUri)
                .header("Authorization", "Bearer " + accessToken())
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofFile(file))
                .build();
        HttpResponse<String> uploadResponse = httpClient.send(
                uploadRequest, HttpResponse.BodyHandlers.ofString());
        if (uploadResponse.statusCode() < 200 || uploadResponse.statusCode() >= 300) {
            throw apiError(uploadResponse.statusCode(), uploadResponse.body());
        }
        JsonNode uploaded = parseJson(uploadResponse.body(), uploadResponse.statusCode());
        String id = uploaded.path("id").asText("");
        if (id.isBlank()) {
            throw new IOException("YouTube accepted the upload but returned no video ID.");
        }
        return new Video("", "", id, uploaded.path("snippet").path("title").asText(title));
    }

    Video updateVideo(
            String videoId,
            String title,
            String description,
            List<String> tags,
            boolean clearTags,
            String privacy) throws IOException, InterruptedException {
        boolean updateSnippet = title != null || description != null || tags != null || clearTags;
        boolean updateStatus = privacy != null;
        String part = updateSnippet && updateStatus ? "snippet,status" : updateSnippet ? "snippet" : "status";
        JsonNode existing = get(apiBase + "/videos?part=" + part + "&id=" + encode(videoId));
        JsonNode currentVideo = existing.path("items").path(0);
        if (currentVideo.isMissingNode()) {
            throw new IOException("Video not found or not accessible: " + videoId);
        }

        ObjectNode update = JSON.createObjectNode().put("id", videoId);
        if (updateSnippet) {
            JsonNode currentSnippet = currentVideo.path("snippet");
            String currentTitle = currentSnippet.path("title").asText("");
            String currentCategory = currentSnippet.path("categoryId").asText("");
            if (currentTitle.isBlank() || currentCategory.isBlank()) {
                throw new IOException("YouTube did not return the existing title and category for video "
                        + videoId + "; refusing to overwrite its snippet.");
            }
            ObjectNode snippet = JSON.createObjectNode()
                    .put("title", title == null ? currentTitle : title)
                    .put("categoryId", currentCategory)
                    .put("description", description == null
                            ? currentSnippet.path("description").asText("") : description);
            JsonNode currentTags = currentSnippet.path("tags");
            if (tags != null) {
                ArrayNode tagArray = snippet.putArray("tags");
                tags.forEach(tagArray::add);
            } else if (clearTags) {
                snippet.putArray("tags");
            } else if (currentTags.isArray()) {
                snippet.set("tags", currentTags.deepCopy());
            }
            copyIfPresent(currentSnippet, snippet, "defaultLanguage");
            copyIfPresent(currentSnippet, snippet, "defaultAudioLanguage");
            update.set("snippet", snippet);
        }
        if (updateStatus) {
            JsonNode currentStatus = currentVideo.path("status");
            if (!currentStatus.isObject() || currentStatus.path("privacyStatus").isMissingNode()) {
                throw new IOException("YouTube did not return the existing video status; refusing to overwrite it.");
            }
            ObjectNode status = JSON.createObjectNode()
                    .put("privacyStatus", privacy.toLowerCase(Locale.ROOT));
            for (String field : List.of("license", "embeddable", "publicStatsViewable",
                    "selfDeclaredMadeForKids", "containsSyntheticMedia")) {
                copyIfPresent(currentStatus, status, field);
            }
            update.set("status", status);
        }

        JsonNode updated = sendJson("PUT", apiBase + "/videos?part=" + part, update);
        return new Video("", "", videoId, updated.path("snippet").path("title").asText(
                title == null ? currentVideo.path("snippet").path("title").asText("") : title));
    }

    void deleteVideo(String videoId) throws IOException, InterruptedException {
        URI uri = URI.create(apiBase + "/videos?id=" + encode(videoId));
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + accessToken())
                .DELETE()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw apiError(response.statusCode(), response.body());
        }
    }

    private JsonNode sendJson(String method, String url, ObjectNode body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + accessToken())
                .header("Content-Type", "application/json; charset=UTF-8")
                .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw apiError(response.statusCode(), response.body());
        }
        return parseJson(response.body(), response.statusCode());
    }

    private JsonNode get(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + accessToken())
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw apiError(response.statusCode(), response.body());
        }
        return parseJson(response.body(), response.statusCode());
    }

    private String accessToken() throws IOException {
        credentials.refreshIfExpired();
        if (credentials.getAccessToken() == null) {
            throw new IOException("YouTube authorization has expired. Run `yts auth login` again.");
        }
        return credentials.getAccessToken().getTokenValue();
    }

    private static JsonNode parseJson(String responseBody, int statusCode) throws IOException {
        JsonNode body;
        try {
            body = JSON.readTree(responseBody);
        } catch (IOException exception) {
            throw new IOException("YouTube API returned an unreadable response (HTTP "
                    + statusCode + ").", exception);
        }
        if (body == null) {
            throw new IOException("YouTube API returned an empty response.");
        }
        return body;
    }

    private static IOException apiError(int statusCode, String responseBody) {
        String message = "Request failed.";
        try {
            JsonNode errorBody = JSON.readTree(responseBody);
            if (errorBody != null) {
                message = errorBody.path("error").path("message").asText(message);
            }
        } catch (IOException ignored) {
            // Preserve the HTTP status when the server does not return JSON.
        }
        return new IOException("YouTube API error (HTTP " + statusCode + "): " + message);
    }

    private static void copyIfPresent(JsonNode source, ObjectNode destination, String field) {
        JsonNode value = source.get(field);
        if (value != null && !value.isNull()) {
            destination.set(field, value.deepCopy());
        }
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
