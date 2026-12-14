package com.samabcde.youtubestudiocli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.ClientId;
import com.google.auth.oauth2.DefaultPKCEProvider;
import com.google.auth.oauth2.TokenStore;
import com.google.auth.oauth2.UserAuthorizer;
import com.google.auth.oauth2.UserCredentials;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class OAuthService {
    private static final String USER_ID = "youtube-account";
    private static final String YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path CONFIG_DIRECTORY = configDirectory();
    private static final Path CLIENT_FILE = CONFIG_DIRECTORY.resolve("oauth-client.json");
    private static final Path TOKEN_FILE = CONFIG_DIRECTORY.resolve("tokens.json");

    private OAuthService() {
    }

    static void login(Path clientSecretsPath) throws Exception {
        if (!Files.isRegularFile(clientSecretsPath)) {
            throw new IOException("OAuth client file does not exist: " + clientSecretsPath);
        }
        byte[] clientJson = Files.readAllBytes(clientSecretsPath);
        ClientId clientId = readDesktopClient(clientJson);

        HttpServer callbackServer = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        String state = randomUrlSafe(32);
        URI callbackUri = URI.create("http://127.0.0.1:" +
                callbackServer.getAddress().getPort() + "/oauth2callback");
        UserAuthorizer authorizer = newAuthorizer(clientId, callbackUri);
        AtomicReference<String> authorizationCode = new AtomicReference<>();
        AtomicReference<String> callbackError = new AtomicReference<>();
        CountDownLatch callbackReceived = new CountDownLatch(1);
        callbackServer.createContext("/oauth2callback", exchange ->
                handleCallback(exchange, state, authorizationCode, callbackError, callbackReceived));

        try {
            writePrivateFile(CLIENT_FILE, new String(clientJson, StandardCharsets.UTF_8));
            callbackServer.start();
            URI authorizationUri = authorizer.getAuthorizationUrl(null, state, null).toURI();
            System.out.println("Opening your browser to authorize YouTube access...");
            try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(authorizationUri);
                } else {
                    System.out.println("Open this URL in your browser:\n" + authorizationUri);
                }
            } catch (IOException | UnsupportedOperationException exception) {
                System.out.println("Could not open a browser automatically.");
                System.out.println("Open this URL in your browser:\n" + authorizationUri);
            }

            if (!callbackReceived.await(Duration.ofMinutes(3).toSeconds(), TimeUnit.SECONDS)) {
                throw new IOException("Authorization timed out. Run `yts auth login` to try again.");
            }
            if (callbackError.get() != null) {
                throw new IOException(callbackError.get());
            }
            authorizer.getAndStoreCredentialsFromCode(USER_ID, authorizationCode.get(), callbackUri);
        } finally {
            callbackServer.stop(0);
        }
    }

    static UserCredentials loadCredentials() throws IOException {
        if (!Files.isRegularFile(CLIENT_FILE) || !Files.isRegularFile(TOKEN_FILE)) {
            return null;
        }
        ClientId clientId = readDesktopClient(Files.readAllBytes(CLIENT_FILE));
        UserAuthorizer authorizer = newAuthorizer(clientId, null);
        UserCredentials credentials = authorizer.getCredentials(USER_ID);
        if (credentials != null) {
            credentials.refreshIfExpired();
        }
        return credentials;
    }

    static void logout() throws IOException {
        if (!Files.isRegularFile(CLIENT_FILE) || !Files.isRegularFile(TOKEN_FILE)) {
            Files.deleteIfExists(TOKEN_FILE);
            return;
        }
        ClientId clientId = readDesktopClient(Files.readAllBytes(CLIENT_FILE));
        newAuthorizer(clientId, null).revokeAuthorization(USER_ID);
    }

    private static UserAuthorizer newAuthorizer(ClientId clientId, URI callbackUri) {
        UserAuthorizer.Builder builder = UserAuthorizer.newBuilder()
                .setClientId(clientId)
                .setScopes(java.util.List.of(YOUTUBE_SCOPE))
                .setTokenStore(new FileTokenStore());
        if (callbackUri != null) {
            builder.setCallbackUri(callbackUri);
            builder.setPKCEProvider(new DefaultPKCEProvider());
        }
        return builder.build();
    }

    private static ClientId readDesktopClient(byte[] content) throws IOException {
        JsonNode root = JSON.readTree(content);
        if (root == null) {
            throw new IOException("OAuth client file is empty or does not contain valid JSON.");
        }
        JsonNode installed = root.path("installed");
        if (!installed.isObject()) {
            throw new IOException("OAuth client JSON must be for a Desktop app (contain an `installed` object).");
        }
        String clientId = installed.path("client_id").asText("");
        String clientSecret = installed.path("client_secret").asText("");
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw new IOException("OAuth client JSON is missing its client_id or client_secret.");
        }
        return ClientId.of(clientId, clientSecret);
    }

    private static void handleCallback(
            HttpExchange exchange,
            String expectedState,
            AtomicReference<String> authorizationCode,
            AtomicReference<String> callbackError,
            CountDownLatch callbackReceived) throws IOException {
        if (!"GET".equals(exchange.getRequestMethod())) {
            respond(exchange, 405, "This authorization callback only accepts GET requests.");
            return;
        }

        Map<String, String> parameters;
        try {
            parameters = parseQuery(exchange.getRequestURI().getRawQuery());
        } catch (IllegalArgumentException exception) {
            callbackError.set("Authorization callback contained invalid parameters.");
            respond(exchange, 400, callbackError.get());
            callbackReceived.countDown();
            return;
        }
        String receivedState = parameters.getOrDefault("state", "");
        if (!MessageDigest.isEqual(
                expectedState.getBytes(StandardCharsets.UTF_8),
                receivedState.getBytes(StandardCharsets.UTF_8))) {
            callbackError.set("Authorization callback state did not match; the response was rejected.");
            respond(exchange, 400, callbackError.get());
        } else if (parameters.containsKey("error")) {
            callbackError.set("Google authorization failed: " + parameters.get("error"));
            respond(exchange, 400, callbackError.get());
        } else if (parameters.getOrDefault("code", "").isBlank()) {
            callbackError.set("Google authorization callback did not include an authorization code.");
            respond(exchange, 400, callbackError.get());
        } else {
            authorizationCode.set(parameters.get("code"));
            respond(exchange, 200, "Authorization received. You can close this browser window.");
        }
        callbackReceived.countDown();
    }

    private static void respond(HttpExchange exchange, int status, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (var responseBody = exchange.getResponseBody()) {
            responseBody.write(body);
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> parameters = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return parameters;
        }
        for (String part : query.split("&")) {
            String[] pair = part.split("=", 2);
            String key = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
            String value = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
            if (parameters.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("Duplicate query parameter.");
            }
        }
        return parameters;
    }

    private static String randomUrlSafe(int byteCount) {
        byte[] bytes = new byte[byteCount];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Path configDirectory() {
        String os = System.getProperty("os.name").toLowerCase();
        if (os.startsWith("windows")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) {
                return Path.of(appData, "yts");
            }
        } else if (os.contains("mac")) {
            return Path.of(System.getProperty("user.home"), "Library", "Application Support", "yts");
        } else {
            String xdgConfigHome = System.getenv("XDG_CONFIG_HOME");
            if (xdgConfigHome != null && !xdgConfigHome.isBlank()) {
                return Path.of(xdgConfigHome, "yts");
            }
        }
        return Path.of(System.getProperty("user.home"), ".config", "yts");
    }

    private static void writePrivateFile(Path destination, String content) throws IOException {
        Path directory = destination.getParent();
        if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(destination)) {
            throw new IOException("Refusing to write OAuth data through a symbolic link.");
        }
        Files.createDirectories(directory);
        setOwnerOnlyPermissions(directory, true);

        Path temporaryFile = Files.createTempFile(directory, "yts-", ".tmp");
        try {
            Files.writeString(temporaryFile, content, StandardCharsets.UTF_8);
            setOwnerOnlyPermissions(temporaryFile, false);
            try {
                Files.move(temporaryFile, destination,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporaryFile, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    private static void setOwnerOnlyPermissions(Path path, boolean directory) throws IOException {
        try {
            var permissions = directory
                    ? EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE)
                    : EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            // Windows user profile directories use the account's default access controls.
        }
    }

    private static final class FileTokenStore implements TokenStore {
        @Override
        public String load(String id) throws IOException {
            return Files.isRegularFile(TOKEN_FILE)
                    ? Files.readString(TOKEN_FILE, StandardCharsets.UTF_8)
                    : null;
        }

        @Override
        public void store(String id, String tokens) throws IOException {
            writePrivateFile(TOKEN_FILE, tokens);
        }

        @Override
        public void delete(String id) throws IOException {
            Files.deleteIfExists(TOKEN_FILE);
        }
    }
}
