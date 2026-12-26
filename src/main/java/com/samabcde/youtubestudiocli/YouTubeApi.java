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

    JsonNode getVideo(String videoId, List<String> parts) throws IOException, InterruptedException {
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("At least one part must be specified.");
        }
        JsonNode response = get(apiBase + "/videos?part=" + encode(String.join(",", parts))
                + "&id=" + encode(videoId));
        JsonNode video = response.path("items").path(0);
        if (video.isMissingNode()) {
            throw new IOException("Video not found or not accessible: " + videoId);
        }
        return video;
    }

    List<Playlist> listMyPlaylists(int limit) throws IOException, InterruptedException {
        List<Playlist> playlists = new ArrayList<>();
        String pageToken = null;
        do {
            int pageSize = Math.min(50, limit - playlists.size());
            String url = apiBase + "/playlists?part=snippet,contentDetails&mine=true&maxResults="
                    + pageSize + optionalPageToken(pageToken);
            JsonNode response = get(url);
            for (JsonNode item : response.path("items")) {
                String id = item.path("id").asText("");
                if (!id.isBlank()) {
                    playlists.add(new Playlist(
                            id,
                            item.path("contentDetails").path("itemCount").asInt(0),
                            item.path("snippet").path("title").asText("")));
                    if (playlists.size() >= limit) {
                        return playlists;
                    }
                }
            }
            pageToken = response.path("nextPageToken").asText(null);
        } while (pageToken != null);
        return playlists;
    }

    Video uploadVideo(VideoUploadOptions options) throws IOException, InterruptedException {
        ObjectNode snippet = JSON.createObjectNode()
                .put("title", options.title())
                .put("description", options.description())
                .put("categoryId", options.categoryId())
                .put("defaultLanguage", options.defaultLanguage());
        if (options.defaultAudioLanguage() != null) {
            snippet.put("defaultAudioLanguage", options.defaultAudioLanguage());
        }
        List<String> normalizedTags = normalizeTags(options.tags());
        if (!normalizedTags.isEmpty()) {
            ArrayNode tagArray = snippet.putArray("tags");
            normalizedTags.forEach(tagArray::add);
        }

        ObjectNode status = JSON.createObjectNode()
                .put("privacyStatus", options.privacy().toLowerCase(Locale.ROOT))
                .put("selfDeclaredMadeForKids", options.selfDeclaredMadeForKids());
        putIfNotNull(status, "publishAt", options.publishAt());
        putIfNotNull(status, "containsSyntheticMedia", options.containsSyntheticMedia());
        putIfNotNull(status, "license", options.license());
        putIfNotNull(status, "embeddable", options.embeddable());
        putIfNotNull(status, "publicStatsViewable", options.publicStatsViewable());

        List<String> parts = new ArrayList<>(List.of("snippet", "status"));
        ObjectNode metadata = JSON.createObjectNode();
        metadata.set("snippet", snippet);
        metadata.set("status", status);

        if (options.recordingDate() != null) {
            metadata.set("recordingDetails", JSON.createObjectNode()
                    .put("recordingDate", options.recordingDate()));
            parts.add("recordingDetails");
        }
        metadata.set("paidProductPlacementDetails", JSON.createObjectNode()
                .put("hasPaidProductPlacement", options.hasPaidProductPlacement()));
        parts.add("paidProductPlacementDetails");

        if (options.localizations() != null) {
            metadata.set("localizations", options.localizations());
            parts.add("localizations");
        }

        long contentLength = Files.size(options.file());
        String contentType = Files.probeContentType(options.file());
        if (contentType == null || !contentType.startsWith("video/")) {
            contentType = "application/octet-stream";
        }
        URI initiationUri = URI.create(uploadBase()
                + "/upload/youtube/v3/videos?uploadType=resumable&part=" + String.join(",", parts)
                + "&notifySubscribers=" + options.notifySubscribers());
        JsonNode uploaded = resumableUpload(initiationUri, metadata, options.file(), contentType, contentLength);
        String id = uploaded.path("id").asText("");
        if (id.isBlank()) {
            throw new IOException("YouTube accepted the upload but returned no video ID.");
        }
        return new Video("", "", id, uploaded.path("snippet").path("title").asText(options.title()));
    }

    Video updateVideo(String videoId, VideoUpdateOptions options) throws IOException, InterruptedException {
        boolean updateSnippet = options.title() != null
                || options.description() != null
                || options.categoryId() != null
                || options.defaultLanguage() != null
                || options.defaultAudioLanguage() != null
                || options.tags() != null
                || options.clearTags();
        boolean updateStatus = options.privacy() != null
                || options.publishAt() != null
                || options.selfDeclaredMadeForKids() != null
                || options.containsSyntheticMedia() != null
                || options.license() != null
                || options.embeddable() != null
                || options.publicStatsViewable() != null;
        boolean updateRecordingDetails = options.recordingDate() != null;
        boolean updatePaidPlacement = options.hasPaidProductPlacement() != null;
        boolean updateLocalizations = options.localizations() != null;

        List<String> fetchParts = new ArrayList<>();
        if (updateSnippet) {
            fetchParts.add("snippet");
        }
        if (updateStatus) {
            fetchParts.add("status");
        }
        List<String> putParts = new ArrayList<>(fetchParts);
        if (updateRecordingDetails) {
            putParts.add("recordingDetails");
        }
        if (updatePaidPlacement) {
            putParts.add("paidProductPlacementDetails");
        }
        if (updateLocalizations) {
            putParts.add("localizations");
        }

        JsonNode currentVideo = JSON.createObjectNode();
        if (!fetchParts.isEmpty()) {
            JsonNode existing = get(apiBase + "/videos?part=" + String.join(",", fetchParts)
                    + "&id=" + encode(videoId));
            currentVideo = existing.path("items").path(0);
            if (currentVideo.isMissingNode()) {
                throw new IOException("Video not found or not accessible: " + videoId);
            }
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
                    .put("title", options.title() == null ? currentTitle : options.title())
                    .put("categoryId", options.categoryId() == null ? currentCategory : options.categoryId())
                    .put("description", options.description() == null
                            ? currentSnippet.path("description").asText("") : options.description());
            JsonNode currentTags = currentSnippet.path("tags");
            if (options.tags() != null) {
                ArrayNode tagArray = snippet.putArray("tags");
                normalizeTags(options.tags()).forEach(tagArray::add);
            } else if (options.clearTags()) {
                snippet.putArray("tags");
            } else if (currentTags.isArray()) {
                snippet.set("tags", currentTags.deepCopy());
            }
            if (options.defaultLanguage() != null) {
                snippet.put("defaultLanguage", options.defaultLanguage());
            } else {
                copyIfPresent(currentSnippet, snippet, "defaultLanguage");
            }
            if (options.defaultAudioLanguage() != null) {
                snippet.put("defaultAudioLanguage", options.defaultAudioLanguage());
            } else {
                copyIfPresent(currentSnippet, snippet, "defaultAudioLanguage");
            }
            update.set("snippet", snippet);
        }
        if (updateStatus) {
            JsonNode currentStatus = currentVideo.path("status");
            if (!currentStatus.isObject() || currentStatus.path("privacyStatus").isMissingNode()) {
                throw new IOException("YouTube did not return the existing video status; refusing to overwrite it.");
            }
            ObjectNode status = JSON.createObjectNode()
                    .put("privacyStatus", options.privacy() == null
                            ? currentStatus.path("privacyStatus").asText()
                            : options.privacy().toLowerCase(Locale.ROOT));
            for (String field : List.of("publishAt", "license", "embeddable", "publicStatsViewable",
                    "selfDeclaredMadeForKids", "containsSyntheticMedia")) {
                copyIfPresent(currentStatus, status, field);
            }
            putIfNotNull(status, "publishAt", options.publishAt());
            putIfNotNull(status, "license", options.license());
            putIfNotNull(status, "embeddable", options.embeddable());
            putIfNotNull(status, "publicStatsViewable", options.publicStatsViewable());
            putIfNotNull(status, "selfDeclaredMadeForKids", options.selfDeclaredMadeForKids());
            putIfNotNull(status, "containsSyntheticMedia", options.containsSyntheticMedia());
            update.set("status", status);
        }
        if (updateRecordingDetails) {
            update.set("recordingDetails", JSON.createObjectNode()
                    .put("recordingDate", options.recordingDate()));
        }
        if (updatePaidPlacement) {
            update.set("paidProductPlacementDetails", JSON.createObjectNode()
                    .put("hasPaidProductPlacement", options.hasPaidProductPlacement()));
        }
        if (updateLocalizations) {
            update.set("localizations", options.localizations());
        }

        JsonNode updated = sendJson("PUT", apiBase + "/videos?part=" + String.join(",", putParts), update);
        return new Video("", "", videoId, updated.path("snippet").path("title").asText(
                options.title() == null ? currentVideo.path("snippet").path("title").asText("") : options.title()));
    }

    void setThumbnail(String videoId, Path thumbnailFile) throws IOException, InterruptedException {
        String contentType = Files.probeContentType(thumbnailFile);
        if (!"image/jpeg".equals(contentType) && !"image/png".equals(contentType)) {
            contentType = "application/octet-stream";
        }
        URI uri = URI.create(uploadBase() + "/upload/youtube/v3/thumbnails/set?videoId=" + encode(videoId));
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMinutes(2))
                .header("Authorization", "Bearer " + accessToken())
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofFile(thumbnailFile))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw apiError(response.statusCode(), response.body());
        }
    }

    void addVideoToPlaylist(String playlistId, String videoId) throws IOException, InterruptedException {
        ObjectNode body = JSON.createObjectNode();
        ObjectNode snippet = body.putObject("snippet");
        snippet.put("playlistId", playlistId);
        snippet.putObject("resourceId")
                .put("kind", "youtube#video")
                .put("videoId", videoId);
        sendJson("POST", apiBase + "/playlistItems?part=snippet", body);
    }

    void uploadCaption(String videoId, Path captionFile, String language, String name)
            throws IOException, InterruptedException {
        ObjectNode snippet = JSON.createObjectNode()
                .put("videoId", videoId)
                .put("language", language)
                .put("name", name == null ? "" : name);
        ObjectNode metadata = JSON.createObjectNode();
        metadata.set("snippet", snippet);

        long contentLength = Files.size(captionFile);
        URI initiationUri = URI.create(uploadBase()
                + "/upload/youtube/v3/captions?uploadType=resumable&part=snippet");
        resumableUpload(initiationUri, metadata, captionFile, "application/octet-stream", contentLength);
    }

    private JsonNode resumableUpload(
            URI initiationUri, ObjectNode metadata, Path file, String contentType, long contentLength)
            throws IOException, InterruptedException {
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
        return parseJson(uploadResponse.body(), uploadResponse.statusCode());
    }

    private String uploadBase() {
        return apiBase.getScheme() + "://" + apiBase.getAuthority();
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

    static JsonNode readLocalizationsFile(Path path) throws IOException {
        JsonNode node = JSON.readTree(Files.readString(path, StandardCharsets.UTF_8));
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("--localizations file must contain a JSON object.");
        }
        return node;
    }

    private static List<String> normalizeTags(List<String> tags) {
        return tags.stream()
                .filter(tag -> tag != null)
                .map(String::trim)
                .filter(tag -> !tag.isEmpty())
                .toList();
    }

    private static void putIfNotNull(ObjectNode target, String field, String value) {
        if (value != null) {
            target.put(field, value);
        }
    }

    private static void putIfNotNull(ObjectNode target, String field, Boolean value) {
        if (value != null) {
            target.put(field, value);
        }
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

    record Playlist(String id, int itemCount, String title) {
    }

    record VideoUploadOptions(
            Path file,
            String title,
            String description,
            String categoryId,
            String defaultLanguage,
            String defaultAudioLanguage,
            String privacy,
            String publishAt,
            boolean selfDeclaredMadeForKids,
            Boolean containsSyntheticMedia,
            String license,
            Boolean embeddable,
            Boolean publicStatsViewable,
            String recordingDate,
            boolean hasPaidProductPlacement,
            JsonNode localizations,
            List<String> tags,
            boolean notifySubscribers) {
    }

    record VideoUpdateOptions(
            String title,
            String description,
            String categoryId,
            String defaultLanguage,
            String defaultAudioLanguage,
            List<String> tags,
            boolean clearTags,
            String privacy,
            String publishAt,
            Boolean selfDeclaredMadeForKids,
            Boolean containsSyntheticMedia,
            String license,
            Boolean embeddable,
            Boolean publicStatsViewable,
            String recordingDate,
            Boolean hasPaidProductPlacement,
            JsonNode localizations) {
        boolean hasVideoResourceUpdates() {
            return title != null
                    || description != null
                    || categoryId != null
                    || defaultLanguage != null
                    || defaultAudioLanguage != null
                    || tags != null
                    || clearTags
                    || privacy != null
                    || publishAt != null
                    || selfDeclaredMadeForKids != null
                    || containsSyntheticMedia != null
                    || license != null
                    || embeddable != null
                    || publicStatsViewable != null
                    || recordingDate != null
                    || hasPaidProductPlacement != null
                    || localizations != null;
        }
    }
}
